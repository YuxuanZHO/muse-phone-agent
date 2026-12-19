//! Account / API Pool engine.
//!
//! Independent core logic (no UI): a pool of [`PoolCredential`]s (one per
//! account/API key) with priority-ordered failover, per-key health state,
//! exponential cooldown backoff, and a structured `POOL_EXHAUSTED` error.
//!
//! Rules (see `README.md`):
//! * Selection: enabled, non-cooldown credentials, lowest `priority` first
//!   (lower number = tried first); round-robin within the same priority.
//! * 401/403 -> [`CredentialState::AuthFailed`], no retry of that key.
//! * 429 / 5xx / timeout -> [`CredentialState::Cooldown`], backoff 60s,
//!   doubling to a 300s cap, and an immediate switch to the next key.
//! * A cooldown that expired is probed again on the next request.
//! * Every credential is tried at most once per request: no infinite loop.
//! * All keys down -> [`PoolError::Exhausted`] with a per-key reason list
//!   plus a fallback hint.
//! * API keys are never logged in full: [`PoolCredential`] has a hand-written
//!   `Debug` impl and [`PoolCredential::masked_api_key`]; error reasons
//!   carry only HTTP status / error kind, never a key or response body.

use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, HashMap};
use std::fmt;
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

pub mod transport;

use transport::{ChatRequest, ChatResponse, Transport, TransportError};

/// Backoff base (seconds) for a 429/5xx/timeout failure.
pub const COOLDOWN_BASE_SECS: u64 = 60;
/// Backoff cap (seconds).
pub const COOLDOWN_MAX_SECS: u64 = 300;

// ---- Clock ----------------------------------------------------------------

/// Millisecond epoch clock; injectable so tests can fast-forward cooldowns.
pub trait Clock: Send + Sync {
    fn now_millis(&self) -> u64;
}

/// Wall-clock implementation.
#[derive(Debug, Default, Clone, Copy)]
pub struct SystemClock;

impl Clock for SystemClock {
    fn now_millis(&self) -> u64 {
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0)
    }
}

/// Manually advanced clock for tests (and deterministic tooling).
#[derive(Debug, Default)]
pub struct ManualClock {
    now: std::sync::Mutex<u64>,
}

impl ManualClock {
    pub fn new(now_millis: u64) -> Self {
        Self {
            now: std::sync::Mutex::new(now_millis),
        }
    }

    pub fn set(&self, now_millis: u64) {
        if let Ok(mut guard) = self.now.lock() {
            *guard = now_millis;
        }
    }

    pub fn advance(&self, millis: u64) {
        if let Ok(mut guard) = self.now.lock() {
            *guard = guard.saturating_add(millis);
        }
    }
}

impl Clock for ManualClock {
    fn now_millis(&self) -> u64 {
        self.now.lock().map(|g| *g).unwrap_or(0)
    }
}

// ---- Types ----------------------------------------------------------------

/// Provider flavour. A plain string newtype: the pool speaks OpenAI-compatible
/// HTTP everywhere, so new providers need no code change.
#[derive(Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(transparent)]
pub struct ProviderType(pub String);

impl ProviderType {
    pub const OPENAI_COMPATIBLE: &'static str = "openai_compatible";
    pub const KESALLY: &'static str = "kesally";

    pub fn openai_compatible() -> Self {
        Self(Self::OPENAI_COMPATIBLE.to_owned())
    }

    pub fn kesally() -> Self {
        Self(Self::KESALLY.to_owned())
    }

    pub fn custom(name: impl Into<String>) -> Self {
        Self(name.into())
    }
}

impl fmt::Debug for ProviderType {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_tuple("ProviderType").field(&self.0).finish()
    }
}

impl fmt::Display for ProviderType {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

/// Runtime health of one credential.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum CredentialState {
    /// Usable.
    Healthy,
    /// Backing off after 429/5xx/timeout until `cooldown_until`.
    Cooldown,
    /// 401/403: the key is wrong/revoked. Sticky until an operator
    /// re-enables it (see [`Pool::reenable`]); never auto-retried.
    AuthFailed,
    /// Administratively disabled (mirrors `enabled == false`).
    Disabled,
}

