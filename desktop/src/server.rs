//! A minimal HTTP/1.1 server. It understands two requests, both with the pairing key as a bearer token:
//! `POST /events` with a `Content-Length` body (the phone's events), and `GET /clipboard` with an optional
//! `?after=<id>` (the phone asking for the PC's clipboard text). Everything else is refused.

use crate::pairing;
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const MAX_HEADER_BYTES: usize = 8 * 1024;
pub const MAX_BODY_BYTES: usize = 256 * 1024;
const IO_TIMEOUT: Duration = Duration::from_secs(5);

/// Called with the request body. `Err` becomes a 400 reply.
pub type Handler = Arc<dyn Fn(&str) -> Result<(), String> + Send + Sync>;

/// Called when the phone asks for the PC's clipboard text, with the id of the text it already has (none
/// on its first question). Returns the id of the newest text (0 when there is none) and the text itself,
/// unless the phone has the newest already.
pub type ClipboardSource = Arc<dyn Fn(Option<i64>) -> (i64, Option<String>) + Send + Sync>;

/// What a valid, authorised request asks for.
enum Request {
    Events(String),
    Clipboard(Option<i64>),
}

/// The pairing key. The UI can replace it while the server is running.
pub type Key = Arc<Mutex<String>>;

/// A number that stays the same while this program runs and differs the next time.
fn run_id() -> u128 {
    static RUN: OnceLock<u128> = OnceLock::new();
    *RUN.get_or_init(|| SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_nanos()))
}

/// Accepts connections forever, one thread per connection.
pub fn serve(listener: TcpListener, key: Key, handler: Handler, clipboard: ClipboardSource) {
    for stream in listener.incoming().flatten() {
        let (key, handler, clipboard) = (key.clone(), handler.clone(), clipboard.clone());
        std::thread::spawn(move || {
            let _ = handle(stream, &key, &handler, &clipboard);
        });
    }
}

fn handle(mut stream: TcpStream, key: &Key, handler: &Handler, clipboard: &ClipboardSource) -> std::io::Result<()> {
    stream.set_read_timeout(Some(IO_TIMEOUT))?;
    stream.set_write_timeout(Some(IO_TIMEOUT))?;
    match read_request(&mut stream, key) {
        Ok(Request::Events(body)) => {
            let status = if handler(&body).is_ok() { "204 No Content" } else { "400 Bad Request" };
            // The phone compares the run with the last one: a new one means this app was restarted and has forgotten everything.
            write!(stream, "HTTP/1.1 {status}\r\nX-PC-Run: {}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n", run_id())
        }
        Ok(Request::Clipboard(after)) => match clipboard(after) {
            (id, Some(text)) => {
                write!(stream, "HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nX-Clip-Id: {id}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n", text.len())?;
                stream.write_all(text.as_bytes())
            }
            (id, None) => write!(stream, "HTTP/1.1 204 No Content\r\nX-Clip-Id: {id}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"),
        },
        Err(status) => write!(stream, "HTTP/1.1 {status}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"),
    }
}

/// Returns what a valid, authorised request asks for, or the status line to reply with.
/// The key is checked before a body is read.
fn read_request(stream: &mut TcpStream, key: &Key) -> Result<Request, &'static str> {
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
    let clipboard_after = match request_line.strip_prefix("GET /clipboard").and_then(|rest| rest.strip_suffix(" HTTP/1.1")) {
        Some("") => Some(None),
        Some(query) => Some(Some(query.strip_prefix("?after=").and_then(|n| n.parse().ok()).ok_or("404 Not Found")?)),
        None => None,
    };
    if clipboard_after.is_none() && request_line != "POST /events HTTP/1.1" {
        return Err("404 Not Found");
    }
    let mut length: Option<usize> = None;
    let mut token = "";
    for line in lines {
        if let Some((name, value)) = line.split_once(':') {
            if name.eq_ignore_ascii_case("content-length") {
                length = value.trim().parse().ok();
            } else if name.eq_ignore_ascii_case("authorization") {
                token = value.trim().strip_prefix("Bearer ").unwrap_or("");
            }
        }
    }
    if !pairing::matches(&key.lock().unwrap(), token) {
        return Err("401 Unauthorized");
    }
    if let Some(after) = clipboard_after {
        return Ok(Request::Clipboard(after));
    }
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
    String::from_utf8(body).map(Request::Events).map_err(|_| "400 Bad Request")
}

