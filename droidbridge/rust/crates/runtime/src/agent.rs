//! On-device agent (`agent` mother tool): a local observe-decide-act loop.
//!
//! The loop runs on the phone: it observes through this device's own loopback MCP
//! (visual.observe, preferring UI-tree text and OCR blocks; a screenshot is sent to
//! the model only when both are empty), asks the owner's model pool for one JSON
//! action at a time, and executes it through the same MCP. Muse delegates and
//! supervises via delegate/status/log/stop; step and wall-clock budgets bound every
//! run. Safe writes/commands inside sdcard/workspace run automatically;
//! irreversible actions (delete/move/send/pay, writes outside those roots)
//! pause for confirmation unless explicitly allowed.
//!
//! Configuration lives in the daemon state directory (root-only): `agent-config.json`
//! ({enabled, base_url, model}), `agent-api-key` (the pool key, written from the app
//! settings, chmod 600, never logged or returned), and the existing `mcp.json` token
//! for the loopback MCP. `AGENT_STATE_DIR` overrides the directory for tests.

use contract::{
    AgentCall, AgentDelegateInput, AgentDelegateResult, AgentLogResult, AgentStatusResult,
    AgentStopResult, AgentToolInfo, AgentToolsResult, AgentTrustDevice, AgentTrustResult,
    AgentWishInfo, AgentWishResult, ErrorCode,
    True,
};
use std::sync::atomic::{AtomicU64, Ordering};
use domain::DomainError;
use serde_json::{Value, json};
use std::{
    path::PathBuf,
    sync::{Mutex, OnceLock},
    time::{Duration, Instant},
};

const DEFAULT_BASE_URL: &str = "https://work.h.kesally.ren";
const DEFAULT_MODEL: &str = "glm-5.3-flash";
const MCP_PORT: u16 = 8766;
const LOG_LIMIT: usize = 500;
const IRREVERSIBLE_KEYWORDS: [&str; 16] = [
    "发送", "支付", "付款", "转账", "删除", "购买", "下单", "发布", "send", "pay", "delete",
    "purchase", "transfer", "post", "submit", "confirm payment",
];

#[derive(Clone, Default)]
struct AgentState {
    state: String, // idle|running|awaiting_confirmation|done|failed|stopped
    task: Option<String>,
    step: u32,
    max_steps: u32,
    summary: Option<String>,
    log: Vec<String>,
    stop_requested: bool,
}

fn shared() -> &'static Mutex<AgentState> {
    static STATE: OnceLock<Mutex<AgentState>> = OnceLock::new();
    STATE.get_or_init(|| {
        Mutex::new(AgentState {
            state: "idle".to_owned(),
            ..Default::default()
        })
    })
}

fn log_line(line: String) {
    if let Ok(mut state) = shared().lock() {
        state.log.push(line);
        if state.log.len() > LOG_LIMIT {
            let excess = state.log.len() - LOG_LIMIT;
            state.log.drain(..excess);
        }
    }
    // Persist best-effort so the log survives a daemon restart; never contains keys.
    let path = state_dir().join("agent.log");
    if let Ok(mut file) = std::fs::OpenOptions::new()
        .create(true)
        .append(true)
        .open(&path)
    {
        use std::io::Write;
        let _ = writeln!(file, "{}", state_log_tail());
    }
}

static TOKENS_USED: AtomicU64 = AtomicU64::new(0);

pub fn tokens_used_total() -> u64 {
    TOKENS_USED.load(Ordering::Relaxed)
}

/// Rough pool-credit estimate: ~0.08 credits per 1k tokens for the default flash
/// model (relative units only; the pool's exact billing unit is unknown).
pub fn credits_for_tokens(tokens: u64) -> f64 {
    (tokens as f64 / 1000.0) * 0.08
}

pub fn log_line_pub(line: String) {
    log_line(line);
}

fn state_log_tail() -> String {
    shared()
        .lock()
        .ok()
        .and_then(|state| state.log.last().cloned())
        .unwrap_or_default()
}