/// One account / API key in the pool.
#[derive(Clone, Serialize, Deserialize)]
pub struct PoolCredential {
    /// Stable id, e.g. `"kesally-main"`.
    pub id: String,
    pub provider_type: ProviderType,
    /// e.g. `https://work.h.kesally.ren` (no trailing slash).
    pub base_url: String,
    /// Full secret. Never printed: see the manual `Debug` impl and
    /// [`PoolCredential::masked_api_key`].
    pub api_key: String,
    pub model: String,
    /// Lower number = tried first.
    pub priority: u32,
    /// Admin toggle. `false` behaves like [`CredentialState::Disabled`].
    pub enabled: bool,
    pub state: CredentialState,
    /// Epoch millis when a cooldown ends; `None` when not cooling down.
    pub cooldown_until: Option<u64>,
    /// Latency of the most recent attempt, if any.
    pub last_latency_ms: Option<u64>,
    /// Consecutive failures (drives the backoff; reset on success).
    pub fail_count: u32,
    pub success_count: u64,
}

impl PoolCredential {
    pub fn new(
        id: impl Into<String>,
        provider_type: ProviderType,
        base_url: impl Into<String>,
        api_key: impl Into<String>,
        model: impl Into<String>,
        priority: u32,
    ) -> Self {
        Self {
            id: id.into(),
            provider_type,
            base_url: base_url.into().trim_end_matches('/').to_owned(),
            api_key: api_key.into(),
            model: model.into(),
            priority,
            enabled: true,
            state: CredentialState::Healthy,
            cooldown_until: None,
            last_latency_ms: None,
            fail_count: 0,
            success_count: 0,
        }
    }

    /// `sk-…abcd` style mask: first 4 + last 4 chars, `****` for short keys.
    /// The full key never appears in logs, display output, or error text.
    pub fn masked_api_key(&self) -> String {
        let key = self.api_key.as_str();
        let chars: Vec<char> = key.chars().collect();
        if chars.len() <= 8 {
            return "****".to_owned();
        }
        let head: String = chars.iter().take(4).collect();
        let tail: String = chars.iter().skip(chars.len() - 4).collect();
        format!("{head}…{tail}")
    }

    /// Public summary for status/UI/logs: same fields as the credential
    /// except the key, which is masked.
    pub fn public_summary(&self) -> serde_json::Value {
        serde_json::json!({
            "id": self.id,
            "provider_type": self.provider_type.0,
            "base_url": self.base_url,
            "api_key": self.masked_api_key(),
            "model": self.model,
            "priority": self.priority,
            "enabled": self.enabled,
            "state": self.state,
            "cooldown_until": self.cooldown_until,
            "last_latency_ms": self.last_latency_ms,
            "fail_count": self.fail_count,
            "success_count": self.success_count,
        })
    }
}

/// `Debug` deliberately masks the key (derived `Debug` would leak it).
impl fmt::Debug for PoolCredential {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("PoolCredential")
            .field("id", &self.id)
            .field("provider_type", &self.provider_type)
            .field("base_url", &self.base_url)
            .field("api_key", &self.masked_api_key())
            .field("model", &self.model)
            .field("priority", &self.priority)
            .field("enabled", &self.enabled)
            .field("state", &self.state)
            .field("cooldown_until", &self.cooldown_until)
            .field("last_latency_ms", &self.last_latency_ms)
            .field("fail_count", &self.fail_count)
            .field("success_count", &self.success_count)
            .finish()
    }
}

/// Why one credential could not serve a request.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct CredentialFailure {
    pub credential_id: String,
    pub state: CredentialState,
    /// Short reason: HTTP status / error kind only, never a key or body.
    pub reason: String,
}

/// Structured payload for a fully exhausted pool.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct PoolExhausted {
    /// Always `"POOL_EXHAUSTED"`.
    pub code: String,
    /// One entry per credential that was considered (attempted or skipped).
    pub reasons: Vec<CredentialFailure>,
    /// What to do next (human hint, e.g. re-enable a key in app settings).
    pub fallback: Option<String>,
}

impl PoolExhausted {
    fn new(reasons: Vec<CredentialFailure>) -> Self {
        Self {
            code: "POOL_EXHAUSTED".to_owned(),
            reasons,
            fallback: Some(
                "no usable API key: check the pool credentials in app settings, \
                 re-enable a key, or add a new one"
                    .to_owned(),
            ),
        }
    }
}

impl fmt::Display for PoolExhausted {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let parts: Vec<String> = self
            .reasons
            .iter()
            .map(|r| format!("{} ({:?}): {}", r.credential_id, r.state, r.reason))
            .collect();
        write!(f, "POOL_EXHAUSTED [{}]", parts.join("; "))
    }
}

