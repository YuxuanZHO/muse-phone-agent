//! Node instruction protocol (NODE-PROTOCOL-DESIGN.md §2): the request envelope,
//! structured receipt and session states spoken on the loopback control surface.
//! This crate only defines the wire shapes; the state machine lives in `domain`
//! and execution/dedup wiring in `runtime`.

use crate::string_enum;
use schemars::JsonSchema;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::collections::BTreeMap;

/// The only node protocol version this node speaks. A request carrying any
/// other version is rejected with a readable `PROTOCOL_INCOMPATIBLE` receipt,
/// never executed.
pub const NODE_PROTOCOL_VERSION: u32 = 1;
/// Idempotency window: the same `request_id` executes once within this window
/// (NODE-PROTOCOL-DESIGN.md §2.4).
pub const NODE_IDEMPOTENCY_WINDOW_MS: u64 = 600_000;
/// Default per-step wait when the caller does not set `timeout_ms`.
pub const NODE_DEFAULT_TIMEOUT_MS: u64 = 17_000;
/// Largest `timeout_ms` a caller may ask for.
pub const NODE_MAX_TIMEOUT_MS: u64 = 120_000;
/// Largest node-request body the listener reads.
pub const NODE_BODY_LIMIT_BYTES: usize = 1_048_576;
/// Default `timeout_ms` for a task envelope (Module 1 gap 1): a whole
/// `ui_plan` observe→plan→act→verify loop, not one step.
pub const NODE_TASK_DEFAULT_TIMEOUT_MS: u64 = 30_000;
/// Retry-deadlock threshold for the `ui_plan` loop: this many consecutive
/// no-progress steps report `deadlock` instead of retrying forever.
pub const UI_PLAN_MAX_RETRIES: u32 = 3;
/// Longest visible-text snippet attached to a deadlock report.
pub const PAGE_SUMMARY_TEXT_LIMIT: usize = 500;

string_enum!(NodeNext { Look=>"look", FixCommand=>"fix_command", AskUser=>"ask_user", UserOnPhone=>"user_on_phone", RetryLater=>"retry_later", None=>"none" });
string_enum!(NodeSessionState { Idle=>"idle", Running=>"running", AwaitingConfirm=>"awaiting_confirm", Ask=>"ask", PausedTakeover=>"paused_takeover", Done=>"done", Failed=>"failed", Cancelled=>"cancelled" });
string_enum!(NodeHealthStatus { Ready=>"ready", Degraded=>"degraded", Frozen=>"frozen", Unavailable=>"unavailable" });
// Task envelope vocab (Module 1 gap 1): TaskActionType is what a task asks
// the node to do — unknown values are rejected at deserialization, never
// executed. TaskPriority is P0/P1/P2 with P1 the default. ReportKind is the
// graded reporting for a `ui_plan` loop (Module 1 gap 3):
// completed/deadlock/key_breaker — the node reports back only on final
// completion, on retry-deadlock, or on a Key circuit-breaker trigger, never
// a progress stream.
string_enum!(TaskActionType { UiPlan=>"ui_plan", LspFastCall=>"lsp_fast_call", SystemQuery=>"system_query" });
string_enum!(TaskPriority { P0=>"P0", P1=>"P1", P2=>"P2" });
string_enum!(ReportKind { Completed=>"completed", Deadlock=>"deadlock", KeyBreaker=>"key_breaker" });

impl Default for TaskPriority {
    fn default() -> Self {
        Self::P1
    }
}

impl Default for ReportKind {
    fn default() -> Self {
        Self::Completed
    }
}

impl TaskActionType {
    /// The `cmd` this action type maps to on the existing `/node` control
    /// plane.
    pub const fn as_cmd(&self) -> &'static str {
        match self {
            Self::UiPlan => "ui_plan",
            Self::LspFastCall => "lsp_fast_call",
            Self::SystemQuery => "system_query",
        }
    }
}

/// The page a deadlocked `ui_plan` loop was stuck on, attached to the
/// `deadlock` report so the controller can decide without asking the node
/// for another screenshot.
#[derive(Clone, Debug, Default, JsonSchema, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PageSummary {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub top_window: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub package: Option<String>,
    #[serde(default)]
    pub text_snippet: String,
}