fn state_dir() -> PathBuf {
    std::env::var_os("AGENT_STATE_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("/data/adb/droidbridge/muse-phone-agent"))
}

struct AgentConfig {
    enabled: bool,
    base_url: String,
    model: String,
    api_key: Option<String>,
    mcp_token: Option<String>,
}

fn load_config() -> AgentConfig {
    let dir = state_dir();
    let mut config = AgentConfig {
        enabled: false,
        base_url: DEFAULT_BASE_URL.to_owned(),
        model: DEFAULT_MODEL.to_owned(),
        api_key: None,
        mcp_token: None,
    };
    if let Ok(text) = std::fs::read_to_string(dir.join("agent-config.json")) {
        if let Ok(value) = serde_json::from_str::<Value>(&text) {
            config.enabled = value
                .get("enabled")
                .and_then(Value::as_bool)
                .unwrap_or(false);
            if let Some(base) = value.get("base_url").and_then(Value::as_str) {
                if base.starts_with("https://") {
                    config.base_url = base.trim_end_matches('/').to_owned();
                }
            }
            if let Some(model) = value.get("model").and_then(Value::as_str) {
                if !model.is_empty() {
                    config.model = model.to_owned();
                }
            }
        }
    }
    if let Ok(key) = std::fs::read_to_string(dir.join("agent-api-key")) {
        let key = key.trim().to_owned();
        if !key.is_empty() {
            config.api_key = Some(key);
        }
    }
    if let Ok(text) = std::fs::read_to_string(dir.join("mcp.json")) {
        if let Ok(value) = serde_json::from_str::<Value>(&text) {
            config.mcp_token = value
                .get("token")
                .and_then(Value::as_str)
                .map(ToOwned::to_owned);
        }
    }
    config
}

pub async fn handle_agent_public(call: AgentCall) -> Result<Value, DomainError> {
    match call {
        AgentCall::Delegate(input) => delegate(input),
        AgentCall::Status(_) => {
            let config = load_config();
            let state = shared()
                .lock()
                .map_err(|_| DomainError::new(ErrorCode::InternalError, "agent state lock"))?;
            to_value(&AgentStatusResult {
                state: state.state.clone(),
                task: state.task.clone(),
                step: state.step,
                max_steps: state.max_steps,
                summary: state.summary.clone(),
                model: Some(config.model),
                configured: config.enabled && config.api_key.is_some(),
            })
        }
        AgentCall::Log(input) => {
            let state = shared()
                .lock()
                .map_err(|_| DomainError::new(ErrorCode::InternalError, "agent state lock"))?;
            let limit = input.limit as usize;
            let start = state.log.len().saturating_sub(limit);
            to_value(&AgentLogResult {
                lines: state.log[start..].to_vec(),
            })
        }
        AgentCall::Tools(input) => {
            let config = load_config();
            let client = reqwest::Client::builder()
                .timeout(Duration::from_secs(30))
                .tls_backend_preconfigured(crate::network_tls_client_config().as_ref().clone())
                .build()
                .map_err(|_| DomainError::new(ErrorCode::InternalError, "http client"))?;
            let (all, unreachable) =
                crate::mcp_client::discover_all(&client, config.mcp_token.as_deref()).await;
            let total = all.len() as u32;
            let selected = crate::mcp_client::select_for_task(
                &all,
                input.task.as_deref().unwrap_or_default(),
                input.limit as usize,
            );
            to_value(&AgentToolsResult {
                tools: selected
                    .into_iter()
                    .map(|tool| AgentToolInfo {
                        server: tool.server,
                        name: tool.name,
                        description: tool.description,
                        read_only: tool.read_only,
                    })
                    .collect(),
                total_discovered: total,
                unreachable_servers: unreachable,
            })
        }
        AgentCall::Wish(input) => {
            crate::wish::init();
            let mut message: Option<String> = None;
            match input.operation.as_str() {
                "create" => {
                    let text = input.text.clone().unwrap_or_default();
                    match crate::wish::create_wish(&text) {
                        Ok(wish) => {
                            message = Some(if wish.needs_confirmation {
                                format!(
                                    "愿望已创建（{}），涉及不可逆动作，首次执行前需 confirm",
                                    wish.schedule_label()
                                )
                            } else {
                                format!("愿望已创建：{}", wish.schedule_label())
                            });
                        }
                        Err(error) => {
                            let mut domain = DomainError::invalid("wish rejected");
                            domain.peer_reason = Some(error);
                            return Err(domain);
                        }
                    }
                }
                "list" => {}
                "delete" => {
                    let id = input.wish_id.clone().unwrap_or_default();
                    message = Some(if crate::wish::delete_wish(&id) {
                        "愿望已删除".into()
                    } else {
                        "愿望不存在".into()
                    });
                }
                "confirm" => {
                    let id = input.wish_id.clone().unwrap_or_default();
                    message = Some(if crate::wish::confirm_wish(&id) {
                        "已确认，愿望将按计划执行".into()
                    } else {
                        "愿望不存在".into()
                    });
                }
                "run_now" => {
                    let id = input.wish_id.clone().unwrap_or_default();
                    match crate::wish::run_wish_now(&id) {
                        Ok(()) => message = Some("愿望开始执行".into()),
                        Err(error) => {
                            let mut domain = DomainError::invalid("wish rejected");
                            domain.peer_reason = Some(error);
                            return Err(domain);
                        }
                    }
                }
                other => {
                    let mut domain = DomainError::invalid("unknown wish operation");
                    domain.peer_reason = Some(other.to_owned());
                    return Err(domain);
                }
            }
            to_value(&AgentWishResult {
                wishes: crate::wish::list_wishes()
                    .into_iter()
                    .map(|wish| AgentWishInfo {
                        schedule: wish.schedule_label(),
                        id: wish.id,
                        text: wish.text,
                        next_run_epoch: if wish.enabled && !wish.needs_confirmation {
                            wish.next_run_epoch
                        } else {
                            None
                        },
                        enabled: wish.enabled,
                        needs_confirmation: wish.needs_confirmation,
                        last_status: wish.last_status,
                        last_summary: wish.last_summary,
                        credits_used: wish.credits_used,
                    })
                    .collect(),
                message,
            })
        }
        AgentCall::Trust(input) => {
            match crate::trust::apply(
                &input.operation,
                input.device.as_deref(),
                input.role.as_deref(),
            ) {
                Ok((state, message)) => to_value(&AgentTrustResult {
                    role: state.role,
                    frozen: state.frozen,
                    devices: state
                        .devices
                        .into_iter()
                        .map(|d| AgentTrustDevice {
                            name: d.name,
                            role: d.role,
                            approved: d.approved,
                        })
                        .collect(),
                    message: Some(message),
                }),
                Err(error) => {
                    let mut domain = DomainError::invalid("trust rejected");
                    domain.peer_reason = Some(error);
                    Err(domain)
                }
            }
        }
        AgentCall::Stop(_) => {
            let mut state = shared()
                .lock()
                .map_err(|_| DomainError::new(ErrorCode::InternalError, "agent state lock"))?;
            let was_running = state.state == "running" || state.state == "awaiting_confirmation";
            state.stop_requested = true;
            if state.state == "awaiting_confirmation" {
                state.state = "stopped".to_owned();
            }
            to_value(&AgentStopResult {
                stopped: was_running,
                state: state.state.clone(),
            })
        }
    }
}

fn delegate(input: AgentDelegateInput) -> Result<Value, DomainError> {
    if crate::trust::is_frozen() {
        return Err(DomainError::new(
            ErrorCode::CapabilityUnavailable,
            "command channels are frozen by the owner; unfreeze via agent.trust",
        ));
    }
    if input.task.trim().is_empty() || input.task.len() > 4096 {
        return Err(DomainError::invalid("agent task is empty or too long"));
    }
    let config = load_config();
    if !config.enabled {
        return Err(DomainError::new(
            ErrorCode::CapabilityUnavailable,
            "on-device agent is disabled; enable it in the app settings",
        ));
    }
    if config.api_key.is_none() {
        return Err(DomainError::new(
            ErrorCode::CapabilityUnavailable,
            "on-device agent has no API key; paste one in the app settings",
        ));
    }
    {
        let mut state = shared()
            .lock()
            .map_err(|_| DomainError::new(ErrorCode::InternalError, "agent state lock"))?;
        if state.state == "running" {
            return Err(DomainError::new(
                ErrorCode::AlreadyExists,
                "on-device agent is already running a task",
            ));
        }
        state.state = "running".to_owned();
        state.task = Some(input.task.clone());
        state.step = 0;
        state.max_steps = input.max_steps;
        state.summary = None;
        state.stop_requested = false;
    }
    log_line(format!("delegate: {}", input.task));
    let result = AgentDelegateResult {
        accepted: True,
        task: input.task.clone(),
        max_steps: input.max_steps,
    };
    // Own thread + runtime so the wish scheduler (plain std thread) can delegate too.
    std::thread::spawn(move || {
        if let Ok(runtime) = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
        {
            runtime.block_on(run_loop(input, config));
        }
    });
    to_value(&result)
}

fn to_value<T: serde::Serialize>(value: &T) -> Result<Value, DomainError> {
    serde_json::to_value(value)
        .map_err(|_| DomainError::new(ErrorCode::InternalError, "agent result encoding failed"))
}

fn finish(state_name: &str, summary: String) {
    log_line(format!("{state_name}: {summary}"));
    if let Ok(mut state) = shared().lock() {
        state.state = state_name.to_owned();
        state.summary = Some(summary);
    }
}

fn stop_requested() -> bool {
    shared()
        .lock()
        .map(|state| state.stop_requested)
        .unwrap_or(true)
}

/// One loopback MCP tools/call; returns the structured result value.
async fn mcp_call(
    client: &reqwest::Client,
    token: &str,
    tool: &str,
    action: &str,
    input: Value,
) -> Result<Value, String> {
    let body = json!({
        "jsonrpc": "2.0",
        "id": 1,
        "method": "tools/call",
        "params": {"name": tool, "arguments": {"action": action, "input": input}},
    });
    let response = client
        .post(format!("http://127.0.0.1:{MCP_PORT}/mcp"))
        .header("Authorization", format!("Bearer {token}"))
        .header("MCP-Protocol-Version", "2025-06-18")
        .json(&body)
        .send()
        .await
        .map_err(|error| format!("mcp call failed: {error}"))?;
    let value: Value = response
        .json()
        .await
        .map_err(|error| format!("mcp reply unreadable: {error}"))?;
    if let Some(error) = value.get("error") {
        return Err(format!("mcp error: {error}"));
    }
    let result = value.get("result").cloned().unwrap_or(Value::Null);
    if result.get("isError").and_then(Value::as_bool) == Some(true) {
        return Err(format!("mcp tool error: {result}"));
    }
    if let Some(structured) = result.get("structuredContent") {
        return Ok(structured.clone());
    }
    // Fall back to the first text content block parsed as JSON.
    if let Some(text) = result
        .get("content")
        .and_then(Value::as_array)
        .and_then(|items| items.first())
        .and_then(|item| item.get("text"))
        .and_then(Value::as_str)
    {
        if let Ok(parsed) = serde_json::from_str::<Value>(text) {
            return Ok(parsed);
        }
        return Ok(json!({"text": text}));
    }
    Ok(result)
}

/// Screenshot image content (base64) from an observe result, when present.
fn observe_image(result: &Value) -> Option<String> {
    result
        .get("content")
        .and_then(Value::as_array)
        .and_then(|items| {
            items.iter().find_map(|item| {
                if item.get("type").and_then(Value::as_str) == Some("image") {
                    item.get("data").and_then(Value::as_str).map(ToOwned::to_owned)
                } else {
                    None
                }
            })
        })
}

/// Compact screen description for the model: tree text first, OCR blocks second.
fn describe_screen(observed: &Value) -> (String, bool) {
    let mut lines = Vec::new();
    if let Some(nodes) = observed.get("nodes").and_then(Value::as_array) {
        for node in nodes {
            let text = node
                .get("text")
                .and_then(Value::as_str)
                .filter(|text| !text.is_empty())
                .or_else(|| {
                    node.get("content_description")
                        .and_then(Value::as_str)
                        .filter(|text| !text.is_empty())
                });
            if let Some(text) = text {
                let bounds = node.get("bounds");
                let center = bounds.map(|b| {
                    let l = b.get("left").and_then(Value::as_i64).unwrap_or(0);
                    let t = b.get("top").and_then(Value::as_i64).unwrap_or(0);
                    let r = b.get("right").and_then(Value::as_i64).unwrap_or(0);
                    let bo = b.get("bottom").and_then(Value::as_i64).unwrap_or(0);
                    format!(" @({},{})", (l + r) / 2, (t + bo) / 2)
                });
                lines.push(format!("- {text}{}", center.unwrap_or_default()));
            }
        }
    }
    let mut ocr_lines = Vec::new();
    if let Some(blocks) = observed.get("ocr_blocks").and_then(Value::as_array) {
        for block in blocks {
            if let Some(text) = block.get("text").and_then(Value::as_str) {
                let b = block.get("bounds");
                let center = b.map(|b| {
                    let l = b.get("left").and_then(Value::as_i64).unwrap_or(0);
                    let t = b.get("top").and_then(Value::as_i64).unwrap_or(0);
                    let r = b.get("right").and_then(Value::as_i64).unwrap_or(0);
                    let bo = b.get("bottom").and_then(Value::as_i64).unwrap_or(0);
                    format!(" @({},{})", (l + r) / 2, (t + bo) / 2)
                });
                ocr_lines.push(format!("- {text}{}", center.unwrap_or_default()));
            }
        }
    }
    let display = observed.get("display");
    let size = display
        .map(|d| {
            format!(
                "{}x{}",
                d.get("width").and_then(Value::as_u64).unwrap_or(0),
                d.get("height").and_then(Value::as_u64).unwrap_or(0)
            )
        })
        .unwrap_or_default();
    let foreground = observed
        .get("foreground")
        .and_then(|f| f.get("package"))
        .and_then(Value::as_str)
        .unwrap_or("unknown");
    let has_text = !lines.is_empty() || !ocr_lines.is_empty();
    let mut description = format!("Display {size}, foreground package: {foreground}\n");
    if !lines.is_empty() {
        description.push_str("UI tree text (tap coordinates are centers):\n");
        description.push_str(&lines.join("\n"));
        description.push('\n');
    }
    if !ocr_lines.is_empty() {
        description.push_str("OCR text blocks:\n");
        description.push_str(&ocr_lines.join("\n"));
        description.push('\n');
    }
    if !has_text {
        description.push_str("(no readable text; screenshot attached)\n");
    }
    (description, has_text)
}

async fn ask_model(
    client: &reqwest::Client,
    config: &AgentConfig,
    messages: &[Value],
) -> Result<String, String> {
    let api_key = config.api_key.as_deref().unwrap_or_default();
    let body = json!({
        "model": config.model,
        "messages": messages,
        "max_tokens": 2000,
        "temperature": 0.2,
    });
    let response = client
        .post(format!("{}/v1/chat/completions", config.base_url))
        .header("Authorization", format!("Bearer {api_key}"))
        .json(&body)
        .send()
        .await
        .map_err(|error| format!("model call failed: {error}"))?;
    let status = response.status();
    let value: Value = response
        .json()
        .await
        .map_err(|error| format!("model reply unreadable: {error}"))?;
    if !status.is_success() {
        return Err(format!("model call HTTP {status}"));
    }
    if let Some(total) = value
        .pointer("/usage/total_tokens")
        .and_then(Value::as_u64)
    {
        TOKENS_USED.fetch_add(total, Ordering::Relaxed);
    }
    value
        .pointer("/choices/0/message/content")
        .and_then(Value::as_str)
        .map(ToOwned::to_owned)
        .filter(|content| !content.trim().is_empty())
        .ok_or_else(|| "model returned empty content".to_owned())
}

/// Extracts the first JSON object from a model reply (tolerates code fences/prose).
fn parse_action(reply: &str) -> Option<Value> {
    let start = reply.find('{')?;
    let end = reply.rfind('}')?;
    if end <= start {
        return None;
    }
    serde_json::from_str(&reply[start..=end]).ok()
}

fn contains_irreversible_keyword(text: &str) -> bool {
    let haystack = text.to_lowercase();
    IRREVERSIBLE_KEYWORDS
        .iter()
        .any(|keyword| haystack.contains(&keyword.to_lowercase()))
}

/// Screen-action gate. Typing text and launching an app are reversible (the
/// following tap on 发送/支付 is what gets gated), so only tap/swipe/key are
/// keyword-checked, and only on their label — never on typed content, which
/// made creating a .txt containing e.g. "delete" pause for confirmation.
fn is_irreversible(action: &Value) -> bool {
    match action.get("action").and_then(Value::as_str).unwrap_or_default() {
        "tap" | "swipe" | "key" => ["label", "reason"]
            .iter()
            .filter_map(|field| action.get(field).and_then(Value::as_str))
            .any(contains_irreversible_keyword),
        _ => false,
    }
}

// ---- Tool permission gate -------------------------------------------------
// Previously every non-read-only mother tool paused as awaiting_confirmation,
// so a delegated "create a .txt" could never write a file or run a command.
// The gate is now per action + arguments: safe writes/commands confined to
// the sdcard/workspace roots run automatically; delete/move, send/pay/post,
// network fetch, writes outside those roots and unknown commands still pause
// (unless the delegate call set allow_irreversible=true). File *content* is
// never keyword-scanned.

#[derive(Debug, PartialEq, Eq)]
enum Gate {
    Allow,
    Confirm(String),
}

fn confirm(reason: impl Into<String>) -> Gate {
    Gate::Confirm(reason.into())
}

/// Lexically normalize an absolute path (resolve `.`/`..` without touching
/// the filesystem, so a not-yet-created file still checks correctly).
fn normalize_abs(path: &str) -> Option<String> {
    if !path.starts_with('/') || path.contains('\0') || path.contains('\n') {
        return None;
    }
    let mut parts: Vec<&str> = Vec::new();
    for part in path.split('/') {
        match part {
            "" | "." => {}
            ".." => {
                parts.pop()?;
            }
            other => parts.push(other),
        }
    }
    Some(format!("/{}", parts.join("/")))
}

/// Roots the local agent may read/write without confirmation: shared storage
/// (incl. /sdcard/Muse工作区), the agent workspace subdir, and scratch tmp.
/// Deliberately NOT the agent state dir itself (it holds the API key/token).
fn is_safe_path(path: &str) -> bool {
    let Some(normalized) = normalize_abs(path) else {
        return false;
    };
    if normalized.starts_with("/sdcard/")
        || normalized.starts_with("/storage/self/primary/")
        || normalized.starts_with("/data/adb/droidbridge/muse-phone-agent/workspace/")
        || normalized.starts_with("/data/local/tmp/")
    {
        return true;
    }
    // /storage/emulated/<user>/...
    if let Some(rest) = normalized.strip_prefix("/storage/emulated/") {
        if let Some((user, tail)) = rest.split_once('/') {
            return !user.is_empty()
                && user.chars().all(|c| c.is_ascii_digit())
                && !tail.is_empty();
        }
    }
    false
}

/// Extract a filesystem path from a FileTarget ({type:"path",value}) or a
/// plain string / {path:...} the model may emit. content_uri is not safe.
fn target_path(value: Option<&Value>) -> Option<String> {
    let value = value?;
    if let Some(text) = value.as_str() {
        return Some(text.to_owned());
    }
    if let Some(kind) = value.get("type").and_then(Value::as_str) {
        if kind != "path" {
            return None;
        }
    }
    value
        .get("value")
        .or_else(|| value.get("path"))
        .and_then(Value::as_str)
        .map(ToOwned::to_owned)
}

fn safe_target(value: Option<&Value>) -> bool {
    target_path(value).is_some_and(|path| is_safe_path(&path))
}

fn filesystem_gate(action: &str, input: &Value) -> Gate {
    let overwrite = input.get("overwrite").and_then(Value::as_bool) == Some(true);
    match action {
        // Reads are confined too: the model pool is external, so reading
        // e.g. the agent API key / MCP token must never auto-run.
        "inspect" | "read" => {
            if input.get("data_ref").is_some() || safe_target(input.get("target")) {
                Gate::Allow
            } else {
                confirm("filesystem read outside sdcard/workspace")
            }
        }
        "write" => {
            if safe_target(input.get("target")) {
                Gate::Allow
            } else {
                confirm("filesystem write outside sdcard/workspace")
            }
        }
        "manage" => match input.get("operation").and_then(Value::as_str).unwrap_or_default() {
            "mkdir" if safe_target(input.get("target")) => Gate::Allow,
            "copy"
                if !overwrite
                    && safe_target(input.get("source"))
                    && safe_target(input.get("destination")) =>
            {
                Gate::Allow
            }
            // delete and move (delete+create) stay irreversible.
            other => confirm(format!("filesystem manage {other} needs confirmation")),
        },
        "archive" => match input.get("operation").and_then(Value::as_str).unwrap_or_default() {
            "list" if safe_target(input.get("target")) => Gate::Allow,
            "extract"
                if !overwrite
                    && safe_target(input.get("target"))
                    && safe_target(input.get("destination")) =>
            {
                Gate::Allow
            }
            "create"
                if !overwrite
                    && safe_target(input.get("destination"))
                    && input
                        .get("sources")
                        .and_then(Value::as_array)
                        .is_some_and(|sources| {
                            !sources.is_empty()
                                && sources.iter().all(|source| safe_target(Some(source)))
                        }) =>
            {
                Gate::Allow
            }
            other => confirm(format!("filesystem archive {other} needs confirmation")),
        },
        // download fetches an arbitrary URL: network action, keep gated.
        other => confirm(format!("filesystem {other} needs confirmation")),
    }
}

/// Split a shell command into segments on ; && || | and newlines, honoring
/// single/double quotes. Returns None on an unterminated quote.
fn split_segments(command: &str) -> Option<Vec<String>> {
    let mut segments = Vec::new();
    let mut current = String::new();
    let mut chars = command.chars().peekable();
    let mut quote: Option<char> = None;
    while let Some(c) = chars.next() {
        match quote {
            Some(q) => {
                current.push(c);
                if c == q {
                    quote = None;
                } else if c == '\\' && q == '"' {
                    if let Some(next) = chars.next() {
                        current.push(next);
                    }
                }
            }
            None => match c {
                '\'' | '"' => {
                    quote = Some(c);
                    current.push(c);
                }
                ';' | '\n' => {
                    segments.push(std::mem::take(&mut current));
                }
                '&' | '|' => {
                    if chars.peek() == Some(&c) {
                        chars.next();
                        segments.push(std::mem::take(&mut current));
                    } else if c == '|' {
                        segments.push(std::mem::take(&mut current));
                    } else {
                        // Lone & = backgrounding; keep it so the gate rejects it.
                        current.push(c);
                    }
                }
                _ => current.push(c),
            },
        }
    }
    if quote.is_some() {
        return None;
    }
    segments.push(current);
    Some(segments.into_iter().filter(|s| !s.trim().is_empty()).collect())
}

/// Tokenize one segment; redirection operators become their own tokens even
/// when attached (echo hi>/sdcard/a.txt, 2>/dev/null).
fn tokenize(segment: &str) -> Vec<String> {
    let mut tokens = Vec::new();
    let mut current = String::new();
    let mut chars = segment.chars().peekable();
    let mut quote: Option<char> = None;
    while let Some(c) = chars.next() {
        match quote {
            Some(q) => {
                if c == q {
                    quote = None;
                } else if c == '\\' && q == '"' {
                    if let Some(next) = chars.next() {
                        current.push(next);
                    }
                } else {
                    current.push(c);
                }
            }
            None => match c {
                '\'' | '"' => quote = Some(c),
                c if c.is_whitespace() => {
                    if !current.is_empty() {
                        tokens.push(std::mem::take(&mut current));
                    }
                }
                '>' | '<' => {
                    // Fold a preceding fd digit (2>) into the operator.
                    let fd = if current.chars().all(|d| d.is_ascii_digit()) && !current.is_empty()
                    {
                        std::mem::take(&mut current)
                    } else {
                        if !current.is_empty() {
                            tokens.push(std::mem::take(&mut current));
                        }
                        String::new()
                    };
                    let mut op = format!("{fd}{c}");
                    if chars.peek() == Some(&c) {
                        op.push(chars.next().unwrap());
                    }
                    tokens.push(op);
                }
                _ => current.push(c),
            },
        }
    }
    if !current.is_empty() {
        tokens.push(current);
    }
    tokens
}

const SAFE_COMMANDS: [&str; 35] = [
    // read / info
    "ls", "cat", "head", "tail", "wc", "grep", "egrep", "fgrep", "find", "stat", "du", "df",
    "id", "date", "echo", "printf", "pwd", "whoami", "uname", "getprop", "basename", "dirname",
    "realpath", "readlink", "file", "md5sum", "sha256sum", "sort", "uniq", "cut", "tr", "test",
    "[", "true", "false",
];
const SAFE_WRITE_COMMANDS: [&str; 6] = ["mkdir", "touch", "cp", "tee", "chmod", "cd"];

fn resolve_in_cwd(path: &str, cwd: Option<&str>) -> Option<String> {
    if path.starts_with('/') {
        normalize_abs(path)
    } else {
        normalize_abs(&format!("{}/{path}", cwd?))
    }
}

/// A path argument is safe when it resolves inside the safe roots (relative
/// paths only with a safe cwd), or is /dev/null.
fn safe_path_arg(path: &str, cwd: Option<&str>) -> bool {
    if path == "/dev/null" {
        return true;
    }
    // The roots themselves are listable (ls /sdcard); writing to a root
    // directory fails in the shell/filesystem layer, and filesystem.write
    // still requires a path strictly inside a root via is_safe_path.
    resolve_in_cwd(path, cwd).is_some_and(|resolved| {
        is_safe_path(&resolved)
            || matches!(
                resolved.as_str(),
                "/sdcard"
                    | "/storage/self/primary"
                    | "/data/adb/droidbridge/muse-phone-agent/workspace"
                    | "/data/local/tmp"
            )
            || resolved
                .strip_prefix("/storage/emulated/")
                .is_some_and(|user| {
                    !user.is_empty() && user.chars().all(|c| c.is_ascii_digit())
                })
    })
}

fn command_gate(command: &str, cwd: Option<&str>) -> Gate {
    if command.trim().is_empty() || command.len() > 8192 {
        return confirm("empty or oversized command");
    }
    // Command/process substitution can smuggle anything past the allowlist.
    if command.contains("$(") || command.contains('`') || command.contains("<(")
        || command.contains(">(")
    {
        return confirm("command substitution needs confirmation");
    }
    let Some(segments) = split_segments(command) else {
        return confirm("unparseable command");
    };
    if segments.is_empty() {
        return confirm("empty command");
    }
    let mut effective_cwd: Option<String> = cwd.map(ToOwned::to_owned);
    if let Some(dir) = &effective_cwd {
        if !is_safe_path(dir) && dir != "/sdcard" {
            return confirm("command cwd outside sdcard/workspace");
        }
    }
    for segment in &segments {
        let tokens = tokenize(segment);
        // Skip leading VAR=value assignments; the real command follows.
        let mut index = 0;
        while index < tokens.len()
            && tokens[index].contains('=')
            && !tokens[index].starts_with('=')
            && tokens[index]
                .split('=')
                .next()
                .is_some_and(|name| {
                    !name.is_empty()
                        && name.chars().all(|c| c.is_ascii_alphanumeric() || c == '_')
                })
        {
            index += 1;
        }
        let Some(head) = tokens.get(index) else {
            continue;
        };
        if head.contains('&') {
            return confirm("background command needs confirmation");
        }
        let base = head.rsplit('/').next().unwrap_or(head);
        if head.contains('/')
            && !["/system/bin/", "/system/xbin/", "/bin/", "/usr/bin/"]
                .iter()
                .any(|prefix| head.starts_with(prefix))
        {
            return confirm(format!("command {head} needs confirmation"));
        }
        let is_write = SAFE_WRITE_COMMANDS.contains(&base);
        if !is_write && !SAFE_COMMANDS.contains(&base) && base != "sed" {
            // rm/mv/dd/curl/am/input/pm/sh/su/... all land here.
            return confirm(format!("command {base} needs confirmation"));
        }
        let args = &tokens[index + 1..];
        // Redirections: target must be a safe path (or /dev/null).
        let mut plain_args: Vec<&String> = Vec::new();
        let mut i = 0;
        while i < args.len() {
            let arg = &args[i];
            if arg.ends_with('>') || arg.ends_with('<') {
                let Some(target) = args.get(i + 1) else {
                    return confirm("redirection without target");
                };
                if !safe_path_arg(target, effective_cwd.as_deref()) {
                    return confirm("redirection outside sdcard/workspace");
                }
                i += 2;
            } else if arg.contains('&') {
                return confirm("background command needs confirmation");
            } else {
                plain_args.push(arg);
                i += 1;
            }
        }
        // Any absolute path mentioned must stay inside the safe roots
        // (covers cat /data/.../agent-api-key and KEY=/data/... forms).
        for arg in &plain_args {
            let candidate = arg.rsplit('=').next().unwrap_or(arg);
            if candidate.starts_with('/') && !safe_path_arg(candidate, effective_cwd.as_deref()) {
                return confirm(format!("path {candidate} outside sdcard/workspace"));
            }
        }
        let path_args: Vec<&String> = plain_args
            .iter()
            .filter(|arg| !arg.starts_with('-'))
            .copied()
            .collect();
        match base {
            "echo" | "printf" | "id" | "date" | "pwd" | "whoami" | "uname" | "df" | "true"
            | "false" | "test" | "[" | "getprop" | "basename" | "dirname" => {}
            "cd" => {
                let Some(dir) = path_args.first() else {
                    return confirm("cd without a safe directory");
                };
                match resolve_in_cwd(dir, effective_cwd.as_deref()) {
                    Some(resolved) if is_safe_path(&resolved) || resolved == "/sdcard" => {
                        effective_cwd = Some(resolved);
                    }
                    _ => return confirm("cd outside sdcard/workspace"),
                }
            }
            "mkdir" | "touch" | "tee" => {
                if path_args.is_empty()
                    || !path_args
                        .iter()
                        .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm(format!("{base} target outside sdcard/workspace"));
                }
            }
            "cp" => {
                if plain_args.iter().any(|arg| {
                    *arg == "-f" || *arg == "--force" || (arg.starts_with('-') && arg.contains('f'))
                }) {
                    return confirm("cp --force (overwrite) needs confirmation");
                }
                if path_args.len() < 2
                    || !path_args
                        .iter()
                        .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm("cp source/destination outside sdcard/workspace");
                }
            }
            "chmod" => {
                // Mode argument first, then safe paths only.
                if path_args.len() < 2
                    || !path_args[1..]
                        .iter()
                        .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm("chmod target outside sdcard/workspace");
                }
            }
            "sed" => {
                // In-place edit only on safe files; script itself is arg 1.
                let in_place = plain_args
                    .iter()
                    .any(|arg| arg.starts_with("-i") || *arg == "--in-place");
                let files = &path_args[1.min(path_args.len())..];
                if files.is_empty()
                    || !files
                        .iter()
                        .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm("sed file outside sdcard/workspace");
                }
                let _ = in_place;
            }
            "find" => {
                if plain_args.iter().any(|arg| {
                    matches!(
                        arg.as_str(),
                        "-delete" | "-exec" | "-execdir" | "-ok" | "-okdir" | "-fprint"
                    )
                }) {
                    return confirm("find with delete/exec needs confirmation");
                }
                if !path_args
                    .iter()
                    .filter(|arg| arg.starts_with('/') || arg.contains('/'))
                    .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm("find path outside sdcard/workspace");
                }
            }
            "sort" => {
                if plain_args.iter().any(|arg| arg.starts_with("-o")) {
                    return confirm("sort -o (write) needs confirmation");
                }
                if !path_args
                    .iter()
                    .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm("sort file outside sdcard/workspace");
                }
            }
            // Remaining read commands: file args must resolve inside roots.
            // grep's first plain arg is the pattern, not a path.
            "grep" | "egrep" | "fgrep" => {
                let files = &path_args[1.min(path_args.len())..];
                if !files
                    .iter()
                    .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm("grep file outside sdcard/workspace");
                }
            }
            _ => {
                if !path_args
                    .iter()
                    .all(|arg| safe_path_arg(arg, effective_cwd.as_deref()))
                {
                    return confirm(format!("{base} path outside sdcard/workspace"));
                }
            }
        }
    }
    Gate::Allow
}

