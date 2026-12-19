//! Node instruction service (NODE-PROTOCOL-DESIGN.md §2): parses the request
//! envelope, negotiates the version, dedups by `request_id`, drives the
//! per-session state machine, dispatches commands to an executor and returns
//! the structured receipt. Served on the loopback MCP listener (`/node`,
//! `/ready`); nothing here opens a new port or wakes the screen.

use contract::{
    NODE_PROTOCOL_VERSION, NodeArgs, NodeExecution, NodeNext, NodeReadyReport, NodeReceipt,
    NodeRequest, NodeSessionState, NodeStepReceipt, TaskEnvelope, sniff_envelope_fields,
    sniff_task_fields,
};
use domain::{NodeDedupDecision, NodeHealth, NodeIdempotencyStore, NodeSession, NodeSessionEvent};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::{
    collections::{HashMap, VecDeque},
    fs,
    io::Write,
    os::unix::fs::OpenOptionsExt,
    path::{Path, PathBuf},
    sync::Arc,
    time::SystemTime,
};

/// File name of the persistent executed-tasks table, stored next to
/// `shadow-antifreeze.json` under the daemon state base (Module 1 gap 2).
pub const EXECUTED_TASKS_FILE: &str = "shadow-executed-tasks.json";
/// Hard cap on retained executed tasks; the oldest entries are evicted first.
pub const MAX_EXECUTED_TASKS: usize = 1000;
/// Schema version of the persisted executed-tasks file.
const EXECUTED_TASKS_SCHEMA_VERSION: u32 = 1;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
struct ExecutedTaskRecord {
    task_id: String,
    completed_at_ms: u64,
    receipt: NodeReceipt,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
struct ExecutedTaskTableFile {
    schema_version: u32,
    tasks: Vec<ExecutedTaskRecord>,
}

/// Persistent idempotent dedup table (Module 1 gap 2): executed `task_id`s
/// and their receipts, kept in a 0600 JSON file next to
/// `shadow-antifreeze.json`. Adopted on daemon restart, so a retried task
/// replays its cached receipt instead of re-clicking or re-sending — even
/// across restarts. In-memory dedup still guards the 10-minute window
/// inside one process; this table is the durable layer under it.
pub struct ExecutedTaskTable {
    path: PathBuf,
    tasks: VecDeque<ExecutedTaskRecord>,
}

impl ExecutedTaskTable {
    /// Loads the table at `path`, adopting whatever a previous daemon run
    /// persisted. A missing or corrupt file starts empty — a corrupt table
    /// must never block the node from serving; the worst case is one task
    /// re-executing after its receipt was lost.
    pub fn load(path: PathBuf) -> Self {
        let tasks = fs::read(&path)
            .ok()
            .and_then(|bytes| serde_json::from_slice::<ExecutedTaskTableFile>(&bytes).ok())
            .filter(|file| file.schema_version == EXECUTED_TASKS_SCHEMA_VERSION)
            .map(|file| file.tasks)
            .unwrap_or_default();
        let mut table = Self {
            path,
            tasks: VecDeque::from(tasks),
        };
        while table.tasks.len() > MAX_EXECUTED_TASKS {
            table.tasks.pop_front();
        }
        table
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn len(&self) -> usize {
        self.tasks.len()
    }

    pub fn is_empty(&self) -> bool {
        self.tasks.is_empty()
    }

    /// The cached receipt for an already-executed `task_id`, if any.
    pub fn lookup(&self, task_id: &str) -> Option<NodeReceipt> {
        self.tasks
            .iter()
            .find(|record| record.task_id == task_id)
            .map(|record| record.receipt.clone())
    }

    /// Records a completed task and persists the table. Evicts the oldest
    /// entries past [`MAX_EXECUTED_TASKS`]. Persistence is best-effort: a
    /// failed write is logged and the in-memory record still stands for
    /// this process lifetime.
    pub fn record(&mut self, task_id: &str, receipt: NodeReceipt, completed_at_ms: u64) {
        if let Some(existing) = self
            .tasks
            .iter_mut()
            .find(|record| record.task_id == task_id)
        {
            existing.receipt = receipt;
            existing.completed_at_ms = completed_at_ms;
        } else {
            self.tasks.push_back(ExecutedTaskRecord {
                task_id: task_id.to_owned(),
                completed_at_ms,
                receipt,
            });
        }
        while self.tasks.len() > MAX_EXECUTED_TASKS {
            self.tasks.pop_front();
        }
        if let Err(error) = self.persist() {
            eprintln!("droidbridged: executed-tasks persist failed: {error}");
        }
    }

    /// Writes the table via a 0600 temp file + rename, so a crash mid-write
    /// can never leave a torn table behind; the directory is synced so the
    /// rename itself survives a reboot.
    fn persist(&self) -> Result<(), std::io::Error> {
        let file = ExecutedTaskTableFile {
            schema_version: EXECUTED_TASKS_SCHEMA_VERSION,
            tasks: self.tasks.iter().cloned().collect(),
        };
        let bytes = serde_json::to_vec(&file)
            .map_err(|error| std::io::Error::new(std::io::ErrorKind::InvalidData, error))?;
        if let Some(parent) = self.path.parent() {
            fs::create_dir_all(parent)?;
        }
        let temporary = self.path.with_extension("json.tmp");
        {
            let mut handle = fs::OpenOptions::new()
                .write(true)
                .create(true)
                .truncate(true)
                .mode(0o600)
                .open(&temporary)?;
            handle.write_all(&bytes)?;
            handle.sync_all()?;
        }
        fs::rename(&temporary, &self.path)?;
        if let Ok(dir) = fs::File::open(self.path.parent().unwrap_or(Path::new("."))) {
            let _ = dir.sync_all();
        }
        Ok(())
    }
}

fn session_state_str(state: NodeSessionState) -> &'static str {
    match state {
        NodeSessionState::Idle => "idle",
        NodeSessionState::Running => "running",
        NodeSessionState::AwaitingConfirm => "awaiting_confirm",
        NodeSessionState::Ask => "ask",
        NodeSessionState::PausedTakeover => "paused_takeover",
        NodeSessionState::Done => "done",
        NodeSessionState::Failed => "failed",
        NodeSessionState::Cancelled => "cancelled",
    }
}

/// Session control commands, handled by the service itself (they move the
/// session state machine); everything else goes to the [`NodeCommandExecutor`].
pub const NODE_SESSION_COMMANDS: [&str; 7] = [
    "session_status",
    "session_cancel",
    "session_takeover",
    "session_resume",
    "session_await_confirm",
    "session_ask",
    "session_confirm",
];

/// Executes one automation command. Implementations never deal with the
/// envelope, dedup or sessions — they only run `cmd` and report the outcome.
pub trait NodeCommandExecutor: Send + Sync {
    fn execute(&self, cmd: &str, args: &NodeArgs, timeout_ms: u64) -> NodeExecution;
}

/// Built-in executor: connectivity probe and echo only. Real automation
/// commands (`tap`, `type`, …) plug in here later; an unknown command is
/// refused without touching the device.
pub struct DefaultNodeExecutor;

impl NodeCommandExecutor for DefaultNodeExecutor {
    fn execute(&self, cmd: &str, args: &NodeArgs, _timeout_ms: u64) -> NodeExecution {
        match cmd {
            "ping" => {
                let mut execution = NodeExecution::ok("pong");
                execution.steps = vec![NodeStepReceipt::done(1, "ping")];
                execution.done = vec!["ping".to_owned()];
                execution
            }
            "echo" => {
                let args_json =
                    serde_json::to_string(&serde_json::to_value(args).unwrap_or(Value::Null))
                        .unwrap_or_default();
                let mut execution = NodeExecution::ok(format!("echo: {args_json}"));
                execution.steps = vec![NodeStepReceipt::done(1, "echo")];
                execution.done = vec!["echo".to_owned()];
                execution
            }
            _ => NodeExecution::err(
                "UNSUPPORTED",
                NodeNext::FixCommand,
                format!("unknown node command: {cmd}"),
            ),
        }
    }
}

pub fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(SystemTime::UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0)
}

