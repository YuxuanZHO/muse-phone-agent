//! Virtual-display anti-freeze (blocker 4): keep a shadow-screen app out of Doze, App
//! Standby and background restriction while its task runs, then restore what was there.
//!
//! Why this lives in the daemon, not the framework helper: the target package is only
//! known when it is launched onto a display (`MagiskAndroidPort::launch` with a
//! `display_id`), and the display's end is only known in `MagiskVisualPort::display_control`
//! (`Destroy`). The virtual-display `Create` carries no package, so there is nothing to
//! exempt at create time. One shared [`AntiFreezeGuard`] is therefore passed to both ports
//! in `magisk_host.rs`: launch acquires, destroy releases, and a `Status` that reports no
//! live display reconciles a record left behind by a crashed daemon.
//!
//! Mechanism (the same three calls the standalone Shizuku path already makes, here as
//! fixed-argv root primitives in `command.rs`, package as argument position, never shell
//! text):
//!
//! * `cmd deviceidle whitelist +<pkg>` — Doze whitelist; verified with
//!   `dumpsys deviceidle whitelist`.
//! * `cmd appops set --user 0 <pkg> RUN_ANY_IN_BACKGROUND allow` — lifts the user's
//!   background restriction (the Shizuku path's `setBackgroundAllowed(true)`).
//! * `am set-standby-bucket --user 0 <pkg> 10` — standby bucket ACTIVE, so the app is
//!   not demoted to a cached/background bucket while the shadow task runs.
//!
//! Every field is applied only after its previous state was probed successfully, and
//! only changed fields are restored — so restore can never remove an exemption the user
//! already had (e.g. a manually whitelisted WeChat). A held exemption is also persisted
//! to `shadow-antifreeze.json` under the canonical base, so a daemon restart adopts it
//! and the next destroy/status still restores it instead of leaking it.
//!
//! The Android cgroup freezer is deliberately untouched: there is no per-app freezer
//! exemption command, and the global `cached_apps_freezer` toggle is device-wide and
//! persistent. The freezer only freezes cached processes; the trio above keeps the app
//! out of the cached state it targets, and while its activity is resumed on the virtual
//! display the process counts as visible, not cached.
//!
//! Failure policy is best-effort and never blocks the task: a failed probe skips that
//! field, a failed apply is logged and the launch still proceeds, and a failed restore
//! keeps the persisted record so the next reconcile retries it.

use crate::command::{AntiFreezePrimitive, RootCommandGuard};
use contract::UuidV4;
use runtime::LocalExecutionClaim;
use serde::{Deserialize, Serialize};
use std::{
    fs,
    io::Write,
    os::unix::fs::OpenOptionsExt,
    path::{Path, PathBuf},
    sync::{Arc, Mutex, MutexGuard},
};

/// App Standby bucket ACTIVE: the app is in active use.
const STANDBY_BUCKET_ACTIVE: u8 = 10;
/// The app-ops gate for background execution, same op the Shizuku path toggles.
const APPOPS_BACKGROUND_OP: &str = "RUN_ANY_IN_BACKGROUND";

/// What one shadow task changed, and what to put back. `prev_*` is `Some` exactly when
/// the field was probed; a field is only restored when its `applied_*` flag is set, and
/// only a field whose previous state was probed is ever applied.
#[derive(Clone, Debug, Serialize, Deserialize, PartialEq)]
struct Exemption {
    package_name: String,
    display_id: i32,
    was_whitelisted: bool,
    prev_appops: Option<String>,
    prev_standby_bucket: Option<u8>,
    applied_whitelist: bool,
    applied_appops: bool,
    applied_bucket: bool,
}

/// The shared anti-freeze state for the Magisk/root path. One virtual display exists at
/// a time, so at most one exemption is held; a launch for a different package replaces
/// the held one (restore first, then acquire).
pub(crate) struct AntiFreezeGuard {
    root: Arc<RootCommandGuard>,
    state: Mutex<Option<Exemption>>,
    state_path: PathBuf,
}

