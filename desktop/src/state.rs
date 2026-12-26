use crate::json::{self, Value};
use std::collections::HashMap;
use std::time::{Duration, Instant};

const MAX_NOTIFICATIONS: usize = 500;
const MAX_CALLS: usize = 50;
const MAX_ICONS: usize = 300;
const MAX_PHOTOS: usize = 200;
pub const MAX_CLIPBOARD_BYTES: usize = 128 * 1024;
const MAX_ICON_SIDE: usize = 128;
pub const HELLO_TIMEOUT: Duration = Duration::from_secs(90);

#[derive(Debug, Clone, PartialEq)]
pub struct Notification {
    pub key: String,
    pub package: String,
    pub app: String,
    pub title: String,
    pub text: String,
    pub time_ms: i64,
    pub can_reply: bool,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Call {
    pub id: String,
    pub kind: String,
    pub name: String,
    pub number: String,
    pub start_ms: i64,
    pub duration_s: i64,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Toast {
    pub title: String,
    pub text: String,
    pub code: Option<String>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct Icon {
    pub side: u32,
    pub rgba: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq)]
pub struct CommandResult {
    pub id: i64,
    pub ok: bool,
    pub error: String,
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct Location {
    pub lat: f64,
    pub lon: f64,
    pub accuracy_m: f64,
    pub time_ms: i64,
}

#[derive(Default)]
pub struct State {
    pub icons: HashMap<String, Icon>,
    pub photos: HashMap<String, Icon>,
    pub phone: String,
    pub last_seen: Option<Instant>,
    pub notifications: Vec<Notification>,
    pub calls: Vec<Call>,
    pub missed_seen_ms: i64,
    pub paired: bool,
    pub hides_notifications: bool,
    pub hides_calls: bool,
    pub on_trigger: bool,
    pub paused: bool,
    pub battery: Option<(i64, bool)>,
    pub network: String,
    pub phone_shares_clipboard: bool,
    pub phone_shares_location: bool,
    pub location: Option<Location>,
    pub can_control: bool,
    results: Vec<CommandResult>,
    ring_stopped: bool,
    own_replies: Vec<(String, String)>,
    phone_clipboard: Option<String>,
    pub pc_clipboard: Option<(i64, String)>,
    toasts: Vec<Toast>,
}

impl State {
    pub fn connected(&self) -> bool {
        self.last_seen.is_some_and(|t| t.elapsed() < HELLO_TIMEOUT)
    }

    pub fn reachable(&self) -> bool {
        self.connected() || (self.on_trigger && self.last_seen.is_some())
    }

    pub fn apply(&mut self, body: &str) -> Result<(), String> {
        let root = json::parse(body)?;
        let events = root.get("events").and_then(Value::as_array).ok_or("missing \"events\" array")?;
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
                self.can_control = e.get("control").and_then(Value::as_bool).unwrap_or(false);
                self.phone_shares_clipboard = share.and_then(|s| s.get("clipboard")).and_then(Value::as_bool).unwrap_or(false);
                self.phone_shares_location = share.and_then(|s| s.get("location")).and_then(Value::as_bool).unwrap_or(false);
                if !self.phone_shares_location && !self.paused {
                    self.location = None;
                }
            }
            "location" => self.location = Some(location(e)?),
            "notifications_snapshot" => {
                let items = e.get("notifications").and_then(Value::as_array).ok_or("missing notifications")?;
                self.notifications = items.iter().map(notification).collect();
                self.sort_notifications();
            }
            "notification_posted" => {
                let n = notification(e);
                let echo = self.own_replies.iter().any(|(key, text)| *key == n.key && *text == n.text);
                if !echo && !self.notifications.iter().any(|old| old.key == n.key && old.title == n.title && old.text == n.text) {
                    let title = if n.title.is_empty() { n.app.clone() } else { format!("{}: {}", n.app, n.title) };
                    let code = crate::code::one_time_code(&format!("{} {}", n.title, n.text));
                    self.toasts.push(Toast { title, text: n.text.clone(), code });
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
                if !self.calls.is_empty() {
                    for c in calls.iter().filter(|c| c.kind == "missed" && !self.calls.iter().any(|old| old.id == c.id)) {
                        let who = if c.name.is_empty() { c.number.clone() } else { c.name.clone() };
                        self.toasts.push(Toast { title: "Missed call".into(), text: who, code: None });
                    }
                }
                self.calls = calls;
            }
            "command_result" => self.results.push(CommandResult {
                id: e.int_field("id"),
                ok: e.get("ok").and_then(Value::as_bool).unwrap_or(false),
                error: e.str_field("error"),
            }),
            "ring_stopped" => self.ring_stopped = true,
            other => return Err(format!("unknown event type {other:?}")),
        }
        Ok(())
    }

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

    pub fn take_results(&mut self) -> Vec<CommandResult> {
        std::mem::take(&mut self.results)
    }

    pub fn take_ring_stopped(&mut self) -> bool {
        std::mem::take(&mut self.ring_stopped)
    }

    pub fn replied(&mut self, key: &str, text: &str) {
        self.own_replies.push((key.to_string(), text.to_string()));
        if self.own_replies.len() > 20 {
            self.own_replies.remove(0);
        }
    }

    pub fn take_phone_clipboard(&mut self) -> Option<String> {
        self.phone_clipboard.take()
    }

    pub fn take_toasts(&mut self) -> Vec<Toast> {
        std::mem::take(&mut self.toasts)
    }

    pub fn unseen_missed(&self) -> usize {
        self.calls.iter().filter(|c| c.kind == "missed" && c.start_ms > self.missed_seen_ms).count()
    }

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

fn picture(e: &Value) -> Result<Icon, String> {
    let side = e.int_field("size") as usize;
    let rgba = crate::base64::decode(&e.str_field("rgba")).ok_or("picture is not base64")?;
    if side == 0 || side > MAX_ICON_SIDE || rgba.len() != side * side * 4 {
        return Err("bad picture".into());
    }
    Ok(Icon { side: side as u32, rgba })
}

fn location(e: &Value) -> Result<Location, String> {
    let number = |name: &str| e.get(name).and_then(Value::as_f64).filter(|n| n.is_finite());
    let (Some(lat), Some(lon)) = (number("lat"), number("lon")) else {
        return Err("location without coordinates".into());
    };
    if lat.abs() > 90.0 || lon.abs() > 180.0 {
        return Err("location out of range".into());
    }
    Ok(Location { lat, lon, accuracy_m: number("accuracy").unwrap_or(0.0).max(0.0), time_ms: e.int_field("time") })
}

fn notification(v: &Value) -> Notification {
    Notification {
        key: v.str_field("key"),
        package: v.str_field("package"),
        app: v.str_field("app"),
        title: v.str_field("title"),
        text: v.str_field("text"),
        time_ms: v.int_field("time"),
        can_reply: v.get("reply").and_then(Value::as_bool).unwrap_or(false),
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
        let Some(long_ago) = long_ago else { return };
        s.last_seen = Some(long_ago);
        assert!(!s.connected() && s.reachable());
        s.apply(&events(r#"{"type":"hello","phone":"P"}"#)).unwrap();
        s.last_seen = Some(long_ago);
        assert!(!s.on_trigger && !s.reachable());
    }

    #[test]
    fn a_location_is_kept_until_the_phone_stops_sharing_it() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"hello","phone":"P","share":{"location":true}}"#)).unwrap();
        assert!(s.phone_shares_location && s.location.is_none());
        s.apply(&events(r#"{"type":"location","lat":51.4779,"lon":-0.0015,"accuracy":12.5,"time":1000}"#)).unwrap();
        assert_eq!(s.location, Some(Location { lat: 51.4779, lon: -0.0015, accuracy_m: 12.5, time_ms: 1000 }));
        assert!(s.apply(&events(r#"{"type":"location","lat":91,"lon":0}"#)).is_err());
        assert!(s.apply(&events(r#"{"type":"location","lat":0}"#)).is_err());
        s.apply(&events(r#"{"type":"hello","phone":"P","paused":true,"share":{"location":false}}"#)).unwrap();
        assert!(s.location.is_some());
        s.apply(&events(r#"{"type":"hello","phone":"P","share":{"location":false}}"#)).unwrap();
        assert!(s.location.is_none());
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
    fn what_the_phone_can_do_and_how_commands_went() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"hello","phone":"P"}"#)).unwrap();
        assert!(!s.can_control);
        s.apply(&events(r#"{"type":"hello","phone":"P","control":true}"#)).unwrap();
        assert!(s.can_control);
        s.apply(&events(r#"{"type":"notification_posted","key":"a","title":"Sam","text":"hi","reply":true}"#)).unwrap();
        assert!(s.notifications[0].can_reply);
        s.apply(&events(r#"{"type":"command_result","id":7,"ok":false,"error":"gone"},{"type":"ring_stopped"}"#)).unwrap();
        assert_eq!(s.take_results(), [CommandResult { id: 7, ok: false, error: "gone".into() }]);
        assert!(s.take_ring_stopped() && !s.take_ring_stopped());
    }

    #[test]
    fn a_reply_coming_back_from_the_phone_is_not_announced() {
        let mut s = State::default();
        s.replied("a", "on my way");
        s.apply(&events(r#"{"type":"notification_posted","key":"a","app":"Msgs","title":"Sam","text":"on my way"}"#)).unwrap();
        assert!(s.take_toasts().is_empty());
        s.apply(&events(r#"{"type":"notification_posted","key":"a","app":"Msgs","title":"Sam","text":"great"}"#)).unwrap();
        assert_eq!(s.take_toasts().len(), 1);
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
    fn notification_with_code_puts_it_on_its_toast() {
        let mut s = State::default();
        s.apply(&events(
            r#"{"type":"notification_posted","key":"a","app":"Msgs","title":"Acme","text":"Your verification code is 904417","time":100}"#,
        ))
        .unwrap();
        let toasts = s.take_toasts();
        assert_eq!(toasts.len(), 1);
        assert_eq!(toasts[0].code.as_deref(), Some("904417"));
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