/// Owns the idempotency store, the session machines and the health counters
/// for the node protocol. One instance serves the whole listener; it is
/// created once by the daemon so a token rotation or listener restart never
/// drops the dedup window.
pub struct NodeService {
    store: NodeIdempotencyStore,
    sessions: HashMap<String, NodeSession>,
    health: NodeHealth,
    executor: Arc<dyn NodeCommandExecutor>,
    /// Durable executed-tasks table (Module 1 gap 2). `None` keeps the
    /// in-memory-only behaviour (tests, listeners without a state base).
    task_table: Option<ExecutedTaskTable>,
}

impl NodeService {
    pub fn new(executor: Arc<dyn NodeCommandExecutor>) -> Self {
        let started_at_ms = now_ms();
        Self {
            store: NodeIdempotencyStore::default(),
            sessions: HashMap::new(),
            health: NodeHealth::new(started_at_ms),
            executor,
            task_table: None,
        }
    }

    pub fn with_default_executor() -> Self {
        Self::new(Arc::new(DefaultNodeExecutor))
    }

    /// Default executor plus the persistent executed-tasks table at `path`
    /// (adopted on daemon restart, `shadow-executed-tasks.json` under the
    /// state base). This is the constructor the daemon uses.
    pub fn with_persistent_tasks(path: PathBuf) -> Self {
        let mut service = Self::with_default_executor();
        service.task_table = Some(ExecutedTaskTable::load(path));
        service
    }

