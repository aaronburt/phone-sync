#![cfg_attr(all(not(debug_assertions), windows), windows_subsystem = "windows")]

mod base64;
mod code;
mod commands;
mod config;
mod json;
mod map;
mod mapview;
mod pairing;
mod qr;
mod relay;
mod seal;
mod server;
mod shot;
mod state;
#[cfg_attr(windows, path = "sys_windows.rs")]
#[cfg_attr(not(windows), path = "sys_other.rs")]
mod sys;
mod update;

use commands::Action;
use slint::{Color, ComponentHandle, Image, ModelRc, Rgba8Pixel, SharedPixelBuffer, SharedString, VecModel};
use state::State;
use std::net::TcpListener;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

slint::include_modules!();

const HTTP_PORT: u16 = 47821;
const MAX_REPLY_CHARS: usize = 2000;
const STALE_MS: u64 = 5 * 60 * 1000;
const CLIPBOARD_LIFE: Duration = Duration::from_secs(10 * 60);

type Shared = Arc<Mutex<State>>;
type UpdateFound = (String, Option<String>);
type Apply = Arc<dyn Fn(&str, bool) -> Result<(), String> + Send + Sync>;

fn main() {
    if std::env::var_os("PHONESYNC_SHOTS").is_none() && sys::wake_running_copy() {
        return;
    }
    let state: Shared = Arc::new(Mutex::new(State::default()));
    let ui = MainWindow::new().unwrap();
    let mut error = String::new();

    let key_path = pairing::key_path();
    pairing::forget_old_key();
    let (first_key, first_run) = pairing::load_or_create(&key_path).unwrap_or_else(|e| {
        error = format!("Can't save the pairing key: {e}");
        (pairing::new_key().unwrap_or_default(), true)
    });
    let key: server::Key = Arc::new(Mutex::new(first_key));

    let clipboard_on = Arc::new(AtomicBool::new(config::flag("clipboard", false)));
    let echo = Arc::new(Mutex::new(String::new()));

    let queue = Arc::new(commands::Queue::new(commands::HOLD));

    let relay = Arc::new(relay::Relay::new(relay::Settings::load()));
    let last_direct = Arc::new(AtomicU64::new(0));

    let paired_path = config::file("paired");
    state.lock().unwrap().paired = paired_path.exists();

    match TcpListener::bind(("0.0.0.0", HTTP_PORT)) {
        Ok(listener) => {
            let (state, weak, key) = (state.clone(), ui.as_weak(), key.clone());
            let (clipboard_on, echo) = (clipboard_on.clone(), echo.clone());
            let command_source: server::CommandSource = {
                let (state, queue) = (state.clone(), queue.clone());
                Arc::new(move |ack| {
                    state.lock().unwrap().last_seen = Some(std::time::Instant::now());
                    queue.wait(ack)
                })
            };
            let queue = queue.clone();
            let source: server::ClipboardSource = {
                let (state, clipboard_on) = (state.clone(), clipboard_on.clone());
                Arc::new(move |after| {
                    let mut s = state.lock().unwrap();
                    s.last_seen = Some(std::time::Instant::now());
                    match &s.pc_clipboard {
                        Some((id, text)) if clipboard_on.load(Ordering::SeqCst) => (*id, after.filter(|&seen| seen < *id).map(|_| text.clone())),
                        _ => (0, None),
                    }
                })
            };
            let apply: Apply = Arc::new(move |body, fresh| {
                let (first_hello, toasts, from_phone) = {
                    let mut s = state.lock().unwrap();
                    let was_paired = s.paired;
                    let seen = s.last_seen;
                    s.apply(body)?;
                    if !fresh {
                        s.last_seen = seen.or(s.last_seen);
                    }
                    s.paired = s.paired || s.last_seen.is_some();
                    for result in s.take_results() {
                        queue.finish(result.id, result.ok, &result.error);
                    }
                    if s.take_ring_stopped() {
                        queue.ring_stopped();
                    }
                    s.notifications.retain(|n| !queue.dismissing(&n.key, n.time_ms));
                    let (toasts, from_phone) = (s.take_toasts(), s.take_phone_clipboard());
                    (s.paired && !was_paired, toasts.into_iter().filter(|_| fresh).collect::<Vec<_>>(), from_phone.filter(|_| fresh))
                };
                if let Some(text) = from_phone.filter(|_| clipboard_on.load(Ordering::SeqCst)) {
                    *echo.lock().unwrap() = text.clone();
                    if sys::set_clipboard_text(&text) && config::flag("toasts", true) {
                        sys::notify("Clipboard from your phone", "Paste it with Ctrl+V");
                    }
                }
                if first_hello {
                    let _ = std::fs::write(&paired_path, "1");
                }
                let copied_code = toasts
                    .iter()
                    .rev()
                    .find_map(|t| t.code.as_deref())
                    .filter(|_| config::flag("copy_codes", true))
                    .and_then(|code| {
                        *echo.lock().unwrap() = code.to_string();
                        sys::set_clipboard_text(code).then(|| code.to_string())
                    });
                if !toasts.is_empty() && config::flag("toasts", true) {
                    for toast in toasts.iter().take(3) {
                        if let Some(code) = &toast.code {
                            if copied_code.as_deref() == Some(code.as_str()) {
                                sys::notify(&toast.title, &format!("Code {code} copied. Paste it with Ctrl+V"));
                            } else {
                                sys::notify(&toast.title, &format!("Code {code}: open PhoneSync to copy it"));
                            }
                        } else {
                            sys::notify(&toast.title, &one_line(&toast.text));
                        }
                    }
                }
                let state = state.clone();
                let queue = queue.clone();
                let _ = weak.upgrade_in_event_loop(move |ui| refresh(&ui, &state, &queue));
                Ok(())
            });
            let handler: server::Handler = {
                let (apply, last_direct) = (apply.clone(), last_direct.clone());
                Arc::new(move |body, time| {
                    last_direct.fetch_max(time, Ordering::SeqCst);
                    apply(body, true)
                })
            };
            let relayed: relay::Receiver = {
                let last_direct = last_direct.clone();
                Arc::new(move |body, sent| {
                    if sent > last_direct.load(Ordering::SeqCst) {
                        let _ = apply(body, (now_ms() as u64).saturating_sub(sent) < STALE_MS);
                    }
                })
            };
            relay::start(relay.clone(), key.clone(), relayed);
            let relay_source: server::RelaySource = {
                let relay = relay.clone();
                Arc::new(move || relay.settings().for_phone())
            };
            let sources = server::Sources { handler, clipboard: source, commands: command_source, relay: relay_source };
            std::thread::spawn(move || server::serve(listener, key, sources));
        }
        Err(e) => error = format!("Can't listen on port {HTTP_PORT}: {e}"),
    }

    let send: Arc<dyn Fn(Action)> = {
        let (queue, relay, key) = (queue.clone(), relay.clone(), key.clone());
        Arc::new(move |action| {
            let (json, life) = queue.push(action);
            relay.publish(&key.lock().unwrap(), "commands", &json, life);
        })
    };

    ui.set_error_text(error.into());
    ui.on_clear_notifications({
        let (state, weak, queue, send) = (state.clone(), ui.as_weak(), queue.clone(), send.clone());
        move || {
            {
                let mut s = state.lock().unwrap();
                let cleared = std::mem::take(&mut s.notifications);
                if s.can_control {
                    for n in cleared {
                        send(Action::Dismiss { key: n.key, time_ms: n.time_ms });
                    }
                }
            }
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state, &queue);
            }
        }
    });
    ui.on_dismiss({
        let (state, weak, queue, send) = (state.clone(), ui.as_weak(), queue.clone(), send.clone());
        move |key| {
            {
                let mut s = state.lock().unwrap();
                if let Some(at) = s.notifications.iter().position(|n| n.key == key.as_str()) {
                    let n = s.notifications.remove(at);
                    if s.can_control {
                        send(Action::Dismiss { key: n.key, time_ms: n.time_ms });
                    }
                }
            }
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state, &queue);
            }
        }
    });
    ui.on_send_reply({
        let (state, weak, queue, send) = (state.clone(), ui.as_weak(), queue.clone(), send.clone());
        move |key, text| {
            let text: String = text.trim().chars().take(MAX_REPLY_CHARS).collect();
            if text.is_empty() {
                return;
            }
            state.lock().unwrap().replied(&key, &text);
            send(Action::Reply { key: key.into(), text });
            if let Some(ui) = weak.upgrade() {
                ui.set_reply_key("".into());
                ui.set_reply_text("".into());
                refresh(&ui, &state, &queue);
            }
        }
    });
    ui.on_ring_clicked({
        let (state, weak, queue, send) = (state.clone(), ui.as_weak(), queue.clone(), send.clone());
        move || {
            send(if queue.ringing() { Action::StopRing } else { Action::Ring });
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state, &queue);
            }
        }
    });

    mapview::connect(&ui, state.clone());
    ui.on_find_clicked({
        let (state, weak, queue, send) = (state.clone(), ui.as_weak(), queue.clone(), send.clone());
        move || {
            send(Action::Locate);
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state, &queue);
            }
        }
    });

    let seen_path = config::file("missed_seen");
    state.lock().unwrap().missed_seen_ms = std::fs::read_to_string(&seen_path).ok().and_then(|t| t.trim().parse().ok()).unwrap_or(0);
    ui.on_mark_calls_seen({
        let (state, weak, queue) = (state.clone(), ui.as_weak(), queue.clone());
        move || {
            let mark = state.lock().unwrap().mark_missed_seen();
            if let Err(e) = std::fs::write(&seen_path, mark.to_string()) {
                if let Some(ui) = weak.upgrade() {
                    ui.set_error_text(format!("Can't save which calls you have seen: {e}").into());
                }
            }
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state, &queue);
            }
        }
    });
    ui.on_filters_changed({
        let (state, weak, queue) = (state.clone(), ui.as_weak(), queue.clone());
        move || {
            if let Some(ui) = weak.upgrade() {
                refresh(&ui, &state, &queue);
            }
        }
    });
    ui.set_can_autostart(cfg!(windows));
    ui.set_autostart(sys::autostart_enabled());
    ui.on_autostart_toggled({
        let weak = ui.as_weak();
        move |on| {
            if let Err(e) = sys::set_autostart(on) {
                if let Some(ui) = weak.upgrade() {
                    ui.set_error_text(format!("Can't change starting with Windows: {e}").into());
                    ui.set_autostart(sys::autostart_enabled());
                }
            }
        }
    });
    ui.set_toasts(config::flag("toasts", true));
    ui.on_toasts_toggled({
        let weak = ui.as_weak();
        move |on| {
            if let Err(e) = config::set_flag("toasts", on) {
                if let Some(ui) = weak.upgrade() {
                    ui.set_error_text(format!("Can't save the setting: {e}").into());
                }
            }
        }
    });
    ui.set_copy_codes(config::flag("copy_codes", true));
    ui.on_copy_codes_toggled({
        let weak = ui.as_weak();
        move |on| {
            if let Err(e) = config::set_flag("copy_codes", on) {
                if let Some(ui) = weak.upgrade() {
                    ui.set_error_text(format!("Can't save the setting: {e}").into());
                }
            }
        }
    });
    ui.on_copy_code({
        let (echo, weak) = (echo.clone(), ui.as_weak());
        move |code| {
            *echo.lock().unwrap() = code.to_string();
            if !sys::set_clipboard_text(&code) {
                if let Some(ui) = weak.upgrade() {
                    ui.set_error_text("Can't copy the code to the clipboard".into());
                }
            }
        }
    });
    ui.set_clipboard(clipboard_on.load(Ordering::SeqCst));
    ui.on_clipboard_toggled({
        let (clipboard_on, weak) = (clipboard_on.clone(), ui.as_weak());
        move |on| {
            clipboard_on.store(on, Ordering::SeqCst);
            if let Err(e) = config::set_flag("clipboard", on) {
                if let Some(ui) = weak.upgrade() {
                    ui.set_error_text(format!("Can't save the setting: {e}").into());
                }
            }
        }
    });
    let last_sequence = std::cell::Cell::new(sys::clipboard_sequence());
    let clipboard_timer = slint::Timer::default();
    clipboard_timer.start(slint::TimerMode::Repeated, Duration::from_secs(1), {
        let (state, clipboard_on, echo) = (state.clone(), clipboard_on.clone(), echo.clone());
        let (relay, key) = (relay.clone(), key.clone());
        move || {
            let sequence = sys::clipboard_sequence();
            if sequence == last_sequence.get() {
                return;
            }
            last_sequence.set(sequence);
            let wanted = clipboard_on.load(Ordering::SeqCst) && {
                let s = state.lock().unwrap();
                (s.reachable() || relay.enabled()) && s.phone_shares_clipboard
            };
            let Some(text) = sys::clipboard_text().filter(|_| wanted) else { return };
            if text.is_empty() || text.len() > state::MAX_CLIPBOARD_BYTES || text == *echo.lock().unwrap() {
                return;
            }
            let mut s = state.lock().unwrap();
            let id = now_ms().max(s.pc_clipboard.as_ref().map_or(0, |(id, _)| id + 1));
            relay.publish(&key.lock().unwrap(), "clipboard", &format!("{id}\n{text}"), CLIPBOARD_LIFE);
            s.pc_clipboard = Some((id, text));
        }
    });
    let saved = relay.settings();
    ui.set_relay_address(saved.address.into());
    ui.set_relay_user(saved.user.into());
    ui.set_relay_password(saved.password.into());
    ui.set_relay_prefix(saved.prefix.into());
    ui.on_save_relay({
        let (relay, weak) = (relay.clone(), ui.as_weak());
        move || {
            let Some(ui) = weak.upgrade() else { return };
            let settings = relay::Settings::new(&ui.get_relay_address(), &ui.get_relay_user(), &ui.get_relay_password(), &ui.get_relay_prefix());
            if let Err(e) = settings.check().and_then(|()| settings.save().map_err(|e| format!("Can't save the relay settings: {e}"))) {
                ui.set_relay_status(e.into());
                return;
            }
            ui.set_relay_status(if settings.enabled() { "Connecting..." } else { "Off" }.into());
            relay.configure(settings);
        }
    });
    ui.set_port_text(HTTP_PORT.to_string().into());
    ui.set_pc_address(pairing::lan_address().map(|a| a.to_string()).unwrap_or_default().into());

    ui.on_show_pair({
        let (key, weak) = (key.clone(), ui.as_weak());
        move || {
            if let Some(ui) = weak.upgrade() {
                show_pair(&ui, &key.lock().unwrap());
            }
        }
    });
    ui.on_new_key({
        let (key, state, weak) = (key.clone(), state.clone(), ui.as_weak());
        move || {
            if let Some(ui) = weak.upgrade() {
                match pairing::replace(&key_path) {
                    Ok(new_key) => {
                        let _ = std::fs::remove_file(config::file("paired"));
                        {
                            let mut s = state.lock().unwrap();
                            s.paired = false;
                            s.location = None;
                        }
                        ui.invoke_map_changed();
                        show_pair(&ui, &new_key);
                        *key.lock().unwrap() = new_key;
                        ui.set_error_text("".into());
                    }
                    Err(e) => ui.set_error_text(format!("Can't save the new key: {e}").into()),
                }
            }
        }
    });
    if first_run && !state.lock().unwrap().paired {
        ui.set_tab(2);
        show_pair(&ui, &key.lock().unwrap());
    }

    ui.set_update_status(format!("Version {}", update::show(update::current())).into());
    let pending: Arc<Mutex<Option<UpdateFound>>> = Arc::new(Mutex::new(None));
    ui.on_update_clicked({
        let weak = ui.as_weak();
        move || {
            let found = pending.lock().unwrap().clone();
            let weak = weak.clone();
            match found {
                Some((_, Some(installer))) => {
                    if let Some(ui) = weak.upgrade() {
                        ui.set_update_status("Downloading the update...".into());
                    }
                    std::thread::spawn(move || {
                        let result = update::install(&installer);
                        let _ = weak.upgrade_in_event_loop(move |ui| match result {
                            Ok(()) => {
                                ui.set_update_status("Installing... PhoneSync will restart".into());
                                let _ = slint::quit_event_loop();
                            }
                            Err(e) => ui.set_update_status(format!("Update failed: {e}").into()),
                        });
                    });
                }
                Some((url, None)) => update::open(&url),
                None => {
                    if let Some(ui) = weak.upgrade() {
                        ui.set_update_status("Checking...".into());
                    }
                    let pending = pending.clone();
                    std::thread::spawn(move || {
                        let result = update::check();
                        let _ = weak.upgrade_in_event_loop(move |ui| match result {
                            Ok(update::Check::Newer { version, url, installer }) => {
                                ui.set_update_status(format!("Version {} is available", update::show(version)).into());
                                ui.set_update_button(if installer.is_some() { "Install update" } else { "Open download page" }.into());
                                *pending.lock().unwrap() = Some((url, installer));
                            }
                            Ok(update::Check::UpToDate) => {
                                ui.set_update_status(format!("Up to date (version {})", update::show(update::current())).into());
                            }
                            Err(e) => ui.set_update_status(format!("Update check failed: {e}").into()),
                        });
                    });
                }
            }
        }
    });

    let timer = slint::Timer::default();
    timer.start(slint::TimerMode::Repeated, Duration::from_secs(2), {
        let (state, weak, queue) = (state.clone(), ui.as_weak(), queue.clone());
        let ticks = std::cell::Cell::new(0u32);
        let shown = std::cell::RefCell::new((String::new(), String::new(), false, String::new(), false));
        let relay = relay.clone();
        let relay_shown = std::cell::RefCell::new(String::new());
        move || {
            if let Some(ui) = weak.upgrade() {
                ticks.set(ticks.get().wrapping_add(1));
                let status = relay.status();
                if *relay_shown.borrow() != status {
                    ui.set_relay_status(status.as_str().into());
                    *relay_shown.borrow_mut() = status;
                }
                let now = (queue.ring_status(), queue.reply_status(), queue.ringing(), queue.locate_status(), queue.locating());
                let changed = *shown.borrow() != now;
                *shown.borrow_mut() = now;
                if changed || ticks.get().is_multiple_of(3) {
                    refresh(&ui, &state, &queue);
                }
            }
        }
    });

    let tray_ui = Mutex::new(ui.as_weak());
    sys::start_tray(move |action| {
        let weak = tray_ui.lock().unwrap().clone();
        let _ = slint::invoke_from_event_loop(move || match action {
            sys::TrayAction::Open => {
                if let Some(ui) = weak.upgrade() {
                    let _ = ui.show();
                    ui.window().set_minimized(false);
                }
            }
            sys::TrayAction::Quit => {
                let _ = slint::quit_event_loop();
            }
        });
    });

    refresh(&ui, &state, &queue);
    let _shots = shot::start_if_requested(&ui);
    let _timers = (&timer, &clipboard_timer);
    if !(std::env::args().any(|a| a == "--background") && !first_run) {
        ui.show().unwrap();
    }
    slint::run_event_loop_until_quit().unwrap();
    sys::remove_tray();
}

