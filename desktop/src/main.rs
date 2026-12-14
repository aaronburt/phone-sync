#![cfg_attr(all(not(debug_assertions), windows), windows_subsystem = "windows")]

mod discovery;
mod json;
mod server;
mod state;
mod update;

use slint::{Color, ComponentHandle, ModelRc, SharedString, VecModel};
use state::State;
use std::net::{TcpListener, UdpSocket};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

slint::include_modules!();

const HTTP_PORT: u16 = 47821;

type Shared = Arc<Mutex<State>>;

fn main() {
    let state: Shared = Arc::new(Mutex::new(State::default()));
    let ui = MainWindow::new().unwrap();
    let mut error = String::new();

    // HTTP server: the phone posts events here.
    match TcpListener::bind(("0.0.0.0", HTTP_PORT)) {
        Ok(listener) => {
            let (state, weak) = (state.clone(), ui.as_weak());
            let handler: server::Handler = Arc::new(move |body| {
                state.lock().unwrap().apply(body)?;
                let state = state.clone();
                let _ = weak.upgrade_in_event_loop(move |ui| refresh(&ui, &state));
                Ok(())
            });
            std::thread::spawn(move || server::serve(listener, handler));
        }
        Err(e) => error = format!("Can't listen on port {HTTP_PORT}: {e}"),
    }

    // Discovery: the phone broadcasts to find this PC.
    match UdpSocket::bind(("0.0.0.0", discovery::DISCOVERY_PORT)) {
        Ok(socket) => {
            std::thread::spawn(move || discovery::answer(socket, &pc_name(), HTTP_PORT));
        }
        Err(e) => error = format!("Can't listen on discovery port {}: {e}", discovery::DISCOVERY_PORT),
    }

    ui.set_error_text(error.into());
    ui.on_clear_notifications({
        let (state, weak) = (state.clone(), ui.as_weak());
        move || {
            state.lock().unwrap().notifications.clear();
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state);
            }
        }
    });

    // "Check for updates": looks at GitHub, then the same button opens the release page.
    ui.set_update_status(format!("Version {}", update::show(update::current())).into());
    let update_url: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    ui.on_update_clicked({
        let weak = ui.as_weak();
        move || {
            if let Some(url) = update_url.lock().unwrap().clone() {
                update::open(&url);
                return;
            }
            if let Some(ui) = weak.upgrade() {
                ui.set_update_status("Checking...".into());
            }
            let (weak, update_url) = (weak.clone(), update_url.clone());
            std::thread::spawn(move || {
                let result = update::check();
                let _ = weak.upgrade_in_event_loop(move |ui| match result {
                    Ok(update::Check::Newer { version, url }) => {
                        ui.set_update_status(format!("Version {} is available", update::show(version)).into());
                        ui.set_update_button("Open download page".into());
                        *update_url.lock().unwrap() = Some(url);
                    }
                    Ok(update::Check::UpToDate) => {
                        ui.set_update_status(format!("Up to date (version {})", update::show(update::current())).into());
                    }
                    Err(e) => ui.set_update_status(format!("Update check failed: {e}").into()),
                });
            });
        }
    });

    // Re-check the connection state and the "x min ago" labels every few seconds.
    let timer = slint::Timer::default();
    timer.start(slint::TimerMode::Repeated, Duration::from_secs(5), {
        let (state, weak) = (state.clone(), ui.as_weak());
        move || {
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state);
            }
        }
    });

    refresh(&ui, &state);
    ui.run().unwrap();
}

fn pc_name() -> String {
    std::env::var("COMPUTERNAME").or_else(|_| std::env::var("HOSTNAME")).unwrap_or_else(|_| "PC".into())
}

fn refresh(ui: &MainWindow, state: &Shared) {
    let s = state.lock().unwrap();
    let now = now_ms();

    let notifications: Vec<NotifItem> = s
        .notifications
        .iter()
        .map(|n| NotifItem {
            app: n.app.clone().into(),
            title: n.title.clone().into(),
            text: n.text.clone().into(),
            when: ago(now, n.time_ms).into(),
            initial: n.app.chars().next().map(|c| c.to_uppercase().to_string()).unwrap_or_default().into(),
            color: app_color(&n.app),
        })
        .collect();

    let calls: Vec<CallItem> = s
        .calls
        .iter()
        .map(|c| CallItem {
            kind: capitalise(&c.kind).into(),
            name: if c.name.is_empty() { "Unknown".into() } else { SharedString::from(c.name.as_str()) },
            number: c.number.clone().into(),
            when: ago(now, c.start_ms).into(),
            duration: duration(c.duration_s).into(),
            missed: c.kind == "missed",
        })
        .collect();

    let missed = s.calls.iter().filter(|c| c.kind == "missed").count();
    ui.set_phone_name(if s.phone.is_empty() { "No phone yet".into() } else { SharedString::from(s.phone.as_str()) });
    ui.set_phone_detail(format!("Listening on port {HTTP_PORT}").into());
    ui.set_connected(s.connected());
    ui.set_missed_badge(if missed > 0 { format!("{missed} missed").into() } else { "".into() });
    ui.set_notifications(ModelRc::new(VecModel::from(notifications)));
    ui.set_calls(ModelRc::new(VecModel::from(calls)));
}

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

/// "just now", "5 min ago", "3 h ago", "2 d ago".
fn ago(now_ms: i64, then_ms: i64) -> String {
    let secs = ((now_ms - then_ms) / 1000).max(0);
    match secs {
        0..=59 => "just now".into(),
        60..=3599 => format!("{} min ago", secs / 60),
        3600..=86_399 => format!("{} h ago", secs / 3600),
        _ => format!("{} d ago", secs / 86_400),
    }
}

fn duration(secs: i64) -> String {
    if secs <= 0 {
        "—".into()
    } else {
        format!("{}:{:02}", secs / 60, secs % 60)
    }
}

fn capitalise(word: &str) -> String {
    let mut chars = word.chars();
    chars.next().map(|c| c.to_uppercase().chain(chars).collect()).unwrap_or_default()
}

/// A steady colour per app name, from a small palette.
fn app_color(app: &str) -> Color {
    const PALETTE: [(u8, u8, u8); 6] = [
        (0x0F, 0x6C, 0xBD),
        (0xB4, 0x23, 0x18),
        (0x1A, 0x7F, 0x37),
        (0x6E, 0x40, 0xC9),
        (0xB5, 0x5A, 0x0A),
        (0x00, 0x7A, 0x87),
    ];
    let sum = app.bytes().fold(0usize, |a, b| a.wrapping_mul(31).wrapping_add(b as usize));
    let (r, g, b) = PALETTE[sum % PALETTE.len()];
    Color::from_rgb_u8(r, g, b)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ago_labels() {
        assert_eq!(ago(100_000, 100_000), "just now");
        assert_eq!(ago(400_000, 100_000), "5 min ago");
        assert_eq!(ago(100_000 + 3 * 3_600_000, 100_000), "3 h ago");
        assert_eq!(ago(100_000 + 2 * 86_400_000, 100_000), "2 d ago");
        assert_eq!(ago(0, 5_000), "just now");
    }

    #[test]
    fn duration_labels() {
        assert_eq!(duration(0), "—");
        assert_eq!(duration(65), "1:05");
    }
}