impl PageSummary {
    /// Builds a summary, truncating the visible-text snippet to
    /// [`PAGE_SUMMARY_TEXT_LIMIT`] characters.
    pub fn new(
        top_window: Option<String>,
        package: Option<String>,
        text_snippet: impl Into<String>,
    ) -> Self {
        let text: String = text_snippet.into().chars().take(PAGE_SUMMARY_TEXT_LIMIT).collect();
        Self {
            top_window,
            package,
            text_snippet: text,
        }
    }
}

/// One node task (Module 1 gap 1): the cloud-facing envelope accepted on
/// `POST /task`. `task_id` is the global idempotency key — it maps straight
/// onto the existing `request_id` dedup key, so a retried task replays its
/// first receipt instead of re-clicking or re-sending.
#[derive(Clone, Debug, JsonSchema, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct TaskEnvelope {
    pub task_id: String,
    pub target_node: String,
    pub action_type: TaskActionType,
    pub goal: Value,
    #[serde(default = "default_task_timeout_ms")]
    pub timeout_ms: u64,
    #[serde(default)]
    pub priority: TaskPriority,
}

fn default_task_timeout_ms() -> u64 {
    NODE_TASK_DEFAULT_TIMEOUT_MS
}

impl TaskEnvelope {
    /// Human-readable validation. `task_id` must parse as a UUID;
    /// `action_type`/`priority` are already rejected at deserialization when
    /// unknown, so this only checks the value-bearing fields.
    pub fn validate(&self) -> Result<(), String> {
        if uuid::Uuid::parse_str(&self.task_id).is_err() {
            return Err("task_id must be a UUID".to_owned());
        }
        if self.target_node.is_empty() || self.target_node.len() > 128 {
            return Err("target_node must be 1-128 characters".to_owned());
        }
        let goal_empty = match &self.goal {
            Value::Null => true,
            Value::String(text) => text.trim().is_empty(),
            Value::Array(items) => items.is_empty(),
            Value::Object(map) => map.is_empty(),
            _ => false,
        };
        if goal_empty {
            return Err("goal must not be empty".to_owned());
        }
        if self.timeout_ms == 0 {
            return Err("timeout_ms must be greater than 0".to_owned());
        }
        if self.timeout_ms > NODE_MAX_TIMEOUT_MS {
            return Err(format!(
                "timeout_ms must be at most {NODE_MAX_TIMEOUT_MS}"
            ));
        }
        Ok(())
    }

    /// Maps the envelope onto the existing `/node` request shape:
    /// `task_id` becomes the `request_id` dedup key, and also the session —
    /// each task owns its session, so the session state machine records that
    /// task's own terminal state and a later task to the same node is never
    /// blocked by an earlier task's `DONE`. `target_node` is carried in
    /// `args` for routing/logging; the daemon only serves its own node, so
    /// a task addressed elsewhere is refused by the caller, not here.
    pub fn to_node_request(&self) -> NodeRequest {
        let mut rest = BTreeMap::new();
        rest.insert(
            "task_id".to_owned(),
            Value::String(self.task_id.clone()),
        );
        rest.insert(
            "target_node".to_owned(),
            Value::String(self.target_node.clone()),
        );
        rest.insert(
            "action_type".to_owned(),
            Value::String(match self.action_type {
                TaskActionType::UiPlan => "ui_plan".to_owned(),
                TaskActionType::LspFastCall => "lsp_fast_call".to_owned(),
                TaskActionType::SystemQuery => "system_query".to_owned(),
            }),
        );
        rest.insert(
            "priority".to_owned(),
            Value::String(match self.priority {
                TaskPriority::P0 => "P0".to_owned(),
                TaskPriority::P1 => "P1".to_owned(),
                TaskPriority::P2 => "P2".to_owned(),
            }),
        );
        rest.insert("goal".to_owned(), self.goal.clone());
        NodeRequest {
            protocol_version: NODE_PROTOCOL_VERSION,
            session: self.task_id.clone(),
            request_id: self.task_id.clone(),
            cmd: self.action_type.as_cmd().to_owned(),
            args: NodeArgs {
                timeout_ms: Some(self.timeout_ms),
                rest,
            },
        }
    }
}

