//! Screenshot mode, used by CI. When `PHONESYNC_SHOTS` names a folder, the app waits until a file
//! called `go` appears there (the test script creates it after sending fake phone data), saves one
//! PNG per tab as `<PHONESYNC_SHOT_PREFIX>-<tab>.png`, and quits. Without the variable it does nothing.

use crate::MainWindow;
use slint::ComponentHandle;
use std::cell::Cell;
use std::path::PathBuf;
use std::time::Duration;

/// The pictures, in order. Each is a tab of the main window, and "pairing" is the Settings tab with
/// the pairing code showing (the fake phone has paired, so Pair a phone lives in Settings).
const TABS: [&str; 4] = ["notifications", "calls", "settings", "pairing"];

pub fn start_if_requested(ui: &MainWindow) -> Option<slint::Timer> {
    let folder = PathBuf::from(std::env::var_os("PHONESYNC_SHOTS")?);
    let prefix = std::env::var("PHONESYNC_SHOT_PREFIX").unwrap_or_else(|_| "shot".into());
    let _ = std::fs::create_dir_all(&folder);
    let _ = std::fs::remove_file(folder.join("go"));
    ui.window().set_size(slint::PhysicalSize::new(1000, 640)); // the same size on every machine

    // Each tick does one thing: wait for `go`, then alternately switch to a tab and photograph it,
    // so the window has drawn the tab before the picture is taken.
    let step = Cell::new(None::<usize>);
    let weak = ui.as_weak();
    let timer = slint::Timer::default();
    timer.start(slint::TimerMode::Repeated, Duration::from_millis(400), move || {
        let Some(ui) = weak.upgrade() else { return };
        let Some(n) = step.get() else {
            if folder.join("go").exists() {
                step.set(Some(0));
            }
            return;
        };
        let tab = n / 2;
        if tab == TABS.len() {
            slint::quit_event_loop().ok();
            return;
        }
        if n % 2 == 0 {
            ui.set_tab(if TABS[tab] == "notifications" { 0 } else if TABS[tab] == "calls" { 1 } else { 3 });
            ui.set_show_code(TABS[tab] == "pairing");
            if TABS[tab] == "pairing" {
                ui.invoke_show_pair();
            }
        } else {
            let path = folder.join(format!("{prefix}-{}.png", TABS[tab]));
            match ui.window().take_snapshot() {
                Ok(pixels) => {
                    let png = png(pixels.width(), pixels.height(), pixels.as_bytes());
                    if let Err(e) = std::fs::write(&path, png) {
                        eprintln!("can't write {}: {e}", path.display());
                    }
                }
                Err(e) => eprintln!("can't take a screenshot: {e}"),
            }
        }
        step.set(Some(n + 1));
    });
    Some(timer)
}

/// An RGBA picture as a PNG file. The pixels are stored without compression, which keeps this
/// short; the files are a few MB each.
fn png(width: u32, height: u32, rgba: &[u8]) -> Vec<u8> {
    let row = width as usize * 4;
    let mut raw = Vec::with_capacity((row + 1) * height as usize);
    for line in rgba.chunks(row) {
        raw.push(0); // filter: none
        raw.extend_from_slice(line);
    }

    // zlib wrapper around "stored" deflate blocks of at most 65535 bytes.
    let mut z = vec![0x78, 0x01];
    let mut blocks = raw.chunks(65535).peekable();
    while let Some(block) = blocks.next() {
        z.push(blocks.peek().is_none() as u8);
        z.extend_from_slice(&(block.len() as u16).to_le_bytes());
        z.extend_from_slice(&(!(block.len() as u16)).to_le_bytes());
        z.extend_from_slice(block);
    }
    z.extend_from_slice(&adler32(&raw).to_be_bytes());

    let mut header = Vec::new();
    header.extend_from_slice(&width.to_be_bytes());
    header.extend_from_slice(&height.to_be_bytes());
    header.extend_from_slice(&[8, 6, 0, 0, 0]); // 8 bits, RGBA

    let mut out = b"\x89PNG\r\n\x1a\n".to_vec();
    chunk(&mut out, b"IHDR", &header);
    chunk(&mut out, b"IDAT", &z);
    chunk(&mut out, b"IEND", &[]);
    out
}

fn chunk(out: &mut Vec<u8>, kind: &[u8; 4], data: &[u8]) {
    out.extend_from_slice(&(data.len() as u32).to_be_bytes());
    let start = out.len();
    out.extend_from_slice(kind);
    out.extend_from_slice(data);
    let crc = crc32(&out[start..]);
    out.extend_from_slice(&crc.to_be_bytes());
}

fn crc32(data: &[u8]) -> u32 {
    let mut crc = !0u32;
    for &byte in data {
        crc ^= byte as u32;
        for _ in 0..8 {
            crc = (crc >> 1) ^ (0xEDB8_8320 & (crc & 1).wrapping_neg());
        }
    }
    !crc
}

fn adler32(data: &[u8]) -> u32 {
    let (mut a, mut b) = (1u32, 0u32);
    for &byte in data {
        a = (a + byte as u32) % 65521;
        b = (b + a) % 65521;
    }
    (b << 16) | a
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn checksums() {
        assert_eq!(crc32(b"123456789"), 0xCBF4_3926);
        assert_eq!(adler32(b"Wikipedia"), 0x11E6_0398);
    }

    #[test]
    fn png_has_signature_and_one_block_per_65535_bytes() {
        let out = png(2, 1, &[0; 8]);
        assert_eq!(&out[..8], b"\x89PNG\r\n\x1a\n");
        assert_eq!(&out[out.len() - 12..], b"\0\0\0\0IEND\xAE\x42\x60\x82");
    }
}