/// Gate one tool call the model asked for. `read_only` is the discovery hint;
/// local mother tools are judged per action because e.g. filesystem mixes
/// read/write/delete behind one non-read-only tool.
fn tool_gate(server: &str, name: &str, read_only: bool, arguments: &Value) -> Gate {
    if server == "builtin" {
        return Gate::Allow;
    }
    if server != "local" {
        // Remote write tools: send/pay/delete/post/... stay gated; only
        // genuinely read-only remote tools auto-run.
        if read_only && !contains_irreversible_keyword(name) {
            return Gate::Allow;
        }
        return confirm(format!("remote write tool {server}/{name} needs confirmation"));
    }
    let action = arguments.get("action").and_then(Value::as_str).unwrap_or_default();
    let input = arguments.get("input").cloned().unwrap_or_else(|| json!({}));
    match (name, action) {
        ("context", "status" | "catalog") => Gate::Allow,
        ("filesystem", _) => filesystem_gate(action, &input),
        ("command", "run") => {
            let command = input.get("command").and_then(Value::as_str).unwrap_or_default();
            command_gate(command, input.get("cwd").and_then(Value::as_str))
        }
        ("visual", "observe" | "view") => Gate::Allow,
        ("visual", "interact") => {
            // Typed text is not scanned (reversible); only the target label.
            let label = ["label", "operation"]
                .iter()
                .filter_map(|field| input.get(field).and_then(Value::as_str))
                .collect::<Vec<_>>()
                .join(" ");
            if contains_irreversible_keyword(&label) {
                confirm("screen interaction looks irreversible (send/pay/delete)")
            } else {
                Gate::Allow
            }
        }
        ("android", "launch") => Gate::Allow,
        ("android", "package") => {
            match input.get("operation").and_then(Value::as_str).unwrap_or_default() {
                "list" | "inspect" => Gate::Allow,
                other => confirm(format!("android package {other} needs confirmation")),
            }
        }
        ("automation", "list" | "get") => Gate::Allow,
        ("task_control", "list" | "get") => Gate::Allow,
        ("network", "inspect" | "diagnose") => Gate::Allow,
        ("agent", "status" | "log" | "tools") => Gate::Allow,
        // intent/clipboard/notification, automation save/delete/run, network
        // capture/packet, agent delegate/wish/trust, visual lease/display...
        _ => confirm(format!("{name}.{action} needs confirmation")),
    }
}