    pub fn session_state(&self, session: &str) -> Option<NodeSessionState> {
        self.sessions.get(session).map(NodeSession::state)
    }

    pub fn record_frozen(&mut self) {
        self.health.record_frozen();
    }

    pub fn record_degraded(&mut self) {
        self.health.record_degraded();
    }

    pub fn record_recovered(&mut self) {
        self.health.record_recovered();
    }

    /// Passive health ping: counters and session counts only — no wake-up,
    /// no screen read, no command execution.
    pub fn ready(&self) -> NodeReadyReport {
        self.ready_at(now_ms())
    }

    pub fn ready_at(&self, now_ms: u64) -> NodeReadyReport {
        self.health.report(
            self.sessions.len() as u64,
            self.sessions
                .values()
                .filter(|session| session.state() == NodeSessionState::Running)
                .count() as u64,
            now_ms,
        )
    }

    /// Parses one raw request body and answers with a receipt. HTTP is
    /// always 200 at the listener; the truth lives in the receipt.
    pub fn handle_bytes(&mut self, body: &[u8]) -> NodeReceipt {
        self.handle_bytes_at(body, now_ms())
    }

    pub fn handle_bytes_at(&mut self, body: &[u8], now_ms: u64) -> NodeReceipt {
        match serde_json::from_slice::<NodeRequest>(body) {
            Ok(request) => self.handle(request, now_ms),
            Err(error) => {
                let (session, request_id) = sniff_envelope_fields(body);
                NodeReceipt::err(
                    &session,
                    &request_id,
                    "INVALID_ARGUMENT",
                    NodeNext::FixCommand,
                    format!("node request could not be parsed: {error}"),
                )
            }
        }
    }

    /// Parses one raw task envelope body and answers with a receipt. HTTP is
    /// always 200 at the listener; the truth lives in the receipt.
    pub fn handle_task_bytes(&mut self, body: &[u8]) -> NodeReceipt {
        self.handle_task_bytes_at(body, now_ms())
    }

    pub fn handle_task_bytes_at(&mut self, body: &[u8], now_ms: u64) -> NodeReceipt {
        match serde_json::from_slice::<TaskEnvelope>(body) {
            Ok(envelope) => self.handle_task(envelope, now_ms),
            Err(error) => {
                let (task_id, target_node) = sniff_task_fields(body);
                NodeReceipt::err(
                    &target_node,
                    &task_id,
                    "INVALID_ARGUMENT",
                    NodeNext::FixCommand,
                    format!("task envelope could not be parsed: {error}"),
                )
            }
        }
    }