/// Command arguments: `timeout_ms` is the only first-class field; every other
/// key is command-specific and carried verbatim.
#[derive(Clone, Debug, Default, JsonSchema, PartialEq, Serialize, Deserialize)]
pub struct NodeArgs {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub timeout_ms: Option<u64>,
    #[serde(flatten)]
    pub rest: BTreeMap<String, Value>,
}

/// One node instruction. `protocol_version` is a plain `u32` (not the
/// `ProtocolVersion` newtype) so a mismatched version can be parsed and then
/// rejected with a readable receipt instead of failing deserialization.
#[derive(Clone, Debug, JsonSchema, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NodeRequest {
    pub protocol_version: u32,
    pub session: String,
    pub request_id: String,
    pub cmd: String,
    #[serde(default)]
    pub args: NodeArgs,
}

impl NodeRequest {
    /// Human-readable validation of the envelope fields (not the version,
    /// which the service rejects separately as `PROTOCOL_INCOMPATIBLE`).
    pub fn validate(&self) -> Result<(), String> {
        if self.session.is_empty() || self.session.len() > 128 {
            return Err("session must be 1-128 characters".to_owned());
        }
        if self.request_id.is_empty() || self.request_id.len() > 128 {
            return Err("request_id must be 1-128 characters".to_owned());
        }
        if self.request_id.bytes().any(|b| b.is_ascii_control()) {
            return Err("request_id must not contain control characters".to_owned());
        }
        if self.cmd.is_empty() || self.cmd.len() > 64 {
            return Err("cmd must be 1-64 characters".to_owned());
        }
        match self.args.timeout_ms {
            Some(0) => return Err("args.timeout_ms must be greater than 0".to_owned()),
            Some(timeout) if timeout > NODE_MAX_TIMEOUT_MS => {
                return Err(format!(
                    "args.timeout_ms must be at most {NODE_MAX_TIMEOUT_MS}"
                ));
            }
            _ => {}
        }
        Ok(())
    }

    pub fn timeout_ms(&self) -> u64 {
        self.args.timeout_ms.unwrap_or(NODE_DEFAULT_TIMEOUT_MS)
    }
}

/// One executed step inside a receipt. Step-specific fields (for example the
/// `x`/`y` of a tap) ride in `extra` so the shape stays closed for readers
/// that only need `n`/`step`/`status`/`code`.
#[derive(Clone, Debug, Default, JsonSchema, PartialEq, Serialize, Deserialize)]
pub struct NodeStepReceipt {
    pub n: u32,
    pub step: String,
    pub status: String,
    pub code: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub changed: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub detail: Option<String>,
    #[serde(flatten)]
    pub extra: BTreeMap<String, Value>,
}

impl NodeStepReceipt {
    pub fn done(n: u32, step: impl Into<String>) -> Self {
        Self {
            n,
            step: step.into(),
            status: "done".to_owned(),
            code: "OK".to_owned(),
            changed: None,
            detail: None,
            extra: BTreeMap::new(),
        }
    }

    pub fn failed(n: u32, step: impl Into<String>, code: impl Into<String>) -> Self {
        Self {
            n,
            step: step.into(),
            status: "failed".to_owned(),
            code: code.into(),
            changed: None,
            detail: None,
            extra: BTreeMap::new(),
        }
    }
}

/// The screen observed while (or after) executing. `image` is a reference,
/// never raw pixels; `elements` carries the control-tree nodes the step saw.
#[derive(Clone, Debug, Default, JsonSchema, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NodeScreen {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub app: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub activity: Option<String>,
    #[serde(default)]
    pub width: u32,
    #[serde(default)]
    pub height: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub image: Option<String>,
    #[serde(default)]
    pub elements: Vec<Value>,
    #[serde(default)]
    pub elements_total: u64,
}