impl AntiFreezeGuard {
    pub(crate) fn new(canonical_base: &Path, root: Arc<RootCommandGuard>) -> Self {
        let state_path = canonical_base.join("shadow-antifreeze.json");
        let adopted = load_persisted(&state_path);
        if let Some(exemption) = &adopted {
            eprintln!(
                "droidbridged: antifreeze adopted persisted exemption for {} (restores on next display destroy/status)",
                exemption.package_name
            );
        }
        Self {
            root,
            state: Mutex::new(adopted),
            state_path,
        }
    }

    /// Exempts [package_name] for the shadow task on [display_id]. Best-effort: a field
    /// whose previous state could not be probed is skipped, a failed apply is logged,
    /// and the launch proceeds either way — the whitelist hardens the task, it is not a
    /// precondition for starting it. Idempotent for the same package and display
    /// (launch retries); replaces a held exemption for a different package/display.
    pub(crate) fn acquire(
        &self,
        execution_id: &UuidV4,
        package_name: &str,
        display_id: i32,
        claim: &LocalExecutionClaim,
    ) {
        if claim.checkpoint().is_err() {
            return;
        }
        if runtime::validate_package_name(package_name).is_err() {
            eprintln!("droidbridged: antifreeze acquire refused: invalid package name");
            return;
        }
        if let Some(held) = self.take_held() {
            if held.package_name == package_name && held.display_id == display_id {
                self.store(held);
                return;
            }
            // A different package/display replaces the held exemption, but only once
            // the old one is restored: if that restore fails, the old record is kept
            // (and retried on the next reconcile) and the new acquire is skipped
            // rather than overwriting the only record of it.
            if !self.restore_inner(execution_id, &held, claim) {
                self.store(held);
                eprintln!(
                    "droidbridged: antifreeze {package_name}: previous exemption restore failed, keeping it; new exemption skipped"
                );
                return;
            }
        }
        let probe = Probe {
            was_whitelisted: self
                .run(AntiFreezePrimitive::DeviceIdleWhitelistQuery, execution_id, claim)
                .and_then(|out| parse_deviceidle_whitelist(&out, package_name)),
            prev_appops: self
                .run(
                    AntiFreezePrimitive::AppOpsGet {
                        package_name: package_name.to_owned(),
                    },
                    execution_id,
                    claim,
                )
                .and_then(|out| parse_appops_get(&out)),
            prev_standby_bucket: self
                .run(
                    AntiFreezePrimitive::StandbyBucketGet {
                        package_name: package_name.to_owned(),
                    },
                    execution_id,
                    claim,
                )
                .and_then(|out| parse_standby_bucket(&out)),
        };
        if probe.was_whitelisted.is_none() {
            eprintln!(
                "droidbridged: antifreeze {package_name}: deviceidle whitelist probe failed, skipping whitelist"
            );
        }
        if probe.prev_appops.is_none() {
            eprintln!(
                "droidbridged: antifreeze {package_name}: appops probe failed, skipping background exemption"
            );
        }
        if probe.prev_standby_bucket.is_none() {
            eprintln!(
                "droidbridged: antifreeze {package_name}: standby-bucket probe failed, skipping bucket"
            );
        }
        let applied_whitelist = match probe.was_whitelisted {
            Some(false) => self
                .run(
                    AntiFreezePrimitive::DeviceIdleWhitelist {
                        package_name: package_name.to_owned(),
                        exempt: true,
                    },
                    execution_id,
                    claim,
                )
                .is_some(),
            Some(true) => false,
            None => false,
        };
        let applied_appops = match probe.prev_appops.as_deref() {
            Some(prev) if prev != "allow" => self
                .run(
                    AntiFreezePrimitive::AppOpsSet {
                        package_name: package_name.to_owned(),
                        mode: "allow".to_owned(),
                    },
                    execution_id,
                    claim,
                )
                .is_some(),
            _ => false,
        };
        let applied_bucket = match probe.prev_standby_bucket {
            Some(prev) if prev != STANDBY_BUCKET_ACTIVE => self
                .run(
                    AntiFreezePrimitive::StandbyBucketSet {
                        package_name: package_name.to_owned(),
                        bucket: STANDBY_BUCKET_ACTIVE,
                    },
                    execution_id,
                    claim,
                )
                .is_some(),
            _ => false,
        };
        if !applied_whitelist && !applied_appops && !applied_bucket {
            eprintln!(
                "droidbridged: antifreeze {package_name}: no exemption applied (already exempt or probes failed)"
            );
            return;
        }
        let exemption = Exemption {
            package_name: package_name.to_owned(),
            display_id,
            was_whitelisted: probe.was_whitelisted.unwrap_or(false),
            prev_appops: probe.prev_appops,
            prev_standby_bucket: probe.prev_standby_bucket,
            applied_whitelist,
            applied_appops,
            applied_bucket,
        };
        eprintln!(
            "droidbridged: antifreeze exempted {package_name} on display {display_id} (whitelist={applied_whitelist} appops={applied_appops} bucket={applied_bucket})"
        );
        self.store(exemption);
    }

