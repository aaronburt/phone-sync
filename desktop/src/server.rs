//! A minimal HTTP/1.1 server. It understands exactly one request:
//! `POST /events` with a `Content-Length` body. Everything else is refused.

use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::Arc;
use std::time::Duration;

const MAX_HEADER_BYTES: usize = 8 * 1024;
pub const MAX_BODY_BYTES: usize = 256 * 1024;
const IO_TIMEOUT: Duration = Duration::from_secs(5);

/// Called with the request body. `Err` becomes a 400 reply.
pub type Handler = Arc<dyn Fn(&str) -> Result<(), String> + Send + Sync>;

/// Accepts connections forever, one thread per connection.
pub fn serve(listener: TcpListener, handler: Handler) {
    for stream in listener.incoming().flatten() {
        let handler = handler.clone();
        std::thread::spawn(move || {
            let _ = handle(stream, &handler);
        });
    }
}

fn handle(mut stream: TcpStream, handler: &Handler) -> std::io::Result<()> {
    stream.set_read_timeout(Some(IO_TIMEOUT))?;
    stream.set_write_timeout(Some(IO_TIMEOUT))?;
    let status = match read_request(&mut stream) {
        Ok(body) => match handler(&body) {
            Ok(()) => "204 No Content",
            Err(_) => "400 Bad Request",
        },
        Err(status) => status,
    };
    write!(stream, "HTTP/1.1 {status}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
}

/// Returns the body of a valid `POST /events`, or the status line to reply with.
fn read_request(stream: &mut TcpStream) -> Result<String, &'static str> {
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
    if lines.next() != Some("POST /events HTTP/1.1") {
        return Err("404 Not Found");
    }
    let mut length: Option<usize> = None;
    for line in lines {
        if let Some((name, value)) = line.split_once(':') {
            if name.eq_ignore_ascii_case("content-length") {
                length = value.trim().parse().ok();
            }
        }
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
    String::from_utf8(body).map_err(|_| "400 Bad Request")
}

fn find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
    haystack.windows(needle.len()).position(|w| w == needle)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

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
        std::thread::spawn(move || serve(listener, handler));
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
        format!("POST /events HTTP/1.1\r\nHost: pc\r\nContent-Length: {}\r\n\r\n{body}", body.len()).into_bytes()
    }

    #[test]
    fn accepts_a_post_and_passes_the_body_on() {
        let (port, seen) = start();
        assert_eq!(send(port, &post("hello")), "HTTP/1.1 204 No Content");
        assert_eq!(seen.lock().unwrap().as_slice(), ["hello"]);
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
        assert_eq!(send(port, b"POST /events HTTP/1.1\r\n\r\n"), "HTTP/1.1 411 Length Required");
    }

    #[test]
    fn refuses_oversized_bodies_without_reading_them() {
        let (port, seen) = start();
        let req = format!("POST /events HTTP/1.1\r\nContent-Length: {}\r\n\r\n", MAX_BODY_BYTES + 1);
        assert_eq!(send(port, req.as_bytes()), "HTTP/1.1 413 Content Too Large");
        assert!(seen.lock().unwrap().is_empty());
    }

    #[test]
    fn reads_a_body_that_arrives_in_pieces() {
        let (port, seen) = start();
        let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap();
        s.write_all(b"POST /events HTTP/1.1\r\nContent-Length: 10\r\n\r\nhello").unwrap();
        std::thread::sleep(Duration::from_millis(100));
        s.write_all(b"world").unwrap();
        let mut reply = String::new();
        s.read_to_string(&mut reply).unwrap();
        assert!(reply.starts_with("HTTP/1.1 204"));
        assert_eq!(seen.lock().unwrap().as_slice(), ["helloworld"]);
    }
}
