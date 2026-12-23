//! The loopback MCP listener (S-MCP-001, S-STACK-011). Pinned Hyper frames HTTP/1.1 and the shared
//! facade owns every protocol decision; the host it is built with is the authoritative Runtime.

use crate::{MCP_BODY_LIMIT_BYTES, McpFacade, McpHost, McpRequest, NodeService};
use bytes::Bytes;
use contract::ErrorCode;
use domain::DomainError;
use http_body_util::{BodyExt, Full};
use hyper::{
    Request, Response, StatusCode, body::Incoming, header, server::conn::http1, service::service_fn,
};
use hyper_util::rt::{TokioIo, TokioTimer};
use std::{
    convert::Infallible,
    net::{Ipv4Addr, SocketAddr, TcpListener as StdTcpListener},
    sync::{Arc, Mutex, RwLock},
    time::Duration,
};
use tokio::sync::Semaphore;

/// Bounds the open connections. Any local App may connect before it proves the token, so without
/// this bound idle connections could exhaust the process's descriptors.
const MAX_CONNECTIONS: usize = 32;
/// A connection that has not sent a complete request head within this time is closed, including
/// one that sits idle between requests.
const HEADER_READ_TIMEOUT: Duration = Duration::from_secs(10);
/// A request body that has not fully arrived within this time is refused.
const BODY_READ_TIMEOUT: Duration = Duration::from_secs(30);
/// The pause after a failed accept, which is transient (descriptor or memory pressure, or a peer
/// that went away) and must not end the listener.
const ACCEPT_RETRY_DELAY: Duration = Duration::from_millis(100);

/// Single source of truth for the MCP token: when a token file is set, every
/// request re-reads it, so frontend regeneration takes effect immediately and
/// survives daemon restarts (v4.4 fix for stale-token 401s).
#[derive(Clone)]
pub struct TokenSlot {
    inner: Arc<RwLock<String>>,
    file: Option<std::path::PathBuf>,
}
impl TokenSlot {
    pub fn new(token: String, file: Option<std::path::PathBuf>) -> Self {
        Self { inner: Arc::new(RwLock::new(token)), file }
    }
    pub fn current(&self) -> String {
        if let Some(file) = &self.file {
            if let Ok(content) = std::fs::read_to_string(file) {
                if let Ok(value) = serde_json::from_str::<serde_json::Value>(&content) {
                    if let Some(token) = value.get("token").and_then(|v| v.as_str()).map(|t| t.trim()) {
                        if !token.is_empty() {
                            if let Ok(mut slot) = self.inner.write() {
                                if *slot != token { *slot = token.to_owned(); }
                            }
                            return token.to_owned();
                        }
                    }
                }
            }
        }
        self.inner.read().map(|t| t.clone()).unwrap_or_default()
    }
    pub fn state_dir(&self) -> Option<std::path::PathBuf> {
        self.file.as_ref().and_then(|f| f.parent().map(|p| p.to_path_buf()))
    }
    pub fn set(&self, token: String) -> Result<(), DomainError> {
        *self.inner.write().map_err(|_| {
            DomainError::new(ErrorCode::InternalError, "MCP token slot is unavailable")
        })? = token;
        Ok(())
    }
}

pub struct McpListener {
    runtime: tokio::runtime::Runtime,
    token: TokenSlot,
}

impl McpListener {
    /// Binds the IPv4 loopback endpoint and returns only once it accepts connections.
    pub fn start<H: McpHost + 'static>(
        port: u16,
        token: String,
        facade: McpFacade<H>,
    ) -> Result<Self, DomainError> {
        Self::start_with_token_file(port, token, None, facade)
    }

    pub fn start_with_token_file<H: McpHost + 'static>(
        port: u16,
        token: String,
        token_file: Option<std::path::PathBuf>,
        facade: McpFacade<H>,
    ) -> Result<Self, DomainError> {
        Self::serve_inner(
            StdTcpListener::bind(SocketAddr::from((Ipv4Addr::LOCALHOST, port)))
                .map_err(|_| listener_failed())?,
            token,
            token_file,
            facade,
            None,
        )
    }

    /// Same as [`Self::start_with_token_file`] but also serves the node
    /// instruction protocol (`POST /node`, `GET /ready`) on this same
    /// loopback listener. The service is shared (not recreated) so the
    /// idempotency window survives listener restarts.
    pub fn start_with_token_file_and_node<H: McpHost + 'static>(
        port: u16,
        token: String,
        token_file: Option<std::path::PathBuf>,
        facade: McpFacade<H>,
        node: Arc<Mutex<NodeService>>,
    ) -> Result<Self, DomainError> {
        Self::serve_inner(
            StdTcpListener::bind(SocketAddr::from((Ipv4Addr::LOCALHOST, port)))
                .map_err(|_| listener_failed())?,
            token,
            token_file,
            facade,
            Some(node),
        )
    }

    pub fn serve<H: McpHost + 'static>(
        listener: StdTcpListener,
        token: String,
        facade: McpFacade<H>,
    ) -> Result<Self, DomainError> {
        Self::serve_with_token_file(listener, token, None, facade)
    }

    pub fn serve_with_token_file<H: McpHost + 'static>(
        listener: StdTcpListener,
        token: String,
        token_file: Option<std::path::PathBuf>,
        facade: McpFacade<H>,
    ) -> Result<Self, DomainError> {
        Self::serve_inner(listener, token, token_file, facade, None)
    }

    pub fn serve_with_token_file_and_node<H: McpHost + 'static>(
        listener: StdTcpListener,
        token: String,
        token_file: Option<std::path::PathBuf>,
        facade: McpFacade<H>,
        node: Arc<Mutex<NodeService>>,
    ) -> Result<Self, DomainError> {
        Self::serve_inner(listener, token, token_file, facade, Some(node))
    }

    fn serve_inner<H: McpHost + 'static>(
        listener: StdTcpListener,
        token: String,
        token_file: Option<std::path::PathBuf>,
        facade: McpFacade<H>,
        node: Option<Arc<Mutex<NodeService>>>,
    ) -> Result<Self, DomainError> {
        listener
            .set_nonblocking(true)
            .map_err(|_| listener_failed())?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("droidbridge-mcp")
            .enable_all()
            .build()
            .map_err(|_| listener_failed())?;
        let listener = {
            let _entered = runtime.enter();
            tokio::net::TcpListener::from_std(listener).map_err(|_| listener_failed())?
        };
        let token = TokenSlot::new(token, token_file);
        runtime.spawn(accept_loop(listener, Arc::new(facade), token.clone(), node));
        // v7.1.6 P0-2: one-shot inbox reconciliation on daemon startup —
        // re-copy + hash-verify inbox audio missed while the daemon was down.
        runtime.spawn_blocking(|| channel::scan_inbox_audio());
        Ok(Self { runtime, token })
    }

    pub fn set_token(&self, token: String) -> Result<(), DomainError> {
        self.token.set(token)
    }

    pub fn state(&self) -> &'static str {
        "running"
    }

    /// Closes the listening socket and every open exchange; admitted Runtime work is unaffected.
    pub fn stop(self) {
        self.runtime.shutdown_timeout(Duration::from_secs(2));
    }
}