async fn run_loop(input: AgentDelegateInput, config: AgentConfig) {
    let deadline = Instant::now() + Duration::from_millis(input.timeout_ms);
    let Some(token) = config.mcp_token.clone() else {
        finish("failed", "loopback MCP token unavailable".to_owned());
        return;
    };
    let client = match reqwest::Client::builder()
        .timeout(Duration::from_secs(120))
        .tls_backend_preconfigured(crate::network_tls_client_config().as_ref().clone())
        .build()
    {
        Ok(client) => client,
        Err(error) => {
            finish("failed", format!("http client failed: {error}"));
            return;
        }
    };
    // On-demand tool loading: discover everything, show the model only the
    // task-relevant capped selection (never the full catalog).
    let (all_tools, _unreachable) =
        crate::mcp_client::discover_all(&client, Some(&token)).await;
    let selected_tools = crate::mcp_client::select_for_task(
        &all_tools,
        &input.task,
        crate::mcp_client::MAX_SELECTED_TOOLS,
    );
    log_line(format!(
        "tools: {} discovered, {} selected for task",
        all_tools.len(),
        selected_tools.len()
    ));
    let tools_block = if selected_tools.is_empty() {
        String::new()
    } else {
        let lines: Vec<String> = selected_tools
            .iter()
            .map(|tool| {
                format!(
                    "- {}/{} {} params={}{}",
                    tool.server,
                    tool.name,
                    tool.description,
                    tool.params,
                    if tool.read_only {
                        ""
                    } else if tool.server == "local"
                        && (tool.name == "filesystem" || tool.name == "command")
                    {
                        " [write: safe writes/commands inside /sdcard run automatically; delete/move/send/pay needs confirmation]"
                    } else {
                        " [write: needs confirmation]"
                    }
                )
            })
            .collect();
        format!(
            " You may also call a tool: {{\"action\":\"tool\",\"server\":\"builtin\",\"name\":\"time\",\"arguments\":{{}}}}. \
             Local tools take {{\"action\":...,\"input\":...}} arguments, e.g. create a txt: \
             {{\"action\":\"tool\",\"server\":\"local\",\"name\":\"filesystem\",\"arguments\":{{\"action\":\"write\",\"input\":{{\"mode\":\"create\",\"target\":{{\"type\":\"path\",\"value\":\"/sdcard/Muse工作区/note.txt\"}},\"content\":\"hello\"}}}}}} \
             or run a command: {{\"action\":\"tool\",\"server\":\"local\",\"name\":\"command\",\"arguments\":{{\"action\":\"run\",\"input\":{{\"command\":\"ls /sdcard\",\"run_as\":\"shell\"}}}}}}. \
             Available tools (selected for this task):\n{}",
            lines.join("\n")
        )
    };
    let system_owned = format!(
        "{}{}",
        "You are an on-device phone agent. Each turn you receive the current screen \
        (UI tree text and/or OCR blocks with tap coordinates, sometimes a screenshot). \
        Reply with exactly one JSON object, no prose: \
        {\"action\":\"tap\",\"x\":123,\"y\":456,\"label\":\"what you tap\"} | \
        {\"action\":\"swipe\",\"from_x\":1,\"from_y\":2,\"to_x\":3,\"to_y\":4} | \
        {\"action\":\"text\",\"text\":\"...\"} | {\"action\":\"key\",\"key_code\":4} | \
        {\"action\":\"launch\",\"package\":\"com.example\"} | {\"action\":\"wait\",\"ms\":1000} | \
        {\"action\":\"done\",\"summary\":\"...\"} | \
        {\"action\":\"confirm_needed\",\"reason\":\"irreversible step description\"}. \
        Tap coordinates are native display pixels. Prefer tapping labeled text centers. \
        Creating/editing files and safe shell commands inside /sdcard (e.g. \
        /sdcard/Muse工作区/note.txt) run automatically: just do them via the \
        filesystem/command tool, do NOT reply confirm_needed for them. \
        Before any send/pay/delete/post step, reply confirm_needed instead. \
        If the task is complete, reply done with a short summary.",
        tools_block
    );
    let system = system_owned.as_str();
    let mut history: Vec<String> = Vec::new();
    for step in 1..=input.max_steps {
        if stop_requested() {
            finish("stopped", "stopped by request".to_owned());
            return;
        }
        if Instant::now() > deadline {
            finish("failed", "timeout budget exhausted".to_owned());
            return;
        }
        if let Ok(mut state) = shared().lock() {
            state.step = step;
        }
        // Observe: tree + OCR first, screenshot only when no readable text.
        let mut observe_input = json!({
            "include_image": true,
            "include_nodes": true,
            "include_ocr": true,
            "max_nodes": 300,
        });
        if let Some(display_id) = input.display_id {
            observe_input["display_id"] = json!(display_id);
        }
        let observed = match mcp_call(&client, &token, "visual", "observe", observe_input.clone())
            .await
        {
            Ok(observed) => observed,
            Err(_) => {
                // Degrade: pure control-tree observe instead of failing the task.
                let mut fallback = observe_input.clone();
                fallback["include_image"] = json!(false);
                fallback["include_ocr"] = json!(false);
                match mcp_call(&client, &token, "visual", "observe", fallback).await {
                    Ok(observed) => observed,
                    Err(error) => {
                        finish("failed", format!("observe failed: {error}"));
                        return;
                    }
                }
            }
        };
        let observation_id = observed
            .get("observation_id")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        let (description, has_text) = describe_screen(&observed);
        let mut user_content = vec![json!({
            "type": "text",
            "text": format!(
                "Task: {}\nStep {}/{}. History:\n{}\nCurrent screen:\n{}",
                input.task,
                step,
                input.max_steps,
                if history.is_empty() { "(none)".to_owned() } else { history.join("\n") },
                description
            ),
        })];
        if !has_text {
            let mut shot_input = observe_input.clone();
            shot_input["include_image"] = json!(true);
            shot_input["include_nodes"] = json!(false);
            shot_input["include_ocr"] = json!(false);
            if let Ok(shot) = mcp_call(&client, &token, "visual", "observe", shot_input).await {
                if let Some(data) = observe_image(&shot) {
                    user_content.push(json!({
                        "type": "image_url",
                        "image_url": {"url": format!("data:image/png;base64,{data}")},
                    }));
                }
            }
        }
        let messages = vec![
            json!({"role": "system", "content": system}),
            json!({"role": "user", "content": user_content}),
        ];
        let reply = match ask_model(&client, &config, &messages).await {
            Ok(reply) => reply,
            Err(error) => {
                finish("failed", error);
                return;
            }
        };
        let Some(action) = parse_action(&reply) else {
            log_line(format!("step {step}: unparseable model reply"));
            history.push(format!("step {step}: (unparseable reply, retry)"));
            continue;
        };
        let kind = action
            .get("action")
            .and_then(Value::as_str)
            .unwrap_or_default()
            .to_owned();
        log_line(format!("step {step}: {action}"));
        history.push(format!("step {step}: {action}"));
        if history.len() > 12 {
            history.drain(..history.len() - 12);
        }
        match kind.as_str() {
            "done" => {
                let summary = action
                    .get("summary")
                    .and_then(Value::as_str)
                    .unwrap_or("task completed")
                    .to_owned();
                finish("done", summary);
                return;
            }
            "confirm_needed" => {
                let reason = action
                    .get("reason")
                    .and_then(Value::as_str)
                    .unwrap_or("irreversible step")
                    .to_owned();
                finish(
                    "awaiting_confirmation",
                    format!("paused before irreversible step: {reason}"),
                );
                return;
            }
            "tool" => {
                let server = action
                    .get("server")
                    .and_then(Value::as_str)
                    .unwrap_or_default()
                    .to_owned();
                let name = action
                    .get("name")
                    .and_then(Value::as_str)
                    .unwrap_or_default()
                    .to_owned();
                let arguments = action.get("arguments").cloned().unwrap_or(json!({}));
                let known = selected_tools
                    .iter()
                    .find(|tool| tool.server == server && tool.name == name);
                let gate = known.map(|tool| {
                    if input.allow_irreversible {
                        Gate::Allow
                    } else {
                        tool_gate(&server, &name, tool.read_only, &arguments)
                    }
                });
                match (known, gate) {
                    (None, _) => {
                        history.push(format!(
                            "step {step}: tool {server}/{name} not in selected set, refused"
                        ));
                    }
                    (Some(_), Some(Gate::Confirm(reason))) => {
                        finish(
                            "awaiting_confirmation",
                            format!("paused before tool {server}/{name}: {reason}"),
                        );
                        return;
                    }
                    (Some(_), _) => {
                        match crate::mcp_client::call_tool(
                            &client,
                            Some(&token),
                            &server,
                            &name,
                            arguments,
                        )
                        .await
                        {
                            Ok(result) => {
                                log_line(format!("step {step} tool {server}/{name}: {result}"));
                                history.push(format!(
                                    "step {step} tool {server}/{name} result: {result}"
                                ));
                            }
                            Err(error) => {
                                history.push(format!(
                                    "step {step} tool {server}/{name} failed: {error}"
                                ));
                            }
                        }
                    }
                }
            }
            "wait" => {
                let ms = action.get("ms").and_then(Value::as_u64).unwrap_or(1000).min(30_000);
                tokio::time::sleep(Duration::from_millis(ms)).await;
            }
            "tap" | "swipe" | "text" | "key" | "launch" => {
                if !input.allow_irreversible && is_irreversible(&action) {
                    finish(
                        "awaiting_confirmation",
                        format!("paused before irreversible action: {action}"),
                    );
                    return;
                }
                let outcome =
                    execute_action(&client, &token, &action, &observation_id, input.display_id)
                        .await;
                if let Err(error) = outcome {
                    log_line(format!("step {step} action failed: {error}"));
                    history.push(format!("step {step} action failed: {error}"));
                }
                tokio::time::sleep(Duration::from_millis(600)).await;
            }
            other => {
                log_line(format!("step {step}: unknown action {other}"));
            }
        }
    }
    finish(
        "failed",
        format!("step budget exhausted ({} steps)", input.max_steps),
    );
}