    /// Handles one task envelope (Module 1 gap 1): validates it, replays the
    /// cached receipt when the `task_id` already executed — from the durable
    /// table first, so a restart does not lose it — and otherwise maps it
    /// onto the existing `/node` request shape (`task_id` is the
    /// `request_id` dedup key) and executes it exactly once. The receipt is
    /// recorded in the durable table on completion, so a retry never
    /// re-clicks or re-sends.
    pub fn handle_task(&mut self, envelope: TaskEnvelope, now_ms: u64) -> NodeReceipt {
        let task_id = envelope.task_id.clone();
        let target_node = envelope.target_node.clone();
        if let Err(reason) = envelope.validate() {
            return NodeReceipt::err(
                &target_node,
                &task_id,
                "INVALID_ARGUMENT",
                NodeNext::FixCommand,
                reason,
            );
        }
        if let Some(table) = &self.task_table {
            if let Some(receipt) = table.lookup(&task_id) {
                return receipt.as_replay();
            }
        }
        let request = envelope.to_node_request();
        let receipt = self.handle(request, now_ms);
        // `IN_FLIGHT` only comes from a concurrent execution; this service
        // is synchronous behind one lock, so any other receipt is terminal
        // and safe to cache — including rejections, which replay the same
        // answer instead of re-executing.
        if receipt.code != "IN_FLIGHT" {
            if let Some(table) = self.task_table.as_mut() {
                table.record(&task_id, receipt.clone(), now_ms);
            }
        }
        receipt
    }

    pub fn handle(&mut self, request: NodeRequest, now_ms: u64) -> NodeReceipt {
        let session = request.session.clone();
        let request_id = request.request_id.clone();

        if request.protocol_version != NODE_PROTOCOL_VERSION {
            return NodeReceipt::err(
                &session,
                &request_id,
                "PROTOCOL_INCOMPATIBLE",
                NodeNext::FixCommand,
                format!(
                    "protocol_version {} is not supported; this node speaks version {NODE_PROTOCOL_VERSION}",
                    request.protocol_version
                ),
            );
        }
        if let Err(reason) = request.validate() {
            return NodeReceipt::err(
                &session,
                &request_id,
                "INVALID_ARGUMENT",
                NodeNext::FixCommand,
                reason,
            );
        }

        let args_value = serde_json::to_value(&request.args).unwrap_or(Value::Null);
        let payload_sha256 = domain::node_payload_sha256(
            &request.session,
            &request.request_id,
            &request.cmd,
            &args_value,
        );
        match self
            .store
            .decide_and_reserve(&request.request_id, &payload_sha256, now_ms)
        {
            Ok(NodeDedupDecision::Replay) => {
                if let Some(receipt) = self.store.replayed_receipt(&request.request_id) {
                    return receipt;
                }
                return NodeReceipt::err(
                    &session,
                    &request_id,
                    "INTERNAL_ERROR",
                    NodeNext::RetryLater,
                    "request_id was retained without a stored receipt",
                );
            }
            Ok(NodeDedupDecision::InFlight) => {
                return NodeReceipt::err(
                    &session,
                    &request_id,
                    "IN_FLIGHT",
                    NodeNext::RetryLater,
                    format!(
                        "request_id {request_id} is already executing; retry later with the same request_id"
                    ),
                );
            }
            Ok(NodeDedupDecision::Admit) => {}
            Err(error) => {
                let (code, next) = match error.code {
                    contract::ErrorCode::ResourceLimit => ("RESOURCE_LIMIT", NodeNext::RetryLater),
                    _ => ("INVALID_ARGUMENT", NodeNext::FixCommand),
                };
                return NodeReceipt::err(
                    &session,
                    &request_id,
                    code,
                    next,
                    error.reason.to_owned(),
                );
            }
        }

        let receipt = if NODE_SESSION_COMMANDS.contains(&request.cmd.as_str()) {
            self.execute_session_command(&request)
        } else {
            self.execute_command(&request)
        };
        // The reservation is settled even for rejections (busy/terminal/
        // unsupported): the same request_id replays the same answer inside
        // its window instead of re-executing.
        let _ = self
            .store
            .settle(&request.request_id, receipt.clone(), now_ms);
        receipt
    }