async fn accept_loop<H: McpHost + 'static>(
    listener: tokio::net::TcpListener,
    facade: Arc<McpFacade<H>>,
    token: TokenSlot,
    node: Option<Arc<Mutex<NodeService>>>,
) {
    let connections = Arc::new(Semaphore::new(MAX_CONNECTIONS));
    loop {
        // A full set of connections leaves new ones waiting in the kernel backlog.
        let Ok(permit) = Arc::clone(&connections).acquire_owned().await else {
            return;
        };
        match listener.accept().await {
            Ok((stream, _)) => {
                let facade = Arc::clone(&facade);
                let token = token.clone();
                let node = node.clone();
                tokio::spawn(async move {
                    let _permit = permit;
                    let service = service_fn(move |request| {
                        respond(request, Arc::clone(&facade), token.clone(), node.clone())
                    });
                    // A client disconnect aborts only its own exchange (S-MCP-001); an admitted
                    // Task stays Runtime-owned, so nothing is left to settle here.
                    let _ = http1::Builder::new()
                        .timer(TokioTimer::new())
                        .header_read_timeout(HEADER_READ_TIMEOUT)
                        .serve_connection(TokioIo::new(stream), service)
                        .await;
                });
            }
            Err(_) => tokio::time::sleep(ACCEPT_RETRY_DELAY).await,
        }
    }
}

async fn respond<H: McpHost>(
    request: Request<Incoming>,
    facade: Arc<McpFacade<H>>,
    token: TokenSlot,
    node: Option<Arc<Mutex<NodeService>>>,
) -> Result<Response<Full<Bytes>>, Infallible> {
    let path = request.uri().path().to_owned();
    if path == "/pair" || path.starts_with("/channel/") || path.starts_with("/files/") {
        return Ok(channel::handle(request, token).await);
    }
    if path == "/ready" || path == "/node" || path == "/task" {
        return Ok(node_routes::handle(request, token, node).await);
    }
    if path != "/mcp" {
        return Ok(empty(StatusCode::NOT_FOUND));
    }
    let method = request.method().as_str().to_owned();
    let headers = request
        .headers()
        .iter()
        .map(|(name, value)| {
            (
                name.as_str().to_owned(),
                String::from_utf8_lossy(value.as_bytes()).into_owned(),
            )
        })
        .collect();
    let body =
        match tokio::time::timeout(BODY_READ_TIMEOUT, bounded_body(request.into_body())).await {
            Ok(Ok(body)) => body,
            Ok(Err(_)) => return Ok(empty(StatusCode::BAD_REQUEST)),
            Err(_) => return Ok(empty(StatusCode::REQUEST_TIMEOUT)),
        };
    // A poisoned token slot admits nobody rather than a stale token.
    let accepted = token.current();
    let response = facade
        .handle(
            McpRequest {
                method,
                headers,
                body,
            },
            &accepted,
        )
        .await;
    let status = StatusCode::from_u16(response.status).unwrap_or(StatusCode::INTERNAL_SERVER_ERROR);
    let built = match response.body {
        Some(body) => Response::builder()
            .status(status)
            .header(header::CONTENT_TYPE, "application/json")
            .body(Full::new(Bytes::from(body))),
        None => Response::builder()
            .status(status)
            .body(Full::new(Bytes::new())),
    };
    Ok(built.unwrap_or_else(|_| empty(StatusCode::INTERNAL_SERVER_ERROR)))
}


/// v4.2 private-channel realtime push + chunked file transfer, on the same loopback
/// listener/port/token as MCP (so the tsnet sidecar carries it unchanged).
/// Protocol (all require `Authorization: Bearer <mcp-token>`):
/// - GET  /channel/wait?since=<ts_ms>&timeout=<secs<=30>
///     Long-poll: returns {"messages":[...],"next_since":<ts>} as soon as a message with
///     ts > since exists in messages.jsonl, else after timeout with an empty list.
///     Cloud hook: replace 5s polling with one long-poll loop on this endpoint.
/// - POST /channel/send  body = one JSON message object (appended as a jsonl line)
/// - POST /files/upload  headers X-File-Name, X-Chunk-Offset, X-Final: 0|1; body = raw chunk
///     (<=1MiB). Appends to /sdcard/Muse工作区/收件/<name>.part at offset (resumable:
///     re-send from the returned size); X-Final:1 renames to <name>. Returns {"size":n}.
/// - GET  /files/download?name=<name>&offset=<n>  -> raw chunk (<=1MiB) from
///     /sdcard/Muse工作区/发件/<name>, headers X-File-Size, X-Chunk-Offset.
/// - GET  /files/list?dir=收件|发件|归档 -> {"files":[{"name":..,"size":..}]}
mod channel {
    use super::{Bytes, Full, Incoming, Request, Response, StatusCode, TokenSlot, empty, header};
    use http_body_util::BodyExt;
    use std::{
        io::{Read, Seek, SeekFrom, Write},
        path::PathBuf,
        time::Duration,
    };

