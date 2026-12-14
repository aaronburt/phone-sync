//! Update check: asks GitHub for the newest "desktop-vX.Y" release and says whether it is newer
//! than this build. Nothing is installed; the caller opens the release page in the browser.
//!
//! HTTPS is done by curl.exe, which ships with Windows 10 (1803) and later, so no TLS code or
//! crate is needed here.

use crate::json;
use std::process::Command;

const RELEASES_URL: &str = "https://api.github.com/repos/aaronburt/phone-sync/releases?per_page=50";
const TAG_PREFIX: &str = "desktop-v";

/// Major.Minor, as CI numbers releases (see .github/scripts/next-version.sh).
pub type Version = (u32, u32);

pub enum Check {
    UpToDate,
    Newer { version: Version, url: String },
}

/// This build's version. CI writes "<major>.<minor>.0" into Cargo.toml; a local build says 0.1.0.
pub fn current() -> Version {
    parse_version(env!("CARGO_PKG_VERSION")).unwrap_or((0, 0))
}

pub fn show(v: Version) -> String {
    format!("{}.{}", v.0, v.1)
}

/// "1.2" or "1.2.0" -> (1, 2).
fn parse_version(s: &str) -> Option<Version> {
    let mut parts = s.split('.');
    let major = parts.next()?.parse().ok()?;
    let minor = parts.next()?.parse().ok()?;
    Some((major, minor))
}

/// Fetches the release list and compares it with this build. Blocks, so call it off the UI thread.
pub fn check() -> Result<Check, String> {
    let body = fetch(RELEASES_URL)?;
    newest(&body, current())
}

fn fetch(url: &str) -> Result<String, String> {
    let mut curl = Command::new("curl");
    curl.args(["--silent", "--show-error", "--fail", "--location", "--max-time", "15"])
        .args(["--user-agent", "phonesync", "--header", "Accept: application/vnd.github+json"])
        .arg(url);
    #[cfg(windows)]
    std::os::windows::process::CommandExt::creation_flags(&mut curl, 0x0800_0000); // no console window
    let out = curl.output().map_err(|e| format!("could not run curl: {e}"))?;
    if !out.status.success() {
        let why = String::from_utf8_lossy(&out.stderr);
        return Err(format!("could not reach GitHub: {}", why.trim()));
    }
    String::from_utf8(out.stdout).map_err(|_| "GitHub sent something that is not text".to_string())
}

/// Picks the highest "desktop-vX.Y" release from GitHub's release list.
fn newest(releases_json: &str, current: Version) -> Result<Check, String> {
    let list = json::parse(releases_json)?;
    let releases = list.as_array().ok_or("GitHub's answer was not a list of releases")?;
    let best = releases
        .iter()
        .filter(|r| r.get("draft") != Some(&json::Value::Bool(true)))
        .filter_map(|r| {
            let version = parse_version(r.str_field("tag_name").strip_prefix(TAG_PREFIX)?)?;
            Some((version, r.str_field("html_url")))
        })
        .max_by_key(|(version, _)| *version);
    match best {
        None => Err("no desktop release found on GitHub".into()),
        Some((version, url)) if version > current => Ok(Check::Newer { version, url }),
        Some(_) => Ok(Check::UpToDate),
    }
}

/// Opens a web page in the default browser.
pub fn open(url: &str) {
    // Only ever called with a github.com page from the release list.
    let _ = if cfg!(windows) { Command::new("explorer").arg(url).spawn() } else { Command::new("xdg-open").arg(url).spawn() };
}

#[cfg(test)]
mod tests {
    use super::*;

    const LIST: &str = r#"[
        {"tag_name":"android-v1.7","html_url":"https://x/android-v1.7"},
        {"tag_name":"desktop-v1.2","html_url":"https://x/desktop-v1.2"},
        {"tag_name":"desktop-v1.10","html_url":"https://x/desktop-v1.10"},
        {"tag_name":"desktop-v2.0","html_url":"https://x/draft","draft":true},
        {"tag_name":"desktop-v1.9","html_url":"https://x/desktop-v1.9"}
    ]"#;

    fn url_if_newer(current: Version) -> Option<String> {
        match newest(LIST, current).unwrap() {
            Check::Newer { url, .. } => Some(url),
            Check::UpToDate => None,
        }
    }

    #[test]
    fn versions() {
        assert_eq!(parse_version("1.2"), Some((1, 2)));
        assert_eq!(parse_version("1.2.0"), Some((1, 2)));
        assert_eq!(parse_version("0.0-dev"), None);
        assert_eq!(parse_version("1"), None);
    }

    #[test]
    fn picks_highest_desktop_release_and_ignores_drafts() {
        assert_eq!(url_if_newer((1, 2)).as_deref(), Some("https://x/desktop-v1.10"));
        assert_eq!(url_if_newer((0, 1)).as_deref(), Some("https://x/desktop-v1.10"));
    }

    #[test]
    fn up_to_date_when_not_older() {
        assert_eq!(url_if_newer((1, 10)), None);
        assert_eq!(url_if_newer((3, 0)), None);
    }

    #[test]
    fn errors() {
        assert!(newest("[]", (1, 0)).is_err());
        assert!(newest(r#"[{"tag_name":"android-v1.0"}]"#, (1, 0)).is_err());
        assert!(newest("{}", (1, 0)).is_err());
        assert!(newest("nope", (1, 0)).is_err());
    }
}
