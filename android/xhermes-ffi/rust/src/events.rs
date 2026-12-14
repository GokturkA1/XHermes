use serde::Serialize;
use std::collections::VecDeque;
use std::sync::{Mutex, OnceLock};
use std::time::{SystemTime, UNIX_EPOCH};

const MAX_NATIVE_EVENTS: usize = 256;

#[derive(Clone, Debug, Serialize)]
pub struct NativeEvent {
    pub id: u64,
    pub ts: i64,
    pub topic: String,
    pub payload: String,
}

#[derive(Serialize)]
struct DrainResponse {
    ok: bool,
    #[serde(rename = "lastId")]
    last_id: u64,
    events: Vec<NativeEvent>,
}

struct EventQueue {
    events: VecDeque<NativeEvent>,
    next_id: u64,
}

impl EventQueue {
    fn new() -> Self {
        Self {
            events: VecDeque::with_capacity(MAX_NATIVE_EVENTS),
            next_id: 1,
        }
    }
}

fn queue() -> &'static Mutex<EventQueue> {
    static QUEUE: OnceLock<Mutex<EventQueue>> = OnceLock::new();
    QUEUE.get_or_init(|| Mutex::new(EventQueue::new()))
}

fn now_millis() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub fn push_event(topic: &str, payload: &str) {
    let mut guard = match queue().lock() {
        Ok(g) => g,
        Err(poisoned) => poisoned.into_inner(),
    };
    let id = guard.next_id;
    guard.next_id = guard.next_id.saturating_add(1);

    guard.events.push_back(NativeEvent {
        id,
        ts: now_millis(),
        topic: topic.to_owned(),
        payload: payload.to_owned(),
    });
    while guard.events.len() > MAX_NATIVE_EVENTS {
        guard.events.pop_front();
    }
}

pub fn drain_events_json(after_id: u64) -> String {
    let mut batch = Vec::new();
    let mut last_id = after_id;
    {
        let guard = match queue().lock() {
            Ok(g) => g,
            Err(poisoned) => poisoned.into_inner(),
        };
        for ev in &guard.events {
            if ev.id > after_id {
                batch.push(ev.clone());
                if ev.id > last_id {
                    last_id = ev.id;
                }
            }
        }
    }
    let resp = DrainResponse {
        ok: true,
        last_id,
        events: batch,
    };
    serde_json::to_string(&resp)
        .unwrap_or_else(|_| r#"{"ok":true,"lastId":0,"events":[]}"#.to_owned())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    static TEST_LOCK: Mutex<()> = Mutex::new(());

    #[test]
    fn event_push_and_drain_works() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let before: serde_json::Value =
            serde_json::from_str(&drain_events_json(0)).expect("valid json");
        let start_id = before["lastId"].as_u64().unwrap_or(0);

        push_event("vivox:test", r#"{"state":"connected"}"#);
        push_event("vivox:msg", "hello \"world\"\nline2");

        let after_str = drain_events_json(start_id);
        let after: serde_json::Value = serde_json::from_str(&after_str).expect("valid json");
        assert_eq!(after["ok"], true);
        let events = after["events"].as_array().expect("events array");
        assert!(events.len() >= 2);

        let last_two = &events[events.len() - 2..];
        assert_eq!(last_two[0]["topic"], "vivox:test");
        assert_eq!(last_two[0]["payload"], r#"{"state":"connected"}"#);
        assert_eq!(last_two[1]["topic"], "vivox:msg");
        assert_eq!(last_two[1]["payload"], "hello \"world\"\nline2");
    }

    #[test]
    fn event_queue_caps_at_max() {
        let _guard = TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        for i in 0..(MAX_NATIVE_EVENTS + 40) {
            push_event("cap_test", &format!("payload-{i}"));
        }
        let drained: serde_json::Value =
            serde_json::from_str(&drain_events_json(0)).expect("valid json");
        let events = drained["events"].as_array().expect("events array");
        assert!(events.len() <= MAX_NATIVE_EVENTS);
    }
}