    /// Restores whatever a shadow task exempted. Best-effort and unconditional: it runs
    /// even when the display destroy itself failed, and a partially failed restore keeps
    /// the persisted record so the next reconcile retries it instead of leaking silently.
    pub(crate) fn release(&self, execution_id: &UuidV4, claim: &LocalExecutionClaim) {
        if claim.checkpoint().is_err() {
            return;
        }
        let Some(held) = self.take_held() else {
            return;
        };
        if self.restore_inner(execution_id, &held, claim) {
            self.clear_state();
            eprintln!(
                "droidbridged: antifreeze restored {}",
                held.package_name
            );
        } else {
            self.store(held);
            eprintln!(
                "droidbridged: antifreeze restore incomplete, persisted record kept for retry"
            );
        }
    }

    /// No virtual display is live, so no shadow task can own an exemption: release any
    /// held one. This is what reaps a record left by a daemon that died mid-task (or a
    /// helper that died and took its display with it) on the next status check.
    pub(crate) fn reconcile_no_display(
        &self,
        execution_id: &UuidV4,
        claim: &LocalExecutionClaim,
    ) {
        self.release(execution_id, claim);
    }

    /// Undoes one held exemption field by field. Returns false when any applied field
    /// could not be restored; only changed fields are touched.
    fn restore_inner(
        &self,
        execution_id: &UuidV4,
        exemption: &Exemption,
        claim: &LocalExecutionClaim,
    ) -> bool {
        let mut restored = true;
        if exemption.applied_whitelist && !exemption.was_whitelisted {
            let removed = self
                .run(
                    AntiFreezePrimitive::DeviceIdleWhitelist {
                        package_name: exemption.package_name.clone(),
                        exempt: false,
                    },
                    execution_id,
                    claim,
                )
                .is_some();
            if !removed {
                restored = false;
                eprintln!(
                    "droidbridged: antifreeze restore failed: deviceidle whitelist -{}",
                    exemption.package_name
                );
            }
        }
        if exemption.applied_appops {
            // Previous state was probed before applying; "default" only covers a
            // corrupted persisted record.
            let mode = exemption
                .prev_appops
                .clone()
                .unwrap_or_else(|| "default".to_owned());
            let reset = self
                .run(
                    AntiFreezePrimitive::AppOpsSet {
                        package_name: exemption.package_name.clone(),
                        mode,
                    },
                    execution_id,
                    claim,
                )
                .is_some();
            if !reset {
                restored = false;
                eprintln!(
                    "droidbridged: antifreeze restore failed: appops {}",
                    exemption.package_name
                );
            }
        }
        if exemption.applied_bucket {
            // 30 (FREQUENT) only covers a corrupted persisted record.
            let bucket = exemption.prev_standby_bucket.unwrap_or(30);
            let reset = self
                .run(
                    AntiFreezePrimitive::StandbyBucketSet {
                        package_name: exemption.package_name.clone(),
                        bucket,
                    },
                    execution_id,
                    claim,
                )
                .is_some();
            if !reset {
                restored = false;
                eprintln!(
                    "droidbridged: antifreeze restore failed: standby bucket {}",
                    exemption.package_name
                );
            }
        }
        restored
    }

    fn run(
        &self,
        primitive: AntiFreezePrimitive,
        execution_id: &UuidV4,
        claim: &LocalExecutionClaim,
    ) -> Option<Vec<u8>> {
        self.root
            .run_antifreeze(execution_id, primitive, claim)
            .ok()
    }

