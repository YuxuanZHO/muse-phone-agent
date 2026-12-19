//! Device trust tiers + remote freeze (biometric security completion).
//!
//! Roles: `owner` (main phone, may issue commands / approve devices / freeze)
//! and `executor` (spare nodes, execute only). A new device joins as
//! `pending` and must be approved — approval is expected to happen in the app
//! behind BiometricPrompt on the owner device; the daemon only records the
//! decision in `state/trust.json` (600). When `frozen` is true, agent
//! delegate and wish execution refuse to run (command channels frozen) until
//! the owner unfreezes. No biometric data is stored anywhere.

use crate::mcp_client::state_dir;
use serde::{Deserialize, Serialize};
use std::sync::Mutex;

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct TrustDevice {
    pub name: String,
    /// owner | executor | pending
    pub role: String,
    pub approved: bool,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct TrustState {
    /// This device's own role: owner | executor.
    pub role: String,
    pub frozen: bool,
    pub devices: Vec<TrustDevice>,
}

impl Default for TrustState {
    fn default() -> Self {
        Self {
            role: "executor".to_owned(),
            frozen: false,
            devices: Vec::new(),
        }
    }
}

static LOCK: Mutex<()> = Mutex::new(());

fn path_in(dir: &std::path::Path) -> std::path::PathBuf {
    dir.join("trust.json")
}

pub fn load() -> TrustState {
    load_from(&state_dir())
}

fn load_from(dir: &std::path::Path) -> TrustState {
    std::fs::read_to_string(path_in(dir))
        .ok()
        .and_then(|text| serde_json::from_str(&text).ok())
        .unwrap_or_default()
}

fn save_to(dir: &std::path::Path, state: &TrustState) {
    let _ = std::fs::create_dir_all(dir);
    if let Ok(text) = serde_json::to_string_pretty(state) {
        let _ = std::fs::write(path_in(dir), text);
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let _ = std::fs::set_permissions(path_in(dir), std::fs::Permissions::from_mode(0o600));
        }
    }
}

pub fn is_frozen() -> bool {
    load().frozen
}

/// Mutate trust state; returns (state, message) or an error string.
pub fn apply(operation: &str, device: Option<&str>, role: Option<&str>) -> Result<(TrustState, String), String> {
    apply_in(&state_dir(), operation, device, role)
}

fn apply_in(dir: &std::path::Path, operation: &str, device: Option<&str>, role: Option<&str>) -> Result<(TrustState, String), String> {
    let _guard = LOCK.lock().map_err(|_| "trust lock".to_owned())?;
    let mut state = load_from(dir);
    let message = match operation {
        "status" => "信任状态".to_owned(),
        "set_role" => {
            let role = role.unwrap_or_default();
            if role != "owner" && role != "executor" {
                return Err("role must be owner or executor".into());
            }
            state.role = role.to_owned();
            format!("本机角色已设为 {role}")
        }
        "freeze" => {
            state.frozen = true;
            "已冻结：智能体与许愿机指令通道暂停，解冻前不执行".into()
        }
        "unfreeze" => {
            state.frozen = false;
            "已解冻，指令通道恢复".into()
        }
        "request_join" => {
            let name = device.unwrap_or_default().trim();
            if name.is_empty() || name.len() > 64 {
                return Err("device name required".into());
            }
            if state.devices.iter().any(|d| d.name == name) {
                "该设备已在名单中".into()
            } else {
                state.devices.push(TrustDevice {
                    name: name.to_owned(),
                    role: "pending".into(),
                    approved: false,
                });
                format!("设备 {name} 已申请加入，等待主人在 App 内指纹批准")
            }
        }
        "approve" => {
            let name = device.unwrap_or_default();
            let role = role.unwrap_or("executor");
            if role != "owner" && role != "executor" {
                return Err("role must be owner or executor".into());
            }
            match state.devices.iter_mut().find(|d| d.name == name) {
                Some(d) => {
                    d.role = role.to_owned();
                    d.approved = true;
                    format!("设备 {name} 已批准为 {role}")
                }
                None => return Err("device not found; request_join first".into()),
            }
        }
        "revoke" => {
            let name = device.unwrap_or_default();
            let before = state.devices.len();
            state.devices.retain(|d| d.name != name);
            if state.devices.len() < before {
                format!("设备 {name} 已移除")
            } else {
                "设备不存在".into()
            }
        }
        other => return Err(format!("unknown trust operation: {other}")),
    };
    if operation != "status" {
        save_to(dir, &state);
    }
    Ok((state, message))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn trust_flow() {
        let dir = std::env::temp_dir().join(format!("trust-test-{}", std::process::id()));
        let apply = |op: &str, dev: Option<&str>, role: Option<&str>| apply_in(&dir, op, dev, role);
        let (s, _) = apply("request_join", Some("muse-pad"), None).unwrap();
        assert_eq!(s.devices[0].role, "pending");
        let (s, _) = apply("approve", Some("muse-pad"), Some("executor")).unwrap();
        assert!(s.devices[0].approved);
        let (s, _) = apply("freeze", None, None).unwrap();
        assert!(s.frozen && load_from(&dir).frozen);
        let (s, _) = apply("unfreeze", None, None).unwrap();
        assert!(!s.frozen);
        let (s, _) = apply("revoke", Some("muse-pad"), None).unwrap();
        assert!(s.devices.is_empty());
        assert!(apply("bogus", None, None).is_err());
    }
}
