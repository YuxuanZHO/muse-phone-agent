//! Node instruction protocol state (NODE-PROTOCOL-DESIGN.md §2): the
//! idempotency store, the per-session state machine and the passive health
//! counters. Pure domain logic: no I/O, no clock — callers pass `now_ms` in.

use crate::DomainError;
use contract::{
    ErrorCode, NODE_IDEMPOTENCY_WINDOW_MS, NodeHealthStatus, NodeReadyReport, NodeReceipt,
    NodeSessionState,
};
use sha2::{Digest, Sha256};

/// Hard cap on retained node requests; eviction only ever drops completed
/// entries whose 10-minute window has expired, never in-flight ones.
pub const MAX_NODE_REQUESTS: usize = 1024;

#[derive(Clone, Debug, Eq, PartialEq)]
pub enum NodeDedupDecision {
    /// First sight of this `request_id`: execute it.
    Admit,
    /// Same `request_id` + same content, already executed: return the stored
    /// receipt with `replayed: true`.
    Replay,
    /// Same `request_id` + same content, still executing: do not re-execute.
    InFlight,
}

#[derive(Clone, Debug, PartialEq)]
struct NodeRetainedRequest {
    request_id: String,
    payload_sha256: String,
    receipt: Option<NodeReceipt>,
    first_seen_ms: u64,
    completed_at_ms: Option<u64>,
    in_flight: bool,
}

/// Idempotency store for node requests: the same `request_id` within
/// [`NODE_IDEMPOTENCY_WINDOW_MS`] executes once. A replay of the same content
/// returns the first result; a replay with different content is rejected; an
/// in-flight request is never evicted.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct NodeIdempotencyStore {
    entries: Vec<NodeRetainedRequest>,
}

impl NodeIdempotencyStore {
    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    pub fn in_flight_count(&self) -> usize {
        self.entries.iter().filter(|entry| entry.in_flight).count()
    }

    /// Drops completed entries whose window expired. In-flight entries are
    /// never dropped, however old they are.
    fn evict_expired(&mut self, now_ms: u64) {
        self.entries.retain(|entry| {
            entry.in_flight
                || entry.completed_at_ms.is_none_or(|completed| {
                    completed.saturating_add(NODE_IDEMPOTENCY_WINDOW_MS) > now_ms
                })
        });
    }

    pub fn decide_and_reserve(
        &mut self,
        request_id: &str,
        payload_sha256: &str,
        now_ms: u64,
    ) -> Result<NodeDedupDecision, DomainError> {
        if payload_sha256.len() != 64
            || !payload_sha256
                .bytes()
                .all(|byte| byte.is_ascii_digit() || (b'a'..=b'f').contains(&byte))
        {
            return Err(DomainError::invalid(
                "payload_sha256 must be lowercase hexadecimal SHA-256",
            ));
        }
        self.evict_expired(now_ms);
        if let Some(existing) = self
            .entries
            .iter()
            .find(|entry| entry.request_id == request_id)
        {
            if existing.payload_sha256 != payload_sha256 {
                return Err(DomainError::invalid(
                    "request_id was retained with different request content",
                ));
            }
            return Ok(if existing.in_flight {
                NodeDedupDecision::InFlight
            } else {
                NodeDedupDecision::Replay
            });
        }
        if self.entries.len() >= MAX_NODE_REQUESTS {
            return Err(DomainError::new(
                ErrorCode::ResourceLimit,
                "retained node request capacity is full",
            ));
        }
        self.entries.push(NodeRetainedRequest {
            request_id: request_id.to_owned(),
            payload_sha256: payload_sha256.to_owned(),
            receipt: None,
            first_seen_ms: now_ms,
            completed_at_ms: None,
            in_flight: true,
        });
        Ok(NodeDedupDecision::Admit)
    }

    /// Stores the first execution's receipt and marks the request completed;
    /// its 10-minute replay window runs from `completed_at_ms`.
    pub fn settle(
        &mut self,
        request_id: &str,
        receipt: NodeReceipt,
        completed_at_ms: u64,
    ) -> Result<(), DomainError> {
        let entry = self
            .entries
            .iter_mut()
            .find(|entry| entry.request_id == request_id)
            .ok_or_else(|| DomainError::new(ErrorCode::NotFound, "request_id is not retained"))?;
        entry.receipt = Some(receipt);
        entry.completed_at_ms = Some(completed_at_ms);
        entry.in_flight = false;
        Ok(())
    }