/// Errors from [`Pool::chat_completions`].
#[derive(Clone, Debug)]
pub enum PoolError {
    /// Every credential failed or was unusable; see per-key reasons.
    Exhausted(PoolExhausted),
    /// The request itself was invalid (e.g. empty messages).
    InvalidRequest(String),
}

impl PoolError {
    pub fn exhausted(&self) -> Option<&PoolExhausted> {
        match self {
            PoolError::Exhausted(inner) => Some(inner),
            _ => None,
        }
    }
}

impl fmt::Display for PoolError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            PoolError::Exhausted(inner) => write!(f, "{inner}"),
            PoolError::InvalidRequest(reason) => write!(f, "invalid request: {reason}"),
        }
    }
}

impl std::error::Error for PoolError {}

// ---- Backoff ---------------------------------------------------------------

/// Cooldown for the `fail_count`-th consecutive failure (1-based):
/// 60s, 120s, 240s, then capped at 300s.
pub fn backoff_secs(fail_count: u32) -> u64 {
    if fail_count == 0 {
        return COOLDOWN_BASE_SECS;
    }
    let shift = fail_count.saturating_sub(1).min(3);
    (COOLDOWN_BASE_SECS << shift).min(COOLDOWN_MAX_SECS)
}

// ---- Pool ------------------------------------------------------------------

/// The pool. Owns the credentials and the [`Transport`] used to call them.
///
/// `chat_completions` is the only entry point that performs network I/O;
/// everything else is pure state management, so it stays unit-testable with
/// a fake transport and a [`ManualClock`].
pub struct Pool<T: Transport> {
    credentials: Vec<PoolCredential>,
    transport: T,
    clock: Arc<dyn Clock>,
    /// Round-robin cursor per priority level (next start index).
    rr_counters: HashMap<u32, usize>,
}

impl<T: Transport> Pool<T> {
    pub fn new(credentials: Vec<PoolCredential>, transport: T) -> Self {
        Self::with_clock(credentials, transport, Arc::new(SystemClock))
    }

    pub fn with_clock(
        credentials: Vec<PoolCredential>,
        transport: T,
        clock: Arc<dyn Clock>,
    ) -> Self {
        Self {
            credentials,
            transport,
            clock,
            rr_counters: HashMap::new(),
        }
    }

    pub fn credentials(&self) -> &[PoolCredential] {
        &self.credentials
    }

    /// Public (key-masked) snapshot for status display / logging.
    pub fn public_summary(&self) -> Vec<serde_json::Value> {
        self.credentials
            .iter()
            .map(PoolCredential::public_summary)
            .collect()
    }

    /// Add a credential (id must be unique).
    pub fn add(&mut self, credential: PoolCredential) -> Result<(), String> {
        if self.credentials.iter().any(|c| c.id == credential.id) {
            return Err(format!("duplicate credential id: {}", credential.id));
        }
        self.credentials.push(credential);
        Ok(())
    }

    /// Remove a credential by id; returns whether one was removed.
    pub fn remove(&mut self, id: &str) -> bool {
        let before = self.credentials.len();
        self.credentials.retain(|c| c.id != id);
        self.credentials.len() != before
    }

    /// Re-enable a credential stuck in [`CredentialState::AuthFailed`]
    /// (operator pasted a fresh key) or [`CredentialState::Disabled`].
    /// Resets failure state so the key is tried again.
    pub fn reenable(&mut self, id: &str) -> bool {
        let Some(cred) = self.credentials.iter_mut().find(|c| c.id == id) else {
            return false;
        };
        cred.enabled = true;
        cred.state = CredentialState::Healthy;
        cred.cooldown_until = None;
        cred.fail_count = 0;
        true
    }

    /// Enable/disable a credential by id.
    pub fn set_enabled(&mut self, id: &str, enabled: bool) -> bool {
        let Some(cred) = self.credentials.iter_mut().find(|c| c.id == id) else {
            return false;
        };
        cred.enabled = enabled;
        if !enabled {
            cred.state = CredentialState::Disabled;
            cred.cooldown_until = None;
        } else if cred.state == CredentialState::Disabled {
            cred.state = CredentialState::Healthy;
        }
        true
    }