fn show_pair(ui: &MainWindow, key: &str) {
    match pairing::lan_address() {
        Some(address) => {
            ui.set_pair_address(address.to_string().into());
            ui.set_qr(qr_image(&pairing::link(address, HTTP_PORT, key)));
        }
        None => {
            ui.set_pair_address("".into());
            ui.set_qr(Image::default());
        }
    }
}

fn one_line(text: &str) -> String {
    let flat = text.split_whitespace().collect::<Vec<_>>().join(" ");
    match flat.char_indices().nth(400) {
        Some((end, _)) => format!("{}…", &flat[..end]),
        None => flat,
    }
}

fn qr_image(text: &str) -> Image {
    const SCALE: usize = 8;
    const BORDER: usize = 4;
    let Some(code) = qr::encode(text) else { return Image::default() };
    let side = (qr::SIZE + 2 * BORDER) * SCALE;
    let mut buffer = SharedPixelBuffer::<Rgba8Pixel>::new(side as u32, side as u32);
    for (i, pixel) in buffer.make_mut_slice().iter_mut().enumerate() {
        let (x, y) = (i % side / SCALE, i / side / SCALE);
        let inside = (BORDER..BORDER + qr::SIZE).contains(&x) && (BORDER..BORDER + qr::SIZE).contains(&y);
        let shade = if inside && code.dark(x - BORDER, y - BORDER) { 0 } else { 255 };
        *pixel = Rgba8Pixel::new(shade, shade, shade, 255);
    }
    Image::from_rgba8(buffer)
}

