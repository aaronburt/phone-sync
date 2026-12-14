//! What the PC currently knows about the phone. Lives in memory only.

use crate::json::{self, Value};
use std::time::{Duration, Instant};

const MAX_NOTIFICATIONS: usize = 500;
const MAX_CALLS: usize = 50;
/// The phone is shown as disconnected when no `hello` arrived within this time.
pub const HELLO_TIMEOUT: Duration = Duration::from_secs(90);

#[derive(Debug, Clone, PartialEq)]
pub struct Notification {
    pub key: String,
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

#[derive(Default)]
pub struct State {
    pub phone: String,
    pub last_hello: Option<Instant>,
    /// Newest first.
    pub notifications: Vec<Notification>,
    /// Newest first, as sent by the phone.
    pub calls: Vec<Call>,
    /// The phone's share switches. An older phone says nothing, which counts as sharing.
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
            "calls_snapshot" => {
                let items = e.get("calls").and_then(Value::as_array).ok_or("missing calls")?;
                self.calls = items.iter().take(MAX_CALLS).map(call).collect();
            }
            other => return Err(format!("unknown event type {other:?}")),
        }
        Ok(())
    }

    fn sort_notifications(&mut self) {
        self.notifications.sort_by_key(|a| std::cmp::Reverse(a.time_ms));
        self.notifications.truncate(MAX_NOTIFICATIONS);
    }
}

fn notification(v: &Value) -> Notification {
    Notification {
        key: v.str_field("key"),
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