    /// The stored first receipt with `replayed: true`, if this request
    /// already completed inside its window.
    pub fn replayed_receipt(&self, request_id: &str) -> Option<NodeReceipt> {
        self.entries
            .iter()
            .find(|entry| entry.request_id == request_id && !entry.in_flight)
            .and_then(|entry| entry.receipt.clone())
            .map(NodeReceipt::as_replay)
    }

    pub fn first_seen_ms(&self, request_id: &str) -> Option<u64> {
        self.entries
            .iter()
            .find(|entry| entry.request_id == request_id)
            .map(|entry| entry.first_seen_ms)
    }
}

/// SHA-256 over the canonical JSON of a node request's identity
/// (`session` + `request_id` + `cmd` + `args`), so key order in the body
/// cannot change the dedup decision.
pub fn node_payload_sha256(
    session: &str,
    request_id: &str,
    cmd: &str,
    args: &serde_json::Value,
) -> String {
    let canonical = contract::canonical_json(&serde_json::json!({
        "session": session,
        "request_id": request_id,
        "cmd": cmd,
        "args": args,
    }));
    let bytes = serde_json::to_vec(&canonical).expect("canonical node payload is serializable");
    let digest = Sha256::digest(bytes);
    digest.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// Task-session state machine (NODE-PROTOCOL-DESIGN.md §2.2):
/// `IDLE → RUNNING → AWAITING_CONFIRM/ASK → PAUSED_TAKEOVER → DONE/FAILED/CANCELLED`.
/// Terminal states (`DONE`/`FAILED`/`CANCELLED`) are never overwritten.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum NodeSessionEvent {
    Start,
    AwaitConfirm,
    Ask,
    Takeover,
    Resume,
    Confirm,
    Complete,
    Fail,
    Cancel,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NodeSession {
    state: NodeSessionState,
}

impl Default for NodeSession {
    fn default() -> Self {
        Self::new()
    }
}

impl NodeSession {
    pub const fn new() -> Self {
        Self {
            state: NodeSessionState::Idle,
        }
    }

    pub const fn state(&self) -> NodeSessionState {
        self.state
    }

    pub const fn is_terminal(&self) -> bool {
        matches!(
            self.state,
            NodeSessionState::Done | NodeSessionState::Failed | NodeSessionState::Cancelled
        )
    }

    pub fn apply(&mut self, event: NodeSessionEvent) -> Result<NodeSessionState, DomainError> {
        if self.is_terminal() {
            return match event {
                // Cancelling a finished session changes nothing and is not an
                // error, so a retried cancel stays idempotent.
                NodeSessionEvent::Cancel => Ok(self.state),
                _ => Err(DomainError::invalid(
                    "terminal node session state cannot change",
                )),
            };
        }
        let next = match (self.state, event) {
            (NodeSessionState::Idle, NodeSessionEvent::Start) => NodeSessionState::Running,
            (
                NodeSessionState::Idle | NodeSessionState::Running,
                NodeSessionEvent::AwaitConfirm,
            ) => NodeSessionState::AwaitingConfirm,
            (NodeSessionState::Idle | NodeSessionState::Running, NodeSessionEvent::Ask) => {
                NodeSessionState::Ask
            }
            (
                NodeSessionState::Idle
                | NodeSessionState::Running
                | NodeSessionState::AwaitingConfirm
                | NodeSessionState::Ask,
                NodeSessionEvent::Takeover,
            ) => NodeSessionState::PausedTakeover,
            (NodeSessionState::PausedTakeover, NodeSessionEvent::Resume) => NodeSessionState::Idle,
            (
                NodeSessionState::AwaitingConfirm | NodeSessionState::Ask,
                NodeSessionEvent::Confirm,
            ) => NodeSessionState::Idle,
            (NodeSessionState::Running, NodeSessionEvent::Complete) => NodeSessionState::Done,
            (NodeSessionState::Running, NodeSessionEvent::Fail) => NodeSessionState::Failed,
            (_, NodeSessionEvent::Cancel) => NodeSessionState::Cancelled,
            _ => {
                return Err(DomainError::invalid("invalid node session transition"));
            }
        };
        self.state = next;
        Ok(self.state)
    }
}

/// Passive health counters (NODE-PROTOCOL-DESIGN.md §2.2): the watchdog
/// records freezes/degradations; `/ready` only reads them — it never wakes
/// the device or reads the screen. Counters are monotonic; the flags clear
/// on recovery.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct NodeHealth {
    frozen_count: u64,
    degraded_count: u64,
    frozen: bool,
    degraded: bool,
    started_at_ms: u64,
}

