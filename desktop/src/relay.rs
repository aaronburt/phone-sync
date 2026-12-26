use crate::{commands, config, seal};
use std::collections::VecDeque;
use std::io::{self, Read, Write};
use std::net::{TcpStream, ToSocketAddrs};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

pub const DEFAULT_PREFIX: &str = "phonesync";
const DEFAULT_PORT: u16 = 8883;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
const POLL: Duration = Duration::from_millis(200);
const PING_EVERY: Duration = Duration::from_secs(30);
const SILENCE_LIMIT: Duration = Duration::from_secs(75);
const KEEP_ALIVE_S: u16 = 60;
const SESSION_S: u32 = 7 * 24 * 60 * 60;
const RESYNC_LIFE: Duration = Duration::from_secs(7 * 24 * 60 * 60);
const MAX_PACKET: usize = 1024 * 1024;
const MAX_OUTBOX: usize = 200;
const TO_PC: &[u8] = b"relay to-pc";
const TO_PHONE: &[u8] = b"relay to-phone";
const REFUSED_TOPIC: &str = "The broker doesn't let this login use these topics. Check the topic prefix.";

pub type Receiver = Arc<dyn Fn(&str, u64) + Send + Sync>;

#[derive(Clone, Default, PartialEq, Debug)]
pub struct Settings {
    pub address: String,
    pub user: String,
    pub password: String,
    pub prefix: String,
}

impl Settings {
    pub fn new(address: &str, user: &str, password: &str, prefix: &str) -> Self {
        Settings {
            address: address.trim().into(),
            user: user.trim().into(),
            password: password.into(),
            prefix: prefix.trim().trim_matches('/').into(),
        }
    }

    pub fn enabled(&self) -> bool {
        self.host_port().is_some()
    }

    pub fn host_port(&self) -> Option<(String, u16)> {
        let address = self.address.strip_prefix("mqtts://").unwrap_or(&self.address).trim_end_matches('/');
        let (host, port) = match address.rsplit_once(':') {
            Some((host, port)) => (host, port.parse().ok()?),
            None => (address, DEFAULT_PORT),
        };
        let valid = !host.is_empty() && port != 0 && host.chars().all(|c| c.is_ascii_alphanumeric() || c == '.' || c == '-');
        valid.then(|| (host.to_string(), port))
    }

    pub fn check(&self) -> Result<(), String> {
        if self.address.is_empty() {
            return Ok(());
        }
        if !self.enabled() {
            return Err("Write the address as mqtts://host:port. Only TLS connections are allowed.".into());
        }
        if self.prefix.contains(['+', '#']) {
            return Err("The topic prefix can't contain + or #".into());
        }
        if [&self.user, &self.password, &self.prefix].iter().any(|f| f.contains(['\n', '\r'])) {
            return Err("The settings can't contain line breaks".into());
        }
        Ok(())
    }

    fn topic(&self, id: &str, direction: &str) -> String {
        let prefix = if self.prefix.is_empty() { DEFAULT_PREFIX } else { &self.prefix };
        format!("{prefix}/{id}/{direction}")
    }

    pub fn for_phone(&self) -> String {
        let Some((host, port)) = self.host_port() else { return "{}".into() };
        let prefix = if self.prefix.is_empty() { DEFAULT_PREFIX } else { &self.prefix };
        format!(
            r#"{{"host":{},"port":{port},"user":{},"password":{},"prefix":{}}}"#,
            commands::quote(&host),
            commands::quote(&self.user),
            commands::quote(&self.password),
            commands::quote(prefix)
        )
    }

    fn parse(text: &str) -> Self {
        let mut lines = text.split('\n');
        let mut next = || lines.next().unwrap_or("").to_string();
        Settings { address: next(), user: next(), password: next(), prefix: next() }
    }

    fn text(&self) -> String {
        [self.address.as_str(), &self.user, &self.password, &self.prefix].join("\n")
    }

    pub fn load() -> Self {
        std::fs::read_to_string(config::file("relay")).map(|t| Self::parse(&t)).unwrap_or_default()
    }