    /// Takes the held exemption: in-memory state first, otherwise the record a previous
    /// daemon instance persisted. The memory is cleared by the take; callers that do not
    /// consume the exemption (already held, restore failed) must [`Self::store`] it back.
    fn take_held(&self) -> Option<Exemption> {
        if let Some(mut state) = self.lock_state() {
            if let Some(exemption) = state.take() {
                return Some(exemption);
            }
        }
        let persisted = load_persisted(&self.state_path)?;
        if let Some(mut state) = self.lock_state() {
            *state = Some(persisted.clone());
        }
        Some(persisted)
    }

    fn store(&self, exemption: Exemption) {
        if let Err(error) = persist(&self.state_path, &exemption) {
            eprintln!(
                "droidbridged: antifreeze state persist failed: {error}; exemption still held in memory"
            );
        }
        if let Some(mut state) = self.lock_state() {
            *state = Some(exemption);
        }
    }

    fn clear_state(&self) {
        if let Some(mut state) = self.lock_state() {
            *state = None;
        }
        if let Err(error) = fs::remove_file(&self.state_path) {
            if error.kind() != std::io::ErrorKind::NotFound {
                eprintln!(
                    "droidbridged: antifreeze state file removal failed: {error}"
                );
            }
        }
    }

    fn lock_state(&self) -> Option<MutexGuard<'_, Option<Exemption>>> {
        self.state.lock().ok()
    }
}

/// The previous state probed before applying anything. A field is `None` when its probe
/// failed, in which case that field is skipped rather than applied blindly.
struct Probe {
    was_whitelisted: Option<bool>,
    prev_appops: Option<String>,
    prev_standby_bucket: Option<u8>,
}

fn persist(path: &Path, exemption: &Exemption) -> Result<(), std::io::Error> {
    let bytes = serde_json::to_vec(exemption)
        .map_err(|error| std::io::Error::new(std::io::ErrorKind::InvalidData, error))?;
    let mut file = fs::OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .mode(0o600)
        .open(path)?;
    file.write_all(&bytes)?;
    file.sync_all()?;
    Ok(())
}

fn load_persisted(path: &Path) -> Option<Exemption> {
    let bytes = fs::read(path).ok()?;
    serde_json::from_slice(&bytes).ok()
}

/// Whether [package_name] is on the user deviceidle whitelist, from
/// `dumpsys deviceidle whitelist` output. Section-aware: only the "User whitelist"
/// section counts (the system section is not ours to remove); when the output carries
/// no section headers at all, an exact-line match anywhere counts. Returns `None` when
/// the output is not parseable at all.
fn parse_deviceidle_whitelist(stdout: &[u8], package_name: &str) -> Option<bool> {
    let text = std::str::from_utf8(stdout).ok()?;
    let mut saw_header = false;
    let mut in_user_section = false;
    let mut found_anywhere = false;
    for line in text.lines() {
        let trimmed = line.trim();
        let lower = trimmed.to_ascii_lowercase();
        if lower.contains("whitelist") && lower.ends_with(':') {
            saw_header = true;
            in_user_section = lower.contains("user");
            continue;
        }
        if trimmed == package_name {
            found_anywhere = true;
            if in_user_section {
                return Some(true);
            }
        }
    }
    if saw_header {
        Some(false)
    } else if found_anywhere {
        Some(true)
    } else {
        Some(false)
    }
}

/// The current mode of `RUN_ANY_IN_BACKGROUND` from `cmd appops get` output, e.g.
/// `RUN_ANY_IN_BACKGROUND: allow`. `None` when the op line is missing or unparseable.
fn parse_appops_get(stdout: &[u8]) -> Option<String> {
    let text = std::str::from_utf8(stdout).ok()?;
    for line in text.lines() {
        let (op, mode) = line.trim().split_once(':')?;
        if op.trim() == APPOPS_BACKGROUND_OP {
            let mode = mode.trim().to_ascii_lowercase();
            return is_valid_appops_mode(&mode).then_some(mode);
        }
    }
    None
}

