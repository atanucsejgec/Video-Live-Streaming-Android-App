//! In-memory stream state machine. No I/O; time is passed in by the caller.

use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::time::{Duration, Instant};
use uuid::Uuid;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Status {
    Starting,
    Live,
    Reconnecting,
    Ended,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum Orientation {
    Portrait,
    Landscape,
}

#[derive(Debug, Clone, Copy)]
pub struct Timeouts {
    pub start: Duration,
    pub grace: Duration,
    pub viewer_window: Duration,
    pub tombstone: Duration,
}

impl Default for Timeouts {
    fn default() -> Self {
        Self {
            start: Duration::from_secs(60),
            grace: Duration::from_secs(60),
            viewer_window: Duration::from_secs(30),
            tombstone: Duration::from_secs(600),
        }
    }
}

#[derive(Debug, Clone)]
pub struct NewStream {
    pub name: String,
    pub title: String,
    pub orientation: Orientation,
}

#[derive(Debug, Clone)]
pub struct Created {
    pub id: String,
    pub manage_token: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize)]
pub struct StreamInfo {
    pub id: String,
    pub name: String,
    pub title: String,
    pub orientation: Orientation,
    pub status: Status,
    pub viewer_count: usize,
    pub started_at_unix: Option<u64>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ValidationError {
    Name,
    Title,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EndError {
    NotFound,
    Forbidden,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum HeartbeatError {
    NotFound,
    Ended,
    BadViewerId,
}

const MAX_NAME_CHARS: usize = 50;
const MAX_TITLE_CHARS: usize = 100;
const MAX_VIEWER_ID_BYTES: usize = 64;

struct Stream {
    token: String,
    name: String,
    title: String,
    orientation: Orientation,
    status: Status,
    seq: u64,
    created: Instant,
    /// When the current Reconnecting grace period began.
    offline_since: Option<Instant>,
    ended_at: Option<Instant>,
    started_at_unix: Option<u64>,
    viewers: HashMap<String, Instant>,
}

pub struct StreamRegistry {
    t: Timeouts,
    streams: HashMap<String, Stream>,
    next_seq: u64,
    /// Ids ended since the last sweep.
    newly_ended: Vec<String>,
}

fn trimmed(s: &str, max_chars: usize) -> Option<String> {
    let s = s.trim();
    let n = s.chars().count();
    (1..=max_chars).contains(&n).then(|| s.to_string())
}

impl StreamRegistry {
    pub fn new(t: Timeouts) -> Self {
        Self { t, streams: HashMap::new(), next_seq: 0, newly_ended: Vec::new() }
    }

    fn insert(&mut self, id: String, token: String, name: String, title: String,
              orientation: Orientation, status: Status, created: Instant, unix: Option<u64>) {
        let seq = self.next_seq;
        self.next_seq += 1;
        self.streams.insert(id, Stream {
            token, name, title, orientation, status, seq, created,
            offline_since: None, ended_at: None, started_at_unix: unix, viewers: HashMap::new(),
        });
    }

    pub fn create(&mut self, s: NewStream, now: Instant) -> Result<Created, ValidationError> {
        let name = trimmed(&s.name, MAX_NAME_CHARS).ok_or(ValidationError::Name)?;
        let title = trimmed(&s.title, MAX_TITLE_CHARS).ok_or(ValidationError::Title)?;
        let id = Uuid::new_v4().simple().to_string();
        let manage_token = format!("{}{}", Uuid::new_v4().simple(), Uuid::new_v4().simple());
        self.insert(id.clone(), manage_token.clone(), name, title, s.orientation,
                    Status::Starting, now, None);
        Ok(Created { id, manage_token })
    }

    fn info(&self, id: &str, st: &Stream, now: Instant) -> StreamInfo {
        let viewer_count = if st.status == Status::Ended {
            0
        } else {
            st.viewers.values().filter(|t| now.saturating_duration_since(**t) < self.t.viewer_window).count()
        };
        StreamInfo {
            id: id.to_string(),
            name: st.name.clone(),
            title: st.title.clone(),
            orientation: st.orientation,
            status: st.status,
            viewer_count,
            started_at_unix: st.started_at_unix,
        }
    }

    pub fn list_visible(&self, now: Instant) -> Vec<StreamInfo> {
        let mut v: Vec<_> = self.streams.iter()
            .filter(|(_, s)| matches!(s.status, Status::Live | Status::Reconnecting))
            .collect();
        v.sort_by(|a, b| b.1.seq.cmp(&a.1.seq));
        v.into_iter().map(|(id, s)| self.info(id, s, now)).collect()
    }

    pub fn get(&self, id: &str, now: Instant) -> Option<StreamInfo> {
        self.streams.get(id).map(|s| self.info(id, s, now))
    }

    fn mark_ended(&mut self, id: &str, now: Instant) {
        if let Some(s) = self.streams.get_mut(id) {
            if s.status != Status::Ended {
                s.status = Status::Ended;
                s.ended_at = Some(now);
                s.offline_since = None;
                s.viewers.clear();
                self.newly_ended.push(id.to_string());
            }
        }
    }

    pub fn end(&mut self, id: &str, token: &str, now: Instant) -> Result<(), EndError> {
        let s = self.streams.get(id).ok_or(EndError::NotFound)?;
        if s.token != token {
            return Err(EndError::Forbidden);
        }
        self.mark_ended(id, now);
        Ok(())
    }

    pub fn heartbeat(&mut self, id: &str, viewer: &str, now: Instant) -> Result<usize, HeartbeatError> {
        let window = self.t.viewer_window;
        let s = self.streams.get_mut(id).ok_or(HeartbeatError::NotFound)?;
        if s.status == Status::Ended {
            return Err(HeartbeatError::Ended);
        }
        if viewer.is_empty() || viewer.len() > MAX_VIEWER_ID_BYTES {
            return Err(HeartbeatError::BadViewerId);
        }
        s.viewers.retain(|_, t| now.saturating_duration_since(*t) < window);
        s.viewers.insert(viewer.to_string(), now);
        Ok(s.viewers.len())
    }

    pub fn authorize_publish(&self, id: &str, token: &str) -> bool {
        self.streams.get(id).is_some_and(|s| s.status != Status::Ended && s.token == token)
    }

    /// Publisher connected. A reconnecting stream restarts its grace clock
    /// so it cannot linger if HLS never becomes ready again.
    pub fn on_online(&mut self, id: &str, now: Instant) {
        if let Some(s) = self.streams.get_mut(id) {
            if s.status == Status::Reconnecting {
                s.offline_since = Some(now);
            }
        }
    }

    pub fn on_hls_ready(&mut self, id: &str, _now: Instant, unix: u64) {
        if let Some(s) = self.streams.get_mut(id) {
            if matches!(s.status, Status::Starting | Status::Reconnecting) {
                s.status = Status::Live;
                s.offline_since = None;
                s.started_at_unix.get_or_insert(unix);
            }
        }
    }

    pub fn on_offline(&mut self, id: &str, now: Instant) {
        if let Some(s) = self.streams.get_mut(id) {
            if s.status == Status::Live {
                s.status = Status::Reconnecting;
                s.offline_since = Some(now);
            }
        }
    }

    /// Ends expired streams and forgets old tombstones. Returns ids newly
    /// ended since the previous sweep (their HLS dirs should be deleted).
    pub fn sweep(&mut self, now: Instant) -> Vec<String> {
        let (t, window) = (self.t, self.t.viewer_window);
        let mut expired = Vec::new();
        for (id, s) in self.streams.iter_mut() {
            s.viewers.retain(|_, v| now.saturating_duration_since(*v) < window);
            let elapsed = |from: Instant| now.saturating_duration_since(from);
            let dead = match s.status {
                Status::Starting => elapsed(s.created) > t.start,
                Status::Reconnecting => s.offline_since.is_some_and(|o| elapsed(o) > t.grace),
                _ => false,
            };
            if dead {
                expired.push(id.clone());
            }
        }
        for id in expired {
            self.mark_ended(&id, now);
        }
        self.streams.retain(|_, s| {
            s.ended_at.is_none_or(|e| now.saturating_duration_since(e) <= t.tombstone)
        });
        let mut out = std::mem::take(&mut self.newly_ended);
        out.retain(|id| self.streams.contains_key(id));
        out
    }

    /// Re-adopt a stream already publishing after an API restart. Name and
    /// title are lost, so placeholders are used.
    pub fn restore(&mut self, id: &str, token: &str, now: Instant, unix: u64) {
        if self.streams.contains_key(id) {
            return;
        }
        self.insert(id.to_string(), token.to_string(), "Live stream".into(), "Live stream".into(),
                    Orientation::Portrait, Status::Live, now, Some(unix));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reg() -> StreamRegistry {
        StreamRegistry::new(Timeouts::default())
    }
    fn new_stream() -> NewStream {
        NewStream { name: "Ravi".into(), title: "Hello".into(), orientation: Orientation::Portrait }
    }
    fn s(n: u64) -> Duration {
        Duration::from_secs(n)
    }
    fn status(r: &StreamRegistry, id: &str, now: Instant) -> Status {
        r.get(id, now).unwrap().status
    }

    #[test]
    fn created_stream_is_not_listed_until_hls_ready() {
        let mut r = reg();
        let t = Instant::now();
        let c = r.create(new_stream(), t).unwrap();
        assert!(r.list_visible(t).is_empty());
        r.on_online(&c.id, t);
        assert!(r.list_visible(t).is_empty());
        r.on_hls_ready(&c.id, t, 1000);
        let l = r.list_visible(t);
        assert_eq!(l.len(), 1);
        assert_eq!(l[0].status, Status::Live);
        assert_eq!(l[0].started_at_unix, Some(1000));
    }

    #[test]
    fn never_started_stream_is_removed_after_start_timeout() {
        let mut r = reg();
        let t = Instant::now();
        let c = r.create(new_stream(), t).unwrap();
        assert!(r.sweep(t + s(59)).is_empty());
        assert!(r.sweep(t + s(61)).contains(&c.id));
        assert_eq!(status(&r, &c.id, t + s(61)), Status::Ended);
    }

    fn live(r: &mut StreamRegistry, t: Instant) -> String {
        let c = r.create(new_stream(), t).unwrap();
        r.on_online(&c.id, t);
        r.on_hls_ready(&c.id, t, 1);
        c.id
    }

    #[test]
    fn offline_keeps_stream_listed_during_grace() {
        let mut r = reg();
        let t = Instant::now();
        let id = live(&mut r, t);
        r.on_offline(&id, t);
        assert!(r.sweep(t + s(59)).is_empty());
        assert_eq!(status(&r, &id, t + s(59)), Status::Reconnecting);
        assert_eq!(r.list_visible(t + s(59)).len(), 1);
    }

    #[test]
    fn stream_ends_when_grace_expires() {
        let mut r = reg();
        let t = Instant::now();
        let id = live(&mut r, t);
        r.on_offline(&id, t);
        assert_eq!(r.sweep(t + s(61)), vec![id.clone()]);
        assert_eq!(status(&r, &id, t + s(61)), Status::Ended);
        assert!(r.list_visible(t + s(61)).is_empty());
    }

    #[test]
    fn reconnect_within_grace_returns_to_live() {
        let mut r = reg();
        let t = Instant::now();
        let id = live(&mut r, t);
        r.on_offline(&id, t);
        r.on_online(&id, t + s(10));
        r.on_hls_ready(&id, t + s(30), 2);
        assert!(r.sweep(t + s(200)).is_empty());
        assert_eq!(status(&r, &id, t + s(200)), Status::Live);
    }

    #[test]
    fn end_requires_correct_token_and_is_idempotent() {
        let mut r = reg();
        let t = Instant::now();
        let c = r.create(new_stream(), t).unwrap();
        assert_eq!(r.end(&c.id, "wrong", t), Err(EndError::Forbidden));
        assert_eq!(r.end(&c.id, &c.manage_token, t), Ok(()));
        assert_eq!(r.end(&c.id, &c.manage_token, t), Ok(()));
        assert_eq!(r.end("nope", "x", t), Err(EndError::NotFound));
    }

    #[test]
    fn ended_stream_rejects_publish() {
        let mut r = reg();
        let t = Instant::now();
        let c = r.create(new_stream(), t).unwrap();
        assert!(r.authorize_publish(&c.id, &c.manage_token));
        assert!(!r.authorize_publish(&c.id, "wrong"));
        r.end(&c.id, &c.manage_token, t).unwrap();
        assert!(!r.authorize_publish(&c.id, &c.manage_token));
    }

    #[test]
    fn viewer_count_uses_30_second_window() {
        let mut r = reg();
        let t = Instant::now();
        let id = live(&mut r, t);
        r.heartbeat(&id, "a", t).unwrap();
        r.heartbeat(&id, "b", t + s(20)).unwrap();
        assert_eq!(r.get(&id, t + s(25)).unwrap().viewer_count, 2);
        assert_eq!(r.get(&id, t + s(35)).unwrap().viewer_count, 1);
        assert_eq!(r.heartbeat(&id, "b", t + s(40)), Ok(1));
    }

    #[test]
    fn same_viewer_counts_once() {
        let mut r = reg();
        let t = Instant::now();
        let id = live(&mut r, t);
        r.heartbeat(&id, "a", t).unwrap();
        assert_eq!(r.heartbeat(&id, "a", t + s(1)), Ok(1));
    }

    #[test]
    fn heartbeat_rejects_ended_and_oversized_viewer_id() {
        let mut r = reg();
        let t = Instant::now();
        let c = r.create(new_stream(), t).unwrap();
        assert_eq!(r.heartbeat(&c.id, &"v".repeat(65), t), Err(HeartbeatError::BadViewerId));
        assert_eq!(r.heartbeat(&c.id, "", t), Err(HeartbeatError::BadViewerId));
        assert!(r.heartbeat(&c.id, &"v".repeat(64), t).is_ok());
        assert_eq!(r.heartbeat("nope", "a", t), Err(HeartbeatError::NotFound));
        r.end(&c.id, &c.manage_token, t).unwrap();
        assert_eq!(r.heartbeat(&c.id, "a", t), Err(HeartbeatError::Ended));
    }

    #[test]
    fn tombstone_is_forgotten_after_10_minutes() {
        let mut r = reg();
        let t = Instant::now();
        let c = r.create(new_stream(), t).unwrap();
        r.end(&c.id, &c.manage_token, t).unwrap();
        r.sweep(t + s(599));
        assert!(r.get(&c.id, t + s(599)).is_some());
        r.sweep(t + s(601));
        assert!(r.get(&c.id, t + s(601)).is_none());
    }

    #[test]
    fn sweep_returns_each_ended_stream_once() {
        let mut r = reg();
        let t = Instant::now();
        let c = r.create(new_stream(), t).unwrap();
        r.end(&c.id, &c.manage_token, t).unwrap();
        assert_eq!(r.sweep(t), vec![c.id.clone()]);
        assert!(r.sweep(t).is_empty());
    }

    #[test]
    fn name_and_title_are_trimmed_and_limited() {
        let mut r = reg();
        let t = Instant::now();
        let mk = |name: &str, title: &str| NewStream {
            name: name.into(),
            title: title.into(),
            orientation: Orientation::Landscape,
        };
        assert_eq!(r.create(mk("   ", "t"), t).err(), Some(ValidationError::Name));
        assert_eq!(r.create(mk(&"a".repeat(51), "t"), t).err(), Some(ValidationError::Name));
        assert!(r.create(mk(&"😀".repeat(50), "t"), t).is_ok());
        assert_eq!(r.create(mk("n", &"t".repeat(101)), t).err(), Some(ValidationError::Title));
        assert_eq!(r.create(mk("n", "  "), t).err(), Some(ValidationError::Title));
        let c = r.create(mk("  Ravi ", "  Hi "), t).unwrap();
        let i = r.get(&c.id, t).unwrap();
        assert_eq!((i.name.as_str(), i.title.as_str()), ("Ravi", "Hi"));
    }

    #[test]
    fn ids_and_tokens_have_no_underscore_and_list_is_newest_first() {
        let mut r = reg();
        let t = Instant::now();
        let a = live(&mut r, t);
        let b = live(&mut r, t);
        assert!(!a.contains('_'));
        let c = r.create(new_stream(), t).unwrap();
        assert!(!c.manage_token.contains('_'));
        assert_eq!(c.manage_token.len(), 64);
        let ids: Vec<_> = r.list_visible(t).into_iter().map(|i| i.id).collect();
        assert_eq!(ids, vec![b, a]);
    }
}
