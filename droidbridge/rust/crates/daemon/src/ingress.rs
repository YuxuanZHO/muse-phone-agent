//! The root edition's MCP ingress: the loopback listener runs in this daemon from the settings it
//! owns, and serves the Runtime host while one is active. The frontend changes the settings only
//! through the operations here, each of which commits before it applies and answers with the
//! committed state.

use crate::settings::SettingsStore;
use runtime::{EXECUTED_TASKS_FILE, McpFacade, McpHost, McpListener, NodeService};
use serde_json::{Value, json};
use std::sync::{Arc, Mutex};

const LISTENER_FAILED: &str = "MCP_LISTENER_FAILED";
const RUNTIME_UNAVAILABLE: &str = "RUNTIME_UNAVAILABLE";

pub(crate) struct DaemonIngress<H> {
    settings: SettingsStore,
    port: u16,
    product_version: String,
    host: Option<H>,
    listener: Option<(McpListener, String)>,
    listener_failed: bool,
    /// One node service for the daemon's lifetime: recreating it on every
    /// listener restart would drop the 10-minute idempotency window.
    node: Arc<Mutex<NodeService>>,
}

impl<H: McpHost + Clone + 'static> DaemonIngress<H> {
    pub(crate) fn new(settings: SettingsStore, port: u16) -> Self {
        // The executed-tasks table is adopted from the state base, so a
        // daemon restart still replays a retried task instead of
        // re-executing it.
        let node = Arc::new(Mutex::new(NodeService::with_persistent_tasks(
            settings.state_base().join(EXECUTED_TASKS_FILE),
        )));
        Self {
            settings,
            port,
            product_version: env!("CARGO_PKG_VERSION").to_owned(),
            host: None,
            listener: None,
            listener_failed: false,
            node,
        }
    }

    /// Serves [host], or nothing while it is none; both stop what served the previous host.
    pub(crate) fn attach(&mut self, host: Option<H>) {
        self.stop_listener();
        self.host = host;
        self.reconcile();
    }

    /// Brings the listener to the committed settings.
    pub(crate) fn reconcile(&mut self) {
        let mcp = self.settings.mcp().ok().filter(|settings| settings.enabled);
        self.reconcile_listener(mcp.map(|settings| settings.token));
    }

    pub(crate) fn mcp_settings(&mut self) -> Value {
        match self.settings.mcp() {
            Ok(settings) => self.mcp_status(settings.enabled),
            Err(_) => failure("IO_ERROR"),
        }
    }

    pub(crate) fn mcp_set_enabled(&mut self, enabled: bool) -> Value {
        let Ok(mut settings) = self.settings.mcp() else {
            return failure("IO_ERROR");
        };
        if settings.enabled != enabled {
            settings.enabled = enabled;
            if self.settings.commit_mcp(&settings).is_err() {
                return failure("IO_ERROR");
            }
        }
        self.reconcile_listener(enabled.then(|| settings.token.clone()));
        self.mcp_status(enabled)
    }

    pub(crate) fn mcp_rotate(&mut self) -> Value {
        let Ok(mut settings) = self.settings.mcp() else {
            return failure("IO_ERROR");
        };
        let Ok(token) = crate::settings::new_token() else {
            return failure("IO_ERROR");
        };
        settings.token = token;
        if self.settings.commit_mcp(&settings).is_err() {
            return failure("IO_ERROR");
        }
        self.reconcile_listener(settings.enabled.then(|| settings.token.clone()));
        self.mcp_status(settings.enabled)
    }

    pub(crate) fn mcp_reveal(&self) -> Value {
        match self.settings.mcp() {
            Ok(settings) => json!({"schema_version": 1, "token": settings.token}),
            Err(_) => failure("IO_ERROR"),
        }
    }

    fn mcp_status(&self, enabled: bool) -> Value {
        let running = self
            .listener
            .as_ref()
            .is_some_and(|(listener, _)| listener.state() == "running");
        let reason = if !enabled || running {
            None
        } else if self.host.is_none() {
            Some(RUNTIME_UNAVAILABLE)
        } else if self.listener_failed || self.listener.is_some() {
            Some(LISTENER_FAILED)
        } else {
            None
        };
        let state = match (reason, running) {
            (Some(_), _) => "failed",
            (None, true) => "running",
            (None, false) => "stopped",
        };
        let mut status = json!({
            "schema_version": 1,
            "enabled": enabled,
            "listener": state,
            "endpoint": format!("http://127.0.0.1:{}/mcp", self.port),
            "protocol_version": runtime::MCP_PROTOCOL_VERSION,
        });
        if let Some(reason) = reason {
            status["reason"] = Value::from(reason);
        }
        status
    }

    fn reconcile_listener(&mut self, token: Option<String>) {
        let (Some(token), Some(host)) = (token, self.host.clone()) else {
            self.stop_listener();
            return;
        };
        if let Some((listener, current)) = &mut self.listener {
            if listener.state() == "running" {
                if *current != token {
                    if listener.set_token(token.clone()).is_ok() {
                        *current = token;
                    } else {
                        // A listener still holding the replaced token must not keep serving.
                        self.stop_listener();
                        self.listener_failed = true;
                    }
                }
                return;
            }
            self.stop_listener();
        }
        let started = McpFacade::new(host, self.product_version.clone()).and_then(|facade| {
            McpListener::start_with_token_file_and_node(
                self.port,
                token.clone(),
                Some(self.settings.mcp_path()),
                facade,
                Arc::clone(&self.node),
            )
        });
        match started {
            Ok(listener) => {
                self.listener = Some((listener, token));
                self.listener_failed = false;
            }
            Err(_) => self.listener_failed = true,
        }
    }

    fn stop_listener(&mut self) {
        if let Some((listener, _)) = self.listener.take() {
            listener.stop();
        }
        self.listener_failed = false;
    }
}

impl<H> Drop for DaemonIngress<H> {
    fn drop(&mut self) {
        if let Some((listener, _)) = self.listener.take() {
            listener.stop();
        }
    }
}

fn failure(code: &str) -> Value {
    json!({"schema_version": 1, "error": code})
}