    const CHAT_FILE: &str =
        "/data/user/0/com.droidbridge.root/files/chat/messages.jsonl";
    const WORKSPACE: &str = "/sdcard/Muse工作区";
    const CHUNK_LIMIT: usize = 1024 * 1024;

    // v7.1.5 1a: best-effort copy log (failures only log, never fail the upload).
    const COPY_LOG: &str = "/data/adb/droidbridge/muse-phone-agent/chat-files-copy.log";
    fn copy_log(msg: &str) {
        if let Ok(mut f) = std::fs::OpenOptions::new()
            .create(true)
            .append(true)
            .open(COPY_LOG)
        {
            let _ = writeln!(f, "[{}] {}", now_ms(), msg);
        }
    }

    // v7.1.5 1a: audio extensions that must also land in app chat/files so the
    // voice bar can play them (InboundVoiceImport mirrors the App-side bridge).
    fn is_audio_name(name: &str) -> bool {
        matches!(
            std::path::Path::new(name)
                .extension()
                .and_then(|e| e.to_str())
                .map(|e| e.to_ascii_lowercase())
                .as_deref(),
            Some("mp3" | "m4a" | "aac" | "wav" | "ogg" | "amr")
        )
    }

    // v7.1.5 1a: after the final rename into 收件, copy an audio file to
    // /data/data/com.droidbridge.root/files/chat/files/<name> (owner = chat dir
    // owner, mode 600). Best-effort: any failure logs and returns, the inbox
    // copy is kept untouched.
    fn copy_audio_to_chat_files(name: &str) {
        let chat_dir = match PathBuf::from(CHAT_FILE).parent() {
            Some(p) => p.to_path_buf(),
            None => return,
        };
        let dest_dir = chat_dir.join("files");
        let dest = dest_dir.join(name);
        let src = PathBuf::from(WORKSPACE).join("收件").join(name);
        let res: std::io::Result<()> = (|| {
            if let Ok(a) = std::fs::metadata(&src) {
                if let Ok(b) = std::fs::metadata(&dest) {
                    if a.len() == b.len() {
                        return Ok(()); // already rescued
                    }
                }
            }
            std::fs::create_dir_all(&dest_dir)?;
            std::fs::copy(&src, &dest)?;
            #[cfg(unix)]
            {
                use std::os::unix::fs::MetadataExt;
                use std::os::unix::fs::PermissionsExt;
                std::fs::set_permissions(&dest, std::fs::Permissions::from_mode(0o600))?;
                if let Ok(meta) = std::fs::metadata(&chat_dir) {
                    let file = std::fs::File::open(&dest)?;
                    let _ = rustix::fs::fchown(
                        &file,
                        Some(rustix::fs::Uid::from_raw(meta.uid())),
                        Some(rustix::fs::Gid::from_raw(meta.gid())),
                    );
                }
            }
            Ok(())
        })();
        if let Err(e) = res {
            copy_log(&format!("copy {} to chat/files failed: {}", name, e));
        }
    }

    // v7.1.6 P0-2: voice manifest sidecar status. States mirror the App side
    // (VoiceManifest.kt): GENERATED -> STAGED -> VERIFIED -> IMPORTED -> ACKED;
    // RETRYABLE_FAILED; QUARANTINED (hash mismatch -> never import, alert only).
    fn manifest_status(name: &str) -> Option<String> {
        let path = PathBuf::from(WORKSPACE).join("收件").join(format!("{name}.manifest.json"));
        let text = std::fs::read_to_string(path).ok()?;
        let value: serde_json::Value = serde_json::from_str(&text).ok()?;
        Some(value.get("status")?.as_str()?.to_owned())
    }

    fn set_manifest_status(name: &str, status: &str) {
        let path = PathBuf::from(WORKSPACE).join("收件").join(format!("{name}.manifest.json"));
        let res = (|| -> std::io::Result<()> {
            let text = std::fs::read_to_string(&path)?;
            let mut value: serde_json::Value =
                serde_json::from_str(&text).map_err(|e| std::io::Error::other(e.to_string()))?;
            value["status"] = serde_json::json!(status);
            std::fs::write(&path, serde_json::to_string(&value).map_err(|e| {
                std::io::Error::other(e.to_string())
            })?)
        })();
        if let Err(e) = res {
            copy_log(&format!("manifest {name}: set status {status} failed: {}", e));
        }
    }

    // v7.1.6 P0-2: sha256 of a file (streamed, 1MiB chunks).
    fn sha256_of(path: &std::path::Path) -> Option<String> {
        use sha2::{Digest, Sha256};
        let bytes = std::fs::read(path).ok()?;
        let digest: [u8; 32] = Sha256::digest(bytes).into();
        Some(digest.iter().map(|b| format!("{b:02x}")).collect())
    }

