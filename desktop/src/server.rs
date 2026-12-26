use crate::{base64, seal};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const MAX_HEADER_BYTES: usize = 8 * 1024;
pub const MAX_BODY_BYTES: usize = 256 * 1024;
const IO_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_AGE_MS: u64 = 5 * 60 * 1000;

type Seen = Mutex<HashMap<[u8; seal::NONCE_BYTES], u64>>;

pub type Handler = Arc<dyn Fn(&str, u64) -> Result<(), String> + Send + Sync>;

pub type RelaySource = Arc<dyn Fn() -> String + Send + Sync>;

#[derive(Clone)]
pub struct Sources {
    pub handler: Handler,
    pub clipboard: ClipboardSource,
    pub commands: CommandSource,
    pub relay: RelaySource,
}

pub type ClipboardSource = Arc<dyn Fn(Option<i64>) -> (i64, Option<String>) + Send + Sync>;

pub type CommandSource = Arc<dyn Fn(i64) -> String + Send + Sync>;

enum Request {
    Events(String, u64, String, Vec<u8>),
    Commands(i64, String, Vec<u8>),
    Clipboard(Option<i64>, String, Vec<u8>),
}

pub type Key = Arc<Mutex<String>>;

fn run_id() -> u128 {
    static RUN: OnceLock<u128> = OnceLock::new();
    *RUN.get_or_init(|| SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_nanos()))
}

pub fn serve(listener: TcpListener, key: Key, sources: Sources) {
    let seen = Arc::new(Seen::default());
    for stream in listener.incoming().flatten() {
        let (key, sources, seen) = (key.clone(), sources.clone(), seen.clone());
        std::thread::spawn(move || {
            let _ = handle(stream, &key, &seen, &sources);
        });
    }
}

fn handle(mut stream: TcpStream, key: &Key, seen: &Seen, sources: &Sources) -> std::io::Result<()> {
    stream.set_read_timeout(Some(IO_TIMEOUT))?;
    stream.set_write_timeout(Some(IO_TIMEOUT))?;
    match read_request(&mut stream, key, seen) {
        Ok(Request::Events(body, time, key, nonce)) => {
            let status = if (sources.handler)(&body, time).is_ok() { "204 No Content" } else { "400 Bad Request" };
            let relay = seal::seal(&key, &reply_context(&nonce), (sources.relay)().as_bytes())
                .map(|sealed| format!("X-Relay: {}\r\n", base64::encode(&sealed)))
                .unwrap_or_default();
            write!(stream, "HTTP/1.1 {status}\r\nX-PC-Run: {}\r\n{relay}Content-Length: 0\r\nConnection: close\r\n\r\n", run_id())
        }
        Ok(Request::Clipboard(after, key, nonce)) => {
            let (id, text) = (sources.clipboard)(after);
            let plain = match text {
                Some(text) => format!("{id}\n{text}"),
                None => id.to_string(),
            };
            write_sealed(&mut stream, &key, &nonce, &plain)
        }
        Ok(Request::Commands(ack, key, nonce)) => write_sealed(&mut stream, &key, &nonce, &(sources.commands)(ack)),
        Err(status) => write!(stream, "HTTP/1.1 {status}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"),
    }
}

fn write_sealed(stream: &mut TcpStream, key: &str, nonce: &[u8], plain: &str) -> std::io::Result<()> {
    let Some(body) = seal::seal(key, &reply_context(nonce), plain.as_bytes()) else {
        return write!(stream, "HTTP/1.1 500 Internal Server Error\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    };
    write!(stream, "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", body.len())?;
    stream.write_all(&body)
}

fn reply_context(nonce: &[u8]) -> Vec<u8> {
    [b"reply ".as_slice(), nonce].concat()
}

fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64)
}

fn fresh(seen: &Seen, nonce: [u8; seal::NONCE_BYTES], time: u64) -> bool {
    let mut seen = seen.lock().unwrap();
    let now = now_ms();
    seen.retain(|_, &mut sent| now.abs_diff(sent) <= MAX_AGE_MS);
    seen.insert(nonce, time).is_none()
}