/// The structured receipt every node call returns (NODE-PROTOCOL-DESIGN.md
/// §2.3). HTTP is always 200; the truth lives in `ok`/`code`/`next`.
#[derive(Clone, Debug, JsonSchema, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NodeReceipt {
    pub ok: bool,
    pub code: String,
    pub next: NodeNext,
    pub session: String,
    pub request_id: String,
    #[serde(default)]
    pub steps: Vec<NodeStepReceipt>,
    #[serde(default)]
    pub screen: NodeScreen,
    #[serde(default)]
    pub notes: Vec<String>,
    #[serde(default)]
    pub meanwhile: Vec<String>,
    #[serde(default)]
    pub done: Vec<String>,
    #[serde(default)]
    pub text: String,
    /// True only when this receipt is a replay of an earlier execution of the
    /// same `request_id` (NODE-PROTOCOL-DESIGN.md §2.4).
    #[serde(default)]
    pub replayed: bool,
    /// Graded report kind (Module 1 gap 3): `completed` for a final result,
    /// `deadlock` when the `ui_plan` loop gave up after
    /// [`UI_PLAN_MAX_RETRIES`] no-progress retries, `key_breaker` when the
    /// Key circuit-breaker fired. The node sends nothing in between.
    #[serde(default)]
    pub report_kind: ReportKind,
    /// Present on a `deadlock` report: the page the loop was stuck on.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub page_summary: Option<PageSummary>,
}

impl NodeReceipt {
    pub fn ok(session: &str, request_id: &str, text: impl Into<String>) -> Self {
        Self {
            ok: true,
            code: "OK".to_owned(),
            next: NodeNext::None,
            session: session.to_owned(),
            request_id: request_id.to_owned(),
            steps: Vec::new(),
            screen: NodeScreen::default(),
            notes: Vec::new(),
            meanwhile: Vec::new(),
            done: Vec::new(),
            text: text.into(),
            replayed: false,
            report_kind: ReportKind::Completed,
            page_summary: None,
        }
    }

    pub fn err(
        session: &str,
        request_id: &str,
        code: impl Into<String>,
        next: NodeNext,
        text: impl Into<String>,
    ) -> Self {
        Self {
            ok: false,
            code: code.into(),
            next,
            session: session.to_owned(),
            request_id: request_id.to_owned(),
            steps: Vec::new(),
            screen: NodeScreen::default(),
            notes: Vec::new(),
            meanwhile: Vec::new(),
            done: Vec::new(),
            text: text.into(),
            replayed: false,
            report_kind: ReportKind::Completed,
            page_summary: None,
        }
    }

    /// Marks a stored receipt as a replay without changing anything else.
    pub fn as_replay(mut self) -> Self {
        self.replayed = true;
        self
    }
}

/// What a command executor returns; the service wraps it in a [`NodeReceipt`]
/// with the envelope fields. Executors never see `session`/`request_id`
/// handling, dedup or the session state machine.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct NodeExecution {
    pub ok: bool,
    pub code: String,
    pub next: NodeNext,
    #[serde(default)]
    pub steps: Vec<NodeStepReceipt>,
    #[serde(default)]
    pub screen: NodeScreen,
    #[serde(default)]
    pub notes: Vec<String>,
    #[serde(default)]
    pub meanwhile: Vec<String>,
    #[serde(default)]
    pub done: Vec<String>,
    #[serde(default)]
    pub text: String,
    /// Graded report kind (Module 1 gap 3); see [`NodeReceipt::report_kind`].
    #[serde(default)]
    pub report_kind: ReportKind,
    /// Present on a `deadlock` report: the page the loop was stuck on.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub page_summary: Option<PageSummary>,
}

impl NodeExecution {
    pub fn ok(text: impl Into<String>) -> Self {
        Self {
            ok: true,
            code: "OK".to_owned(),
            next: NodeNext::None,
            steps: Vec::new(),
            screen: NodeScreen::default(),
            notes: Vec::new(),
            meanwhile: Vec::new(),
            done: Vec::new(),
            text: text.into(),
            report_kind: ReportKind::Completed,
            page_summary: None,
        }
    }

    pub fn err(code: impl Into<String>, next: NodeNext, text: impl Into<String>) -> Self {
        Self {
            ok: false,
            code: code.into(),
            next,
            steps: Vec::new(),
            screen: NodeScreen::default(),
            notes: Vec::new(),
            meanwhile: Vec::new(),
            done: Vec::new(),
            text: text.into(),
            report_kind: ReportKind::Completed,
            page_summary: None,
        }
    }

    /// A `ui_plan` loop that gave up after [`UI_PLAN_MAX_RETRIES`]
    /// no-progress retries: failed, `next` is `retry_later`, and the page
    /// it was stuck on rides along so the controller can decide.
    pub fn deadlock(summary: PageSummary, text: impl Into<String>) -> Self {
        Self {
            ok: false,
            code: "DEADLOCK".to_owned(),
            next: NodeNext::RetryLater,
            steps: Vec::new(),
            screen: NodeScreen::default(),
            notes: Vec::new(),
            meanwhile: Vec::new(),
            done: Vec::new(),
            text: text.into(),
            report_kind: ReportKind::Deadlock,
            page_summary: Some(summary),
        }
    }