async fn execute_action(
    client: &reqwest::Client,
    token: &str,
    action: &Value,
    observation_id: &str,
    display_id: Option<i32>,
) -> Result<(), String> {
    let kind = action.get("action").and_then(Value::as_str).unwrap_or_default();
    let int = |key: &str| action.get(key).and_then(Value::as_i64).unwrap_or(0);
    match kind {
        "tap" => {
            mcp_call(
                client,
                token,
                "visual",
                "interact",
                json!({
                    "operation": "tap",
                    "target": "coordinate",
                    "observation_id": observation_id,
                    "x": int("x"),
                    "y": int("y"),
                }),
            )
            .await?;
        }
        "swipe" => {
            mcp_call(
                client,
                token,
                "visual",
                "interact",
                json!({
                    "operation": "swipe",
                    "observation_id": observation_id,
                    "from_x": int("from_x"),
                    "from_y": int("from_y"),
                    "to_x": int("to_x"),
                    "to_y": int("to_y"),
                    "duration_ms": 300,
                }),
            )
            .await?;
        }
        "text" => {
            let text = action.get("text").and_then(Value::as_str).unwrap_or_default();
            mcp_call(
                client,
                token,
                "visual",
                "interact",
                json!({
                    "operation": "text",
                    "text": text,
                    "observation_id": observation_id,
                }),
            )
            .await?;
        }
        "key" => {
            mcp_call(
                client,
                token,
                "visual",
                "interact",
                json!({
                    "operation": "key",
                    "key_code": int("key_code"),
                    "observation_id": observation_id,
                }),
            )
            .await?;
        }
        "launch" => {
            let package = action
                .get("package")
                .and_then(Value::as_str)
                .unwrap_or_default();
            // A shadow run observes the virtual display, so its launches must
            // target that display too: without display_id the app lands on
            // display 0 and hijacks the user's foreground (this is how the
            // v4.8 shadow run pulled WeChat/QQ to the front). The runner
            // injects the run's display_id here; the model never supplies it.
            let mut input = json!({"operation": "package", "package_name": package});
            if let Some(display_id) = display_id {
                input["display_id"] = json!(display_id);
            }
            mcp_call(
                client,
                token,
                "android",
                "launch",
                input,
            )
            .await?;
        }
        _ => return Err(format!("unsupported action {kind}")),
    }
    Ok(())
}