fn read_request(stream: &mut TcpStream, key: &Key, seen: &Seen) -> Result<Request, &'static str> {
    let mut buf: Vec<u8> = Vec::new();
    let mut chunk = [0u8; 4096];
    let header_end = loop {
        if let Some(pos) = find(&buf, b"\r\n\r\n") {
            break pos;
        }
        if buf.len() > MAX_HEADER_BYTES {
            return Err("431 Request Header Fields Too Large");
        }
        let n = stream.read(&mut chunk).map_err(|_| "408 Request Timeout")?;
        if n == 0 {
            return Err("400 Bad Request");
        }
        buf.extend_from_slice(&chunk[..n]);
    };

    let head = std::str::from_utf8(&buf[..header_end]).map_err(|_| "400 Bad Request")?;
    let mut lines = head.split("\r\n");
    let request_line = lines.next().unwrap_or("");
    let path = match request_line {
        "POST /events HTTP/1.1" => "/events",
        "POST /clipboard HTTP/1.1" => "/clipboard",
        "POST /commands HTTP/1.1" => "/commands",
        _ => return Err("404 Not Found"),
    };
    let mut length: Option<usize> = None;
    let mut time: Option<u64> = None;
    for line in lines {
        if let Some((name, value)) = line.split_once(':') {
            if name.eq_ignore_ascii_case("content-length") {
                length = value.trim().parse().ok();
            } else if name.eq_ignore_ascii_case("x-time") {
                time = value.trim().parse().ok();
            }
        }
    }
    let time = time.ok_or("401 Unauthorized")?;
    let length = length.ok_or("411 Length Required")?;
    if length > MAX_BODY_BYTES {
        return Err("413 Content Too Large");
    }

    let mut body = buf[header_end + 4..].to_vec();
    while body.len() < length {
        let n = stream.read(&mut chunk).map_err(|_| "408 Request Timeout")?;
        if n == 0 {
            return Err("400 Bad Request");
        }
        body.extend_from_slice(&chunk[..n]);
    }
    body.truncate(length);

    let key = key.lock().unwrap().clone();
    let plain = seal::open(&key, format!("{path} {time}").as_bytes(), &body).ok_or("401 Unauthorized")?;
    if now_ms().abs_diff(time) > MAX_AGE_MS {
        return Err("403 Forbidden");
    }
    let nonce: [u8; seal::NONCE_BYTES] = body[..seal::NONCE_BYTES].try_into().map_err(|_| "401 Unauthorized")?;
    if !fresh(seen, nonce, time) {
        return Err("401 Unauthorized");
    }
    let plain = String::from_utf8(plain).map_err(|_| "400 Bad Request")?;
    if path == "/events" {
        return Ok(Request::Events(plain, time, key, nonce.to_vec()));
    }
    if path == "/commands" {
        let ack = plain.parse().map_err(|_| "400 Bad Request")?;
        return Ok(Request::Commands(ack, key, nonce.to_vec()));
    }
    let after = if plain.is_empty() { None } else { Some(plain.parse().map_err(|_| "400 Bad Request")?) };
    Ok(Request::Clipboard(after, key, nonce.to_vec()))
}