    pub fn save(&self) -> io::Result<()> {
        std::fs::create_dir_all(config::dir())?;
        std::fs::write(config::file("relay"), self.text())
    }
}

struct Outgoing {
    key: String,
    payload: Vec<u8>,
    expires: Instant,
    packet: Option<u16>,
}

#[derive(Default)]
struct Inner {
    settings: Settings,
    generation: u64,
    outbox: VecDeque<Outgoing>,
    status: String,
    last_sent: u64,
    last_received: u64,
    resynced: bool,
}

pub struct Relay {
    inner: Mutex<Inner>,
}

impl Relay {
    pub fn new(settings: Settings) -> Self {
        let status = if settings.enabled() { "Connecting..." } else { "Off" }.into();
        Relay { inner: Mutex::new(Inner { settings, status, ..Inner::default() }) }
    }

    pub fn settings(&self) -> Settings {
        self.inner.lock().unwrap().settings.clone()
    }

    pub fn enabled(&self) -> bool {
        self.inner.lock().unwrap().settings.enabled()
    }

    pub fn status(&self) -> String {
        self.inner.lock().unwrap().status.clone()
    }

    fn set_status(&self, text: &str) {
        self.inner.lock().unwrap().status = text.into();
    }

    pub fn configure(&self, settings: Settings) {
        let mut inner = self.inner.lock().unwrap();
        inner.status = if settings.enabled() { "Connecting..." } else { "Off" }.into();
        if !settings.enabled() {
            inner.outbox.clear();
        }
        inner.settings = settings;
        inner.generation += 1;
        inner.resynced = false;
    }

    fn generation(&self) -> u64 {
        self.inner.lock().unwrap().generation
    }

    pub fn publish(&self, key: &str, kind: &str, body: &str, life: Duration) {
        let mut inner = self.inner.lock().unwrap();
        if !inner.settings.enabled() {
            return;
        }
        let now = now_ms();
        inner.last_sent = now.max(inner.last_sent + 1);
        let plain = envelope(inner.last_sent, now + life.as_millis() as u64, kind, body);
        let Some(payload) = seal::seal(key, TO_PHONE, plain.as_bytes()) else { return };
        if inner.outbox.len() == MAX_OUTBOX {
            inner.outbox.pop_front();
        }
        inner.outbox.push_back(Outgoing { key: key.into(), payload, expires: Instant::now() + life, packet: None });
    }

    fn accept(&self, key: &str, payload: &[u8]) -> Option<(u64, String)> {
        let plain = String::from_utf8(seal::open(key, TO_PC, payload)?).ok()?;
        let (sent, expires, kind, body) = split_envelope(&plain)?;
        let mut inner = self.inner.lock().unwrap();
        if sent <= inner.last_received || expires < now_ms() || kind != "events" {
            return None;
        }
        inner.last_received = sent;
        Some((sent, body.to_string()))
    }
}

pub fn envelope(sent: u64, expires: u64, kind: &str, body: &str) -> String {
    format!("{sent}\n{expires}\n{kind}\n{body}")
}

fn split_envelope(plain: &str) -> Option<(u64, u64, &str, &str)> {
    let mut parts = plain.splitn(4, '\n');
    Some((parts.next()?.parse().ok()?, parts.next()?.parse().ok()?, parts.next()?, parts.next()?))
}

fn now_ms() -> u64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as u64)
}

pub fn start(relay: Arc<Relay>, key: Arc<Mutex<String>>, receive: Receiver) {
    let seen = config::file("relay_seen");
    relay.inner.lock().unwrap().last_received = std::fs::read_to_string(&seen).ok().and_then(|t| t.trim().parse().ok()).unwrap_or(0);
    let save: Arc<dyn Fn(u64) + Send + Sync> = Arc::new(move |sent| {
        let _ = std::fs::create_dir_all(config::dir()).and_then(|()| std::fs::write(&seen, sent.to_string()));
    });
    std::thread::spawn(move || {
        let mut wait = Duration::from_secs(2);
        loop {
            let generation = relay.generation();
            let settings = relay.settings();
            let current = key.lock().unwrap().clone();
            let Some((host, port)) = settings.host_port() else {
                std::thread::sleep(POLL);
                continue;
            };
            let started = Instant::now();
            if let Err(e) = connect(&host, port).and_then(|mut stream| session(&mut stream, &relay, &settings, &key, &current, &receive, &*save)) {
                if relay.generation() == generation {
                    relay.set_status(&e);
                }
            }
            if started.elapsed() > SILENCE_LIMIT {
                wait = Duration::from_secs(2);
            }
            let until = Instant::now() + wait;
            while Instant::now() < until && relay.generation() == generation {
                std::thread::sleep(POLL);
            }
            wait = (wait * 2).min(Duration::from_secs(60));
        }
    });
}

