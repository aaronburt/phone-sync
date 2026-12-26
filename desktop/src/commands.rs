use std::sync::{Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

pub const HOLD: Duration = Duration::from_secs(9 * 60);
const DISMISS_LIFE: Duration = Duration::from_secs(24 * 60 * 60);
const REPLY_LIFE: Duration = Duration::from_secs(2 * 60);
const RING_LIFE: Duration = Duration::from_secs(60);
const LOCATE_LIFE: Duration = Duration::from_secs(90);
const RING_LENGTH: Duration = Duration::from_secs(60);
const NOTE_LIFE: Duration = Duration::from_secs(30);

#[derive(Debug, Clone, PartialEq)]
pub enum Action {
    Dismiss { key: String, time_ms: i64 },
    Reply { key: String, text: String },
    Ring,
    StopRing,
    Locate,
}

struct Pending {
    id: i64,
    action: Action,
    expires: Instant,
}

#[derive(Default)]
struct Note {
    text: String,
    until: Option<Instant>,
}

impl Note {
    fn set(&mut self, text: impl Into<String>, life: Duration) {
        self.text = text.into();
        self.until = Some(Instant::now() + life);
    }

    fn current(&self) -> &str {
        if self.until.is_some_and(|t| Instant::now() < t) { &self.text } else { "" }
    }
}

#[derive(Default)]
struct Inner {
    pending: Vec<Pending>,
    last_id: i64,
    listener: u64,
    ringing_until: Option<Instant>,
    ring_note: Note,
    reply_note: Note,
    locate_note: Note,
}

impl Inner {
    fn expire(&mut self) {
        let now = Instant::now();
        let (expired, kept): (Vec<_>, Vec<_>) = std::mem::take(&mut self.pending).into_iter().partition(|p| p.expires <= now);
        self.pending = kept;
        for p in expired {
            match p.action {
                Action::Reply { .. } => self.reply_note.set("No answer from the phone. Check it before sending again.", NOTE_LIFE),
                Action::Ring => self.ring_note.set("The phone didn't answer", NOTE_LIFE),
                Action::Locate => self.locate_note.set("The phone didn't answer", NOTE_LIFE),
                Action::Dismiss { .. } | Action::StopRing => {}
            }
        }
    }

    fn json_after(&self, ack: i64) -> Option<String> {
        let items: Vec<String> = self.pending.iter().filter(|p| p.id > ack).map(|p| p.json()).collect();
        (!items.is_empty()).then(|| format!(r#"{{"commands":[{}]}}"#, items.join(",")))
    }
}

impl Pending {
    fn json(&self) -> String {
        let id = self.id;
        match &self.action {
            Action::Dismiss { key, time_ms } => format!(r#"{{"id":{id},"type":"dismiss","key":{},"time":{time_ms}}}"#, quote(key)),
            Action::Reply { key, text } => format!(r#"{{"id":{id},"type":"reply","key":{},"text":{}}}"#, quote(key), quote(text)),
            Action::Ring => format!(r#"{{"id":{id},"type":"ring"}}"#),
            Action::StopRing => format!(r#"{{"id":{id},"type":"stop_ring"}}"#),
            Action::Locate => format!(r#"{{"id":{id},"type":"locate"}}"#),
        }
    }
}

pub fn quote(text: &str) -> String {
    let mut out = String::from("\"");
    for c in text.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            c if c < ' ' => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

pub struct Queue {
    inner: Mutex<Inner>,
    wake: Condvar,
    hold: Duration,
}

impl Queue {
    pub fn new(hold: Duration) -> Self {
        Queue { inner: Mutex::default(), wake: Condvar::new(), hold }
    }

    fn lock(&self) -> MutexGuard<'_, Inner> {
        let mut inner = self.inner.lock().unwrap();
        inner.expire();
        inner
    }

    pub fn push(&self, action: Action) -> (String, Duration) {
        let mut inner = self.lock();
        let now = SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_millis() as i64);
        inner.last_id = now.max(inner.last_id + 1);
        let life = match &action {
            Action::Dismiss { .. } => DISMISS_LIFE,
            Action::Reply { .. } => {
                inner.reply_note.set("Sending your reply...", REPLY_LIFE);
                REPLY_LIFE
            }
            Action::Ring => {
                inner.ring_note.set("Calling your phone...", RING_LIFE);
                RING_LIFE
            }
            Action::Locate => {
                inner.pending.retain(|p| p.action != Action::Locate);
                inner.locate_note.set("Asking your phone where it is...", LOCATE_LIFE);
                LOCATE_LIFE
            }
            Action::StopRing => {
                inner.pending.retain(|p| p.action != Action::Ring);
                inner.ringing_until = None;
                inner.ring_note = Note::default();
                RING_LIFE
            }
        };
        let id = inner.last_id;
        let pending = Pending { id, action, expires: Instant::now() + life };
        let json = format!(r#"{{"commands":[{}]}}"#, pending.json());
        inner.pending.push(pending);
        self.wake.notify_all();
        (json, life)
    }

    pub fn wait(&self, ack: i64) -> String {
        let deadline = Instant::now() + self.hold;
        let mut inner = self.lock();
        inner.listener += 1;
        let me = inner.listener;
        self.wake.notify_all();
        inner.pending.retain(|p| p.id > ack || !matches!(p.action, Action::Dismiss { .. } | Action::StopRing));
        loop {
            inner.expire();
            if inner.listener == me {
                if let Some(json) = inner.json_after(ack) {
                    return json;
                }
            }
            let now = Instant::now();
            if inner.listener != me || now >= deadline {
                return r#"{"commands":[]}"#.into();
            }
            inner = self.wake.wait_timeout(inner, deadline - now).unwrap().0;
        }
    }

    pub fn finish(&self, id: i64, ok: bool, error: &str) {
        let mut inner = self.lock();
        let Some(at) = inner.pending.iter().position(|p| p.id == id) else { return };
        match inner.pending.remove(at).action {
            Action::Reply { .. } if ok => inner.reply_note.set("Reply sent", NOTE_LIFE),
            Action::Reply { .. } => inner.reply_note.set(format!("Reply not sent: {error}"), NOTE_LIFE),
            Action::Ring if ok => {
                inner.ringing_until = Some(Instant::now() + RING_LENGTH);
                inner.ring_note.set("Your phone is ringing", RING_LENGTH);
            }
            Action::Ring => inner.ring_note.set(format!("Can't ring: {error}"), NOTE_LIFE),
            Action::Locate if ok => inner.locate_note = Note::default(),
            Action::Locate => inner.locate_note.set(format!("Can't find the phone: {error}"), NOTE_LIFE),
            Action::Dismiss { .. } | Action::StopRing => {}
        }
    }

    pub fn ring_stopped(&self) {
        let mut inner = self.lock();
        inner.ringing_until = None;
        inner.ring_note = Note::default();
    }

    pub fn dismissing(&self, key: &str, time_ms: i64) -> bool {
        self.lock().pending.iter().any(|p| matches!(&p.action, Action::Dismiss { key: k, time_ms: t } if k == key && *t >= time_ms))
    }

    pub fn ringing(&self) -> bool {
        let inner = self.lock();
        inner.ringing_until.is_some_and(|t| Instant::now() < t) || inner.pending.iter().any(|p| p.action == Action::Ring)
    }

    pub fn locating(&self) -> bool {
        self.lock().pending.iter().any(|p| p.action == Action::Locate)
    }

    pub fn locate_status(&self) -> String {
        self.lock().locate_note.current().to_string()
    }

    pub fn ring_status(&self) -> String {
        self.lock().ring_note.current().to_string()
    }

    pub fn reply_status(&self) -> String {
        self.lock().reply_note.current().to_string()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::json::{self, Value};
    use std::sync::Arc;

    fn commands(json: &str) -> Vec<Value> {
        json::parse(json).unwrap().get("commands").unwrap().as_array().unwrap().to_vec()
    }

    fn quick() -> Queue {
        Queue::new(Duration::from_millis(30))
    }

    #[test]
    fn text_survives_the_trip_as_json() {
        let q = quick();
        let text = "He said \"hi\" \\ bye\nnext\tline é 🎉";
        q.push(Action::Reply { key: "0|a.b|1".into(), text: text.into() });
        let list = commands(&q.wait(0));
        assert_eq!(list[0].str_field("type"), "reply");
        assert_eq!(list[0].str_field("key"), "0|a.b|1");
        assert_eq!(list[0].str_field("text"), text);
    }

    #[test]
    fn a_dismiss_is_resent_until_the_phone_acknowledges_it() {
        let q = quick();
        q.push(Action::Dismiss { key: "a".into(), time_ms: 100 });
        let id = commands(&q.wait(0))[0].int_field("id");
        assert_eq!(commands(&q.wait(0)).len(), 1);
        assert!(q.dismissing("a", 100) && q.dismissing("a", 90));
        assert!(!q.dismissing("a", 101) && !q.dismissing("b", 100));
        assert!(commands(&q.wait(id)).is_empty());
        assert!(!q.dismissing("a", 100));
    }

    #[test]
    fn ids_only_go_up() {
        let q = quick();
        q.push(Action::Ring);
        q.push(Action::Ring);
        let ids: Vec<_> = commands(&q.wait(0)).iter().map(|c| c.int_field("id")).collect();
        assert!(ids[1] > ids[0]);
    }

    #[test]
    fn a_waiting_phone_gets_a_command_as_soon_as_it_is_queued() {
        let q = Arc::new(Queue::new(Duration::from_secs(30)));
        let waiting = { let q = q.clone(); std::thread::spawn(move || q.wait(0)) };
        std::thread::sleep(Duration::from_millis(50));
        let started = Instant::now();
        q.push(Action::Ring);
        assert_eq!(commands(&waiting.join().unwrap())[0].str_field("type"), "ring");
        assert!(started.elapsed() < Duration::from_secs(5));
    }

    #[test]
    fn a_newer_request_releases_the_older_one() {
        let q = Arc::new(Queue::new(Duration::from_secs(30)));
        let old = { let q = q.clone(); std::thread::spawn(move || q.wait(0)) };
        std::thread::sleep(Duration::from_millis(50));
        let new = { let q = q.clone(); std::thread::spawn(move || q.wait(0)) };
        assert!(commands(&old.join().unwrap()).is_empty());
        q.push(Action::Ring);
        assert_eq!(commands(&new.join().unwrap()).len(), 1);
    }

    #[test]
    fn results_update_what_the_pc_shows() {
        let q = quick();
        q.push(Action::Ring);
        assert_eq!(q.ring_status(), "Calling your phone...");
        let id = commands(&q.wait(0))[0].int_field("id");
        q.finish(id, true, "");
        assert!(q.ringing());
        assert_eq!(q.ring_status(), "Your phone is ringing");
        q.ring_stopped();
        assert!(!q.ringing() && q.ring_status().is_empty());

        q.push(Action::Reply { key: "a".into(), text: "ok".into() });
        let id = commands(&q.wait(0))[0].int_field("id");
        q.finish(id, false, "that notification is gone");
        assert_eq!(q.reply_status(), "Reply not sent: that notification is gone");
    }

    #[test]
    fn a_locate_is_pending_until_the_phone_answers() {
        let q = quick();
        q.push(Action::Locate);
        assert!(q.locating());
        let list = commands(&q.wait(0));
        assert_eq!(list[0].str_field("type"), "locate");
        q.finish(list[0].int_field("id"), false, "location is turned off on the phone");
        assert!(!q.locating());
        assert_eq!(q.locate_status(), "Can't find the phone: location is turned off on the phone");
    }

    #[test]
    fn stopping_cancels_a_ring_that_has_not_arrived() {
        let q = quick();
        q.push(Action::Ring);
        q.push(Action::StopRing);
        let list = commands(&q.wait(0));
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].str_field("type"), "stop_ring");
        assert!(!q.ringing());
    }
}
