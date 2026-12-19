use contract::NodeReadyReport;
use domain::DomainError;
use runtime::{McpArtifactReply, McpFacade, McpHost, McpListener, NodeService, PortFuture};
use serde_json::{Value, json};
use std::{
    io::{Read, Write},
    net::TcpListener as StdTcpListener,
};

const TOKEN: &str = "tXw1sO3n6b2WqQm9J0gKf8yVhZcR4dLpA7eNuTiYkMs";

fn body(session: &str, request_id: &str, cmd: &str, version: u32) -> Vec<u8> {
    serde_json::to_vec(&json!({
        "protocol_version": version,
        "session": session,
        "request_id": request_id,
        "cmd": cmd,
        "args": {"timeout_ms": 17000},
    }))
    .unwrap()
}

#[test]
fn node_service_executes_once_and_replays_within_the_window() {
    let mut service = NodeService::with_default_executor();
    let first = service.handle_bytes_at(&body("s-1", "req-1", "ping", 1), 1_000);
    assert!(first.ok);
    assert_eq!(first.code, "OK");
    assert_eq!(first.next, contract::NodeNext::None);
    assert_eq!(first.session, "s-1");
    assert_eq!(first.request_id, "req-1");
    assert!(!first.replayed);
    assert_eq!(first.steps.len(), 1);
    assert_eq!(first.steps[0].step, "ping");
    assert_eq!(first.steps[0].status, "done");
    assert_eq!(first.text, "pong");
    assert_eq!(
        service.session_state("s-1"),
        Some(contract::NodeSessionState::Done)
    );

    // Same request_id, same content: the first receipt comes back, replayed.
    let replay = service.handle_bytes_at(&body("s-1", "req-1", "ping", 1), 2_000);
    assert!(replay.ok);
    assert!(replay.replayed);
    assert_eq!(replay.text, "pong");
    assert_eq!(replay.steps, first.steps);

    // Same request_id, different content: rejected, never re-executed.
    let clash = service.handle_bytes_at(&body("s-1", "req-1", "echo", 1), 3_000);
    assert!(!clash.ok);
    assert_eq!(clash.code, "INVALID_ARGUMENT");
    assert_eq!(clash.next, contract::NodeNext::FixCommand);
}

#[test]
fn node_service_rejects_wrong_version_without_executing() {
    let mut service = NodeService::with_default_executor();
    let receipt = service.handle_bytes_at(&body("s-1", "req-1", "ping", 2), 1_000);
    assert!(!receipt.ok);
    assert_eq!(receipt.code, "PROTOCOL_INCOMPATIBLE");
    assert!(receipt.text.contains("version 1"));
    assert_eq!(service.session_state("s-1"), None);
}

#[test]
fn node_service_rejects_unparsable_and_unknown_commands() {
    let mut service = NodeService::with_default_executor();
    let receipt = service.handle_bytes_at(b"{\"protocol_version\":1}", 1_000);
    assert!(!receipt.ok);
    assert_eq!(receipt.code, "INVALID_ARGUMENT");

    let receipt = service.handle_bytes_at(&body("s-1", "req-1", "tap", 1), 1_000);
    assert!(!receipt.ok);
    assert_eq!(receipt.code, "UNSUPPORTED");
    // A failed command leaves the session terminal, so it cannot be reused.
    assert_eq!(
        service.session_state("s-1"),
        Some(contract::NodeSessionState::Failed)
    );
    let again = service.handle_bytes_at(&body("s-1", "req-2", "ping", 1), 2_000);
    assert!(!again.ok);
    assert_eq!(again.code, "SESSION_TERMINAL");
}