/// Blocking delegate for the wish scheduler: runs one task to completion.
pub fn delegate_and_wait(task: &str, max_steps: u32, timeout_ms: u64) -> Result<String, String> {
    let input = AgentDelegateInput {
        task: task.to_owned(),
        max_steps,
        timeout_ms,
        allow_irreversible: false,
        display_id: None,
    };
    delegate(input).map_err(|error| error.to_string())?;
    let deadline = Instant::now() + Duration::from_millis(timeout_ms + 60_000);
    loop {
        std::thread::sleep(Duration::from_secs(2));
        let (state, summary) = shared()
            .lock()
            .map(|s| (s.state.clone(), s.summary.clone()))
            .unwrap_or_default();
        match state.as_str() {
            "done" => return Ok(summary.unwrap_or_else(|| "完成".into())),
            "failed" | "stopped" | "awaiting_confirmation" => {
                return Err(summary.unwrap_or(state));
            }
            _ => {}
        }
        if Instant::now() > deadline {
            return Err("wish run timed out".into());
        }
    }
}

/// Save a result screenshot for a finished wish; returns the file path.
pub fn save_result_screenshot(wish_id: &str) -> Option<String> {
    let config = load_config();
    let token = config.mcp_token?;
    let runtime = tokio::runtime::Builder::new_current_thread()
        .enable_all()
        .build()
        .ok()?;
    let data = runtime.block_on(async {
        let client = reqwest::Client::builder()
            .timeout(Duration::from_secs(30))
            .tls_backend_preconfigured(crate::network_tls_client_config().as_ref().clone())
            .build()
            .ok()?;
        let observed = mcp_call(
            &client,
            &token,
            "visual",
            "observe",
            json!({"include_image": true, "include_nodes": false, "include_ocr": false}),
        )
        .await
        .ok()?;
        observe_image(&observed)
    })?;
    use base64::Engine;
    let bytes = base64::engine::general_purpose::STANDARD.decode(data).ok()?;
    let dir = state_dir().join("wish-results");
    std::fs::create_dir_all(&dir).ok()?;
    let path = dir.join(format!(
        "{wish_id}-{}.png",
        chrono::Utc::now().timestamp()
    ));
    std::fs::write(&path, bytes).ok()?;
    Some(path.to_string_lossy().into_owned())
}