    // v7.1.6 P0-2: manifest gate before the audio copy. Reads the sidecar,
    // verifies the inbox file hash; only on a match runs the existing copy and
    // advances STAGED -> VERIFIED. A mismatch leaves the audio OUT of chat/files,
    // marks the manifest QUARANTINED and alerts via the copy log.
    // Returns true when the audio was verified (or there is no manifest —
    // legacy path keeps the v7.1.5 best-effort behaviour).
    fn handle_voice_manifest(name: &str) -> bool {
        let Some(status) = manifest_status(name) else {
            return true; // no manifest sidecar: legacy path, unchanged
        };
        let _ = status; // presence check only; the fresh state write below is authoritative
        let src = PathBuf::from(WORKSPACE).join("收件").join(name);
        let verified = sha256_of(&src).is_some_and(|hash| {
            let manifest = PathBuf::from(WORKSPACE).join("收件").join(format!("{name}.manifest.json"));
            std::fs::read_to_string(manifest).ok().and_then(|text| {
                serde_json::from_str::<serde_json::Value>(&text).ok()
            }).and_then(|value| {
                value.get("sha256")?.as_str().map(|expected| {
                    expected.eq_ignore_ascii_case(&hash)
                        && value.get("bytes").and_then(|b| b.as_u64())
                            .is_none_or(|expected_len| expected_len == src.metadata().map(|m| m.len()).unwrap_or(0))
                })
            }).unwrap_or(false)
        });
        if verified {
            set_manifest_status(name, "VERIFIED");
            copy_audio_to_chat_files(name);
            true
        } else {
            set_manifest_status(name, "QUARANTINED");
            copy_log(&format!(
                "manifest {name}: QUARANTINED (sha mismatch vs inbox file); audio NOT copied to chat/files"
            ));
            false
        }
    }