    /// A Key circuit-breaker trigger: failed, `next` is `retry_later`, no
    /// page summary (the failure is upstream of the screen).
    pub fn key_breaker(text: impl Into<String>) -> Self {
        Self {
            ok: false,
            code: "KEY_BREAKER".to_owned(),
            next: NodeNext::RetryLater,
            steps: Vec::new(),
            screen: NodeScreen::default(),
            notes: Vec::new(),
            meanwhile: Vec::new(),
            done: Vec::new(),
            text: text.into(),
            report_kind: ReportKind::KeyBreaker,
            page_summary: None,
        }
    }

    pub fn into_receipt(self, session: &str, request_id: &str) -> NodeReceipt {
        NodeReceipt {
            ok: self.ok,
            code: self.code,
            next: self.next,
            session: session.to_owned(),
            request_id: request_id.to_owned(),
            steps: self.steps,
            screen: self.screen,
            notes: self.notes,
            meanwhile: self.meanwhile,
            done: self.done,
            text: self.text,
            replayed: false,
            report_kind: self.report_kind,
            page_summary: self.page_summary,
        }
    }
}

/// Passive health report for `GET /ready`: counters only, no wake-up and no
/// screen read. `ready` is false while frozen or degraded.
#[derive(Clone, Debug, JsonSchema, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct NodeReadyReport {
    pub ready: bool,
    pub status: NodeHealthStatus,
    pub frozen_count: u64,
    pub degraded_count: u64,
    pub sessions_total: u64,
    pub sessions_running: u64,
    pub uptime_ms: u64,
}

/// Leniently pulls `task_id`/`target_node` out of a body that failed to parse
/// as a [`TaskEnvelope`], so the error receipt can still echo them.
pub fn sniff_task_fields(body: &[u8]) -> (String, String) {
    let value: Value = match serde_json::from_slice(body) {
        Ok(value) => value,
        Err(_) => return (String::new(), String::new()),
    };
    let task_id = value
        .get("task_id")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_owned();
    let target_node = value
        .get("target_node")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_owned();
    (task_id, target_node)
}

/// Leniently pulls `session`/`request_id` out of a body that failed to parse
/// as a [`NodeRequest`], so the error receipt can still echo them.
pub fn sniff_envelope_fields(body: &[u8]) -> (String, String) {
    let value: Value = match serde_json::from_slice(body) {
        Ok(value) => value,
        Err(_) => return (String::new(), String::new()),
    };
    let session = value
        .get("session")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_owned();
    let request_id = value
        .get("request_id")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .to_owned();
    (session, request_id)
}

