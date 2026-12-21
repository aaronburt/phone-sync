use std::path::PathBuf;

pub fn dir() -> PathBuf {
    let base = std::env::var_os("APPDATA")
        .map(PathBuf::from)
        .or_else(|| std::env::var_os("HOME").map(|h| PathBuf::from(h).join(".config")))
        .unwrap_or_else(|| PathBuf::from("."));
    base.join("PhoneSync")
}

pub fn file(name: &str) -> PathBuf {
    dir().join(name)
}

pub fn flag(name: &str, default: bool) -> bool {
    match std::fs::read_to_string(file(name)) {
        Ok(text) => text.trim() != "0",
        Err(_) => default,
    }
}

pub fn set_flag(name: &str, on: bool) -> std::io::Result<()> {
    std::fs::create_dir_all(dir())?;
    std::fs::write(file(name), if on { "1" } else { "0" })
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
