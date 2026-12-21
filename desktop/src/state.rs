//! What the PC currently knows about the phone. Lives in memory only.

use crate::json::{self, Value};
use std::collections::HashMap;
use std::time::{Duration, Instant};

const MAX_NOTIFICATIONS: usize = 500;
const MAX_CALLS: usize = 50;
const MAX_ICONS: usize = 300;
const MAX_PHOTOS: usize = 200;
/// The longest clipboard text taken from the phone or offered to it, in bytes.
pub const MAX_CLIPBOARD_BYTES: usize = 128 * 1024;
const MAX_ICON_SIDE: usize = 128;
/// The phone is shown as connected when something arrived from it within this time. In its Always On mode it
/// says hello every 30 seconds; on trigger it is quiet until something happens, see [`State::reachable`].
pub const HELLO_TIMEOUT: Duration = Duration::from_secs(90);

#[derive(Debug, Clone, PartialEq)]
pub struct Notification {
    pub key: String,
    pub package: String,
    pub app: String,
    pub title: String,
    pub text: String,
    pub time_ms: i64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Call {
    pub id: String,
    pub kind: String, // incoming, outgoing, missed, rejected
    pub name: String,
    pub number: String,
    pub start_ms: i64,
    pub duration_s: i64,
}

/// Something to tell the user about right away, as a Windows notification.
#[derive(Debug, Clone, PartialEq)]
pub struct Toast {
    pub title: String,
    pub text: String,
}

/// A picture (an app icon or a contact photo) as straight (not premultiplied) RGBA pixels, `side` by `side`.
#[derive(Debug, Clone, PartialEq)]
pub struct Icon {
    pub side: u32,
    pub rgba: Vec<u8>,
}

#[derive(Default)]
pub struct State {
    /// App icons by package name. The phone sends each one once.
    pub icons: HashMap<String, Icon>,
    /// Contact photos by phone number, exactly as the call log has the number. The phone sends each one once.
    pub photos: HashMap<String, Icon>,
    pub phone: String,
    pub last_seen: Option<Instant>,
    /// Newest first.
    pub notifications: Vec<Notification>,
    /// Newest first, as sent by the phone.
    pub calls: Vec<Call>,
    /// The phone's share switches. An older phone says nothing, which counts as sharing.
    /// Missed calls at or before this time (the phone's clock, ms) were marked seen on this PC.
    pub missed_seen_ms: i64,
    /// A phone has paired with this PC's key. Kept in a file, so it survives a restart.
    pub paired: bool,
    pub hides_notifications: bool,
    pub hides_calls: bool,
    /// The phone's hello says it only sends when something happens, so silence does not mean it is gone.
    pub on_trigger: bool,
    /// The phone's hello says sharing is paused (its master switch). Everything is hidden then.
    pub paused: bool,
    /// Battery charge in percent, and whether it is charging, as of the last hello. Older phones send neither.
    pub battery: Option<(i64, bool)>,
    /// How the phone is connected: wifi, mobile, ethernet, other or none. Empty when the phone did not say.
    pub network: String,
    /// The phone shares its clipboard (its hello says so). An older phone does not.
    pub phone_shares_clipboard: bool,
    /// Text the phone sent for this PC's clipboard, until the caller takes it. See [`State::take_phone_clipboard`].
    phone_clipboard: Option<String>,
    /// The text the PC wants the phone to have, and when it was copied (ms). The phone asks for it.
    pub pc_clipboard: Option<(i64, String)>,
    /// New things since the last time the caller took them. See [`State::take_toasts`].
    toasts: Vec<Toast>,
}

impl State {
    pub fn connected(&self) -> bool {
        self.last_seen.is_some_and(|t| t.elapsed() < HELLO_TIMEOUT)
    }

    /// Whether it makes sense to treat the phone as there: just heard from, or heard from at all and only
    /// sending on trigger. Its details stay on screen, and the PC's clipboard is kept ready for it.
    pub fn reachable(&self) -> bool {
        self.connected() || (self.on_trigger && self.last_seen.is_some())
    }