/// Canonical JSON for idempotency hashing: object keys sorted recursively so
/// the same request hashes the same way regardless of key order.
pub fn canonical_json(value: &Value) -> Value {
    match value {
        Value::Object(object) => {
            let sorted: Map<String, Value> = object
                .iter()
                .map(|(key, value)| (key.clone(), canonical_json(value)))
                .collect();
            Value::Object(sorted)
        }
        Value::Array(values) => Value::Array(values.iter().map(canonical_json).collect()),
        scalar => scalar.clone(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn envelope() -> TaskEnvelope {
        TaskEnvelope {
            task_id: "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b".to_owned(),
            target_node: "spare".to_owned(),
            action_type: TaskActionType::UiPlan,
            goal: json!("open QQ and send a message to Yu"),
            timeout_ms: NODE_TASK_DEFAULT_TIMEOUT_MS,
            priority: TaskPriority::P1,
        }
    }

    #[test]
    fn task_envelope_validates_and_maps_onto_the_node_request() {
        let envelope = envelope();
        assert!(envelope.validate().is_ok());
        let request = envelope.to_node_request();
        assert_eq!(request.protocol_version, NODE_PROTOCOL_VERSION);
        // task_id is the dedup key: it becomes request_id.
        assert_eq!(request.request_id, envelope.task_id);
        // Each task owns its session, named after its task_id, so a later
        // task to the same node is never blocked by an earlier DONE.
        assert_eq!(request.session, envelope.task_id);
        assert_eq!(request.cmd, "ui_plan");
        assert_eq!(request.timeout_ms(), NODE_TASK_DEFAULT_TIMEOUT_MS);
        assert_eq!(
            request.args.rest.get("goal"),
            Some(&json!("open QQ and send a message to Yu"))
        );
        assert_eq!(request.args.rest.get("priority"), Some(&json!("P1")));
    }

    #[test]
    fn task_envelope_defaults_timeout_and_priority_when_omitted() {
        let envelope: TaskEnvelope = serde_json::from_value(json!({
            "task_id": "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b",
            "target_node": "host",
            "action_type": "system_query",
            "goal": {"query": "battery"},
        }))
        .unwrap();
        assert_eq!(envelope.timeout_ms, NODE_TASK_DEFAULT_TIMEOUT_MS);
        assert_eq!(envelope.priority, TaskPriority::P1);
        assert!(envelope.validate().is_ok());
    }

    #[test]
    fn task_envelope_rejects_a_non_uuid_task_id() {
        let mut envelope = envelope();
        envelope.task_id = "req-9f31c2".to_owned();
        assert_eq!(
            envelope.validate().unwrap_err(),
            "task_id must be a UUID"
        );
    }

    #[test]
    fn task_envelope_rejects_unknown_action_type_and_priority() {
        let bad_action: Result<TaskEnvelope, _> = serde_json::from_value(json!({
            "task_id": "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b",
            "target_node": "spare",
            "action_type": "screenshot_video",
            "goal": "x",
        }));
        assert!(bad_action.is_err());
        let bad_priority: Result<TaskEnvelope, _> = serde_json::from_value(json!({
            "task_id": "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b",
            "target_node": "spare",
            "action_type": "ui_plan",
            "goal": "x",
            "priority": "P9",
        }));
        assert!(bad_priority.is_err());
    }

    #[test]
    fn task_envelope_rejects_empty_goal_and_bad_timeout() {
        let mut envelope = envelope();
        envelope.goal = Value::Null;
        assert!(envelope.validate().is_err());
        envelope.goal = json!("");
        assert!(envelope.validate().is_err());
        envelope.goal = json!("do it");
        envelope.timeout_ms = 0;
        assert!(envelope.validate().is_err());
        envelope.timeout_ms = NODE_MAX_TIMEOUT_MS + 1;
        assert!(envelope.validate().is_err());
    }

    #[test]
    fn page_summary_truncates_the_text_snippet() {
        let long = "x".repeat(PAGE_SUMMARY_TEXT_LIMIT + 100);
        let summary = PageSummary::new(
            Some("com.tencent.mobileqq/.activity.ChatActivity".to_owned()),
            Some("com.tencent.mobileqq".to_owned()),
            long,
        );
        assert_eq!(summary.text_snippet.chars().count(), PAGE_SUMMARY_TEXT_LIMIT);
    }

    #[test]
    fn graded_report_kinds_round_trip_through_the_receipt() {
        let deadlock = NodeExecution::deadlock(
            PageSummary::new(None, Some("com.tencent.mobileqq".to_owned()), "chat list"),
            "no progress after 3 retries",
        )
        .into_receipt("spare", "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b");
        assert!(!deadlock.ok);
        assert_eq!(deadlock.code, "DEADLOCK");
        assert_eq!(deadlock.report_kind, ReportKind::Deadlock);
        assert_eq!(
            deadlock.page_summary.as_ref().unwrap().package.as_deref(),
            Some("com.tencent.mobileqq")
        );
        let json = serde_json::to_value(&deadlock).unwrap();
        assert_eq!(json["report_kind"], "deadlock");
        let back: NodeReceipt = serde_json::from_value(json).unwrap();
        assert_eq!(back, deadlock);

        let breaker = NodeExecution::key_breaker("key pool exhausted")
            .into_receipt("spare", "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b");
        assert_eq!(breaker.report_kind, ReportKind::KeyBreaker);
        assert_eq!(breaker.code, "KEY_BREAKER");
        assert!(breaker.page_summary.is_none());

        let done = NodeReceipt::ok("spare", "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b", "done");
        assert_eq!(done.report_kind, ReportKind::Completed);
    }
}