fn find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    const KEY: &str = "0123456789abcdef0123456789abcdef";

    fn start() -> (u16, Arc<Mutex<Vec<String>>>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let seen = Arc::new(Mutex::new(Vec::new()));
        let log = seen.clone();
        let handler: Handler = Arc::new(move |body, _| {
            if body.contains("bad") {
                return Err("bad".into());
            }
            log.lock().unwrap().push(body.to_string());
            Ok(())
        });
        let key: Key = Arc::new(Mutex::new(KEY.to_string()));
        let clipboard: ClipboardSource = Arc::new(|after| (7, after.filter(|&id| id < 7).map(|_| "from the pc".to_string())));
        let commands: CommandSource = Arc::new(|ack| format!("after {ack}"));
        let relay: RelaySource = Arc::new(|| "{}".to_string());
        std::thread::spawn(move || serve(listener, key, Sources { handler, clipboard, commands, relay }));
        (port, seen)
    }

    fn exchange(port: u16, request: &[u8]) -> (String, Vec<u8>) {
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        s.write_all(request).unwrap();
        let mut reply = Vec::new();
        s.read_to_end(&mut reply).unwrap();
        let end = find(&reply, b"\r\n\r\n").unwrap();
        let status = String::from_utf8_lossy(&reply[..end]).lines().next().unwrap_or("").to_string();
        (status, reply[end + 4..].to_vec())
    }

    fn send(port: u16, request: &[u8]) -> String {
        exchange(port, request).0
    }

    fn request(path: &str, time: u64, body: &[u8]) -> Vec<u8> {
        let head = format!("POST {path} HTTP/1.1\r\nHost: pc\r\nX-Time: {time}\r\nContent-Length: {}\r\n\r\n", body.len());
        [head.as_bytes(), body].concat()
    }

    fn sealed(key: &str, path: &str, time: u64, plain: &str) -> Vec<u8> {
        request(path, time, &seal::seal(key, format!("{path} {time}").as_bytes(), plain.as_bytes()).unwrap())
    }

    fn post(body: &str) -> Vec<u8> {
        sealed(KEY, "/events", now_ms(), body)
    }

    #[test]
    fn accepts_a_post_and_passes_the_body_on() {
        let (port, seen) = start();
        assert_eq!(send(port, &post("hello")), "HTTP/1.1 204 No Content");
        assert_eq!(seen.lock().unwrap().as_slice(), ["hello"]);
    }

    #[test]
    fn refuses_plain_or_wrongly_keyed_requests_without_calling_the_handler() {
        let (port, seen) = start();
        let now = now_ms();
        let plain = request("/events", now, b"hello");
        let bearer = format!("POST /events HTTP/1.1\r\nAuthorization: Bearer {KEY}\r\nContent-Length: 5\r\n\r\nhello").into_bytes();
        let wrong = sealed("ffffffffffffffffffffffffffffffff", "/events", now, "hello");
        for refused in [plain, bearer, wrong] {
            assert_eq!(send(port, &refused), "HTTP/1.1 401 Unauthorized");
        }
        assert!(seen.lock().unwrap().is_empty());
    }

    #[test]
    fn refuses_a_replayed_or_old_request() {
        let (port, seen) = start();
        let once = post("hello");
        assert_eq!(send(port, &once), "HTTP/1.1 204 No Content");
        assert_eq!(send(port, &once), "HTTP/1.1 401 Unauthorized");
        let old = sealed(KEY, "/events", now_ms() - MAX_AGE_MS - 1000, "hello");
        assert_eq!(send(port, &old), "HTTP/1.1 403 Forbidden");
        assert_eq!(seen.lock().unwrap().len(), 1);
    }

    fn get_clipboard(port: u16, after: &str) -> String {
        let request = sealed(KEY, "/clipboard", now_ms(), after);
        let head = find(&request, b"\r\n\r\n").unwrap() + 4;
        let nonce = &request[head..head + seal::NONCE_BYTES];
        let (status, body) = exchange(port, &request);
        assert_eq!(status, "HTTP/1.1 200 OK");
        assert!(!body.windows(6).any(|w| w == b"the pc"));
        String::from_utf8(seal::open(KEY, &reply_context(nonce), &body).unwrap()).unwrap()
    }

    #[test]
    fn serves_the_clipboard_encrypted_to_a_phone_with_the_key() {
        let (port, _) = start();
        assert_eq!(get_clipboard(port, ""), "7");
        assert_eq!(get_clipboard(port, "3"), "7\nfrom the pc");
        assert_eq!(get_clipboard(port, "7"), "7");
        let wrong = sealed("ffffffffffffffffffffffffffffffff", "/clipboard", now_ms(), "");
        assert_eq!(send(port, &wrong), "HTTP/1.1 401 Unauthorized");
    }

    #[test]
    fn serves_commands_encrypted_to_a_phone_with_the_key() {
        let (port, _) = start();
        let request = sealed(KEY, "/commands", now_ms(), "41");
        let head = find(&request, b"\r\n\r\n").unwrap() + 4;
        let (status, body) = exchange(port, &request);
        assert_eq!(status, "HTTP/1.1 200 OK");
        let plain = seal::open(KEY, &reply_context(&request[head..head + seal::NONCE_BYTES]), &body).unwrap();
        assert_eq!(plain, b"after 41");
        let wrong = sealed("ffffffffffffffffffffffffffffffff", "/commands", now_ms(), "41");
        assert_eq!(send(port, &wrong), "HTTP/1.1 401 Unauthorized");
    }

    #[test]
    fn hands_the_relay_settings_to_the_phone_encrypted() {
        let (port, _) = start();
        let request = post("hello");
        let head = find(&request, b"\r\n\r\n").unwrap() + 4;
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        s.write_all(&request).unwrap();
        let mut reply = String::new();
        s.read_to_string(&mut reply).unwrap();
        let sealed = reply.lines().find_map(|l| l.strip_prefix("X-Relay: ")).unwrap();
        let context = reply_context(&request[head..head + seal::NONCE_BYTES]);
        assert_eq!(seal::open(KEY, &context, &base64::decode(sealed).unwrap()).unwrap(), b"{}");
    }

    #[test]
    fn handler_errors_become_400() {
        let (port, _) = start();
        assert_eq!(send(port, &post("bad body")), "HTTP/1.1 400 Bad Request");
    }

    #[test]
    fn refuses_other_requests() {
        let (port, _) = start();
        assert_eq!(send(port, b"GET /events HTTP/1.1\r\n\r\n"), "HTTP/1.1 404 Not Found");
        assert_eq!(send(port, b"POST /other HTTP/1.1\r\nContent-Length: 0\r\n\r\n"), "HTTP/1.1 404 Not Found");
        assert_eq!(send(port, b"POST /events HTTP/1.1\r\nX-Time: 1\r\n\r\n"), "HTTP/1.1 411 Length Required");
    }

    #[test]
    fn refuses_oversized_bodies_without_reading_them() {
        let (port, seen) = start();
        let req = format!("POST /events HTTP/1.1\r\nX-Time: 1\r\nContent-Length: {}\r\n\r\n", MAX_BODY_BYTES + 1);
        assert_eq!(send(port, req.as_bytes()), "HTTP/1.1 413 Content Too Large");
        assert!(seen.lock().unwrap().is_empty());
    }

    #[test]
    fn reads_a_body_that_arrives_in_pieces() {
        let (port, seen) = start();
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        let whole = post("helloworld");
        let split = whole.len() - 10;
        s.write_all(&whole[..split]).unwrap();
        std::thread::sleep(Duration::from_millis(100));
        s.write_all(&whole[split..]).unwrap();
        let mut reply = String::new();
        s.read_to_string(&mut reply).unwrap();
        assert!(reply.starts_with("HTTP/1.1 204"));
        assert_eq!(seen.lock().unwrap().as_slice(), ["helloworld"]);
    }
}