fn refresh(ui: &MainWindow, state: &Shared, queue: &commands::Queue) {
    let s = state.lock().unwrap();
    let now = now_ms();

    let mut apps: Vec<String> = s.notifications.iter().map(|n| n.app.clone()).collect();
    apps.sort();
    apps.dedup();
    let mut app_filter = ui.get_app_filter().to_string();
    if app_filter != ALL_APPS && !apps.contains(&app_filter) {
        app_filter = ALL_APPS.to_string();
        ui.set_app_filter(ALL_APPS.into());
    }
    let search = ui.get_search_text().to_string().to_lowercase();

    let mut pictures: std::collections::HashMap<&str, Image> = std::collections::HashMap::new();
    for (package, icon) in &s.icons {
        let pixels = SharedPixelBuffer::<Rgba8Pixel>::clone_from_slice(&icon.rgba, icon.side, icon.side);
        pictures.insert(package.as_str(), Image::from_rgba8(pixels));
    }

    let notifications: Vec<NotifItem> = s
        .notifications
        .iter()
        .filter(|n| app_filter == ALL_APPS || n.app == app_filter)
        .filter(|n| search.is_empty() || [&n.app, &n.title, &n.text].iter().any(|f| f.to_lowercase().contains(&search)))
        .map(|n| NotifItem {
            key: n.key.clone().into(),
            can_reply: s.can_control && n.can_reply,
            app: n.app.clone().into(),
            title: one_line(&n.title).into(),
            text: one_line(&n.text).into(),
            when: ago(now, n.time_ms).into(),
            icon: pictures.get(n.package.as_str()).cloned().unwrap_or_default(),
            has_icon: pictures.contains_key(n.package.as_str()),
            initial: n.app.chars().next().map(|c| c.to_uppercase().to_string()).unwrap_or_default().into(),
            color: app_color(&n.app),
            code: code::one_time_code(&format!("{} {}", n.title, n.text)).unwrap_or_default().into(),
        })
        .collect();

    let call_filter = ui.get_call_filter();
    let calls: Vec<CallItem> = s
        .calls
        .iter()
        .filter(|c| call_matches(call_filter, &c.kind))
        .map(|c| {
            let (arrow, color) = call_arrow(&c.kind);
            let photo = s.photos.get(&c.number);
            CallItem {
                photo: photo.map(|p| Image::from_rgba8(SharedPixelBuffer::<Rgba8Pixel>::clone_from_slice(&p.rgba, p.side, p.side))).unwrap_or_default(),
                has_photo: photo.is_some(),
                initial: c.name.chars().next().map(|ch| ch.to_uppercase().to_string()).unwrap_or_else(|| "#".into()).into(),
                avatar: if c.name.is_empty() { Color::from_rgb_u8(0x8A, 0x93, 0x9E) } else { app_color(&c.name) },
                arrow: arrow.into(),
                color,
                name: if c.name.is_empty() { "Unknown".into() } else { SharedString::from(c.name.as_str()) },
                number: c.number.clone().into(),
                when: ago(now, c.start_ms).into(),
                duration: duration(c.duration_s).into(),
                missed: c.kind == "missed",
            }
        })
        .collect();

    let missed = s.unseen_missed();
    ui.set_phone_name(if s.phone.is_empty() { "No phone yet".into() } else { SharedString::from(s.phone.as_str()) });
    ui.set_connected(s.connected());
    let quiet = s.last_seen.filter(|_| s.on_trigger && !s.connected());
    ui.set_last_seen(quiet.map(|t| format!("Last seen {}", ago(t.elapsed().as_millis() as i64, 0))).unwrap_or_default().into());
    ui.set_phone_status(if s.reachable() { s.phone_status().into() } else { "".into() });
    ui.set_missed_badge(if missed > 0 { format!("{missed} missed").into() } else { "".into() });
    ui.set_notification_count(if s.notifications.is_empty() { "".into() } else { s.notifications.len().to_string().into() });
    ui.set_show_notifications(!s.hides_notifications);
    ui.set_show_calls(!s.hides_calls);
    ui.set_paired(s.paired);
    ui.set_can_ring(s.can_control && !s.paused && s.reachable());
    ui.set_ringing(queue.ringing());
    ui.set_ring_status(queue.ring_status().into());
    ui.set_reply_status(queue.reply_status().into());
    ui.set_can_find(s.can_control && s.phone_shares_location && !s.paused && s.reachable());
    ui.set_locating(queue.locating());
    ui.set_find_status(queue.locate_status().into());
    ui.set_has_location(s.location.is_some());
    ui.set_location_text(s.location.map(|l| location_text(now, l)).unwrap_or_default().into());
    if s.paired && ui.get_tab() == 2 {
        ui.set_tab(3);
    }
    if (ui.get_tab() == 0 && s.hides_notifications) || (ui.get_tab() == 1 && s.hides_calls) {
        ui.set_tab(if ui.get_tab() == 0 && !s.hides_calls { 1 } else { 2 });
    }
    let mut names = vec![SharedString::from(ALL_APPS)];
    names.extend(apps.iter().map(|a| SharedString::from(a.as_str())));
    ui.set_app_names(ModelRc::new(VecModel::from(names)));
    ui.set_notifications(ModelRc::new(VecModel::from(notifications)));
    ui.set_calls(ModelRc::new(VecModel::from(calls)));
    drop(s);
    ui.invoke_map_changed();
}