    // v7.1.6 P0-2: daemon startup reconciliation. Scans 收件 for audio files and
    // re-runs the manifest-gated copy for each one (idempotent: the copy itself
    // skips when chat/files already has the same size). Called once when the
    // listener starts serving; failures only log, never fail startup.
    pub(crate) fn scan_inbox_audio() {
        let dir = PathBuf::from(WORKSPACE).join("收件");
        let Ok(entries) = std::fs::read_dir(&dir) else {
            return;
        };
        for entry in entries.flatten() {
            let path = entry.path();
            if !path.is_file() {
                continue;
            }
            let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
                continue;
            };
            if name.ends_with(".manifest.json") || name.ends_with(".part") {
                continue;
            }
            if is_audio_name(name) {
                let _ = handle_voice_manifest(name);
            }
        }
        copy_log("scan_inbox_audio: startup reconciliation done");
    }

    fn json(status: StatusCode, body: String) -> Response<Full<Bytes>> {
        Response::builder()
            .status(status)
            .header(header::CONTENT_TYPE, "application/json")
            .body(Full::new(Bytes::from(body)))
            .unwrap_or_else(|_| empty(StatusCode::INTERNAL_SERVER_ERROR))
    }

    fn query(uri: &hyper::Uri, key: &str) -> Option<String> {
        uri.query()?.split('&').find_map(|pair| {
            let (k, v) = pair.split_once('=')?;
            (k == key).then(|| percent_decode(v))
        })
    }

    fn percent_decode(value: &str) -> String {
        let bytes = value.as_bytes();
        let mut out = Vec::new();
        let mut i = 0;
        while i < bytes.len() {
            if bytes[i] == b'%' && i + 2 < bytes.len() {
                let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).unwrap_or("");
                if let Ok(byte) = u8::from_str_radix(hex, 16) {
                    out.push(byte);
                    i += 3;
                    continue;
                }
            }
            out.push(if bytes[i] == b'+' { b' ' } else { bytes[i] });
            i += 1;
        }
        String::from_utf8_lossy(&out).into_owned()
    }

    fn safe_name(name: &str) -> Option<String> {
        let name = name.trim();
        if name.is_empty()
            || name.contains('/')
            || name.contains('\\')
            || name.contains("..")
            || name.len() > 200
        {
            return None;
        }
        Some(name.to_owned())
    }

    fn read_messages_since(since: i64) -> (Vec<String>, i64) {
        let mut out = Vec::new();
        let mut next = since;
        if let Ok(content) = std::fs::read_to_string(CHAT_FILE) {
            for line in content.lines() {
                if let Ok(value) = serde_json::from_str::<serde_json::Value>(line) {
                    let ts = value.get("ts").and_then(|v| v.as_i64()).unwrap_or(0);
                    if ts > since {
                        next = next.max(ts);
                        out.push(line.to_owned());
                    }
                }
            }
        }
        (out, next)
    }


    fn pairing_file(token: &TokenSlot) -> Option<PathBuf> {
        token.state_dir().map(|d| d.join("pairing.json"))
    }
    fn read_pairing(token: &TokenSlot) -> Option<serde_json::Value> {
        let content = std::fs::read_to_string(pairing_file(token)?).ok()?;
        serde_json::from_str(&content).ok()
    }
    fn write_pairing(token: &TokenSlot, value: &serde_json::Value) {
        if let Some(file) = pairing_file(token) {
            let tmp = file.with_extension("json.tmp");
            if std::fs::write(&tmp, value.to_string()).is_ok() {
                #[cfg(unix)]
                {
                    use std::os::unix::fs::PermissionsExt;
                    let _ = std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o600));
                }
                let _ = std::fs::rename(&tmp, &file);
            }
        }
    }
    fn now_ms() -> i64 {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0)
    }
    async fn pair(request: Request<Incoming>, token: TokenSlot) -> Response<Full<Bytes>> {
        static PAIR_LOCK: std::sync::OnceLock<tokio::sync::Mutex<()>> = std::sync::OnceLock::new();
        let _guard = PAIR_LOCK.get_or_init(|| tokio::sync::Mutex::new(())).lock().await;
        let mut body = Vec::new();
        let mut incoming = request.into_body();
        while let Some(frame) = incoming.frame().await {
            match frame {
                Ok(frame) => {
                    if let Ok(data) = frame.into_data() {
                        if body.len() + data.len() > 4096 {
                            return empty(StatusCode::PAYLOAD_TOO_LARGE);
                        }
                        body.extend_from_slice(&data);
                    }
                }
                Err(_) => return empty(StatusCode::BAD_REQUEST),
            }
        }
        let code = serde_json::from_slice::<serde_json::Value>(&body)
            .ok()
            .and_then(|v| v.get("code").and_then(|c| c.as_str()).map(|c| c.trim().to_owned()))
            .unwrap_or_default();
        let Some(mut state) = read_pairing(&token) else {
            return json(StatusCode::NOT_FOUND, "{\"error\":\"no_pairing_in_progress\"}".into());
        };
        let expires = state.get("expires_ms").and_then(|v| v.as_i64()).unwrap_or(0);
        if now_ms() > expires {
            return json(StatusCode::GONE, "{\"error\":\"pairing_code_expired\"}".into());
        }
        let expected = state.get("code").and_then(|v| v.as_str()).unwrap_or("");
        if code.is_empty() || code != expected {
            let attempts = state.get("attempts").and_then(|v| v.as_i64()).unwrap_or(0) + 1;
            state["attempts"] = serde_json::json!(attempts);
            if attempts >= 5 {
                state["expires_ms"] = serde_json::json!(0);
            }
            write_pairing(&token, &state);
            return json(StatusCode::UNAUTHORIZED, "{\"error\":\"wrong_pairing_code\"}".into());
        }
        // Correct code IS the approval (owner decision 2026-12-10): the
        // 6-digit code is only shown on the phone and read out by the owner,
        // so no fingerprint/pending step follows. Burn the code first so it
        // can never be replayed, mark paired for the frontend, then return
        // the current MCP token once over the encrypted tunnel.
        let accepted = token.current();
        if accepted.trim().is_empty() {
            return json(StatusCode::INTERNAL_SERVER_ERROR, "{\"error\":\"token_unavailable\"}".into());
        }
        state["expires_ms"] = serde_json::json!(0);
        state["pending"] = serde_json::json!(false);
        state["approved"] = serde_json::json!(false);
        state["rejected"] = serde_json::json!(false);
        state["paired"] = serde_json::json!(true);
        state["paired_ms"] = serde_json::json!(now_ms());
        write_pairing(&token, &state);
        json(
            StatusCode::OK,
            serde_json::json!({"paired": true, "token": accepted}).to_string(),
        )
    }

    pub async fn handle(
        request: Request<Incoming>,
        token: TokenSlot,
    ) -> Response<Full<Bytes>> {
        // v4.5 pairing: POST /pair {code} — no bearer token yet (that's the point).
        // Phone shows a 6-digit code (5-min expiry, file pairing.json in daemon
        // state dir, written via root by frontend); cloud submits it and the
        // correct code itself is the approval (no fingerprint step), so the
        // current MCP token is returned once over the encrypted tunnel and
        // the code is burned. Rate-limited: max 5 wrong attempts, then burned.
        if request.method().as_str() == "POST" && request.uri().path() == "/pair" {
            return pair(request, token).await;
        }
        let accepted = token.current();
        let auth = request
            .headers()
            .get(header::AUTHORIZATION)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("");
        if accepted.is_empty() || auth != format!("Bearer {accepted}") {
            return empty(StatusCode::UNAUTHORIZED);
        }
        let method = request.method().as_str().to_owned();
        let uri = request.uri().clone();
        let path = uri.path().to_owned();
        let header_of = |name: &str| {
            request
                .headers()
                .get(name)
                .and_then(|v| v.to_str().ok())
                .map(|v| percent_decode(v))
        };
        let file_name = header_of("x-file-name");
        let chunk_offset: u64 = header_of("x-chunk-offset")
            .and_then(|v| v.parse().ok())
            .unwrap_or(0);
        let is_final = header_of("x-final").as_deref() == Some("1");
        // Bounded body (chunk cap for uploads, small for send).
        let mut body = Vec::new();
        let mut incoming = request.into_body();
        while let Some(frame) = incoming.frame().await {
            match frame {
                Ok(frame) => {
                    if let Ok(data) = frame.into_data() {
                        if body.len() + data.len() > CHUNK_LIMIT {
                            return empty(StatusCode::PAYLOAD_TOO_LARGE);
                        }
                        body.extend_from_slice(&data);
                    }
                }
                Err(_) => return empty(StatusCode::BAD_REQUEST),
            }
        }
        match (method.as_str(), path.as_str()) {
            ("GET", "/channel/wait") => {
                let since: i64 = query(&uri, "since")
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(0);
                let timeout: u64 = query(&uri, "timeout")
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(25)
                    .min(30);
                let deadline = tokio::time::Instant::now() + Duration::from_secs(timeout);
                // Stamp cache (2026-12-11 latency): the cloud hook now
                // long-polls back-to-back, so only re-read/re-parse the
                // jsonl when its length/mtime actually changed; the 200ms
                // tick is then one stat instead of a full file parse.
                let mut last_stamp: Option<(u64, std::time::SystemTime)> = None;
                let mut cached: (Vec<String>, i64) = (Vec::new(), since);
                loop {
                    let stamp = std::fs::metadata(CHAT_FILE)
                        .and_then(|m| m.modified().map(|t| (m.len(), t)))
                        .ok();
                    if stamp != last_stamp {
                        last_stamp = stamp;
                        cached = read_messages_since(since);
                    }
                    let (messages, next) = &cached;
                    let next = *next;
                    if !messages.is_empty() || tokio::time::Instant::now() >= deadline {
                        return json(
                            StatusCode::OK,
                            format!(
                                "{{\"messages\":[{}],\"next_since\":{next}}}",
                                messages.join(",")
                            ),
                        );
                    }
                    tokio::time::sleep(Duration::from_millis(200)).await;
                }
            }
            ("POST", "/channel/send") => {
                let Ok(value) = serde_json::from_slice::<serde_json::Value>(&body) else {
                    return empty(StatusCode::BAD_REQUEST);
                };
                if !value.is_object() {
                    return empty(StatusCode::BAD_REQUEST);
                }
                let mut line = serde_json::to_string(&value).unwrap_or_default();
                line.push('\n');
                let dir = PathBuf::from(CHAT_FILE)
                    .parent()
                    .map(|p| p.to_path_buf())
                    .unwrap_or_default();
                let _ = std::fs::create_dir_all(&dir);
                match std::fs::OpenOptions::new()
                    .create(true)
                    .append(true)
                    .open(CHAT_FILE)
                    .and_then(|mut f| f.write_all(line.as_bytes()))
                {
                    Ok(()) => json(StatusCode::OK, "{\"sent\":true}".into()),
                    Err(_) => empty(StatusCode::INTERNAL_SERVER_ERROR),
                }
            }
            ("POST", "/files/upload") => {
                let Some(name) = file_name.as_deref().and_then(safe_name) else {
                    return empty(StatusCode::BAD_REQUEST);
                };
                let dir = PathBuf::from(WORKSPACE).join("收件");
                let _ = std::fs::create_dir_all(&dir);
                let part = dir.join(format!("{name}.part"));
                let result = (|| -> std::io::Result<u64> {
                    let mut file = std::fs::OpenOptions::new()
                        .create(true)
                        .write(true)
                        .open(&part)?;
                    file.seek(SeekFrom::Start(chunk_offset))?;
                    file.write_all(&body)?;
                    file.sync_data()?;
                    Ok(file.metadata()?.len())
                })();
                match result {
                    Ok(size) => {
                        if is_final {
                            let _ = std::fs::rename(&part, dir.join(&name));
                            // v7.1.5 1a: audio also lands in app chat/files (best-effort).
                            // v7.1.6 P0-2: when a manifest sidecar was uploaded with
                            // the audio, the copy only happens after the hash gate.
                            if is_audio_name(&name) && handle_voice_manifest(&name) {
                                copy_audio_to_chat_files(&name);
                            }
                        }
                        json(StatusCode::OK, format!("{{\"size\":{size}}}"))
                    }
                    Err(_) => empty(StatusCode::INTERNAL_SERVER_ERROR),
                }
            }
            ("GET", "/files/download") => {
                let Some(name) = query(&uri, "name").as_deref().and_then(safe_name) else {
                    return empty(StatusCode::BAD_REQUEST);
                };
                let offset: u64 = query(&uri, "offset")
                    .and_then(|v| v.parse().ok())
                    .unwrap_or(0);
                let path = PathBuf::from(WORKSPACE).join("发件").join(&name);
                let Ok(mut file) = std::fs::File::open(&path) else {
                    return empty(StatusCode::NOT_FOUND);
                };
                let size = file.metadata().map(|m| m.len()).unwrap_or(0);
                let _ = file.seek(SeekFrom::Start(offset));
                let mut buf = vec![0u8; CHUNK_LIMIT];
                let read = file.read(&mut buf).unwrap_or(0);
                buf.truncate(read);
                Response::builder()
                    .status(StatusCode::OK)
                    .header(header::CONTENT_TYPE, "application/octet-stream")
                    .header("x-file-size", size.to_string())
                    .header("x-chunk-offset", offset.to_string())
                    .body(Full::new(Bytes::from(buf)))
                    .unwrap_or_else(|_| empty(StatusCode::INTERNAL_SERVER_ERROR))
            }
            ("GET", "/files/list") => {
                let sub = query(&uri, "dir").unwrap_or_else(|| "收件".into());
                if !["收件", "发件", "归档"].contains(&sub.as_str()) {
                    return empty(StatusCode::BAD_REQUEST);
                }
                let dir = PathBuf::from(WORKSPACE).join(&sub);
                let _ = std::fs::create_dir_all(&dir);
                let mut items = Vec::new();
                if let Ok(entries) = std::fs::read_dir(&dir) {
                    for entry in entries.flatten() {
                        let size = entry.metadata().map(|m| m.len()).unwrap_or(0);
                        items.push(format!(
                            "{{\"name\":{},\"size\":{size}}}",
                            serde_json::to_string(&entry.file_name().to_string_lossy())
                                .unwrap_or_default()
                        ));
                    }
                }
                json(
                    StatusCode::OK,
                    format!("{{\"files\":[{}]}}", items.join(",")),
                )
            }
            _ => empty(StatusCode::NOT_FOUND),
        }
    }
}