    /// Applies one request body: `{"events": [...]}`. Nothing changes if the
    /// body is not valid; events before a bad one in the same body are kept.
    pub fn apply(&mut self, body: &str) -> Result<(), String> {
        let root = json::parse(body)?;
        let events = root.get("events").and_then(Value::as_array).ok_or("missing \"events\" array")?;
        // Only the paired phone has the key, so any request that gets this far shows it is there.
        self.last_seen = Some(Instant::now());
        for e in events {
            self.apply_event(e)?;
        }
        Ok(())
    }

    fn apply_event(&mut self, e: &Value) -> Result<(), String> {
        let kind = e.get("type").and_then(Value::as_str).ok_or("event without a type")?;
        match kind {
            "hello" => {
                self.phone = e.str_field("phone");
                let share = e.get("share");
                let shares = |name: &str| share.and_then(|s| s.get(name)).is_none_or(|v| v.as_bool().unwrap_or(true));
                self.hides_notifications = !shares("notifications");
                self.hides_calls = !shares("calls");
                self.paused = e.get("paused").and_then(Value::as_bool).unwrap_or(false);
                self.battery = e.get("battery").and_then(Value::as_f64).map(|p| (p as i64, e.get("charging").and_then(Value::as_bool).unwrap_or(false)));
                self.network = e.str_field("network");
                self.on_trigger = e.str_field("mode") == "on_trigger";
                self.phone_shares_clipboard = share.and_then(|s| s.get("clipboard")).and_then(Value::as_bool).unwrap_or(false);
            }
            "notifications_snapshot" => {
                let items = e.get("notifications").and_then(Value::as_array).ok_or("missing notifications")?;
                self.notifications = items.iter().map(notification).collect();
                self.sort_notifications();
            }
            "notification_posted" => {
                let n = notification(e);
                // A notification that comes again with the same words (Android does this) is not news.
                if !self.notifications.iter().any(|old| old.key == n.key && old.title == n.title && old.text == n.text) {
                    let title = if n.title.is_empty() { n.app.clone() } else { format!("{}: {}", n.app, n.title) };
                    self.toasts.push(Toast { title, text: n.text.clone() });
                }
                self.notifications.retain(|old| old.key != n.key);
                self.notifications.push(n);
                self.sort_notifications();
            }
            "notification_removed" => {
                let key = e.str_field("key");
                self.notifications.retain(|n| n.key != key);
            }
            "app_icon" => {
                let package = e.str_field("package");
                let icon = picture(e)?;
                if package.is_empty() {
                    return Err("icon without a package".into());
                }
                if self.icons.len() < MAX_ICONS || self.icons.contains_key(&package) {
                    self.icons.insert(package, icon);
                }
            }
            "contact_photo" => {
                let number = e.str_field("number");
                let photo = picture(e)?;
                if number.is_empty() {
                    return Err("photo without a number".into());
                }
                if self.photos.len() < MAX_PHOTOS || self.photos.contains_key(&number) {
                    self.photos.insert(number, photo);
                }
            }
            "clipboard" => {
                let text = e.str_field("text");
                if text.is_empty() || text.len() > MAX_CLIPBOARD_BYTES {
                    return Err("bad clipboard text".into());
                }
                self.phone_clipboard = Some(text);
            }
            "calls_snapshot" => {
                let items = e.get("calls").and_then(Value::as_array).ok_or("missing calls")?;
                let calls: Vec<Call> = items.iter().take(MAX_CALLS).map(call).collect();
                // Only calls that appear after a list was already here are news. The first list after the
                // app starts, or after sharing was off, is history.
                if !self.calls.is_empty() {
                    for c in calls.iter().filter(|c| c.kind == "missed" && !self.calls.iter().any(|old| old.id == c.id)) {
                        let who = if c.name.is_empty() { c.number.clone() } else { c.name.clone() };
                        self.toasts.push(Toast { title: "Missed call".into(), text: who });
                    }
                }
                self.calls = calls;
            }
            other => return Err(format!("unknown event type {other:?}")),
        }
        Ok(())
    }

    /// "87% charging, Wi-Fi" for the sidebar, or nothing while the phone has said nothing about itself.
    pub fn phone_status(&self) -> String {
        if self.paused {
            return "Sharing paused".into();
        }
        let battery = self.battery.map(|(percent, charging)| format!("{percent}%{}", if charging { " charging" } else { "" }));
        let network = match self.network.as_str() {
            "wifi" => Some("Wi-Fi"),
            "mobile" => Some("Mobile data"),
            "ethernet" => Some("Ethernet"),
            "other" => Some("Other network"),
            "none" => Some("No network"),
            _ => None,
        };
        [battery.as_deref(), network].into_iter().flatten().collect::<Vec<_>>().join(", ")
    }

