#[allow(dead_code)]
#[derive(Debug, Clone, Copy, PartialEq)]
pub enum TrayAction {
    Open,
    Quit,
}

pub fn wake_running_copy() -> bool {
    false
}

pub fn start_tray(_on_action: impl Fn(TrayAction) + Send + Sync + 'static) {}

pub fn remove_tray() {}

pub fn notify(title: &str, text: &str) {
    eprintln!("notification: {title}: {text}");
}

pub fn autostart_enabled() -> bool {
    false
}

pub fn set_autostart(_on: bool) -> Result<(), String> {
    Err("only on Windows".into())
}

pub fn clipboard_sequence() -> u32 {
    0
}

pub fn clipboard_text() -> Option<String> {
    None
}

pub fn set_clipboard_text(_text: &str) -> bool {
    false
}
