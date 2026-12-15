//! Self-update: asks GitHub for the newest "desktop-vX.Y" release, says whether it is newer than this
//! build, and can download that release's installer and run it silently (see `install`).
//!
//! HTTPS is done by curl.exe, which ships with Windows 10 (1803) and later, so no TLS code or
//! crate is needed here.

use crate::json;
use std::process::Command;

const RELEASES_URL: &str = "https://api.github.com/repos/aaronburt/phone-sync/releases?per_page=50";
const TAG_PREFIX: &str = "desktop-v";
/// The installer is only ever downloaded from this repository's releases.
const DOWNLOAD_PREFIX: &str = "https://github.com/aaronburt/phone-sync/releases/download/";

/// Major.Minor, as CI numbers releases (see .github/scripts/next-version.sh).
pub type Version = (u32, u32);

pub enum Check {
    UpToDate,
    /// `url` is the release page; `installer` is the setup program's download, when the release has one.
    Newer { version: Version, url: String, installer: Option<String> },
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
            Some((version, r.str_field("html_url"), installer_url(r)))
        })
        .max_by_key(|(version, _, _)| *version);
    match best {
        None => Err("no desktop release found on GitHub".into()),
        Some((version, url, installer)) if version > current => Ok(Check::Newer { version, url, installer }),
        Some(_) => Ok(Check::UpToDate),
    }
}

/// The download address of the "phonesync-setup-vX.Y-windows-x64.exe" asset, if the release has it.
fn installer_url(release: &json::Value) -> Option<String> {
    let assets = release.get("assets")?.as_array()?;
    let asset = assets.iter().find(|a| {
        let name = a.str_field("name");
        name.starts_with("phonesync-setup-") && name.ends_with(".exe")
    })?;
    Some(asset.str_field("browser_download_url")).filter(|url| url.starts_with(DOWNLOAD_PREFIX))
}

/// Downloads the installer and starts it silently. It closes this program, replaces the files, and
/// starts the new version (`/RELAUNCH=1`, see phonesync.iss). The caller should quit right after this
/// returns Ok. Blocks while downloading, so call it off the UI thread.
pub fn install(installer_url: &str) -> Result<(), String> {
    if !installer_url.starts_with(DOWNLOAD_PREFIX) {
        return Err("the download address is not on GitHub".into());
    }
    let setup = std::env::temp_dir().join("phonesync-update.exe");
    let mut curl = Command::new("curl");
    curl.args(["--silent", "--show-error", "--fail", "--location", "--max-time", "300", "--user-agent", "phonesync"])
        .arg("--output")
        .arg(&setup)
        .arg(installer_url);
    #[cfg(windows)]
    std::os::windows::process::CommandExt::creation_flags(&mut curl, 0x0800_0000); // no console window
    let out = curl.output().map_err(|e| format!("could not run curl: {e}"))?;
    if !out.status.success() {
        return Err(format!("download failed: {}", String::from_utf8_lossy(&out.stderr).trim()));
    }
    Command::new(&setup)
        .args(["/VERYSILENT", "/SUPPRESSMSGBOXES", "/NORESTART", "/RELAUNCH=1"])
        .spawn()
        .map(|_| ())
        .map_err(|e| format!("could not start the installer: {e}"))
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
        {"tag_name":"desktop-v1.10","html_url":"https://x/desktop-v1.10","assets":[
            {"name":"phonesync-desktop-v1.10-windows-x64.exe","browser_download_url":"https://github.com/aaronburt/phone-sync/releases/download/desktop-v1.10/phonesync-desktop-v1.10-windows-x64.exe"},
            {"name":"phonesync-setup-v1.10-windows-x64.exe","browser_download_url":"https://github.com/aaronburt/phone-sync/releases/download/desktop-v1.10/phonesync-setup-v1.10-windows-x64.exe"}]},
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
    fn finds_the_installer_asset() {
        let Check::Newer { installer, .. } = newest(LIST, (1, 2)).unwrap() else { panic!("expected a newer release") };
        assert_eq!(
            installer.as_deref(),
            Some("https://github.com/aaronburt/phone-sync/releases/download/desktop-v1.10/phonesync-setup-v1.10-windows-x64.exe")
        );
        // A release without the asset still reports the update, just with no installer to run.
        let Check::Newer { installer, .. } = newest(r#"[{"tag_name":"desktop-v1.3","html_url":"u"}]"#, (1, 2)).unwrap() else { panic!() };
        assert_eq!(installer, None);
    }

    #[test]
    fn ignores_installers_from_other_places() {
        let list = r#"[{"tag_name":"desktop-v1.3","html_url":"u","assets":[{"name":"phonesync-setup-v1.3-windows-x64.exe","browser_download_url":"https://evil.example/setup.exe"}]}]"#;
        let Check::Newer { installer, .. } = newest(list, (1, 2)).unwrap() else { panic!() };
        assert_eq!(installer, None);
        assert!(install("https://evil.example/setup.exe").is_err());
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