/// The current standby bucket from `am get-standby-bucket` output, a bare number.
/// `None` when it is not one of the five known buckets.
fn parse_standby_bucket(stdout: &[u8]) -> Option<u8> {
    let text = std::str::from_utf8(stdout).ok()?;
    let value: u8 = text.trim().parse().ok()?;
    is_valid_standby_bucket(value).then_some(value)
}

fn is_valid_appops_mode(mode: &str) -> bool {
    matches!(mode, "allow" | "ignore" | "deny" | "default")
}

fn is_valid_standby_bucket(bucket: u8) -> bool {
    matches!(bucket, 10 | 20 | 30 | 40 | 50)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn whitelist_probe_reads_the_user_section_only() {
        let output = b"System whitelist:\n  com.android.cellbroadcastreceiver\n  com.tencent.mm\nUser whitelist:\n  com.example.chat\n";
        assert_eq!(
            parse_deviceidle_whitelist(output, "com.example.chat"),
            Some(true)
        );
        // System-whitelisted only: not ours to remove, so not counted.
        assert_eq!(
            parse_deviceidle_whitelist(output, "com.tencent.mm"),
            Some(false)
        );
        assert_eq!(
            parse_deviceidle_whitelist(output, "com.other.app"),
            Some(false)
        );
    }

    #[test]
    fn whitelist_probe_falls_back_without_section_headers() {
        let output = b"com.example.chat\ncom.other.app\n";
        assert_eq!(
            parse_deviceidle_whitelist(output, "com.example.chat"),
            Some(true)
        );
        assert_eq!(
            parse_deviceidle_whitelist(output, "com.missing"),
            Some(false)
        );
    }

    #[test]
    fn whitelist_probe_needs_an_exact_line_match() {
        let output = b"User whitelist:\n  com.example.chat2\n";
        assert_eq!(
            parse_deviceidle_whitelist(output, "com.example.chat"),
            Some(false)
        );
        assert_eq!(parse_deviceidle_whitelist(b"\xff\xfe", "com.example.chat"), None);
    }

    #[test]
    fn appops_probe_parses_the_mode_line() {
        assert_eq!(
            parse_appops_get(b"RUN_ANY_IN_BACKGROUND: allow\n"),
            Some("allow".to_owned())
        );
        assert_eq!(
            parse_appops_get(b"RUN_ANY_IN_BACKGROUND: ignore\n"),
            Some("ignore".to_owned())
        );
        assert_eq!(parse_appops_get(b"No operations.\n"), None);
        assert_eq!(parse_appops_get(b"RUN_ANY_IN_BACKGROUND: bogus\n"), None);
    }

    #[test]
    fn standby_bucket_probe_accepts_only_known_buckets() {
        assert_eq!(parse_standby_bucket(b"10\n"), Some(10));
        assert_eq!(parse_standby_bucket(b"  40  "), Some(40));
        assert_eq!(parse_standby_bucket(b"5\n"), None);
        assert_eq!(parse_standby_bucket(b"active\n"), None);
        assert_eq!(parse_standby_bucket(b""), None);
    }

    #[test]
    fn exemption_state_round_trips_through_the_persisted_file() {
        let dir = std::env::temp_dir().join(format!(
            "droidbridge-antifreeze-test-{}",
            std::process::id()
        ));
        let _ = fs::create_dir_all(&dir);
        let path = dir.join("shadow-antifreeze.json");
        let exemption = Exemption {
            package_name: "com.example.chat".to_owned(),
            display_id: 7,
            was_whitelisted: false,
            prev_appops: Some("ignore".to_owned()),
            prev_standby_bucket: Some(40),
            applied_whitelist: true,
            applied_appops: true,
            applied_bucket: true,
        };
        persist(&path, &exemption).unwrap();
        assert_eq!(load_persisted(&path), Some(exemption));
        {
            use std::os::unix::fs::PermissionsExt;
            assert_eq!(
                fs::metadata(&path).unwrap().permissions().mode() & 0o777,
                0o600
            );
        }
        let _ = fs::remove_file(&path);
        let _ = fs::remove_dir(&dir);
        assert_eq!(load_persisted(&path), None);
    }
}