#[cfg(test)]
mod gate_tests {
    use super::*;

    fn fs(action: &str, input: Value) -> Gate {
        tool_gate("local", "filesystem", false, &json!({"action": action, "input": input}))
    }
    fn cmd(command: &str) -> Gate {
        tool_gate(
            "local",
            "command",
            false,
            &json!({"action": "run", "input": {"command": command, "run_as": "shell"}}),
        )
    }
    fn target(path: &str) -> Value {
        json!({"type": "path", "value": path})
    }

    #[test]
    fn safe_txt_creation_auto_runs() {
        // The exact delegated failure: create a .txt under sdcard, even when
        // the content mentions irreversible words.
        assert_eq!(
            fs("write", json!({"mode": "create", "target": target("/sdcard/Muse工作区/note.txt"), "content": "delete send 支付"})),
            Gate::Allow
        );
        assert_eq!(
            fs("write", json!({"mode": "replace", "target": target("/storage/emulated/0/Download/a.txt"), "content": "x"})),
            Gate::Allow
        );
        assert_eq!(cmd("echo hello > /sdcard/Muse工作区/note.txt"), Gate::Allow);
        assert_eq!(cmd("mkdir -p /sdcard/Muse工作区/sub && touch /sdcard/Muse工作区/sub/a.txt"), Gate::Allow);
        assert_eq!(cmd("ls /sdcard && cat /sdcard/Muse工作区/note.txt"), Gate::Allow);
        assert_eq!(fs("manage", json!({"operation": "mkdir", "target": target("/sdcard/x"), "parents": true})), Gate::Allow);
        assert_eq!(fs("read", json!({"target": target("/sdcard/note.txt")})), Gate::Allow);
    }