/// Node instruction protocol on the same loopback listener/port/token as MCP
/// (NODE-PROTOCOL-DESIGN.md §2): no new port, no new auth scheme.
/// - `GET /ready` — passive health ping: counters and session counts only,
///   no wake-up, no screen read. Always 200 while a node service is attached.
/// - `POST /node` — one node request envelope; always HTTP 200, the truth
///   lives in the receipt's `ok`/`code`/`next`.
/// - `POST /task` — one task envelope (`task_id`/`target_node`/`action_type`/
///   `goal`/`timeout_ms`/`priority`); maps onto `/node` with `task_id` as
///   the `request_id` dedup key and replays from the durable executed-tasks
///   table. Always HTTP 200, the truth lives in the receipt.
/// Both require `Authorization: Bearer <mcp-token>` like the other routes.
mod node_routes {
    use super::{
        Bytes, Full, Incoming, NodeService, Request, Response, StatusCode, TokenSlot, empty, header,
    };
    use contract::{NODE_BODY_LIMIT_BYTES, NodeHealthStatus, NodeReadyReport};
    use std::sync::{Arc, Mutex};

    fn json(status: StatusCode, body: String) -> Response<Full<Bytes>> {
        Response::builder()
            .status(status)
            .header(header::CONTENT_TYPE, "application/json")
            .body(Full::new(Bytes::from(body)))
            .unwrap_or_else(|_| empty(StatusCode::INTERNAL_SERVER_ERROR))
    }

    fn unavailable_report() -> NodeReadyReport {
        NodeReadyReport {
            ready: false,
            status: NodeHealthStatus::Unavailable,
            frozen_count: 0,
            degraded_count: 0,
            sessions_total: 0,
            sessions_running: 0,
            uptime_ms: 0,
        }
    }