    /// Ordered candidate credential indices for one request: lowest priority
    /// first, round-robin start within each priority level. Expired
    /// cooldowns are probed: the credential returns to `Healthy` here and
    /// is tried again by this request.
    fn ordered_candidates(&mut self, now: u64) -> Vec<usize> {
        let mut by_priority: BTreeMap<u32, Vec<usize>> = BTreeMap::new();
        for (index, cred) in self.credentials.iter_mut().enumerate() {
            if !cred.enabled || cred.state == CredentialState::Disabled {
                continue;
            }
            if cred.state == CredentialState::AuthFailed {
                continue;
            }
            if cred.state == CredentialState::Cooldown {
                match cred.cooldown_until {
                    // Still cooling down: skip.
                    Some(until) if until > now => continue,
                    // Expired: probe — back to Healthy for this request.
                    _ => {
                        cred.state = CredentialState::Healthy;
                        cred.cooldown_until = None;
                    }
                }
            }
            by_priority.entry(cred.priority).or_default().push(index);
        }
        let mut ordered = Vec::new();
        for (priority, mut indices) in by_priority {
            if indices.len() > 1 {
                let cursor = self.rr_counters.entry(priority).or_insert(0);
                let rotate = *cursor % indices.len();
                indices.rotate_left(rotate);
                *cursor = cursor.wrapping_add(1);
            }
            ordered.extend(indices);
        }
        ordered
    }

    /// Per-credential reasons for why nothing is usable (used when the
    /// candidate list is empty, so `POOL_EXHAUSTED` still explains itself).
    fn unusable_reasons(&self, now: u64) -> Vec<CredentialFailure> {
        self.credentials
            .iter()
            .map(|cred| {
                let reason = if !cred.enabled || cred.state == CredentialState::Disabled {
                    "disabled".to_owned()
                } else if cred.state == CredentialState::AuthFailed {
                    "auth failed (HTTP 401/403); key needs replacement".to_owned()
                } else if cred.state == CredentialState::Cooldown {
                    match cred.cooldown_until {
                        Some(until) if until > now => {
                            format!("cooling down until {until} ms epoch")
                        }
                        _ => "cooling down".to_owned(),
                    }
                } else {
                    "not eligible".to_owned()
                };
                CredentialFailure {
                    credential_id: cred.id.clone(),
                    state: cred.state,
                    reason,
                }
            })
            .collect()
    }

    /// One chat completion with failover across the pool.
    ///
    /// Each credential is tried at most once; the attempt order is fixed
    /// before the first try, so this always terminates.
    pub async fn chat_completions(
        &mut self,
        request: ChatRequest,
    ) -> Result<ChatResponse, PoolError> {
        if request.messages.is_empty() {
            return Err(PoolError::InvalidRequest(
                "messages must not be empty".to_owned(),
            ));
        }
        let now = self.clock.now_millis();
        let candidates = self.ordered_candidates(now);
        if candidates.is_empty() {
            return Err(PoolError::Exhausted(PoolExhausted::new(
                self.unusable_reasons(now),
            )));
        }
        let mut failures: Vec<CredentialFailure> = Vec::new();
        for index in candidates {
            let attempt_now = self.clock.now_millis();
            let outcome = {
                let cred = &self.credentials[index];
                self.transport.chat(cred, &request).await
            };
            let cred = &mut self.credentials[index];
            match outcome {
                Ok(response) => {
                    cred.last_latency_ms = Some(response.latency_ms);
                    cred.success_count += 1;
                    cred.fail_count = 0;
                    cred.state = CredentialState::Healthy;
                    cred.cooldown_until = None;
                    return Ok(ChatResponse {
                        content: response.content,
                        total_tokens: response.total_tokens,
                        credential_id: cred.id.clone(),
                        latency_ms: response.latency_ms,
                    });
                }
                Err(error) => {
                    let (state, reason) = classify_failure(&error);
                    cred.last_latency_ms = Some(error.latency_ms().unwrap_or(0));
                    cred.fail_count += 1;
                    match state {
                        CredentialState::AuthFailed => {
                            cred.state = CredentialState::AuthFailed;
                            cred.cooldown_until = None;
                        }
                        CredentialState::Cooldown => {
                            let secs = backoff_secs(cred.fail_count);
                            cred.state = CredentialState::Cooldown;
                            cred.cooldown_until = Some(attempt_now.saturating_add(secs * 1000));
                        }
                        // Other 4xx / malformed reply: key health is
                        // unchanged, but this request moves to the next key.
                        _ => {}
                    }
                    failures.push(CredentialFailure {
                        credential_id: cred.id.clone(),
                        state: cred.state,
                        reason,
                    });
                }
            }
        }
        Err(PoolError::Exhausted(PoolExhausted::new(failures)))
    }
}