fn connect(host: &str, port: u16) -> Result<native_tls::TlsStream<TcpStream>, String> {
    let addresses = (host, port).to_socket_addrs().map_err(|e| format!("Can't find {host}: {e}"))?;
    let mut failure = format!("Can't find {host}");
    for address in addresses {
        match TcpStream::connect_timeout(&address, CONNECT_TIMEOUT) {
            Ok(tcp) => {
                let fail = |e: &dyn std::fmt::Display| format!("Secure connection failed: {e}");
                tcp.set_read_timeout(Some(CONNECT_TIMEOUT)).map_err(|e| fail(&e))?;
                tcp.set_write_timeout(Some(CONNECT_TIMEOUT)).map_err(|e| fail(&e))?;
                let connector = native_tls::TlsConnector::new().map_err(|e| fail(&e))?;
                let stream = connector.connect(host, tcp).map_err(|e| fail(&e))?;
                stream.get_ref().set_read_timeout(Some(POLL)).map_err(|e| fail(&e))?;
                return Ok(stream);
            }
            Err(e) => failure = format!("Can't connect to {host}:{port}: {e}"),
        }
    }
    Err(failure)
}

fn session<S: Read + Write>(
    stream: &mut S,
    relay: &Relay,
    settings: &Settings,
    key: &Mutex<String>,
    current: &str,
    receive: &Receiver,
    save: &dyn Fn(u64),
) -> Result<(), String> {
    let generation = relay.generation();
    let id = seal::topic_id(current).ok_or("Can't work out the relay topic")?;
    let inbox = settings.topic(&id, "to-pc");
    let outbox = settings.topic(&id, "to-phone");
    let lost = |e: io::Error| format!("Connection to the broker lost: {e}");
    let mut buffer = Vec::new();
    let mut heard = Instant::now();
    let mut pinged = Instant::now();
    let mut next_packet = 2u16;
    let mut probe_accepted = false;
    let mut probe_returned = false;
    let mut connected = false;
    for message in relay.inner.lock().unwrap().outbox.iter_mut() {
        message.packet = None;
    }
    stream.write_all(&connect_packet(&format!("ps-{}-pc", &id[..16]), &settings.user, &settings.password)).map_err(lost)?;

    loop {
        if relay.generation() != generation || *key.lock().unwrap() != current {
            relay.inner.lock().unwrap().outbox.retain(|m| m.key != current);
            let _ = stream.write_all(&[0xE0, 0]);
            return Ok(());
        }
        let mut chunk = [0u8; 4096];
        match stream.read(&mut chunk) {
            Ok(0) => return Err("The broker closed the connection".into()),
            Ok(n) => {
                buffer.extend_from_slice(&chunk[..n]);
                heard = Instant::now();
            }
            Err(e) if matches!(e.kind(), io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut | io::ErrorKind::Interrupted) => {}
            Err(e) => return Err(lost(e)),
        }
        while let Some((first, body)) = take_packet(&mut buffer)? {
            match first >> 4 {
                2 => {
                    match body.get(1) {
                        Some(0) => {}
                        Some(0x86 | 0x87) => return Err("The broker refused the username or password".into()),
                        code => return Err(format!("The broker refused the connection (code {})", code.copied().unwrap_or(0))),
                    }
                    stream.write_all(&subscribe_packet(1, &inbox)).map_err(lost)?;
                }
                9 => {
                    if body.last().is_none_or(|&code| code >= 0x80) {
                        return Err(REFUSED_TOPIC.into());
                    }
                    stream.write_all(&publish_packet(&inbox, 1, &[], 60)).map_err(lost)?;
                }
                3 => {
                    let message = parse_publish(first, &body).ok_or("The broker sent an unreadable message")?;
                    if message.topic == inbox {
                        if message.payload.is_empty() {
                            probe_returned = true;
                        } else if let Some((sent, events)) = relay.accept(current, &message.payload) {
                            receive(&events, sent);
                            save(sent);
                        }
                    }
                    if let Some(packet) = message.packet {
                        stream.write_all(&puback_packet(packet)).map_err(lost)?;
                    }
                }
                4 => {
                    let (packet, code) = parse_puback(&body).ok_or("The broker sent an unreadable reply")?;
                    if code >= 0x80 {
                        return Err(REFUSED_TOPIC.into());
                    }
                    if packet == 1 {
                        probe_accepted = true;
                    } else {
                        relay.inner.lock().unwrap().outbox.retain(|m| m.packet != Some(packet));
                    }
                }
                14 => return Err("The broker ended the session".into()),
                _ => {}
            }
        }
        if probe_accepted && probe_returned && !connected {
            connected = true;
            relay.set_status("Connected");
            if !std::mem::replace(&mut relay.inner.lock().unwrap().resynced, true) {
                let json = format!(r#"{{"commands":[{{"id":{},"type":"resync"}}]}}"#, now_ms());
                relay.publish(current, "commands", &json, RESYNC_LIFE);
            }
        }
        if probe_accepted {
            let waiting: Vec<Vec<u8>> = {
                let mut inner = relay.inner.lock().unwrap();
                inner.outbox.retain(|m| m.expires > Instant::now());
                inner
                    .outbox
                    .iter_mut()
                    .filter(|m| m.packet.is_none() && m.key == current)
                    .map(|m| {
                        let packet = next_packet;
                        next_packet = next_packet.checked_add(1).unwrap_or(2);
                        m.packet = Some(packet);
                        let life = m.expires.saturating_duration_since(Instant::now()).as_secs().max(1) as u32;
                        publish_packet(&outbox, packet, &m.payload, life)
                    })
                    .collect()
            };
            for packet in waiting {
                stream.write_all(&packet).map_err(lost)?;
            }
        }
        if pinged.elapsed() > PING_EVERY {
            stream.write_all(&[0xC0, 0]).map_err(lost)?;
            pinged = Instant::now();
        }
        if heard.elapsed() > SILENCE_LIMIT {
            return Err("The broker stopped answering".into());
        }
    }
}

fn push_text(out: &mut Vec<u8>, text: &str) {
    out.extend_from_slice(&(text.len() as u16).to_be_bytes());
    out.extend_from_slice(text.as_bytes());
}

fn packet(first: u8, body: &[u8]) -> Vec<u8> {
    let mut out = vec![first];
    let mut length = body.len();
    loop {
        let byte = (length % 128) as u8;
        length /= 128;
        out.push(if length > 0 { byte | 128 } else { byte });
        if length == 0 {
            break;
        }
    }
    out.extend_from_slice(body);
    out
}

fn connect_packet(client: &str, user: &str, password: &str) -> Vec<u8> {
    let mut body = Vec::new();
    push_text(&mut body, "MQTT");
    body.push(5);
    let mut flags = 0u8;
    if !user.is_empty() {
        flags |= 0x80;
    }
    if !password.is_empty() {
        flags |= 0x40;
    }
    body.push(flags);
    body.extend_from_slice(&KEEP_ALIVE_S.to_be_bytes());
    body.extend_from_slice(&[5, 0x11]);
    body.extend_from_slice(&SESSION_S.to_be_bytes());
    push_text(&mut body, client);
    if !user.is_empty() {
        push_text(&mut body, user);
    }
    if !password.is_empty() {
        push_text(&mut body, password);
    }
    packet(0x10, &body)
}

fn subscribe_packet(id: u16, topic: &str) -> Vec<u8> {
    let mut body = id.to_be_bytes().to_vec();
    body.push(0);
    push_text(&mut body, topic);
    body.push(1);
    packet(0x82, &body)
}

fn publish_packet(topic: &str, id: u16, payload: &[u8], life_s: u32) -> Vec<u8> {
    let mut body = Vec::new();
    push_text(&mut body, topic);
    body.extend_from_slice(&id.to_be_bytes());
    body.extend_from_slice(&[5, 0x02]);
    body.extend_from_slice(&life_s.to_be_bytes());
    body.extend_from_slice(payload);
    packet(0x32, &body)
}

fn puback_packet(id: u16) -> Vec<u8> {
    packet(0x40, &id.to_be_bytes())
}

fn varint(bytes: &[u8]) -> Option<(usize, usize)> {
    let mut value = 0;
    for (i, &byte) in bytes.iter().take(4).enumerate() {
        value |= ((byte & 127) as usize) << (7 * i);
        if byte < 128 {
            return Some((value, i + 1));
        }
    }
    None
}

fn take_packet(buffer: &mut Vec<u8>) -> Result<Option<(u8, Vec<u8>)>, String> {
    let Some(&first) = buffer.first() else { return Ok(None) };
    let Some((length, used)) = varint(&buffer[1..]) else {
        return if buffer.len() > 4 { Err("The broker sent an unreadable message".into()) } else { Ok(None) };
    };
    if length > MAX_PACKET {
        return Err("The broker sent a message that is too large".into());
    }
    let end = 1 + used + length;
    if buffer.len() < end {
        return Ok(None);
    }
    let body = buffer[1 + used..end].to_vec();
    buffer.drain(..end);
    Ok(Some((first, body)))
}

struct Message {
    topic: String,
    packet: Option<u16>,
    payload: Vec<u8>,
}

fn parse_publish(first: u8, body: &[u8]) -> Option<Message> {
    let length = u16::from_be_bytes(body.get(..2)?.try_into().ok()?) as usize;
    let topic = String::from_utf8(body.get(2..2 + length)?.to_vec()).ok()?;
    let mut at = 2 + length;
    let mut packet = None;
    if first & 0x06 != 0 {
        packet = Some(u16::from_be_bytes(body.get(at..at + 2)?.try_into().ok()?));
        at += 2;
    }
    let (properties, used) = varint(body.get(at..)?)?;
    let payload = body.get(at + used + properties..)?.to_vec();
    Some(Message { topic, packet, payload })
}

fn parse_puback(body: &[u8]) -> Option<(u16, u8)> {
    Some((u16::from_be_bytes(body.get(..2)?.try_into().ok()?), body.get(2).copied().unwrap_or(0)))
}

#[cfg(test)]
mod tests {
    use super::*;

    const KEY: &str = "0123456789abcdef0123456789abcdef";

    fn settings() -> Settings {
        Settings::new("mqtts://broker.example:443", "user", "pass", "")
    }

    #[test]
    fn reads_tls_addresses_only() {
        let parsed = |a: &str| Settings::new(a, "", "", "").host_port();
        assert_eq!(parsed("mqtts://broker.example:443"), Some(("broker.example".into(), 443)));
        assert_eq!(parsed("broker.example"), Some(("broker.example".into(), 8883)));
        for bad in ["", "mqtt://broker.example:1883", "wss://broker.example", "broker.example:0", "a b:1"] {
            assert_eq!(parsed(bad), None, "{bad}");
        }
        assert!(Settings::new("mqtt://x", "", "", "").check().is_err());
        assert!(Settings::new("x.example", "", "", "a/#").check().is_err());
        assert!(Settings::new("", "", "", "").check().is_ok());
    }

    #[test]
    fn settings_survive_saving_and_reach_the_phone() {
        let s = Settings::new("mqtts://broker.example:443", "user", "p\"w", "/mine/");
        assert_eq!(Settings::parse(&s.text()), s);
        assert_eq!(s.for_phone(), r#"{"host":"broker.example","port":443,"user":"user","password":"p\"w","prefix":"mine"}"#);
        assert_eq!(Settings::default().for_phone(), "{}");
    }

    #[test]
    fn packets_round_trip() {
        let payload = vec![7u8; 100_000];
        let mut wire = publish_packet("a/b", 9, &payload, 60);
        wire.extend_from_slice(&puback_packet(3));
        let mut buffer = wire[..50].to_vec();
        assert!(take_packet(&mut buffer).unwrap().is_none());
        buffer.extend_from_slice(&wire[50..]);
        let (first, body) = take_packet(&mut buffer).unwrap().unwrap();
        let message = parse_publish(first, &body).unwrap();
        assert_eq!((message.topic.as_str(), message.packet, message.payload), ("a/b", Some(9), payload));
        let (_, body) = take_packet(&mut buffer).unwrap().unwrap();
        assert_eq!(parse_puback(&body), Some((3, 0)));
        assert!(buffer.is_empty());
    }

    #[test]
    fn accepts_each_message_from_the_phone_once() {
        let relay = Relay::new(settings());
        let now = now_ms();
        let sealed = |sent, expires, context: &[u8]| seal::seal(KEY, context, envelope(sent, expires, "events", "{}").as_bytes()).unwrap();
        let good = sealed(now, now + 1000, TO_PC);
        assert_eq!(relay.accept(KEY, &good), Some((now, "{}".into())));
        assert_eq!(relay.accept(KEY, &good), None);
        assert_eq!(relay.accept(KEY, &sealed(now - 1, now + 1000, TO_PC)), None);
        assert_eq!(relay.accept(KEY, &sealed(now + 1, now - 1000, TO_PC)), None);
        assert_eq!(relay.accept(KEY, &sealed(now + 2, now + 1000, TO_PHONE)), None);
        assert_eq!(relay.accept(&"f".repeat(32), &sealed(now + 3, now + 1000, TO_PC)), None);
    }

    #[test]
    fn queues_nothing_while_the_relay_is_off() {
        let relay = Relay::new(Settings::default());
        relay.publish(KEY, "commands", "{}", Duration::from_secs(1));
        assert!(relay.inner.lock().unwrap().outbox.is_empty());
        assert_eq!(relay.status(), "Off");
    }

    struct Broker {
        replies: VecDeque<Vec<u8>>,
    }

    impl Read for Broker {
        fn read(&mut self, out: &mut [u8]) -> io::Result<usize> {
            let Some(reply) = self.replies.pop_front() else { return Ok(0) };
            out[..reply.len()].copy_from_slice(&reply);
            Ok(reply.len())
        }
    }

    impl Write for Broker {
        fn write(&mut self, data: &[u8]) -> io::Result<usize> {
            Ok(data.len())
        }

        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    fn talk(replies: Vec<Vec<u8>>) -> (String, String) {
        let relay = Relay::new(settings());
        let key = Mutex::new(KEY.to_string());
        let receive: Receiver = Arc::new(|_, _| {});
        let mut broker = Broker { replies: replies.into() };
        let end = session(&mut broker, &relay, &settings(), &key, KEY, &receive, &|_| {}).unwrap_err();
        (relay.status(), end)
    }

    #[test]
    fn connects_whether_the_probe_or_its_receipt_comes_first() {
        let topic = settings().topic(&seal::topic_id(KEY).unwrap(), "to-pc");
        let connack = packet(0x20, &[0, 0, 0]);
        let suback = packet(0x90, &[0, 1, 0, 1]);
        let echo = publish_packet(&topic, 1, &[], 60);
        let receipt = puback_packet(1);
        for replies in [[echo.clone(), receipt.clone()], [receipt.clone(), echo.clone()]] {
            let mut all = vec![connack.clone(), suback.clone()];
            all.extend(replies);
            assert_eq!(talk(all).0, "Connected");
        }
    }

    #[test]
    fn says_why_the_broker_turned_it_away() {
        assert!(talk(vec![packet(0x20, &[0, 0x86, 0])]).1.contains("username or password"));
        let refused = vec![packet(0x20, &[0, 0, 0]), packet(0x90, &[0, 1, 0, 1]), packet(0x40, &[0, 1, 0x87])];
        assert_eq!(talk(refused).1, REFUSED_TOPIC);
    }

}