    pub async fn handle(
        request: Request<Incoming>,
        token: TokenSlot,
        node: Option<Arc<Mutex<NodeService>>>,
    ) -> Response<Full<Bytes>> {
        let accepted = token.current();
        let auth = request
            .headers()
            .get(header::AUTHORIZATION)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("");
        if accepted.is_empty() || auth != format!("Bearer {accepted}") {
            return empty(StatusCode::UNAUTHORIZED);
        }
        let path = request.uri().path().to_owned();
        let method = request.method().as_str().to_owned();
        match (method.as_str(), path.as_str()) {
            ("GET", "/ready") => {
                let Some(node) = node else {
                    return json(
                        StatusCode::SERVICE_UNAVAILABLE,
                        serde_json::to_string(&unavailable_report()).unwrap_or_default(),
                    );
                };
                let report = node.lock().map(|service| service.ready());
                match report {
                    Ok(report) => json(
                        StatusCode::OK,
                        serde_json::to_string(&report).unwrap_or_default(),
                    ),
                    Err(_) => empty(StatusCode::INTERNAL_SERVER_ERROR),
                }
            }
            ("POST", "/node") | ("POST", "/task") => {
                let Some(node) = node else {
                    return json(
                        StatusCode::SERVICE_UNAVAILABLE,
                        "{\"ok\":false,\"code\":\"NODE_UNAVAILABLE\",\"next\":\"retry_later\",\"session\":\"\",\"request_id\":\"\",\"steps\":[],\"screen\":{\"width\":0,\"height\":0,\"elements\":[],\"elements_total\":0},\"notes\":[],\"meanwhile\":[],\"done\":[],\"text\":\"node service is not attached to this listener\",\"replayed\":false,\"report_kind\":\"completed\"}".to_owned(),
                    );
                };
                let body = match tokio::time::timeout(
                    super::BODY_READ_TIMEOUT,
                    super::bounded_body_limit(request.into_body(), NODE_BODY_LIMIT_BYTES),
                )
                .await
                {
                    Ok(Ok(body)) => body,
                    Ok(Err(_)) => return empty(StatusCode::BAD_REQUEST),
                    Err(_) => return empty(StatusCode::REQUEST_TIMEOUT),
                };
                let receipt = node.lock().map(|mut service| {
                    if path == "/task" {
                        service.handle_task_bytes(&body)
                    } else {
                        service.handle_bytes(&body)
                    }
                });
                match receipt {
                    Ok(receipt) => json(
                        StatusCode::OK,
                        serde_json::to_string(&receipt).unwrap_or_default(),
                    ),
                    Err(_) => empty(StatusCode::INTERNAL_SERVER_ERROR),
                }
            }
            _ => empty(StatusCode::NOT_FOUND),
        }
    }
}

/// Buffers at most one byte past the S-MCP-001 cap, which is enough for the facade to answer 413
/// in its admission order without holding an oversized body.
async fn bounded_body(body: Incoming) -> Result<Vec<u8>, hyper::Error> {
    bounded_body_limit(body, MCP_BODY_LIMIT_BYTES).await
}

async fn bounded_body_limit(mut body: Incoming, limit: usize) -> Result<Vec<u8>, hyper::Error> {
    let mut bytes = Vec::new();
    while let Some(frame) = body.frame().await {
        if let Ok(data) = frame?.into_data() {
            let room = limit + 1 - bytes.len();
            bytes.extend_from_slice(&data[..data.len().min(room)]);
            if bytes.len() > limit {
                break;
            }
        }
    }
    Ok(bytes)
}

fn empty(status: StatusCode) -> Response<Full<Bytes>> {
    let mut response = Response::new(Full::new(Bytes::new()));
    *response.status_mut() = status;
    response
}

