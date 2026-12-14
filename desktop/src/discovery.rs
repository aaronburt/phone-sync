//! Answers the phone's UDP broadcast `PHONESYNC?` with `PHONESYNC! <name> <http port>`.

use std::net::UdpSocket;

pub const DISCOVERY_PORT: u16 = 47820;

/// Replies to every `PHONESYNC?` it hears. Runs until the socket fails.
pub fn answer(socket: UdpSocket, name: &str, http_port: u16) {
    let reply = format!("PHONESYNC! {} {}", name.replace(' ', "-"), http_port);
    let mut buf = [0u8; 64];
    while let Ok((n, from)) = socket.recv_from(&mut buf) {
        if &buf[..n] == b"PHONESYNC?" {
            let _ = socket.send_to(reply.as_bytes(), from);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[test]
    fn replies_to_the_probe_and_ignores_other_packets() {
        let server = UdpSocket::bind("127.0.0.1:0").unwrap();
        let addr = server.local_addr().unwrap();
        std::thread::spawn(move || answer(server, "MY PC", 47821));

        let client = UdpSocket::bind("127.0.0.1:0").unwrap();
        client.set_read_timeout(Some(Duration::from_millis(500))).unwrap();
        client.send_to(b"something else", addr).unwrap();
        client.send_to(b"PHONESYNC?", addr).unwrap();

        let mut buf = [0u8; 64];
        let (n, _) = client.recv_from(&mut buf).unwrap();
        assert_eq!(&buf[..n], b"PHONESYNC! MY-PC 47821");
    }
}
