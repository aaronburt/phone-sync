use crate::relay::Settings;
use std::io;
use std::net::{IpAddr, Ipv4Addr, UdpSocket};
use std::path::PathBuf;

const KEY_BYTES: usize = 16;

pub fn new_key() -> io::Result<String> {
    let mut bytes = [0u8; KEY_BYTES];
    fill_random(&mut bytes)?;
    Ok(bytes.iter().map(|b| format!("{b:02x}")).collect())
}

pub fn load_or_create(path: &PathBuf) -> io::Result<(String, bool)> {
    if let Ok(saved) = std::fs::read_to_string(path) {
        let saved = saved.trim();
        if is_key(saved) {
            return Ok((saved.to_string(), false));
        }
    }
    Ok((replace(path)?, true))
}

pub fn replace(path: &PathBuf) -> io::Result<String> {
    let key = new_key()?;
    if let Some(folder) = path.parent() {
        std::fs::create_dir_all(folder)?;
    }
    std::fs::write(path, &key)?;
    Ok(key)
}

pub fn key_path() -> PathBuf {
    crate::config::file("secret")
}

pub fn forget_old_key() {
    if std::fs::remove_file(crate::config::file("key")).is_ok() {
        let _ = std::fs::remove_file(crate::config::file("paired"));
    }
}

pub fn link(address: Ipv4Addr, port: u16, key: &str, relay: &Settings) -> String {
    let mut link = format!("phonesync://pair?h={address}:{port}&s={key}");
    if let Some((host, port)) = relay.host_port() {
        link.push_str(&format!("&r={host}:{port}"));
        for (name, value) in [("u", &relay.user), ("p", &relay.password), ("t", &relay.prefix)] {
            if !value.is_empty() {
                link.push_str(&format!("&{name}={}", escape(value)));
            }
        }
    }
    link
}

fn escape(text: &str) -> String {
    text.bytes()
        .map(|b| if b.is_ascii_alphanumeric() || b"-._~/".contains(&b) { (b as char).to_string() } else { format!("%{b:02X}") })
        .collect()
}

pub fn lan_address() -> Option<Ipv4Addr> {
    let socket = UdpSocket::bind("0.0.0.0:0").ok()?;
    socket.connect("192.0.2.1:9").ok()?;
    match socket.local_addr().ok()?.ip() {
        IpAddr::V4(address) if !address.is_unspecified() => Some(address),
        _ => None,
    }
}

fn is_key(text: &str) -> bool {
    text.len() == KEY_BYTES * 2 && text.bytes().all(|b| b.is_ascii_hexdigit())
}

#[cfg(windows)]
pub fn fill_random(buffer: &mut [u8]) -> io::Result<()> {
    #[link(name = "bcrypt")]
    extern "system" {
        fn BCryptGenRandom(algorithm: *mut core::ffi::c_void, buffer: *mut u8, length: u32, flags: u32) -> i32;
    }
    const USE_SYSTEM_PREFERRED_RNG: u32 = 2;
    let status = unsafe { BCryptGenRandom(std::ptr::null_mut(), buffer.as_mut_ptr(), buffer.len() as u32, USE_SYSTEM_PREFERRED_RNG) };
    if status == 0 {
        Ok(())
    } else {
        Err(io::Error::other(format!("BCryptGenRandom failed with status {status:#x}")))
    }
}

#[cfg(not(windows))]
pub fn fill_random(buffer: &mut [u8]) -> io::Result<()> {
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
    fn the_link_has_the_address_and_key() {
        let link = link("192.168.1.20".parse().unwrap(), 47821, "k", &Settings::default());
        assert_eq!(link, "phonesync://pair?h=192.168.1.20:47821&s=k");
    }

    #[test]
    fn the_link_carries_the_relay_settings_when_set() {
        let relay = Settings::new("mqtts://broker.example:443", "user", "p&w =+%", "");
        let link = link("192.168.1.20".parse().unwrap(), 47821, "k", &relay);
        assert_eq!(link, "phonesync://pair?h=192.168.1.20:47821&s=k&r=broker.example:443&u=user&p=p%26w%20%3D%2B%25");
    }
}