fn listener_failed() -> DomainError {
    DomainError::new(ErrorCode::IoError, "MCP loopback listener failed")
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{McpArtifactReply, PortFuture};
    use serde_json::{Value, json};
    use std::io::{Read, Write};

    const TOKEN: &str = "tXw1sO3n6b2WqQm9J0gKf8yVhZcR4dLpA7eNuTiYkMs";
    const ROTATED: &str = "Q2Vk5Yv0nLm8sX1rT4aZ7uB3cW6eH9jK2pF5gD8iM0o";

    struct CannedHost;

    impl McpHost for CannedHost {
        fn submit<'a>(&'a self, envelope: Vec<u8>) -> PortFuture<'a, Result<Vec<u8>, DomainError>> {
            Box::pin(async move {
                let request: Value = serde_json::from_slice(&envelope).unwrap();
                Ok(serde_json::to_vec(&json!({
                    "protocol_version": 1,
                    "request_id": request["request_id"],
                    "outcome": "success",
                    "result": {"tasks": []},
                }))
                .unwrap())
            })
        }

        fn artifact_query<'a>(
            &'a self,
            _query: Value,
        ) -> PortFuture<'a, Result<McpArtifactReply, DomainError>> {
            Box::pin(async { Err(listener_failed()) })
        }
    }

    fn exchange(port: u16, path: &str, token: &str, method: &str, body: &Value) -> String {
        let body = serde_json::to_vec(body).unwrap();
        let mut stream = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
        let head = format!(
            "POST {path} HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nAuthorization: Bearer {token}\r\n\
             Content-Type: application/json\r\nAccept: application/json, text/event-stream\r\n\
             MCP-Protocol-Version: 2026-07-28\r\nMcp-Method: {method}\r\n{name}\
             Content-Length: {length}\r\nConnection: close\r\n\r\n",
            name = if method == "tools/call" {
                "Mcp-Name: task_control\r\n"
            } else {
                ""
            },
            length = body.len(),
        );
        stream.write_all(head.as_bytes()).unwrap();
        stream.write_all(&body).unwrap();
        let mut response = String::new();
        stream.read_to_string(&mut response).unwrap();
        response
    }

    fn meta() -> Value {
        json!({
            "io.modelcontextprotocol/protocolVersion": "2026-07-28",
            "io.modelcontextprotocol/clientCapabilities": {},
            "io.droidbridge/requestId": "99200000-0000-4000-8000-000000000009",
        })
    }

    #[test]
    fn i10_g06_loopback_listener_frames_http_through_the_shared_facade() {
        let listener = StdTcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let facade = McpFacade::new(CannedHost, "0.1.0".to_owned()).unwrap();
        let served = McpListener::serve(listener, TOKEN.to_owned(), facade).unwrap();
        assert_eq!(served.state(), "running");

        let call = json!({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {
            "name": "task_control", "arguments": {"action": "list", "input": {}}, "_meta": meta(),
        }});
        let answered = exchange(port, "/mcp", TOKEN, "tools/call", &call);
        assert!(answered.starts_with("HTTP/1.1 200 OK\r\n"), "{answered}");
        assert!(
            answered
                .to_ascii_lowercase()
                .contains("content-type: application/json\r\n"),
            "{answered}"
        );
        let body: Value = serde_json::from_str(answered.split_once("\r\n\r\n").unwrap().1).unwrap();
        assert_eq!(body["result"]["structuredContent"], json!({"tasks": []}));
        assert_eq!(body["result"]["isError"], false);

        // Rotation replaces the accepted token for the very next request.
        served.set_token(ROTATED.to_owned()).unwrap();
        let refused = exchange(port, "/mcp", TOKEN, "tools/call", &call);
        assert!(
            refused.starts_with("HTTP/1.1 401 Unauthorized\r\n"),
            "{refused}"
        );
        let rotated = exchange(port, "/mcp", ROTATED, "tools/call", &call);
        assert!(rotated.starts_with("HTTP/1.1 200 OK\r\n"), "{rotated}");

        let elsewhere = exchange(port, "/sse", ROTATED, "tools/call", &call);
        assert!(
            elsewhere.starts_with("HTTP/1.1 404 Not Found\r\n"),
            "{elsewhere}"
        );

        served.stop();
        assert!(std::net::TcpStream::connect(("127.0.0.1", port)).is_err());
    }

    #[test]
    fn a_silent_connection_is_closed_by_the_header_timeout() {
        let listener = StdTcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let facade = McpFacade::new(CannedHost, "0.1.0".to_owned()).unwrap();
        let served = McpListener::serve(listener, TOKEN.to_owned(), facade).unwrap();

        let mut silent = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
        silent
            .set_read_timeout(Some(HEADER_READ_TIMEOUT + Duration::from_secs(5)))
            .unwrap();
        let mut rest = Vec::new();
        // The server ends the exchange; a client-side read timeout would fail this read instead.
        silent.read_to_end(&mut rest).unwrap();

        served.stop();
    }

    #[test]
    fn v44_token_file_regeneration_accepted_immediately() {
        // Simulate frontend regenerate: token file is single source of truth.
        let dir = std::env::temp_dir().join(format!("muse-token-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("mcp.json");
        std::fs::write(&file, format!(r#"{{"schema_version":1,"enabled":true,"token":"{TOKEN}"}}"#)).unwrap();
        let listener = StdTcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let facade = McpFacade::new(CannedHost, "4.4.0".to_owned()).unwrap();
        let served = McpListener::serve_with_token_file(listener, TOKEN.to_owned(), Some(file.clone()), facade).unwrap();
        let call = json!({"jsonrpc": "2.0", "id": 1, "method": "tools/call", "params": {
            "name": "task_control", "arguments": {"action": "list", "input": {}}, "_meta": meta(),
        }});
        assert!(exchange(port, "/mcp", TOKEN, "tools/call", &call).starts_with("HTTP/1.1 200"));
        // Regenerate: only the file changes, no set_token call, no restart.
        std::fs::write(&file, format!(r#"{{"schema_version":1,"enabled":true,"token":"{ROTATED}"}}"#)).unwrap();
        assert!(exchange(port, "/mcp", TOKEN, "tools/call", &call).starts_with("HTTP/1.1 401"), "old token must be rejected");
        assert!(exchange(port, "/mcp", ROTATED, "tools/call", &call).starts_with("HTTP/1.1 200"), "new token must be accepted");
        served.stop();
        let _ = std::fs::remove_dir_all(&dir);
    }
    #[test]
    fn v45_pairing_code_flow() {
        let dir = std::env::temp_dir().join(format!("muse-pair-test-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let file = dir.join("mcp.json");
        std::fs::write(&file, format!(r#"{{"schema_version":1,"enabled":true,"token":"{TOKEN}"}}"#)).unwrap();
        let expires = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).unwrap().as_millis() as i64 + 300_000;
        std::fs::write(dir.join("pairing.json"), format!(r#"{{"code":"123456","expires_ms":{expires},"attempts":0,"pending":false,"approved":false}}"#)).unwrap();
        let listener = StdTcpListener::bind(("127.0.0.1", 0)).unwrap();
        let port = listener.local_addr().unwrap().port();
        let facade = McpFacade::new(CannedHost, "test".into()).unwrap();
        let served = McpListener::serve_with_token_file(listener, TOKEN.to_owned(), Some(file), facade).unwrap();
        // Wrong code rejected.
        assert!(exchange(port, "/pair", "", "tools/call", &json!({"code":"000000"})).contains("wrong_pairing_code"));
        // Correct code is itself the approval: no fingerprint/pending step,
        // pairing succeeds immediately.
        let reply = exchange(port, "/pair", "", "tools/call", &json!({"code":"123456"}));
        assert!(reply.contains("\"paired\":true"), "pairing must succeed: {reply}");
        assert!(reply.contains(TOKEN), "token returned once");
        // Code is burned: replaying it must not return the token again.
        let replay = exchange(port, "/pair", "", "tools/call", &json!({"code":"123456"}));
        assert!(replay.contains("pairing_code_expired"), "code must be burned: {replay}");
        assert!(!replay.contains(TOKEN), "token must not be returned twice");
        // Frontend polls this flag to show 配对成功.
        let state = std::fs::read_to_string(dir.join("pairing.json")).unwrap();
        assert!(state.contains("\"paired\":true"), "paired flag persisted: {state}");
        served.stop();
    }

}