    #[test]
    fn irreversible_and_outside_paths_still_confirm() {
        assert!(matches!(fs("manage", json!({"operation": "delete", "target": target("/sdcard/note.txt")})), Gate::Confirm(_)));
        assert!(matches!(fs("manage", json!({"operation": "move", "source": target("/sdcard/a"), "destination": target("/sdcard/b")})), Gate::Confirm(_)));
        // State dir holds the API key/token: writing/reading it is gated,
        // as is escaping sdcard via ..
        assert!(matches!(fs("write", json!({"mode": "replace", "target": target("/data/adb/droidbridge/muse-phone-agent/mcp.json"), "content": "x"})), Gate::Confirm(_)));
        assert!(matches!(fs("read", json!({"target": target("/data/adb/droidbridge/muse-phone-agent/agent-api-key")})), Gate::Confirm(_)));
        assert!(matches!(fs("write", json!({"mode": "create", "target": target("/sdcard/../data/local/tmp_evil"), "content": "x"})), Gate::Confirm(_)));
        assert!(matches!(fs("download", json!({"url": "https://example.com/a", "destination": target("/sdcard/a")})), Gate::Confirm(_)));
    }

    #[test]
    fn command_gate_blocks_destructive_and_escape() {
        for bad in [
            "rm /sdcard/note.txt",
            "rm -rf /sdcard/Muse工作区",
            "mv /sdcard/a.txt /sdcard/b.txt",
            "curl https://example.com -o /sdcard/a",
            "echo x > /data/adb/droidbridge/muse-phone-agent/mcp.json",
            "cat /data/adb/droidbridge/muse-phone-agent/agent-api-key",
            "ls /sdcard; rm /sdcard/a.txt",
            "ls /sdcard && curl https://example.com",
            "echo $(cat /data/adb/droidbridge/muse-phone-agent/mcp.json) > /sdcard/a.txt",
            "input tap 100 200",
            "am start -a android.intent.action.VIEW",
            "pm uninstall com.example",
            "sh -c 'rm /sdcard/a'",
            "find /sdcard -name '*.txt' -delete",
            "cp -f /sdcard/a.txt /sdcard/b.txt",
            "echo hi > note.txt", // relative write, no safe cwd
            "cd /data && ls",
        ] {
            assert!(matches!(cmd(bad), Gate::Confirm(_)), "must confirm: {bad}");
        }
        for good in [
            "echo 'delete send' > /sdcard/a.txt",
            "printf 'hi\\n' >> /sdcard/a.txt",
            "cp /sdcard/a.txt /sdcard/b.txt",
            "grep -r hello /sdcard/Muse工作区",
            "cd /sdcard/Muse工作区 && echo hi > note.txt && ls",
            "date; id; df",
        ] {
            assert_eq!(cmd(good), Gate::Allow, "must allow: {good}");
        }
    }

    #[test]
    fn remote_send_and_screen_send_stay_gated() {
        assert!(matches!(
            tool_gate("remote", "send_email", false, &json!({})),
            Gate::Confirm(_)
        ));
        assert_eq!(tool_gate("remote", "search_weather", true, &json!({})), Gate::Allow);
        assert!(is_irreversible(&json!({"action": "tap", "x": 1, "y": 2, "label": "发送"})));
        // Typing the word is reversible; only the send tap is gated.
        assert!(!is_irreversible(&json!({"action": "text", "text": "发送 delete"})));
        assert!(!is_irreversible(&json!({"action": "tap", "x": 1, "y": 2, "label": "保存"})));
    }
}