    fn execute_session_command(&mut self, request: &NodeRequest) -> NodeReceipt {
        let session_id = request.session.clone();
        let request_id = request.request_id.clone();
        if request.cmd == "session_status" {
            let state = self
                .sessions
                .get(&session_id)
                .map(NodeSession::state)
                .unwrap_or(NodeSessionState::Idle);
            let mut receipt = NodeReceipt::ok(
                &session_id,
                &request_id,
                format!("session {session_id} is {}", session_state_str(state)),
            );
            receipt.notes = vec![format!("session_state={}", session_state_str(state))];
            receipt.steps = vec![NodeStepReceipt::done(1, "session_status")];
            return receipt;
        }

        let session = self
            .sessions
            .entry(session_id.clone())
            .or_insert_with(NodeSession::new);
        if session.is_terminal() && request.cmd != "session_cancel" {
            return NodeReceipt::err(
                &session_id,
                &request_id,
                "SESSION_TERMINAL",
                NodeNext::FixCommand,
                format!(
                    "session {session_id} is {} and cannot change; start a new session",
                    session_state_str(session.state())
                ),
            );
        }
        let event = match request.cmd.as_str() {
            "session_cancel" => NodeSessionEvent::Cancel,
            "session_takeover" => NodeSessionEvent::Takeover,
            "session_resume" => NodeSessionEvent::Resume,
            "session_await_confirm" => NodeSessionEvent::AwaitConfirm,
            "session_ask" => NodeSessionEvent::Ask,
            "session_confirm" => NodeSessionEvent::Confirm,
            _ => unreachable!("session command list is checked by the caller"),
        };
        match session.apply(event) {
            Ok(state) => {
                let mut receipt = NodeReceipt::ok(
                    &session_id,
                    &request_id,
                    format!("session {session_id} is now {}", session_state_str(state)),
                );
                receipt.notes = vec![format!("session_state={}", session_state_str(state))];
                receipt.steps = vec![NodeStepReceipt::done(1, request.cmd.clone())];
                receipt
            }
            Err(error) => NodeReceipt::err(
                &session_id,
                &request_id,
                "INVALID_ARGUMENT",
                NodeNext::FixCommand,
                error.reason.to_owned(),
            ),
        }
    }

