//! Agent-as-MCP-client: tool discovery + on-demand selection for the on-device agent.
//!
//! Sources: tiny built-ins (time, calculator), this device's own loopback MCP, and
//! user-added remote HTTP MCP servers from `state/mcp-servers.json`
//! ([{name, url, auth_header?}], written by the app settings, chmod 600; the auth
//! header is never returned or logged). No third-party server is preconfigured.
//!
//! On-demand loading (hard requirement): discovery lists every tool, but only a
//! task-relevant, capped selection is ever put in front of the model. Read-only
//! tools and safe local writes/commands inside sdcard/workspace run
//! automatically; delete/send/pay and other writes need confirmation
//! (enforced by the agent loop's per-action gate in agent.rs).

use serde_json::{Value, json};
use std::path::PathBuf;

pub const MAX_SELECTED_TOOLS: usize = 12;

#[derive(Clone, Debug)]
pub struct DiscoveredTool {
    pub server: String,
    pub name: String,
    pub description: String,
    pub read_only: bool,
    /// JSON-schema-ish parameter summary for the model prompt (compact).
    pub params: String,
}

#[derive(Clone, Debug)]
pub struct RemoteServer {
    pub name: String,
    pub url: String,
    pub auth_header: Option<String>,
}

pub fn state_dir() -> PathBuf {
    std::env::var_os("AGENT_STATE_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from("/data/adb/droidbridge/muse-phone-agent"))
}

pub fn load_remote_servers() -> Vec<RemoteServer> {
    let Ok(text) = std::fs::read_to_string(state_dir().join("mcp-servers.json")) else {
        return Vec::new();
    };
    let Ok(value) = serde_json::from_str::<Value>(&text) else {
        return Vec::new();
    };
    let Some(items) = value.as_array() else {
        return Vec::new();
    };
    items
        .iter()
        .filter_map(|item| {
            let name = item.get("name")?.as_str()?.trim().to_owned();
            let url = item.get("url")?.as_str()?.trim().to_owned();
            if name.is_empty() || !(url.starts_with("https://") || url.starts_with("http://")) {
                return None;
            }
            Some(RemoteServer {
                name,
                url,
                auth_header: item
                    .get("auth_header")
                    .and_then(Value::as_str)
                    .map(str::trim)
                    .filter(|header| !header.is_empty())
                    .map(ToOwned::to_owned),
            })
        })
        .take(16)
        .collect()
}

pub fn builtin_tools() -> Vec<DiscoveredTool> {
    vec![
        DiscoveredTool {
            server: "builtin".into(),
            name: "time".into(),
            description: "Current date/time on this phone (Asia/Shanghai)".into(),
            read_only: true,
            params: "{}".into(),
        },
        DiscoveredTool {
            server: "builtin".into(),
            name: "calculator".into(),
            description: "Evaluate an arithmetic expression (+ - * / % parentheses)".into(),
            read_only: true,
            params: "{\"expression\":\"string\"}".into(),
        },
    ]
}

const READ_ONLY_VERBS: [&str; 18] = [
    "get", "list", "read", "search", "query", "fetch", "view", "inspect", "status", "check",
    "find", "lookup", "describe", "observe", "time", "calculator", "calculate", "catalog",
];

pub fn classify_read_only(name: &str, annotations: Option<&Value>) -> bool {
    if let Some(hint) = annotations
        .and_then(|a| a.get("readOnlyHint"))
        .and_then(Value::as_bool)
    {
        return hint;
    }
    let lower = name.to_lowercase();
    READ_ONLY_VERBS
        .iter()
        .any(|verb| lower == *verb || lower.starts_with(&format!("{verb}_")) || lower.starts_with(&format!("{verb}-")))
}

/// Compact parameter summary: top-level property names only.
fn params_summary(tool: &Value) -> String {
    let props = tool
        .pointer("/inputSchema/properties")
        .and_then(Value::as_object);
    match props {
        Some(props) if !props.is_empty() => {
            let names: Vec<&str> = props.keys().take(12).map(String::as_str).collect();
            format!("{{{}}}", names.join(","))
        }
        _ => "{}".into(),
    }
}

fn parse_tools_list(server: &str, result: &Value) -> Vec<DiscoveredTool> {
    let Some(tools) = result.get("tools").and_then(Value::as_array) else {
        return Vec::new();
    };
    tools
        .iter()
        .filter_map(|tool| {
            let name = tool.get("name")?.as_str()?.to_owned();
            let description = tool
                .get("description")
                .and_then(Value::as_str)
                .unwrap_or_default()
                .chars()
                .take(160)
                .collect();
            Some(DiscoveredTool {
                server: server.to_owned(),
                read_only: classify_read_only(&name, tool.get("annotations")),
                params: params_summary(tool),
                name,
                description,
            })
        })
        .collect()
}

async fn json_rpc(
    client: &reqwest::Client,
    url: &str,
    auth_header: Option<&str>,
    method: &str,
    params: Value,
) -> Result<Value, String> {
    let body = json!({"jsonrpc": "2.0", "id": 1, "method": method, "params": params});
    let mut request = client
        .post(url)
        .header("MCP-Protocol-Version", "2025-06-18")
        .header("Accept", "application/json, text/event-stream")
        .json(&body);
    if let Some(header) = auth_header {
        // Stored as a full "Name: value" line or a bare bearer token.
        if let Some((name, value)) = header.split_once(':') {
            request = request.header(name.trim(), value.trim());
        } else {
            request = request.header("Authorization", format!("Bearer {header}"));
        }
    }
    let response = request
        .send()
        .await
        .map_err(|error| format!("{method} failed: {error}"))?;
    let text = response
        .text()
        .await
        .map_err(|error| format!("{method} reply unreadable: {error}"))?;
    // Streamable-HTTP servers may answer with SSE framing; take the last data line.
    let payload = text
        .lines()
        .rev()
        .find_map(|line| line.strip_prefix("data:").map(str::trim))
        .unwrap_or(text.trim());
    let value: Value =
        serde_json::from_str(payload).map_err(|_| format!("{method} reply not JSON"))?;
    if let Some(error) = value.get("error") {
        return Err(format!("{method} error: {error}"));
    }
    Ok(value.get("result").cloned().unwrap_or(Value::Null))
}

/// Discover every tool: built-ins + loopback MCP + user remote servers.
/// Returns (tools, unreachable server names). Never includes credentials.
pub async fn discover_all(
    client: &reqwest::Client,
    local_token: Option<&str>,
) -> (Vec<DiscoveredTool>, Vec<String>) {
    let mut tools = builtin_tools();
    let mut unreachable = Vec::new();
    if let Some(token) = local_token {
        match json_rpc(
            client,
            "http://127.0.0.1:8766/mcp",
            Some(&format!("Authorization: Bearer {token}")),
            "tools/list",
            json!({}),
        )
        .await
        {
            Ok(result) => tools.extend(parse_tools_list("local", &result)),
            Err(_) => unreachable.push("local".to_owned()),
        }
    }
    for server in load_remote_servers() {
        // Best-effort initialize; stateless servers may not need it.
        let _ = json_rpc(
            client,
            &server.url,
            server.auth_header.as_deref(),
            "initialize",
            json!({
                "protocolVersion": "2025-06-18",
                "capabilities": {},
                "clientInfo": {"name": "muse-phone-agent", "version": "4.0.0"}
            }),
        )
        .await;
        match json_rpc(
            client,
            &server.url,
            server.auth_header.as_deref(),
            "tools/list",
            json!({}),
        )
        .await
        {
            Ok(result) => tools.extend(parse_tools_list(&server.name, &result)),
            Err(_) => unreachable.push(server.name.clone()),
        }
    }
    (tools, unreachable)
}

/// On-demand selection: score tools against the task text, keep the top `limit`.
/// Built-ins always survive (tiny). This is the only list the model ever sees.
pub fn select_for_task(tools: &[DiscoveredTool], task: &str, limit: usize) -> Vec<DiscoveredTool> {
    let limit = limit.clamp(1, MAX_SELECTED_TOOLS);
    let task_lower = task.to_lowercase();
    let mut scored: Vec<(i64, &DiscoveredTool)> = tools
        .iter()
        .map(|tool| {
            let mut score: i64 = if tool.server == "builtin" { 1000 } else { 0 };
            let haystack = format!("{} {}", tool.name, tool.description).to_lowercase();
            for word in haystack.split(|c: char| !c.is_alphanumeric() && c > '\u{2fff}') {
                if word.len() >= 3 && task_lower.contains(word) {
                    score += 10;
                }
            }
            // Chinese keyword overlap: shared 2-char windows.
            let desc_chars: Vec<char> = tool.description.chars().collect();
            for window in desc_chars.windows(2) {
                let pair: String = window.iter().collect();
                if task.contains(&pair) {
                    score += 5;
                }
            }
            if tool.read_only {
                score += 1;
            }
            (score, tool)
        })
        .collect();
    scored.sort_by(|a, b| b.0.cmp(&a.0));
    scored
        .into_iter()
        .take(limit)
        .map(|(_, tool)| tool.clone())
        .collect()
}

/// Execute one selected tool. Caller enforces the confirmation gate for writes.
pub async fn call_tool(
    client: &reqwest::Client,
    local_token: Option<&str>,
    server: &str,
    name: &str,
    arguments: Value,
) -> Result<String, String> {
    match server {
        "builtin" => call_builtin(name, &arguments),
        "local" => {
            let token = local_token.ok_or("local MCP token unavailable")?;
            let result = json_rpc(
                client,
                "http://127.0.0.1:8766/mcp",
                Some(&format!("Authorization: Bearer {token}")),
                "tools/call",
                json!({"name": name, "arguments": arguments}),
            )
            .await?;
            Ok(summarize_result(&result))
        }
        other => {
            let remote = load_remote_servers()
                .into_iter()
                .find(|s| s.name == other)
                .ok_or_else(|| format!("unknown MCP server {other}"))?;
            let result = json_rpc(
                client,
                &remote.url,
                remote.auth_header.as_deref(),
                "tools/call",
                json!({"name": name, "arguments": arguments}),
            )
            .await?;
            Ok(summarize_result(&result))
        }
    }
}

fn summarize_result(result: &Value) -> String {
    if let Some(structured) = result.get("structuredContent") {
        return structured.to_string().chars().take(2000).collect();
    }
    if let Some(items) = result.get("content").and_then(Value::as_array) {
        let texts: Vec<String> = items
            .iter()
            .filter_map(|item| item.get("text").and_then(Value::as_str).map(ToOwned::to_owned))
            .collect();
        if !texts.is_empty() {
            return texts.join("\n").chars().take(2000).collect();
        }
    }
    result.to_string().chars().take(2000).collect()
}

fn call_builtin(name: &str, arguments: &Value) -> Result<String, String> {
    match name {
        "time" => {
            let now = chrono::Utc::now().with_timezone(&chrono_tz::Asia::Shanghai);
            Ok(now.format("%Y-%m-%d %H:%M:%S %A (Asia/Shanghai)").to_string())
        }
        "calculator" => {
            let expression = arguments
                .get("expression")
                .and_then(Value::as_str)
                .ok_or("calculator needs {expression}")?;
            let value = eval_arithmetic(expression)?;
            Ok(format!("{expression} = {value}"))
        }
        other => Err(format!("unknown builtin tool {other}")),
    }
}

/// Tiny recursive-descent arithmetic evaluator (no eval, no code execution).
fn eval_arithmetic(expression: &str) -> Result<f64, String> {
    let chars: Vec<char> = expression.chars().filter(|c| !c.is_whitespace()).collect();
    if chars.is_empty() || chars.len() > 256 {
        return Err("expression empty or too long".into());
    }
    let mut pos = 0usize;
    fn parse_expr(chars: &[char], pos: &mut usize) -> Result<f64, String> {
        let mut value = parse_term(chars, pos)?;
        while *pos < chars.len() && (chars[*pos] == '+' || chars[*pos] == '-') {
            let op = chars[*pos];
            *pos += 1;
            let rhs = parse_term(chars, pos)?;
            value = if op == '+' { value + rhs } else { value - rhs };
        }
        Ok(value)
    }
    fn parse_term(chars: &[char], pos: &mut usize) -> Result<f64, String> {
        let mut value = parse_factor(chars, pos)?;
        while *pos < chars.len() && matches!(chars[*pos], '*' | '/' | '%') {
            let op = chars[*pos];
            *pos += 1;
            let rhs = parse_factor(chars, pos)?;
            value = match op {
                '*' => value * rhs,
                '/' => {
                    if rhs == 0.0 {
                        return Err("division by zero".into());
                    }
                    value / rhs
                }
                _ => value % rhs,
            };
        }
        Ok(value)
    }
    fn parse_factor(chars: &[char], pos: &mut usize) -> Result<f64, String> {
        if *pos >= chars.len() {
            return Err("unexpected end of expression".into());
        }
        match chars[*pos] {
            '(' => {
                *pos += 1;
                let value = parse_expr(chars, pos)?;
                if *pos >= chars.len() || chars[*pos] != ')' {
                    return Err("missing closing parenthesis".into());
                }
                *pos += 1;
                Ok(value)
            }
            '-' => {
                *pos += 1;
                Ok(-parse_factor(chars, pos)?)
            }
            '+' => {
                *pos += 1;
                parse_factor(chars, pos)
            }
            c if c.is_ascii_digit() || c == '.' => {
                let start = *pos;
                while *pos < chars.len() && (chars[*pos].is_ascii_digit() || chars[*pos] == '.') {
                    *pos += 1;
                }
                chars[start..*pos]
                    .iter()
                    .collect::<String>()
                    .parse::<f64>()
                    .map_err(|_| "bad number".to_string())
            }
            other => Err(format!("unexpected character {other}")),
        }
    }
    let value = parse_expr(&chars, &mut pos)?;
    if pos != chars.len() {
        return Err("trailing characters in expression".into());
    }
    Ok(value)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn calculator_and_selection() {
        assert_eq!(eval_arithmetic("(1+2)*3.5").unwrap(), 10.5);
        assert!(eval_arithmetic("1/0").is_err());
        assert!(eval_arithmetic("os.system(1)").is_err());
        let tools = vec![
            DiscoveredTool {
                server: "remote".into(),
                name: "send_email".into(),
                description: "Send an email message".into(),
                read_only: false,
                params: "{}".into(),
            },
            DiscoveredTool {
                server: "remote".into(),
                name: "search_weather".into(),
                description: "Search weather forecast".into(),
                read_only: true,
                params: "{}".into(),
            },
        ];
        let selected = select_for_task(&tools, "check the weather forecast", 1);
        assert_eq!(selected[0].name, "search_weather");
        assert!(classify_read_only("get_status", None));
        assert!(!classify_read_only("delete_file", None));
    }
}