fn location_text(now: i64, l: state::Location) -> String {
    let found = format!("Where the phone was {}", ago(now, l.time_ms));
    let accuracy = match l.accuracy_m.round() as i64 {
        ..=0 => String::new(),
        m @ ..=999 => format!(", accurate to about {m} m"),
        m => format!(", accurate to about {} km", (m + 500) / 1000),
    };
    format!("{found}{accuracy}. {:.5}, {:.5}", l.lat, l.lon)
}

const ALL_APPS: &str = "All apps";

fn call_matches(filter: i32, kind: &str) -> bool {
    match filter {
        1 => kind == "missed",
        2 => kind == "incoming",
        3 => kind == "outgoing",
        _ => true,
    }
}

fn call_arrow(kind: &str) -> (&'static str, Color) {
    match kind {
        "outgoing" => ("\u{2197}", Color::from_rgb_u8(0x0F, 0x6C, 0xBD)),
        "incoming" => ("\u{2199}", Color::from_rgb_u8(0x1A, 0x7F, 0x37)),
        _ => ("\u{2199}", Color::from_rgb_u8(0xB4, 0x23, 0x18)),
    }
}

fn now_ms() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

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
    fn call_filters() {
        assert!(call_matches(0, "rejected"));
        assert!(call_matches(1, "missed") && !call_matches(1, "incoming"));
        assert!(call_matches(2, "incoming") && !call_matches(2, "outgoing"));
        assert!(call_matches(3, "outgoing") && !call_matches(3, "missed"));
    }

    #[test]
    fn location_labels() {
        let l = state::Location { lat: 51.4779, lon: -0.0015, accuracy_m: 12.4, time_ms: 1_000 };
        assert_eq!(location_text(1_000, l), "Where the phone was just now, accurate to about 12 m. 51.47790, -0.00150");
        let rough = state::Location { accuracy_m: 2_400.0, ..l };
        assert!(location_text(301_000, rough).starts_with("Where the phone was 5 min ago, accurate to about 2 km."));
    }

    #[test]
    fn duration_labels() {
        assert_eq!(duration(0), "—");
        assert_eq!(duration(65), "1:05");
    }
}

#[cfg(test)]
mod one_line_tests {
    use super::one_line;

    #[test]
    fn joins_lines_and_cuts_long_text() {
        assert_eq!(one_line("Hi\n\nthere \t you"), "Hi there you");
        assert_eq!(one_line(&"é".repeat(500)).chars().count(), 401);
    }
}