fn find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    const KEY: &str = "0123456789abcdef0123456789abcdef";

    /// Starts a server on a free port that records every body it is given.
    fn start() -> (u16, Arc<Mutex<Vec<String>>>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let seen = Arc::new(Mutex::new(Vec::new()));
        let log = seen.clone();
        let handler: Handler = Arc::new(move |body| {
            if body.contains("bad") {
                return Err("bad".into());
            }
            log.lock().unwrap().push(body.to_string());
            Ok(())
        });
        let key: Key = Arc::new(Mutex::new(KEY.to_string()));
        // The PC's clipboard holds "from the pc" as text number 7; a phone that already has it, or is asking for the first time, gets only the number.
        let clipboard: ClipboardSource = Arc::new(|after| (7, after.filter(|&id| id < 7).map(|_| "from the pc".to_string())));
        std::thread::spawn(move || serve(listener, key, handler, clipboard));
        (port, seen)
    }

    fn send(port: u16, request: &[u8]) -> String {
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        s.write_all(request).unwrap();
        let mut reply = String::new();
        s.read_to_string(&mut reply).unwrap();
        reply.lines().next().unwrap_or("").to_string()
    }

    fn post(body: &str) -> Vec<u8> {
        format!("POST /events HTTP/1.1\r\nHost: pc\r\nAuthorization: Bearer {KEY}\r\nContent-Length: {}\r\n\r\n{body}", body.len()).into_bytes()
    }

    #[test]
    fn accepts_a_post_and_passes_the_body_on() {
        let (port, seen) = start();
        assert_eq!(send(port, &post("hello")), "HTTP/1.1 204 No Content");
        assert_eq!(seen.lock().unwrap().as_slice(), ["hello"]);
    }

    #[test]
    fn refuses_a_missing_or_wrong_key_without_calling_the_handler() {
        let (port, seen) = start();
        let no_key = "POST /events HTTP/1.1\r\nContent-Length: 5\r\n\r\nhello";
        let wrong = format!("POST /events HTTP/1.1\r\nAuthorization: Bearer {}0\r\nContent-Length: 5\r\n\r\nhello", KEY);
        let not_bearer = format!("POST /events HTTP/1.1\r\nAuthorization: {KEY}\r\nContent-Length: 5\r\n\r\nhello");
        for request in [no_key.to_string(), wrong, not_bearer] {
            assert_eq!(send(port, request.as_bytes()), "HTTP/1.1 401 Unauthorized");
        }
        assert!(seen.lock().unwrap().is_empty());
    }

    fn get_clipboard(port: u16, query: &str, key: &str) -> String {
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        write!(s, "GET /clipboard{query} HTTP/1.1\r\nAuthorization: Bearer {key}\r\n\r\n").unwrap();
        let mut reply = String::new();
        s.read_to_string(&mut reply).unwrap();
        reply
    }

    #[test]
    fn serves_the_clipboard_to_a_phone_with_the_key() {
        let (port, _) = start();
        let first = get_clipboard(port, "", KEY);
        assert!(first.starts_with("HTTP/1.1 204 No Content") && first.contains("X-Clip-Id: 7"), "{first}");
        let news = get_clipboard(port, "?after=3", KEY);
        assert!(news.starts_with("HTTP/1.1 200 OK") && news.contains("X-Clip-Id: 7") && news.ends_with("\r\n\r\nfrom the pc"), "{news}");
        let current = get_clipboard(port, "?after=7", KEY);
        assert!(current.starts_with("HTTP/1.1 204 No Content") && current.contains("X-Clip-Id: 7"), "{current}");
        assert!(get_clipboard(port, "", "wrong").starts_with("HTTP/1.1 401"));
        assert!(get_clipboard(port, "?before=3", KEY).starts_with("HTTP/1.1 404"));
        assert!(get_clipboard(port, "/more", KEY).starts_with("HTTP/1.1 404"));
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
        assert_eq!(send(port, format!("POST /events HTTP/1.1\r\nAuthorization: Bearer {KEY}\r\n\r\n").as_bytes()), "HTTP/1.1 411 Length Required");
    }

    #[test]
    fn refuses_oversized_bodies_without_reading_them() {
        let (port, seen) = start();
        let req = format!("POST /events HTTP/1.1\r\nAuthorization: Bearer {KEY}\r\nContent-Length: {}\r\n\r\n", MAX_BODY_BYTES + 1);
        assert_eq!(send(port, req.as_bytes()), "HTTP/1.1 413 Content Too Large");
        assert!(seen.lock().unwrap().is_empty());
    }

    #[test]
    fn reads_a_body_that_arrives_in_pieces() {
        let (port, seen) = start();
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        s.write_all(format!("POST /events HTTP/1.1\r\nauthorization: Bearer {KEY}\r\nContent-Length: 10\r\n\r\nhello").as_bytes()).unwrap();
        std::thread::sleep(Duration::from_millis(100));
        s.write_all(b"world").unwrap();
        let mut reply = String::new();
        s.read_to_string(&mut reply).unwrap();
        assert!(reply.starts_with("HTTP/1.1 204"));
        assert_eq!(seen.lock().unwrap().as_slice(), ["helloworld"]);
    }
}