impl NodeHealth {
    pub const fn new(started_at_ms: u64) -> Self {
        Self {
            frozen_count: 0,
            degraded_count: 0,
            frozen: false,
            degraded: false,
            started_at_ms,
        }
    }

    pub const fn frozen_count(&self) -> u64 {
        self.frozen_count
    }

    pub const fn degraded_count(&self) -> u64 {
        self.degraded_count
    }

    pub fn record_frozen(&mut self) {
        self.frozen_count = self.frozen_count.saturating_add(1);
        self.frozen = true;
    }

    pub fn record_degraded(&mut self) {
        self.degraded_count = self.degraded_count.saturating_add(1);
        self.degraded = true;
    }

    pub fn record_recovered(&mut self) {
        self.frozen = false;
        self.degraded = false;
    }

    pub const fn status(&self) -> NodeHealthStatus {
        if self.frozen {
            NodeHealthStatus::Frozen
        } else if self.degraded {
            NodeHealthStatus::Degraded
        } else {
            NodeHealthStatus::Ready
        }
    }

    pub fn report(
        &self,
        sessions_total: u64,
        sessions_running: u64,
        now_ms: u64,
    ) -> NodeReadyReport {
        let status = self.status();
        NodeReadyReport {
            ready: status == NodeHealthStatus::Ready,
            status,
            frozen_count: self.frozen_count,
            degraded_count: self.degraded_count,
            sessions_total,
            sessions_running,
            uptime_ms: now_ms.saturating_sub(self.started_at_ms),
        }
    }
}

/// Retry-deadlock detector for the `ui_plan` observe→plan→act→verify loop
/// (Module 1 gap 3): the loop reports back only when it finishes, when the
/// Key circuit-breaker fires, or when this tracker says it is deadlocked —
/// it never streams progress. A step counts as progress only when the
/// screen/tree actually changed; [`UI_PLAN_MAX_RETRIES`] consecutive
/// no-progress steps is a deadlock.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct UiPlanRetryTracker {
    consecutive_no_progress: u32,
}

impl UiPlanRetryTracker {
    pub const fn new() -> Self {
        Self {
            consecutive_no_progress: 0,
        }
    }

    pub const fn consecutive_no_progress(&self) -> u32 {
        self.consecutive_no_progress
    }

    pub const fn is_deadlocked(&self) -> bool {
        self.consecutive_no_progress >= contract::UI_PLAN_MAX_RETRIES
    }

    /// Records one loop step. Returns `true` exactly when this step reaches
    /// the deadlock threshold; a step that changed anything resets the
    /// streak, so a loop that keeps making progress never trips.
    pub fn note_step(&mut self, changed: bool) -> bool {
        if changed {
            self.consecutive_no_progress = 0;
        } else {
            self.consecutive_no_progress = self.consecutive_no_progress.saturating_add(1);
        }
        self.is_deadlocked()
    }

    pub fn reset(&mut self) {
        self.consecutive_no_progress = 0;
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn retry_tracker_trips_only_after_n_consecutive_no_progress_steps() {
        let mut tracker = UiPlanRetryTracker::new();
        assert!(!tracker.is_deadlocked());
        assert!(!tracker.note_step(false));
        assert!(!tracker.note_step(false));
        assert_eq!(tracker.consecutive_no_progress(), 2);
        assert!(tracker.note_step(false));
        assert!(tracker.is_deadlocked());
    }

    #[test]
    fn retry_tracker_resets_on_progress_and_on_reset() {
        let mut tracker = UiPlanRetryTracker::new();
        tracker.note_step(false);
        tracker.note_step(false);
        assert!(!tracker.note_step(true));
        assert_eq!(tracker.consecutive_no_progress(), 0);
        assert!(!tracker.is_deadlocked());
        tracker.note_step(false);
        tracker.reset();
        assert_eq!(tracker.consecutive_no_progress(), 0);
    }
}
