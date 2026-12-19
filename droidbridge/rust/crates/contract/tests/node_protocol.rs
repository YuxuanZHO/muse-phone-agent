use contract::{NODE_PROTOCOL_VERSION, NodeNext, NodeReceipt, NodeRequest, canonical_json};
use serde_json::json;

fn request_json() -> serde_json::Value {
    json!({
        "protocol_version": 1,
        "session": "task-20261211-qq-test",
        "request_id": "req-9f31c2",
        "cmd": "tap",
        "args": {"display_id": 2, "x": 540, "y": 485, "timeout_ms": 17000}
    })
}

#[test]
fn node_envelope_round_trips_and_validates() {
    let request: NodeRequest = serde_json::from_value(request_json()).unwrap();
    assert_eq!(request.protocol_version, NODE_PROTOCOL_VERSION);
    assert_eq!(request.session, "task-20261211-qq-test");
    assert_eq!(request.cmd, "tap");
    assert_eq!(request.timeout_ms(), 17_000);
    assert!(request.validate().is_ok());
    let back: NodeRequest =
        serde_json::from_str(&serde_json::to_string(&request).unwrap()).unwrap();
    assert_eq!(back, request);
}

#[test]
fn node_envelope_rejects_bad_fields_but_keeps_version_for_negotiation() {
    // A version mismatch must stay parseable so the service can answer with
    // a readable PROTOCOL_INCOMPATIBLE receipt instead of a parse error.
    let mut body = request_json();
    body["protocol_version"] = json!(2);
    let request: NodeRequest = serde_json::from_value(body).unwrap();
    assert_eq!(request.protocol_version, 2);

    let mut body = request_json();
    body["args"]["timeout_ms"] = json!(0);
    let request: NodeRequest = serde_json::from_value(body).unwrap();
    assert!(request.validate().is_err());

    let mut body = request_json();
    body["request_id"] = json!("");
    let request: NodeRequest = serde_json::from_value(body).unwrap();
    assert!(request.validate().is_err());
}

#[test]
fn node_receipt_shape_matches_the_design() {
    let receipt = NodeReceipt::ok("task-1", "req-1", "pong");
    let value = serde_json::to_value(&receipt).unwrap();
    assert_eq!(value["ok"], true);
    assert_eq!(value["code"], "OK");
    assert_eq!(value["next"], "none");
    assert_eq!(value["session"], "task-1");
    assert_eq!(value["request_id"], "req-1");
    assert_eq!(value["steps"], json!([]));
    assert_eq!(value["screen"]["width"], 0);
    assert_eq!(value["screen"]["elements_total"], 0);
    assert_eq!(value["notes"], json!([]));
    assert_eq!(value["meanwhile"], json!([]));
    assert_eq!(value["done"], json!([]));
    assert_eq!(value["text"], "pong");
    assert_eq!(value["replayed"], false);

    let replayed = receipt.as_replay();
    assert!(replayed.replayed);
    assert_eq!(serde_json::to_value(&replayed).unwrap()["replayed"], true);

    let err = NodeReceipt::err(
        "task-1",
        "req-1",
        "PROTOCOL_INCOMPATIBLE",
        NodeNext::FixCommand,
        "v2",
    );
    assert!(!err.ok);
    assert_eq!(err.next, NodeNext::FixCommand);
}

#[test]
fn node_canonical_json_is_key_order_independent() {
    let first = canonical_json(&json!({"b": 1, "a": {"d": 4, "c": 3}}));
    let second = canonical_json(&json!({"a": {"c": 3, "d": 4}, "b": 1}));
    assert_eq!(
        serde_json::to_string(&first).unwrap(),
        serde_json::to_string(&second).unwrap()
    );
}
