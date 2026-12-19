//! Transport: how the pool actually calls a provider.
//!
//! The pool logic depends only on the [`Transport`] trait, so unit tests run
//! against [`fake::FakeTransport`] with scripted responses and no network.
//! [`ReqwestTransport`] is the real implementation: OpenAI-compatible
//! `POST {base_url}/v1/chat/completions` with a Bearer key.
//!
//! The API key is sent only in the `Authorization` header of the request to
//! the credential's own `base_url`; it never appears in an error message.

use crate::PoolCredential;
use serde::{Deserialize, Serialize};
use std::time::{Duration, Instant};

/// One chat message in an OpenAI-compatible request.
#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ChatMessage {
    pub role: String,
    pub content: String,
}

/// Request the pool sends to one credential.
#[derive(Clone, Debug)]
pub struct ChatRequest {
    pub messages: Vec<ChatMessage>,
    pub max_tokens: u32,
    pub temperature: f32,
}

/// Successful model reply, as returned to the pool caller.
#[derive(Clone, Debug)]
pub struct ChatResponse {
    pub content: String,
    pub total_tokens: Option<u64>,
    /// Which credential served the request.
    pub credential_id: String,
    pub latency_ms: u64,
}

/// Raw outcome of one HTTP attempt (before the pool classifies it).
#[derive(Clone, Debug)]
pub struct TransportResponse {
    pub status: u16,
    pub content: String,
    pub total_tokens: Option<u64>,
    pub latency_ms: u64,
}

/// Why one HTTP attempt failed. Carries no key and no response body.
#[derive(Clone, Debug)]
pub enum TransportError {
    /// Provider answered with an HTTP error status.
    Http { status: u16, latency_ms: u64 },
    /// No reply within the timeout.
    Timeout { elapsed_ms: u64 },
    /// Could not reach the provider at all (DNS/TLS/connection).
    Network(String),
    /// 2xx reply that is not a usable chat completion.
    InvalidResponse(String),
}

impl TransportError {
    /// Latency of the failed attempt, when measured.
    pub fn latency_ms(&self) -> Option<u64> {
        match self {
            TransportError::Http { latency_ms, .. } => Some(*latency_ms),
            TransportError::Timeout { elapsed_ms } => Some(*elapsed_ms),
            _ => None,
        }
    }
}

impl std::fmt::Display for TransportError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            TransportError::Http { status, .. } => write!(f, "HTTP {status}"),
            TransportError::Timeout { elapsed_ms } => {
                write!(f, "timeout after {elapsed_ms} ms")
            }
            TransportError::Network(message) => write!(f, "network error: {message}"),
            TransportError::InvalidResponse(message) => {
                write!(f, "invalid response: {message}")
            }
        }
    }
}

impl std::error::Error for TransportError {}

/// One HTTP call to one credential. Implementations must be cheap to clone
/// or share state internally; the pool holds one transport for its lifetime.
pub trait Transport: Send + Sync {
    fn chat(
        &self,
        credential: &PoolCredential,
        request: &ChatRequest,
    ) -> impl std::future::Future<Output = Result<TransportResponse, TransportError>> + Send;
}

/// Real OpenAI-compatible HTTP transport over reqwest/rustls.
pub struct ReqwestTransport {
    client: reqwest::Client,
}

impl ReqwestTransport {
    /// `timeout` bounds a single attempt (connect + read).
    pub fn new(timeout: Duration) -> Result<Self, String> {
        // The workspace builds reqwest with `rustls-no-provider`, so install
        // the ring provider once (no-op if another part already did).
        let _ = rustls::crypto::ring::default_provider().install_default();
        let client = reqwest::Client::builder()
            .timeout(timeout)
            .build()
            .map_err(|error| format!("http client failed: {error}"))?;
        Ok(Self { client })
    }
}

impl Transport for ReqwestTransport {
    async fn chat(
        &self,
        credential: &PoolCredential,
        request: &ChatRequest,
    ) -> Result<TransportResponse, TransportError> {
        let body = serde_json::json!({
            "model": credential.model,
            "messages": request.messages,
            "max_tokens": request.max_tokens,
            "temperature": request.temperature,
        });
        let started = Instant::now();
        let response = self
            .client
            .post(format!("{}/v1/chat/completions", credential.base_url))
            .header("Authorization", format!("Bearer {}", credential.api_key))
            .json(&body)
            .send()
            .await;
        let elapsed_ms = started.elapsed().as_millis() as u64;
        let response = match response {
            Ok(response) => response,
            Err(error) if error.is_timeout() => {
                return Err(TransportError::Timeout { elapsed_ms });
            }
            Err(error) => {
                return Err(TransportError::Network(error.to_string()));
            }
        };
        let status = response.status().as_u16();
        let text = response
            .text()
            .await
            .map_err(|error| TransportError::Network(error.to_string()))?;
        let latency_ms = started.elapsed().as_millis() as u64;
        if !(200..300).contains(&status) {
            return Err(TransportError::Http { status, latency_ms });
        }
        let value: serde_json::Value = serde_json::from_str(&text)
            .map_err(|_| TransportError::InvalidResponse("reply is not JSON".to_owned()))?;
        let content = value
            .pointer("/choices/0/message/content")
            .and_then(serde_json::Value::as_str)
            .map(ToOwned::to_owned)
            .filter(|content| !content.trim().is_empty())
            .ok_or_else(|| {
                TransportError::InvalidResponse("no message content in reply".to_owned())
            })?;
        let total_tokens = value
            .pointer("/usage/total_tokens")
            .and_then(|v| v.as_u64());
        Ok(TransportResponse {
            status,
            content,
            total_tokens,
            latency_ms,
        })
    }
}

/// Scripted transport for tests: each credential id maps to a queue of
/// canned outcomes, popped in order. No network is touched.
#[cfg(test)]
pub mod fake {
    use super::*;
    use std::collections::{HashMap, VecDeque};
    use std::sync::Mutex;

    pub struct FakeTransport {
        script: Mutex<HashMap<String, VecDeque<Result<TransportResponse, TransportError>>>>,
        calls: Mutex<HashMap<String, usize>>,
    }

    impl FakeTransport {
        pub fn new(
            script: HashMap<String, VecDeque<Result<TransportResponse, TransportError>>>,
        ) -> Self {
            Self {
                script: Mutex::new(script),
                calls: Mutex::new(HashMap::new()),
            }
        }

        pub fn calls_for(&self, credential_id: &str) -> usize {
            self.calls
                .lock()
                .map(|calls| calls.get(credential_id).copied().unwrap_or(0))
                .unwrap_or(0)
        }
    }

    impl Transport for FakeTransport {
        async fn chat(
            &self,
            credential: &PoolCredential,
            _request: &ChatRequest,
        ) -> Result<TransportResponse, TransportError> {
            if let Ok(mut calls) = self.calls.lock() {
                *calls.entry(credential.id.clone()).or_insert(0) += 1;
            }
            let mut script = self.script.lock().expect("fake script lock");
            match script.get_mut(&credential.id).and_then(VecDeque::pop_front) {
                Some(outcome) => outcome,
                None => Err(TransportError::Network(format!(
                    "no scripted response left for {}",
                    credential.id
                ))),
            }
        }
    }
}
