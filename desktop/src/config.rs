//! Where the app keeps its files: one folder, `%APPDATA%\PhoneSync`, that the installer never touches.
//! Everything the app saves goes in here (today that is just the pairing key), so an update or a
//! reinstall keeps it. Add a new saved file with `file("name")` rather than choosing a new place.

use std::path::PathBuf;

/// `%APPDATA%\PhoneSync` on Windows. The fallbacks only matter when developing on another system.
pub fn dir() -> PathBuf {
    let base = std::env::var_os("APPDATA")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".config")))
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("PhoneSync")
}

/// A file inside the config folder. The folder is made when the file is written, not here.
pub fn file(name: &str) -> PathBuf {
    dir().join(name)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn files_live_in_the_phonesync_folder() {
        let key = file("key");
        assert_eq!(key.file_name().unwrap(), "key");
        assert_eq!(key.parent().unwrap().file_name().unwrap(), "PhoneSync");
    }
}
