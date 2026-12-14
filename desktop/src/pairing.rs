//! The pairing key: made once, saved, shown to the phone as a QR code, and checked on every request.

use std::io;
use std::net::{IpAddr, Ipv4Addr, UdpSocket};
use std::path::PathBuf;

const KEY_BYTES: usize = 16;

/// A new random key as 32 hex characters.
pub fn new_key() -> io::Result<String> {
    let mut bytes = [0u8; KEY_BYTES];
    fill_random(&mut bytes)?;
    Ok(bytes.iter().map(|b| format!("{b:02x}")).collect())
}

/// The saved key, or a new one that is saved first. The flag is true when the key is new.
pub fn load_or_create(path: &PathBuf) -> io::Result<(String, bool)> {
    if let Ok(saved) = std::fs::read_to_string(path) {
        let saved = saved.trim();
        if is_key(saved) {
            return Ok((saved.to_string(), false));
        }
    }
    Ok((replace(path)?, true))
}

/// Makes a new key and saves it over the old one.
pub fn replace(path: &PathBuf) -> io::Result<String> {
    let key = new_key()?;
    if let Some(folder) = path.parent() {
        std::fs::create_dir_all(folder)?;
    }
    std::fs::write(path, &key)?;
    Ok(key)
}

/// `%APPDATA%\PhoneSync\key` on Windows. The fallbacks only matter when developing on another system.
pub fn key_path() -> PathBuf {
    let base = std::env::var_os("APPDATA")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".config")))
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("PhoneSync").join("key")
}

/// The link the phone's camera opens.
pub fn link(address: Ipv4Addr, port: u16, key: &str) -> String {
    format!("phonesync://pair?h={address}:{port}&k={key}")
}

/// This PC's IPv4 address on the network it would use to reach the internet. Connecting a UDP
/// socket only picks the route; nothing is sent.
pub fn lan_address() -> Option<Ipv4Addr> {
    let socket = UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("192.0.2.1:9").ok()?;
    match socket.local_addr().ok()?.ip() {
        IpAddr::V4(address) if !address.is_unspecified() => Some(address),
        _ => None,
    }
}

/// True when `token` is the key. Takes the same time wherever the two differ.
/// An empty key matches nothing.
pub fn matches(key: &str, token: &str) -> bool {
    if key.is_empty() {
        return false;
    }
    let (a, b) = (key.as_bytes(), token.as_bytes());
    let mut difference = (a.len() ^ b.len()) as u8;
    for i in 0..a.len().min(b.len()) {
        difference |= a[i] ^ b[i];
    }
    difference == 0
}

fn is_key(text: &str) -> bool {
    text.len() == KEY_BYTES * 2 && text.bytes().all(|b| b.is_ascii_hexdigit())
}

/// Random bytes from the operating system.
#[cfg(windows)]
fn fill_random(buffer: &mut [u8]) -> io::Result<()> {
    #[link(name = "bcrypt")]
    extern "system" {
        fn BCryptGenRandom(algorithm: *mut core::ffi::c_void, buffer: *mut u8, length: u32, flags: u32) -> i32;
    }
    const USE_SYSTEM_PREFERRED_RNG: u32 = 2;
    // SAFETY: `buffer` is valid for `length` bytes, and a null algorithm with this flag is the documented way to ask for the system generator.
    let status = unsafe { BCryptGenRandom(std::ptr::null_mut(), buffer.as_mut_ptr(), buffer.len() as u32, USE_SYSTEM_PREFERRED_RNG) };
    if status == 0 {
        Ok(())
    } else {
        Err(io::Error::other(format!("BCryptGenRandom failed with status {status:#x}")))
    }
}

#[cfg(not(windows))]
fn fill_random(buffer: &mut [u8]) -> io::Result<()> {
    use std::io::Read;
    std::fs::File::open("/dev/urandom")?.read_exact(buffer)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_are_32_hex_characters_and_differ() {
        let (a, b) = (new_key().unwrap(), new_key().unwrap());
        assert!(is_key(&a) && is_key(&b));
        assert_ne!(a, b);
    }

    #[test]
    fn a_saved_key_is_reused_and_replacing_changes_it() {
        let path = std::env::temp_dir().join(format!("phonesync-test-{}", std::process::id())).join("key");
        let (first, created) = load_or_create(&path).unwrap();
        assert!(created);
        assert_eq!(load_or_create(&path).unwrap(), (first.clone(), false));
        let second = replace(&path).unwrap();
        assert_ne!(first, second);
        assert_eq!(load_or_create(&path).unwrap(), (second, false));
        std::fs::remove_dir_all(path.parent().unwrap()).unwrap();
    }

    #[test]
    fn a_damaged_key_file_is_replaced() {
        let path = std::env::temp_dir().join(format!("phonesync-test-bad-{}", std::process::id())).join("key");
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, "not a key").unwrap();
        let (key, created) = load_or_create(&path).unwrap();
        assert!(created && is_key(&key));
        std::fs::remove_dir_all(path.parent().unwrap()).unwrap();
    }

    #[test]
    fn matches_only_the_exact_key() {
        assert!(matches("abc123", "abc123"));
        assert!(!matches("abc123", "abc124"));
        assert!(!matches("abc123", "abc12"));
        assert!(!matches("abc123", ""));
        assert!(!matches("", ""));
    }

    #[test]
    fn the_link_has_the_address_and_key() {
        let link = link("192.168.1.20".parse().unwrap(), 47821, "k");
        assert_eq!(link, "phonesync://pair?h=192.168.1.20:47821&k=k");
    }
}
