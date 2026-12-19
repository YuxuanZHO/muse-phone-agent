use contract::{NODE_IDEMPOTENCY_WINDOW_MS, NodeHealthStatus, NodeReceipt, NodeSessionState};
use domain::{
    MAX_NODE_REQUESTS, NodeDedupDecision, NodeHealth, NodeIdempotencyStore, NodeSession,
    NodeSessionEvent, node_payload_sha256,
};
use serde_json::json;

fn receipt() -> NodeReceipt {
    NodeReceipt::ok("s", "r", "done")
}

fn digest(id: &str) -> String {
    node_payload_sha256("s", id, "ping", &json!({}))
}

#[test]
fn node_dedup_admits_once_then_replays_the_first_receipt() {
    let mut store = NodeIdempotencyStore::default();
    assert_eq!(
        store
            .decide_and_reserve("req-1", &digest("req-1"), 1_000)
            .unwrap(),
        NodeDedupDecision::Admit
    );
    assert_eq!(
        store
            .decide_and_reserve("req-1", &digest("req-1"), 1_001)
            .unwrap(),
        NodeDedupDecision::InFlight
    );
    store.settle("req-1", receipt(), 2_000).unwrap();
    assert_eq!(
        store
            .decide_and_reserve("req-1", &digest("req-1"), 3_000)
            .unwrap(),
        NodeDedupDecision::Replay
    );
    let replayed = store.replayed_receipt("req-1").unwrap();
    assert!(replayed.replayed);
    assert_eq!(replayed.text, "done");
    assert!(replayed.ok);
}

#[test]
fn node_dedup_rejects_same_id_with_different_content() {
    let mut store = NodeIdempotencyStore::default();
    store
        .decide_and_reserve("req-1", &digest("req-1"), 1_000)
        .unwrap();
    let other = node_payload_sha256("s", "req-1", "tap", &json!({"x": 1}));
    assert!(store.decide_and_reserve("req-1", &other, 1_001).is_err());
}

#[test]
fn node_dedup_window_expires_completed_but_never_evicts_in_flight() {
    let mut store = NodeIdempotencyStore::default();
    store
        .decide_and_reserve("req-a", &digest("req-a"), 0)
        .unwrap();
    store.settle("req-a", receipt(), 0).unwrap();
    store
        .decide_and_reserve("req-b", &digest("req-b"), 0)
        .unwrap(); // stays in-flight
    let later = NODE_IDEMPOTENCY_WINDOW_MS + 1;
    assert_eq!(
        store
            .decide_and_reserve("req-c", &digest("req-c"), later)
            .unwrap(),
        NodeDedupDecision::Admit
    );
    // Completed req-a expired and was evicted; in-flight req-b survived.
    assert_eq!(store.len(), 2);
    assert_eq!(store.in_flight_count(), 2);
    assert_eq!(
        store
            .decide_and_reserve("req-a", &digest("req-a"), later)
            .unwrap(),
        NodeDedupDecision::Admit
    );
    // Settling req-b at `later` restarts its window from there.
    store.settle("req-b", receipt(), later).unwrap();
    assert_eq!(
        store
            .decide_and_reserve(
                "req-b",
                &digest("req-b"),
                later + NODE_IDEMPOTENCY_WINDOW_MS - 1
            )
            .unwrap(),
        NodeDedupDecision::Replay
    );
    assert_eq!(
        store
            .decide_and_reserve(
                "req-b",
                &digest("req-b"),
                later + NODE_IDEMPOTENCY_WINDOW_MS
            )
            .unwrap(),
        NodeDedupDecision::Admit
    );
}