#[test]
fn node_service_session_controls_drive_the_state_machine() {
    let mut service = NodeService::with_default_executor();
    let status = service.handle_bytes_at(&body("s-1", "req-1", "session_status", 1), 1_000);
    assert!(status.ok);
    assert!(status.notes.contains(&"session_state=idle".to_owned()));

    let takeover = service.handle_bytes_at(&body("s-1", "req-2", "session_takeover", 1), 2_000);
    assert!(takeover.ok);
    assert_eq!(
        service.session_state("s-1"),
        Some(contract::NodeSessionState::PausedTakeover)
    );
    // A command cannot run while the user has taken over.
    let busy = service.handle_bytes_at(&body("s-1", "req-3", "ping", 1), 3_000);
    assert!(!busy.ok);
    assert_eq!(busy.code, "SESSION_BUSY");

    let resume = service.handle_bytes_at(&body("s-1", "req-4", "session_resume", 1), 4_000);
    assert!(resume.ok);
    let ping = service.handle_bytes_at(&body("s-1", "req-5", "ping", 1), 5_000);
    assert!(ping.ok);

    let cancel = service.handle_bytes_at(&body("s-2", "req-6", "session_cancel", 1), 6_000);
    assert!(cancel.ok);
    assert_eq!(
        service.session_state("s-2"),
        Some(contract::NodeSessionState::Cancelled)
    );
    // Terminal sessions never change again; cancelling one is a no-op.
    let cancel_again = service.handle_bytes_at(&body("s-2", "req-7", "session_cancel", 1), 7_000);
    assert!(cancel_again.ok);
    assert_eq!(
        service.session_state("s-2"),
        Some(contract::NodeSessionState::Cancelled)
    );
    let takeover_terminal =
        service.handle_bytes_at(&body("s-2", "req-8", "session_takeover", 1), 8_000);
    assert!(!takeover_terminal.ok);
    assert_eq!(takeover_terminal.code, "SESSION_TERMINAL");
}

#[test]
fn node_ready_report_is_passive_and_counts_freezes() {
    let mut service = NodeService::with_default_executor();
    service.handle_bytes_at(&body("s-1", "req-1", "ping", 1), 1_000);
    let report = service.ready_at(6_000);
    assert!(report.ready);
    assert_eq!(report.status, contract::NodeHealthStatus::Ready);
    assert_eq!(report.frozen_count, 0);
    assert_eq!(report.degraded_count, 0);
    assert_eq!(report.sessions_total, 1);

    service.record_degraded();
    service.record_frozen();
    let report = service.ready_at(7_000);
    assert!(!report.ready);
    assert_eq!(report.status, contract::NodeHealthStatus::Frozen);
    assert_eq!(report.frozen_count, 1);
    assert_eq!(report.degraded_count, 1);
    service.record_recovered();
    assert!(service.ready_at(8_000).ready);
}

struct StubHost;

impl McpHost for StubHost {
    fn submit<'a>(&'a self, envelope: Vec<u8>) -> PortFuture<'a, Result<Vec<u8>, DomainError>> {
        Box::pin(async move {
            let request: Value = serde_json::from_slice(&envelope).unwrap();
            Ok(serde_json::to_vec(&json!({
                "protocol_version": 1,
                "request_id": request["request_id"],
                "outcome": "success",
                "result": {"tasks": []},
            }))
            .unwrap())
        })
    }

    fn artifact_query<'a>(
        &'a self,
        _query: Value,
    ) -> PortFuture<'a, Result<McpArtifactReply, DomainError>> {
        Box::pin(async {
            Err(DomainError::new(
                contract::ErrorCode::IoError,
                "no artifact store in node test",
            ))
        })
    }
}

fn exchange(port: u16, method: &str, path: &str, token: &str, body: &[u8]) -> String {
    let mut stream = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
    let head = format!(
        "{method} {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nAuthorization: Bearer {token}\r\n\
         Content-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len(),
    );
    stream.write_all(head.as_bytes()).unwrap();
    stream.write_all(body).unwrap();
    let mut response = String::new();
    stream.read_to_string(&mut response).unwrap();
    response
}

fn response_body(response: &str) -> Value {
    serde_json::from_str(response.split_once("\r\n\r\n").unwrap().1).unwrap()
}