    fn execute_command(&mut self, request: &NodeRequest) -> NodeReceipt {
        let session_id = request.session.clone();
        let request_id = request.request_id.clone();
        let session = self
            .sessions
            .entry(session_id.clone())
            .or_insert_with(NodeSession::new);
        if session.is_terminal() {
            return NodeReceipt::err(
                &session_id,
                &request_id,
                "SESSION_TERMINAL",
                NodeNext::FixCommand,
                format!(
                    "session {session_id} is {} and cannot change; start a new session",
                    session_state_str(session.state())
                ),
            );
        }
        if session.state() != NodeSessionState::Idle {
            return NodeReceipt::err(
                &session_id,
                &request_id,
                "SESSION_BUSY",
                NodeNext::RetryLater,
                format!(
                    "session {session_id} is {}; wait for it to settle or take over first",
                    session_state_str(session.state())
                ),
            );
        }
        if let Err(error) = session.apply(NodeSessionEvent::Start) {
            return NodeReceipt::err(
                &session_id,
                &request_id,
                "INTERNAL_ERROR",
                NodeNext::RetryLater,
                error.reason.to_owned(),
            );
        }
        let timeout_ms = request.timeout_ms();
        let execution = self
            .executor
            .execute(&request.cmd, &request.args, timeout_ms);
        let event = if execution.ok {
            NodeSessionEvent::Complete
        } else {
            NodeSessionEvent::Fail
        };
        let session = self
            .sessions
            .get_mut(&session_id)
            .expect("session was created above");
        if let Err(error) = session.apply(event) {
            let mut receipt = NodeReceipt::err(
                &session_id,
                &request_id,
                "INTERNAL_ERROR",
                NodeNext::RetryLater,
                error.reason.to_owned(),
            );
            receipt.steps = execution.steps;
            return receipt;
        }
        execution.into_receipt(&session_id, &request_id)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use contract::{NodeExecution, PageSummary, ReportKind};
    use serde_json::json;

    /// Test executor: `ui_plan`/`system_query`/`lsp_fast_call` succeed, and
    /// the goal string selects the graded-report outcomes, so the receipt
    /// wiring can be tested without a device.
    struct GradingExecutor;

    impl NodeCommandExecutor for GradingExecutor {
        fn execute(&self, cmd: &str, args: &NodeArgs, _timeout_ms: u64) -> NodeExecution {
            let goal = args
                .rest
                .get("goal")
                .and_then(|value| value.as_str())
                .unwrap_or("");
            match cmd {
                "ui_plan" if goal == "deadlock" => NodeExecution::deadlock(
                    PageSummary::new(
                        Some("com.example/.MainActivity".to_owned()),
                        Some("com.example".to_owned()),
                        "visible text",
                    ),
                    "no progress after 3 retries",
                ),
                "ui_plan" if goal == "key" => {
                    NodeExecution::key_breaker("key pool exhausted")
                }
                "ui_plan" | "system_query" | "lsp_fast_call" => {
                    NodeExecution::ok("task done")
                }
                _ => NodeExecution::err(
                    "UNSUPPORTED",
                    NodeNext::FixCommand,
                    format!("unknown node command: {cmd}"),
                ),
            }
        }
    }

    fn task_body(task_id: &str, goal: &str) -> Vec<u8> {
        serde_json::to_vec(&json!({
            "task_id": task_id,
            "target_node": "spare",
            "action_type": "ui_plan",
            "goal": goal,
        }))
        .unwrap()
    }

    fn temp_dir(name: &str) -> PathBuf {
        let dir = std::env::temp_dir()
            .join(format!("droidbridge-{name}-{}", std::process::id()));
        let _ = fs::create_dir_all(&dir);
        dir
    }

    #[test]
    fn task_executes_once_and_replays_from_the_durable_table_across_restarts() {
        let dir = temp_dir("tasks-replay");
        let path = dir.join(EXECUTED_TASKS_FILE);
        let task_id = "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b";
        {
            let mut service =
                NodeService::new(Arc::new(GradingExecutor));
            // Swap in the durable table the way the daemon does.
            service.task_table = Some(ExecutedTaskTable::load(path.clone()));
            let first = service.handle_task_bytes_at(&task_body(task_id, "do it"), 1_000);
            assert!(first.ok);
            assert_eq!(first.text, "task done");
            assert!(!first.replayed);
            assert_eq!(first.report_kind, ReportKind::Completed);

            // Same task_id, same content: cached receipt, never re-executed.
            let replay = service.handle_task_bytes_at(&task_body(task_id, "do it"), 2_000);
            assert!(replay.ok);
            assert!(replay.replayed);
            assert_eq!(replay.text, "task done");
        }
        // A new service on the same path adopts the table: the retry after a
        // daemon restart still replays instead of re-clicking.
        let mut restarted = NodeService::new(Arc::new(GradingExecutor));
        restarted.task_table = Some(ExecutedTaskTable::load(path.clone()));
        let after_restart =
            restarted.handle_task_bytes_at(&task_body(task_id, "do it"), 3_000);
        assert!(after_restart.ok);
        assert!(after_restart.replayed);
        assert_eq!(after_restart.text, "task done");
        {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(
                fs::metadata(&path).unwrap().permissions().mode() & 0o777,
                0o600
            );
        }
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn two_tasks_to_the_same_node_do_not_block_each_other() {
        let mut service = NodeService::new(Arc::new(GradingExecutor));
        let first = service.handle_task_bytes_at(
            &task_body("9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b", "one"),
            1_000,
        );
        assert!(first.ok);
        let second = service.handle_task_bytes_at(
            &task_body("aaaaaaaa-4b5e-4c8d-9a0b-1c2d3e4f5a6b", "two"),
            2_000,
        );
        assert!(second.ok);
        assert_eq!(second.text, "task done");
    }

    #[test]
    fn task_rejects_a_non_uuid_task_id_and_unknown_action_type() {
        let mut service = NodeService::new(Arc::new(GradingExecutor));
        let bad_id = service.handle_task_bytes_at(
            &serde_json::to_vec(&json!({
                "task_id": "req-9f31c2",
                "target_node": "spare",
                "action_type": "ui_plan",
                "goal": "x",
            }))
            .unwrap(),
            1_000,
        );
        assert!(!bad_id.ok);
        assert_eq!(bad_id.code, "INVALID_ARGUMENT");
        assert_eq!(bad_id.request_id, "req-9f31c2");

        let bad_action = service.handle_task_bytes_at(
            &serde_json::to_vec(&json!({
                "task_id": "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b",
                "target_node": "spare",
                "action_type": "screenshot_video",
                "goal": "x",
            }))
            .unwrap(),
            2_000,
        );
        assert!(!bad_action.ok);
        assert_eq!(bad_action.code, "INVALID_ARGUMENT");
    }

    #[test]
    fn graded_report_kinds_flow_through_task_receipts_and_replay() {
        let dir = temp_dir("tasks-graded");
        let path = dir.join(EXECUTED_TASKS_FILE);
        let mut service = NodeService::new(Arc::new(GradingExecutor));
        service.task_table = Some(ExecutedTaskTable::load(path.clone()));

        let deadlock = service.handle_task_bytes_at(
            &task_body("9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b", "deadlock"),
            1_000,
        );
        assert!(!deadlock.ok);
        assert_eq!(deadlock.code, "DEADLOCK");
        assert_eq!(deadlock.report_kind, ReportKind::Deadlock);
        let summary = deadlock.page_summary.as_ref().unwrap();
        assert_eq!(summary.package.as_deref(), Some("com.example"));
        assert_eq!(summary.text_snippet, "visible text");

        // The deadlock report itself replays with its kind intact.
        let replay = service.handle_task_bytes_at(
            &task_body("9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b", "deadlock"),
            2_000,
        );
        assert!(replay.replayed);
        assert_eq!(replay.report_kind, ReportKind::Deadlock);
        assert_eq!(replay.code, "DEADLOCK");

        let breaker = service.handle_task_bytes_at(
            &task_body("aaaaaaaa-4b5e-4c8d-9a0b-1c2d3e4f5a6b", "key"),
            3_000,
        );
        assert!(!breaker.ok);
        assert_eq!(breaker.code, "KEY_BREAKER");
        assert_eq!(breaker.report_kind, ReportKind::KeyBreaker);
        assert!(breaker.page_summary.is_none());
        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn executed_task_table_round_trips_and_evicts_the_oldest() {
        let dir = temp_dir("tasks-table");
        let path = dir.join(EXECUTED_TASKS_FILE);
        let mut table = ExecutedTaskTable::load(path.clone());
        assert!(table.is_empty());
        table.record(
            "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b",
            NodeReceipt::ok("spare", "9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b", "done"),
            1_000,
        );
        let reloaded = ExecutedTaskTable::load(path.clone());
        assert_eq!(reloaded.len(), 1);
        let receipt = reloaded
            .lookup("9f31c2a1-4b5e-4c8d-9a0b-1c2d3e4f5a6b")
            .unwrap();
        assert_eq!(receipt.text, "done");
        assert!(!receipt.replayed);

        // A corrupt file starts empty instead of blocking the node.
        fs::write(&path, b"{not json").unwrap();
        assert!(ExecutedTaskTable::load(path.clone()).is_empty());

        // Loading a file over the cap keeps only the newest entries.
        let overfull = ExecutedTaskTableFile {
            schema_version: EXECUTED_TASKS_SCHEMA_VERSION,
            tasks: (0..MAX_EXECUTED_TASKS + 2)
                .map(|n| ExecutedTaskRecord {
                    task_id: format!("task-{n:04}"),
                    completed_at_ms: n as u64,
                    receipt: NodeReceipt::ok("spare", &format!("task-{n:04}"), "done"),
                })
                .collect(),
        };
        fs::write(&path, serde_json::to_vec(&overfull).unwrap()).unwrap();
        let capped = ExecutedTaskTable::load(path.clone());
        assert_eq!(capped.len(), MAX_EXECUTED_TASKS);
        assert!(capped.lookup("task-0000").is_none());
        assert!(capped.lookup("task-0001").is_none());
        assert!(capped.lookup("task-0002").is_some());
        let _ = fs::remove_dir_all(&dir);
    }
}