#[test]
fn node_dedup_capacity_pressure_never_evicts_in_flight() {
    let mut store = NodeIdempotencyStore::default();
    for n in 0..MAX_NODE_REQUESTS {
        let id = format!("req-{n}");
        assert_eq!(
            store.decide_and_reserve(&id, &digest(&id), 0).unwrap(),
            NodeDedupDecision::Admit
        );
    }
    assert_eq!(store.len(), MAX_NODE_REQUESTS);
    let overflow = "req-overflow".to_owned();
    assert!(
        store
            .decide_and_reserve(&overflow, &digest(&overflow), 0)
            .is_err()
    );
    // A replay of an in-flight request still answers InFlight at capacity.
    assert_eq!(
        store
            .decide_and_reserve("req-0", &digest("req-0"), 0)
            .unwrap(),
        NodeDedupDecision::InFlight
    );
}

#[test]
fn node_session_happy_path_and_terminal_states_never_overwritten() {
    let mut session = NodeSession::new();
    assert_eq!(session.state(), NodeSessionState::Idle);
    assert_eq!(
        session.apply(NodeSessionEvent::Start).unwrap(),
        NodeSessionState::Running
    );
    assert_eq!(
        session.apply(NodeSessionEvent::Complete).unwrap(),
        NodeSessionState::Done
    );
    assert!(session.is_terminal());
    assert!(session.apply(NodeSessionEvent::Start).is_err());
    assert!(session.apply(NodeSessionEvent::Takeover).is_err());
    assert_eq!(session.state(), NodeSessionState::Done);
    // Cancelling a finished session is a no-op, not an overwrite.
    assert_eq!(
        session.apply(NodeSessionEvent::Cancel).unwrap(),
        NodeSessionState::Done
    );
}

#[test]
fn node_session_confirm_ask_takeover_and_fail_paths() {
    let mut session = NodeSession::new();
    assert_eq!(
        session.apply(NodeSessionEvent::AwaitConfirm).unwrap(),
        NodeSessionState::AwaitingConfirm
    );
    assert_eq!(
        session.apply(NodeSessionEvent::Takeover).unwrap(),
        NodeSessionState::PausedTakeover
    );
    assert_eq!(
        session.apply(NodeSessionEvent::Resume).unwrap(),
        NodeSessionState::Idle
    );
    assert_eq!(
        session.apply(NodeSessionEvent::Ask).unwrap(),
        NodeSessionState::Ask
    );
    assert_eq!(
        session.apply(NodeSessionEvent::Confirm).unwrap(),
        NodeSessionState::Idle
    );
    assert!(session.apply(NodeSessionEvent::Complete).is_err());
    assert_eq!(
        session.apply(NodeSessionEvent::Start).unwrap(),
        NodeSessionState::Running
    );
    assert_eq!(
        session.apply(NodeSessionEvent::Fail).unwrap(),
        NodeSessionState::Failed
    );
    assert!(session.is_terminal());
    assert!(session.apply(NodeSessionEvent::Resume).is_err());
}

#[test]
fn node_health_counters_and_ready_report() {
    let mut health = NodeHealth::new(1_000);
    assert_eq!(health.status(), NodeHealthStatus::Ready);
    let report = health.report(2, 1, 6_000);
    assert!(report.ready);
    assert_eq!(report.uptime_ms, 5_000);
    assert_eq!(report.sessions_total, 2);
    assert_eq!(report.sessions_running, 1);

    health.record_degraded();
    assert_eq!(health.status(), NodeHealthStatus::Degraded);
    assert!(!health.report(0, 0, 6_000).ready);
    health.record_frozen();
    assert_eq!(health.status(), NodeHealthStatus::Frozen);
    assert_eq!(health.frozen_count(), 1);
    assert_eq!(health.degraded_count(), 1);
    let report = health.report(0, 0, 7_000);
    assert_eq!(report.frozen_count, 1);
    assert_eq!(report.degraded_count, 1);
    // Recovery clears the flags but never the counters.
    health.record_recovered();
    assert_eq!(health.status(), NodeHealthStatus::Ready);
    assert_eq!(health.frozen_count(), 1);
    assert_eq!(health.degraded_count(), 1);
}