    /// Clipboard text the phone sent since the last call.
    pub fn take_phone_clipboard(&mut self) -> Option<String> {
        self.phone_clipboard.take()
    }

    /// The notifications to show since the last call, oldest first.
    pub fn take_toasts(&mut self) -> Vec<Toast> {
        std::mem::take(&mut self.toasts)
    }

    /// Missed calls that were not marked seen yet. The "N missed" badge shows this.
    pub fn unseen_missed(&self) -> usize {
        self.calls.iter().filter(|c| c.kind == "missed" && c.start_ms > self.missed_seen_ms).count()
    }

    /// Marks every missed call so far as seen. Returns the new mark, to be saved.
    pub fn mark_missed_seen(&mut self) -> i64 {
        let newest = self.calls.iter().filter(|c| c.kind == "missed").map(|c| c.start_ms).max().unwrap_or(0);
        self.missed_seen_ms = self.missed_seen_ms.max(newest);
        self.missed_seen_ms
    }

    fn sort_notifications(&mut self) {
        self.notifications.sort_by_key(|a| std::cmp::Reverse(a.time_ms));
        self.notifications.truncate(MAX_NOTIFICATIONS);
    }
}

/// The picture in an `app_icon` or `contact_photo` event: `size` and `rgba` (base64).
fn picture(e: &Value) -> Result<Icon, String> {
    let side = e.int_field("size") as usize;
    let rgba = crate::base64::decode(&e.str_field("rgba")).ok_or("picture is not base64")?;
    if side == 0 || side > MAX_ICON_SIDE || rgba.len() != side * side * 4 {
        return Err("bad picture".into());
    }
    Ok(Icon { side: side as u32, rgba })
}

fn notification(v: &Value) -> Notification {
    Notification {
        key: v.str_field("key"),
        package: v.str_field("package"),
        app: v.str_field("app"),
        title: v.str_field("title"),
        text: v.str_field("text"),
        time_ms: v.int_field("time"),
    }
}

fn call(v: &Value) -> Call {
    Call {
        id: v.str_field("id"),
        kind: v.str_field("kind"),
        name: v.str_field("name"),
        number: v.str_field("number"),
        start_ms: v.int_field("start"),
        duration_s: v.int_field("duration"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn events(list: &str) -> String {
        format!(r#"{{"events": [{list}]}}"#)
    }

    #[test]
    fn hello_marks_phone_connected() {
        let mut s = State::default();
        assert!(!s.connected());
        s.apply(&events(r#"{"type":"hello","phone":"Pixel 8"}"#)).unwrap();
        assert!(s.connected());
        assert_eq!(s.phone, "Pixel 8");
    }

    #[test]
    fn any_event_from_the_phone_counts_as_connected() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"calls_snapshot","calls":[]}"#)).unwrap();
        assert!(s.connected());
    }

    #[test]
    fn a_quiet_phone_on_trigger_stays_reachable_but_not_connected() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"hello","phone":"P","mode":"on_trigger"}"#)).unwrap();
        assert!(s.on_trigger && s.connected() && s.reachable());
        let long_ago = Instant::now().checked_sub(HELLO_TIMEOUT * 2);
        // A machine that has only just started cannot express a time that far back.
        let Some(long_ago) = long_ago else { return };
        s.last_seen = Some(long_ago);
        assert!(!s.connected() && s.reachable());
        // An Always On hello (no mode) goes back to expecting one every 30 seconds.
        s.apply(&events(r#"{"type":"hello","phone":"P"}"#)).unwrap();
        s.last_seen = Some(long_ago);
        assert!(!s.on_trigger && !s.reachable());
    }

    #[test]
    fn hello_says_what_the_phone_shares() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"hello","phone":"P"}"#)).unwrap();
        assert!(!s.hides_notifications && !s.hides_calls);
        s.apply(&events(r#"{"type":"hello","phone":"P","share":{"notifications":true,"calls":false}}"#)).unwrap();
        assert!(!s.hides_notifications && s.hides_calls);
    }

    #[test]
    fn paused_hello_hides_everything_and_says_so() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"hello","phone":"P","battery":50,"network":"wifi"}"#)).unwrap();
        assert!(!s.paused && s.phone_status() == "50%, Wi-Fi");
        s.apply(&events(r#"{"type":"hello","phone":"P","paused":true,"share":{"notifications":false,"calls":false,"clipboard":false}}"#)).unwrap();
        assert!(s.paused && s.hides_notifications && s.hides_calls && !s.phone_shares_clipboard);
        assert_eq!(s.phone_status(), "Sharing paused");
        s.apply(&events(r#"{"type":"hello","phone":"P","share":{"notifications":true,"calls":true,"clipboard":false}}"#)).unwrap();
        assert!(!s.paused && !s.hides_notifications);
    }

    #[test]
    fn hello_carries_battery_and_network() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"hello","phone":"P"}"#)).unwrap();
        assert_eq!(s.phone_status(), "");
        s.apply(&events(r#"{"type":"hello","phone":"P","battery":87,"charging":true,"network":"wifi"}"#)).unwrap();
        assert_eq!(s.phone_status(), "87% charging, Wi-Fi");
        s.apply(&events(r#"{"type":"hello","phone":"P","battery":20,"charging":false,"network":"mobile"}"#)).unwrap();
        assert_eq!(s.phone_status(), "20%, Mobile data");
        s.apply(&events(r#"{"type":"hello","phone":"P","network":"none"}"#)).unwrap();
        assert_eq!(s.phone_status(), "No network");
    }

    #[test]
    fn icons_are_kept_per_package_and_checked() {
        let mut s = State::default();
        // 1x1 pixel: 4 bytes of RGBA, "AQIDBA==" is 01 02 03 04.
        s.apply(&events(r#"{"type":"app_icon","package":"a.b","size":1,"rgba":"AQIDBA=="}"#)).unwrap();
        assert_eq!(s.icons["a.b"].rgba, [1, 2, 3, 4]);
        assert!(s.apply(&events(r#"{"type":"app_icon","package":"a.b","size":2,"rgba":"AQIDBA=="}"#)).is_err());
        assert!(s.apply(&events(r#"{"type":"app_icon","package":"a.b","size":1,"rgba":"!!!"}"#)).is_err());
        assert!(s.apply(&events(r#"{"type":"app_icon","package":"","size":1,"rgba":"AQIDBA=="}"#)).is_err());
    }

    #[test]
    fn contact_photos_are_kept_per_number() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"contact_photo","number":"+44 7700 900123","size":1,"rgba":"AQIDBA=="}"#)).unwrap();
        assert_eq!(s.photos["+44 7700 900123"].rgba, [1, 2, 3, 4]);
        assert!(s.apply(&events(r#"{"type":"contact_photo","number":"1","size":3,"rgba":"AQIDBA=="}"#)).is_err());
    }

    #[test]
    fn clipboard_from_the_phone_is_handed_over_once() {
        let mut s = State::default();
        assert!(!s.phone_shares_clipboard);
        s.apply(&events(r#"{"type":"hello","phone":"P","share":{"clipboard":true}}"#)).unwrap();
        assert!(s.phone_shares_clipboard);
        s.apply(&events(r#"{"type":"clipboard","text":"copied on the phone\nline two"}"#)).unwrap();
        assert_eq!(s.take_phone_clipboard().as_deref(), Some("copied on the phone\nline two"));
        assert_eq!(s.take_phone_clipboard(), None);
        assert!(s.apply(&events(r#"{"type":"clipboard","text":""}"#)).is_err());
    }

    #[test]
    fn marking_seen_hides_old_missed_calls_but_not_new_ones() {
        let mut s = State::default();
        let call = |id: &str, kind: &str, start: i64| format!(r#"{{"id":"{id}","kind":"{kind}","start":{start},"duration":0}}"#);
        let list = |extra: &str| events(&format!(
            r#"{{"type":"calls_snapshot","calls":[{extra}{},{},{}]}}"#,
            call("1", "missed", 100), call("2", "incoming", 150), call("3", "missed", 50)
        ));
        s.apply(&list("")).unwrap();
        assert_eq!(s.unseen_missed(), 2);
        assert_eq!(s.mark_missed_seen(), 100);
        assert_eq!(s.unseen_missed(), 0);
        s.apply(&list(&format!("{},", call("4", "missed", 200)))).unwrap();
        assert_eq!(s.unseen_missed(), 1);
        // The mark never moves back.
        s.calls.clear();
        assert_eq!(s.mark_missed_seen(), 100);
    }

    #[test]
    fn posted_replaces_same_key_and_sorts_newest_first() {
        let mut s = State::default();
        s.apply(&events(
            r#"{"type":"notification_posted","key":"a","app":"Msgs","title":"Sam","text":"hi","time":100},
               {"type":"notification_posted","key":"b","app":"Mail","title":"Order","text":"sent","time":200},
               {"type":"notification_posted","key":"a","app":"Msgs","title":"Sam","text":"hi again","time":300}"#,
        ))
        .unwrap();
        let keys: Vec<_> = s.notifications.iter().map(|n| n.key.as_str()).collect();
        assert_eq!(keys, ["a", "b"]);
        assert_eq!(s.notifications[0].text, "hi again");
    }

    #[test]
    fn removed_and_snapshot() {
        let mut s = State::default();
        s.apply(&events(
            r#"{"type":"notifications_snapshot","notifications":[
                {"key":"a","time":1},{"key":"b","time":2}]}"#,
        ))
        .unwrap();
        assert_eq!(s.notifications.len(), 2);
        s.apply(&events(r#"{"type":"notification_removed","key":"a"}"#)).unwrap();
        assert_eq!(s.notifications.len(), 1);
        assert_eq!(s.notifications[0].key, "b");
    }

    #[test]
    fn calls_snapshot_replaces_list() {
        let mut s = State::default();
        s.apply(&events(
            r#"{"type":"calls_snapshot","calls":[
                {"id":"1","kind":"missed","name":"Sam","number":"0770","start":5,"duration":0}]}"#,
        ))
        .unwrap();
        assert_eq!(s.calls.len(), 1);
        assert_eq!(s.calls[0].kind, "missed");
        s.apply(&events(r#"{"type":"calls_snapshot","calls":[]}"#)).unwrap();
        assert!(s.calls.is_empty());
    }

    #[test]
    fn new_notifications_and_missed_calls_make_toasts_but_snapshots_and_repeats_do_not() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"notifications_snapshot","notifications":[{"key":"a","app":"Msgs","title":"Old","text":"x","time":1}]}"#)).unwrap();
        s.apply(&events(r#"{"type":"calls_snapshot","calls":[{"id":"1","kind":"missed","number":"0770","start":5,"duration":0}]}"#)).unwrap();
        assert!(s.take_toasts().is_empty(), "history is not news");

        s.apply(&events(r#"{"type":"notification_posted","key":"b","app":"Msgs","title":"Sam","text":"hi","time":9}"#)).unwrap();
        s.apply(&events(r#"{"type":"notification_posted","key":"b","app":"Msgs","title":"Sam","text":"hi","time":9}"#)).unwrap();
        s.apply(&events(r#"{"type":"notification_posted","key":"c","app":"Mail","title":"","text":"Order sent","time":10}"#)).unwrap();
        let call = |id: &str, kind: &str, name: &str| format!(r#"{{"id":"{id}","kind":"{kind}","name":"{name}","number":"0771","start":9,"duration":0}}"#);
        s.apply(&events(&format!(
            r#"{{"type":"calls_snapshot","calls":[{},{},{},{}]}}"#,
            call("4", "missed", "Sam"), call("3", "incoming", "Kim"), call("2", "missed", ""), format_args!(r#"{{"id":"1","kind":"missed","number":"0770","start":5,"duration":0}}"#)
        )))
        .unwrap();
        let toasts = s.take_toasts();
        let texts: Vec<_> = toasts.iter().map(|t| (t.title.as_str(), t.text.as_str())).collect();
        assert_eq!(texts, [("Msgs: Sam", "hi"), ("Mail", "Order sent"), ("Missed call", "Sam"), ("Missed call", "0771")]);
        assert!(s.take_toasts().is_empty());
    }

    #[test]
    fn bad_bodies_are_errors() {
        let mut s = State::default();
        assert!(s.apply("nope").is_err());
        assert!(s.apply(r#"{"events": 5}"#).is_err());
        assert!(s.apply(&events(r#"{"type":"mystery"}"#)).is_err());
        assert!(s.apply(&events(r#"{"phone":"x"}"#)).is_err());
    }
}