#[test]
fn node_routes_serve_on_the_same_loopback_listener_as_mcp() {
    let listener = StdTcpListener::bind(("127.0.0.1", 0)).unwrap();
    let port = listener.local_addr().unwrap().port();
    let facade = McpFacade::new(StubHost, "6.0.0".to_owned()).unwrap();
    let node = std::sync::Arc::new(std::sync::Mutex::new(NodeService::with_default_executor()));
    let served =
        McpListener::serve_with_token_file_and_node(listener, TOKEN.to_owned(), None, facade, node)
            .unwrap();

    // GET /ready: passive health, no auth bypass.
    let ready = exchange(port, "GET", "/ready", TOKEN, b"");
    assert!(ready.starts_with("HTTP/1.1 200 OK\r\n"), "{ready}");
    let report: NodeReadyReport = serde_json::from_value(response_body(&ready)).unwrap();
    assert!(report.ready);

    // POST /node: always HTTP 200, truth in the receipt.
    let answered = exchange(
        port,
        "POST",
        "/node",
        TOKEN,
        &body("s-1", "req-1", "ping", 1),
    );
    assert!(answered.starts_with("HTTP/1.1 200 OK\r\n"), "{answered}");
    let receipt = response_body(&answered);
    assert_eq!(receipt["ok"], true);
    assert_eq!(receipt["code"], "OK");
    assert_eq!(receipt["replayed"], false);

    // Replay over HTTP returns the first result with replayed:true.
    let replayed = exchange(
        port,
        "POST",
        "/node",
        TOKEN,
        &body("s-1", "req-1", "ping", 1),
    );
    assert_eq!(response_body(&replayed)["replayed"], true);

    // Wrong version is a receipt, not an HTTP error.
    let wrong_version = exchange(
        port,
        "POST",
        "/node",
        TOKEN,
        &body("s-1", "req-2", "ping", 2),
    );
    assert!(
        wrong_version.starts_with("HTTP/1.1 200 OK\r\n"),
        "{wrong_version}"
    );
    assert_eq!(
        response_body(&wrong_version)["code"],
        "PROTOCOL_INCOMPATIBLE"
    );

    // No token, no node routes.
    let refused = exchange(port, "GET", "/ready", "wrong-token", b"");
    assert!(
        refused.starts_with("HTTP/1.1 401 Unauthorized\r\n"),
        "{refused}"
    );

    served.stop();
    assert!(std::net::TcpStream::connect(("127.0.0.1", port)).is_err());
}

#[test]
fn node_routes_are_absent_without_a_service() {
    let listener = StdTcpListener::bind(("127.0.0.1", 0)).unwrap();
    let port = listener.local_addr().unwrap().port();
    let facade = McpFacade::new(StubHost, "6.0.0".to_owned()).unwrap();
    let served = McpListener::serve(listener, TOKEN.to_owned(), facade).unwrap();
    let ready = exchange(port, "GET", "/ready", TOKEN, b"");
    assert!(ready.starts_with("HTTP/1.1 503"), "{ready}");
    served.stop();
}

fn task_body(task_id: &str) -> Vec<u8> {
    serde_json::to_vec(&json!({
        "task_id": task_id,
        "target_node": "spare",
        "action_type": "ui_plan",
        "goal": "open QQ",
    }))
    .unwrap()
}

#[test]
fn task_route_accepts_the_envelope_and_replays_the_task_id() {
    let listener = StdTcpListener::bind(("127.0.0.1", 0)).unwrap();
    let port = listener.local_addr().unwrap().port();
    let facade = McpFacade::new(StubHost, "6.0.0".to_owned()).unwrap();
    let node = std::sync::Arc::new(std::sync::Mutex::new(NodeService::with_default_executor()));
    let _served =
        McpListener::serve_with_token_file_and_node(listener, TOKEN.to_owned(), None, facade, node)
            .unwrap();

    // The default executor has no ui_plan yet, so the task is refused — but
    // the route, the envelope validation and the dedup all run, and the
    // refusal itself is the receipt that replays.
    let answered = exchange(
        port,
        "POST",
        "/task",
        TOKEN,
        &task_body("9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b"),
    );
    assert!(answered.starts_with("HTTP/1.1 200 OK\r\n"), "{answered}");
    let receipt = response_body(&answered);
    assert_eq!(receipt["ok"], false);
    assert_eq!(receipt["code"], "UNSUPPORTED");
    assert_eq!(receipt["request_id"], "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b");
    assert_eq!(receipt["replayed"], false);
    assert_eq!(receipt["report_kind"], "completed");

    let replayed = exchange(
        port,
        "POST",
        "/task",
        TOKEN,
        &task_body("9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b"),
    );
    let receipt = response_body(&replayed);
    assert_eq!(receipt["replayed"], true);
    assert_eq!(receipt["code"], "UNSUPPORTED");

    // A non-UUID task_id is a receipt, not an HTTP error.
    let bad_id = exchange(
        port,
        "POST",
        "/task",
        TOKEN,
        &task_body("req-9f31c2"),
    );
    assert!(bad_id.starts_with("HTTP/1.1 200 OK\r\n"), "{bad_id}");
    assert_eq!(response_body(&bad_id)["code"], "INVALID_ARGUMENT");
}