/// Classify a transport failure into a credential state + short reason.
/// Response bodies are never included (they may contain provider internals).
fn classify_failure(error: &TransportError) -> (CredentialState, String) {
    match error {
        TransportError::Http { status, .. } => {
            if *status == 401 || *status == 403 {
                (
                    CredentialState::AuthFailed,
                    format!("HTTP {status} (unauthorized/forbidden)"),
                )
            } else if *status == 429 || *status >= 500 {
                (
                    CredentialState::Cooldown,
                    format!("HTTP {status} (rate limited/server error)"),
                )
            } else {
                (
                    CredentialState::Healthy,
                    format!("HTTP {status} (request error)"),
                )
            }
        }
        TransportError::Timeout { elapsed_ms } => (
            CredentialState::Cooldown,
            format!("timeout after {elapsed_ms} ms"),
        ),
        TransportError::Network(message) => (
            CredentialState::Cooldown,
            format!("network error: {message}"),
        ),
        TransportError::InvalidResponse(message) => (
            CredentialState::Healthy,
            format!("invalid response: {message}"),
        ),
    }
}

#[cfg(test)]
mod tests {
    use super::transport::fake::FakeTransport;
    use super::transport::{ChatMessage, TransportError, TransportResponse};
    use super::*;
    use std::collections::VecDeque;

    const NOW: u64 = 1_700_000_000_000;

    fn cred(id: &str, priority: u32) -> PoolCredential {
        PoolCredential::new(
            id,
            ProviderType::kesally(),
            "https://work.h.kesally.ren",
            format!("sk-test-key-{id}-secret-value"),
            "glm-5.3-flash",
            priority,
        )
    }

    fn req() -> ChatRequest {
        ChatRequest {
            messages: vec![ChatMessage {
                role: "user".to_owned(),
                content: "hi".to_owned(),
            }],
            max_tokens: 200,
            temperature: 0.2,
        }
    }

    fn ok(content: &str) -> Result<TransportResponse, TransportError> {
        Ok(TransportResponse {
            status: 200,
            content: content.to_owned(),
            total_tokens: Some(42),
            latency_ms: 150,
        })
    }

    fn http(status: u16) -> Result<TransportResponse, TransportError> {
        Err(TransportError::Http {
            status,
            latency_ms: 50,
        })
    }

    fn pool_with(
        creds: Vec<PoolCredential>,
        script: Vec<(String, VecDeque<Result<TransportResponse, TransportError>>)>,
        clock: Arc<ManualClock>,
    ) -> Pool<FakeTransport> {
        let transport = FakeTransport::new(script.into_iter().collect());
        Pool::with_clock(creds, transport, clock)
    }

