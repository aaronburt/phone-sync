//! What the PC currently knows about the phone. Lives in memory only.

use crate::json::{self, Value};
use std::collections::HashMap;
use std::time::{Duration, Instant};

const MAX_NOTIFICATIONS: usize = 500;
const MAX_CALLS: usize = 50;
const MAX_ICONS: usize = 300;
const MAX_ICON_SIDE: usize = 128;
/// The phone is shown as disconnected when no `hello` arrived within this time.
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

/// An app icon as straight (not premultiplied) RGBA pixels, `side` by `side`.
#[derive(Debug, Clone, PartialEq)]
pub struct Icon {
    pub side: u32,
    pub rgba: Vec<u8>,
}

#[derive(Default)]
pub struct State {
    /// App icons by package name. The phone sends each one once.
    pub icons: HashMap<String, Icon>,
    pub phone: String,
    pub last_hello: Option<Instant>,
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
}

impl State {
    pub fn connected(&self) -> bool {
        self.last_hello.is_some_and(|t| t.elapsed() < HELLO_TIMEOUT)
    }

    /// Applies one request body: `{"events": [...]}`. Nothing changes if the
    /// body is not valid; events before a bad one in the same body are kept.
    pub fn apply(&mut self, body: &str) -> Result<(), String> {
        let root = json::parse(body)?;
        let events = root.get("events").and_then(Value::as_array).ok_or("missing \"events\" array")?;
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
                self.last_hello = Some(Instant::now());
                let share = e.get("share");
                let shares = |name: &str| share.and_then(|s| s.get(name)).is_none_or(|v| v.as_bool().unwrap_or(true));
                self.hides_notifications = !shares("notifications");
                self.hides_calls = !shares("calls");
            }
            "notifications_snapshot" => {
                let items = e.get("notifications").and_then(Value::as_array).ok_or("missing notifications")?;
                self.notifications = items.iter().map(notification).collect();
                self.sort_notifications();
            }
            "notification_posted" => {
                let n = notification(e);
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
                let side = e.int_field("size") as usize;
                let rgba = crate::base64::decode(&e.str_field("rgba")).ok_or("icon is not base64")?;
                if package.is_empty() || side == 0 || side > MAX_ICON_SIDE || rgba.len() != side * side * 4 {
                    return Err("bad icon".into());
                }
                if self.icons.len() < MAX_ICONS || self.icons.contains_key(&package) {
                    self.icons.insert(package, Icon { side: side as u32, rgba });
                }
            }
            "calls_snapshot" => {
                let items = e.get("calls").and_then(Value::as_array).ok_or("missing calls")?;
                self.calls = items.iter().take(MAX_CALLS).map(call).collect();
            }
            other => return Err(format!("unknown event type {other:?}")),
        }
        Ok(())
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
    fn hello_says_what_the_phone_shares() {
        let mut s = State::default();
        s.apply(&events(r#"{"type":"hello","phone":"P"}"#)).unwrap();
        assert!(!s.hides_notifications && !s.hides_calls);
        s.apply(&events(r#"{"type":"hello","phone":"P","share":{"notifications":true,"calls":false}}"#)).unwrap();
        assert!(!s.hides_notifications && s.hides_calls);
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
    fn bad_bodies_are_errors() {
        let mut s = State::default();
        assert!(s.apply("nope").is_err());
        assert!(s.apply(r#"{"events": 5}"#).is_err());
        assert!(s.apply(&events(r#"{"type":"mystery"}"#)).is_err());
        assert!(s.apply(&events(r#"{"phone":"x"}"#)).is_err());
    }
}