    #[tokio::test]
    async fn bad_key_fails_over_to_good_key() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("bad", 1), cred("good", 2)],
            vec![
                ("bad".to_owned(), VecDeque::from([http(401)])),
                ("good".to_owned(), VecDeque::from([ok("hello")])),
            ],
            clock,
        );
        let response = pool
            .chat_completions(req())
            .await
            .expect("failover succeeds");
        assert_eq!(response.credential_id, "good");
        assert_eq!(response.content, "hello");
        assert_eq!(response.total_tokens, Some(42));

        let bad = &pool.credentials()[0];
        assert_eq!(bad.state, CredentialState::AuthFailed);
        assert_eq!(bad.fail_count, 1);
        let good = &pool.credentials()[1];
        assert_eq!(good.state, CredentialState::Healthy);
        assert_eq!(good.success_count, 1);
        assert_eq!(good.fail_count, 0);
        assert_eq!(good.last_latency_ms, Some(150));
    }

    #[tokio::test]
    async fn auth_failed_key_is_not_retried_in_same_request() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("a", 1), cred("b", 1)],
            vec![
                ("a".to_owned(), VecDeque::from([http(401)])),
                ("b".to_owned(), VecDeque::from([http(403)])),
            ],
            clock,
        );
        let error = pool
            .chat_completions(req())
            .await
            .expect_err("all auth failed");
        let exhausted = error.exhausted().expect("POOL_EXHAUSTED");
        assert_eq!(exhausted.code, "POOL_EXHAUSTED");
        assert_eq!(exhausted.reasons.len(), 2);
        assert!(exhausted.fallback.is_some());
        // Each key tried exactly once: no infinite loop.
        assert_eq!(pool.transport.calls_for("a"), 1);
        assert_eq!(pool.transport.calls_for("b"), 1);
        assert!(
            pool.credentials()
                .iter()
                .all(|c| c.state == CredentialState::AuthFailed)
        );
    }

    #[tokio::test]
    async fn rate_limit_cools_down_for_60s_and_switches() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("slow", 1), cred("fast", 2)],
            vec![
                ("slow".to_owned(), VecDeque::from([http(429)])),
                ("fast".to_owned(), VecDeque::from([ok("ok")])),
            ],
            clock.clone(),
        );
        let response = pool
            .chat_completions(req())
            .await
            .expect("second key works");
        assert_eq!(response.credential_id, "fast");
        let slow = &pool.credentials()[0];
        assert_eq!(slow.state, CredentialState::Cooldown);
        assert_eq!(slow.cooldown_until, Some(NOW + 60_000));
        assert_eq!(slow.fail_count, 1);
    }

    #[tokio::test]
    async fn server_error_and_timeout_cool_down() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("a", 1), cred("b", 2)],
            vec![
                ("a".to_owned(), VecDeque::from([http(500)])),
                (
                    "b".to_owned(),
                    VecDeque::from([Err(TransportError::Timeout { elapsed_ms: 30_000 })]),
                ),
            ],
            clock,
        );
        let error = pool.chat_completions(req()).await.expect_err("both down");
        assert_eq!(error.exhausted().unwrap().reasons.len(), 2);
        assert!(
            pool.credentials()
                .iter()
                .all(|c| c.state == CredentialState::Cooldown)
        );
        assert_eq!(pool.transport.calls_for("a"), 1);
        assert_eq!(pool.transport.calls_for("b"), 1);
    }

    #[test]
    fn backoff_doubles_to_300s_cap() {
        assert_eq!(backoff_secs(1), 60);
        assert_eq!(backoff_secs(2), 120);
        assert_eq!(backoff_secs(3), 240);
        assert_eq!(backoff_secs(4), 300);
        assert_eq!(backoff_secs(10), 300);
    }

    #[tokio::test]
    async fn cooldown_backoff_grows_across_requests() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("only", 1)],
            vec![(
                "only".to_owned(),
                VecDeque::from([http(429), http(429), http(429), http(429)]),
            )],
            clock.clone(),
        );
        // 1st failure: 60s.
        assert!(pool.chat_completions(req()).await.is_err());
        assert_eq!(pool.credentials()[0].cooldown_until, Some(NOW + 60_000));
        // Still cooling down: not called again, exhausted with a reason.
        clock.advance(30_000);
        assert!(pool.chat_completions(req()).await.is_err());
        assert_eq!(pool.transport.calls_for("only"), 1);
        // Past expiry: probed again, fails again -> 120s from probe time.
        clock.advance(31_000);
        assert!(pool.chat_completions(req()).await.is_err());
        assert_eq!(pool.transport.calls_for("only"), 2);
        assert_eq!(
            pool.credentials()[0].cooldown_until,
            Some(NOW + 61_000 + 120_000)
        );
    }

    #[tokio::test]
    async fn disabled_key_never_called() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut off = cred("off", 1);
        off.enabled = false;
        off.state = CredentialState::Disabled;
        let mut pool = pool_with(
            vec![off, cred("on", 2)],
            vec![("on".to_owned(), VecDeque::from([ok("yes")]))],
            clock,
        );
        let response = pool
            .chat_completions(req())
            .await
            .expect("enabled key works");
        assert_eq!(response.credential_id, "on");
        assert_eq!(pool.transport.calls_for("off"), 0);
    }

    #[tokio::test]
    async fn all_down_reports_per_key_reasons() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("a", 1), cred("b", 2)],
            vec![
                ("a".to_owned(), VecDeque::from([http(401)])),
                ("b".to_owned(), VecDeque::from([http(503)])),
            ],
            clock,
        );
        let error = pool.chat_completions(req()).await.expect_err("all down");
        let exhausted = error.exhausted().unwrap();
        assert_eq!(exhausted.reasons.len(), 2);
        assert_eq!(exhausted.reasons[0].credential_id, "a");
        assert!(exhausted.reasons[0].reason.contains("401"));
        assert_eq!(exhausted.reasons[1].credential_id, "b");
        assert!(exhausted.reasons[1].reason.contains("503"));
        // Serializable structured error (what the caller / UI receives).
        let json = serde_json::to_string(exhausted).unwrap();
        assert!(json.contains("POOL_EXHAUSTED"));
        assert!(json.contains("fallback"));
        assert!(!json.contains("sk-test-key"));
    }

    #[tokio::test]
    async fn empty_pool_is_exhausted_not_a_loop() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(vec![], vec![], clock);
        let error = pool.chat_completions(req()).await.expect_err("no keys");
        let exhausted = error.exhausted().unwrap();
        assert_eq!(exhausted.code, "POOL_EXHAUSTED");
        assert!(exhausted.reasons.is_empty());
        assert!(exhausted.fallback.is_some());
    }

    #[tokio::test]
    async fn round_robin_within_same_priority() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("a", 1), cred("b", 1), cred("c", 2)],
            vec![
                ("a".to_owned(), VecDeque::from([ok("A1"), ok("A2")])),
                ("b".to_owned(), VecDeque::from([ok("B1"), ok("B2")])),
                ("c".to_owned(), VecDeque::from([ok("C1")])),
            ],
            clock,
        );
        // Same priority level rotates; the lower-priority key is never
        // reached while a same-level key succeeds.
        assert_eq!(
            pool.chat_completions(req()).await.unwrap().credential_id,
            "a"
        );
        assert_eq!(
            pool.chat_completions(req()).await.unwrap().credential_id,
            "b"
        );
        assert_eq!(
            pool.chat_completions(req()).await.unwrap().credential_id,
            "a"
        );
        assert_eq!(pool.transport.calls_for("c"), 0);
    }

    #[tokio::test]
    async fn success_resets_fail_count_and_records_latency() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("only", 1)],
            vec![(
                "only".to_owned(),
                VecDeque::from([Err(TransportError::Network("dns".to_owned())), ok("back")]),
            )],
            clock.clone(),
        );
        // First request fails (network -> cooldown 60s); second request
        // before expiry is exhausted without a call; after expiry it is
        // probed and succeeds, resetting fail_count.
        assert!(pool.chat_completions(req()).await.is_err());
        assert_eq!(pool.credentials()[0].fail_count, 1);
        clock.advance(61_000);
        let response = pool.chat_completions(req()).await.expect("probe succeeds");
        assert_eq!(response.credential_id, "only");
        let only = &pool.credentials()[0];
        assert_eq!(only.fail_count, 0);
        assert_eq!(only.success_count, 1);
        assert_eq!(only.last_latency_ms, Some(150));
        assert_eq!(only.state, CredentialState::Healthy);
    }

    #[tokio::test]
    async fn reenable_recovers_auth_failed_key() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(
            vec![cred("only", 1)],
            vec![("only".to_owned(), VecDeque::from([http(401), ok("fresh")]))],
            clock,
        );
        assert!(pool.chat_completions(req()).await.is_err());
        assert_eq!(pool.credentials()[0].state, CredentialState::AuthFailed);
        // Still auth-failed: not retried.
        assert!(pool.chat_completions(req()).await.is_err());
        assert_eq!(pool.transport.calls_for("only"), 1);
        // Operator replaces the key and re-enables it.
        assert!(pool.reenable("only"));
        assert_eq!(pool.chat_completions(req()).await.unwrap().content, "fresh");
    }

    #[test]
    fn api_key_never_leaks_in_debug_or_summary() {
        let c = cred("x", 1);
        let debug = format!("{c:?}");
        assert!(!debug.contains("sk-test-key-x-secret-value"));
        assert!(debug.contains(&c.masked_api_key()));
        assert_eq!(c.masked_api_key(), "sk-t…alue");
        let summary = c.public_summary();
        assert_eq!(summary["api_key"], c.masked_api_key());
        assert_eq!(summary["id"], "x");
        // Short keys mask fully.
        let mut short = cred("y", 1);
        short.api_key = "abc123".to_owned();
        assert_eq!(short.masked_api_key(), "****");
    }

    #[test]
    fn duplicate_ids_rejected() {
        let clock = Arc::new(ManualClock::new(NOW));
        let mut pool = pool_with(vec![cred("a", 1)], vec![], clock);
        assert!(pool.add(cred("a", 2)).is_err());
        assert!(pool.add(cred("b", 2)).is_ok());
        assert!(pool.remove("b"));
        assert!(!pool.remove("b"));
    }
}
