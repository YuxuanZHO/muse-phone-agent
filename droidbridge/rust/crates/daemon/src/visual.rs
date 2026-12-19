use crate::{
    android::HelperPort,
    antifreeze::AntiFreezeGuard,
    command::{RootCommandGuard, VisualRootPrimitive},
    content::RootContentPort,
};
use contract::{
    ErrorCode, FileTarget, FileTargetType, FilesystemCall, FilesystemInspectInput, ImageFormat,
    NodeBounds, OcrBlock, Region,
};
use domain::{DomainError, Preflight};
use runtime::{
    AdmittedExecution, CapabilityPort, ExecutionFailure, ExecutorRecord, FilesystemCandidate,
    FilesystemPreflightPort, LocalExecutionClaim, ProviderToken, VisualDisplaySnapshot,
    VisualDisplayControl, VisualDisplayControlResult, VisualEncodedImage, VisualHierarchySnapshot,
    VisualInteractionRequest, VisualPrimitivePort, VisualSceneProof,
    VisualTransformSource, input_text_delivers, meta_modifier_keys, parse_privileged_hierarchy,
    resolve_filesystem_executor,
};
use std::{
    fs::{self, File, OpenOptions},
    io::{BufRead, BufReader, Read, Seek, SeekFrom, Write},
    process::{Child, ChildStdin, ChildStdout, Command, Stdio},
    os::unix::fs::{MetadataExt, OpenOptionsExt, PermissionsExt, chown},
    path::{Path, PathBuf},
    sync::Arc,
};

const PNG_LIMIT: usize = 8 * 1_024 * 1_024;

#[derive(Clone)]
pub(crate) struct MagiskVisualPort<C> {
    canonical_base: PathBuf,
    capabilities: C,
    root: Arc<RootCommandGuard>,
    content: RootContentPort,
    helper: HelperPort,
    /// Virtual-display anti-freeze exemptions, shared with the Android port so a
    /// launch-on-display acquires and this port's destroy releases.
    antifreeze: Arc<AntiFreezeGuard>,
    /// The jar whose hierarchy child reads the screen; it ships in the module for every API.
    framework_jar: PathBuf,
    /// Module root holding bin/ocr-ppocr and ocr-models/ for on-device OCR.
    module_root: PathBuf,
    ocr_child: Arc<std::sync::Mutex<Option<OcrChild>>>,
}

/// Resident OCR engine process: models load once, requests are JSON lines on stdin/stdout.
struct OcrChild {
    child: Child,
    stdin: ChildStdin,
    stdout: BufReader<ChildStdout>,
}

/// `KEYCODE_PASTE`: the focused editor inserts the primary clip.
const KEYCODE_PASTE: i32 = 279;

/// One paste at a time: two tasks sharing the clipboard would paste each other's text.
static CLIPBOARD_PASTE: std::sync::Mutex<()> = std::sync::Mutex::new(());

impl<C> MagiskVisualPort<C> {
    pub(crate) fn new(
        canonical_base: PathBuf,
        capabilities: C,
        root: Arc<RootCommandGuard>,
        content: RootContentPort,
        helper: HelperPort,
        framework_jar: PathBuf,
        module_root: PathBuf,
        antifreeze: Arc<AntiFreezeGuard>,
    ) -> Self {
        cleanup_visual_temps(&canonical_base);
        Self {
            canonical_base,
            capabilities,
            helper,
            antifreeze,
            root,
            content,
            framework_jar,
            module_root,
            ocr_child: Arc::new(std::sync::Mutex::new(None)),
        }
    }

    fn ocr_blocks(&self, image: &VisualEncodedImage) -> Result<Vec<OcrBlock>, ExecutionFailure> {
        let binary = self.module_root.join("bin/ocr-ppocr");
        let models = self.module_root.join("ocr-models");
        if !binary.is_file() || !models.join("det.param").is_file() {
            return Err(clean_failure(DomainError::new(
                ErrorCode::CapabilityUnavailable,
                "on-device OCR engine is not installed in the module",
            )));
        }
        let tmp_dir = self.canonical_base.join("tmp");
        fs::create_dir_all(&tmp_dir).map_err(io_failure)?;
        static OCR_FRAME_SEQ: std::sync::atomic::AtomicU64 = std::sync::atomic::AtomicU64::new(0);
        let seq = OCR_FRAME_SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
        let frame = tmp_dir.join(format!("ocr-frame-{}-{seq}.png", std::process::id()));
        fs::write(&frame, &image.bytes).map_err(io_failure)?;
        let result = self.ocr_request(&binary, &models, &frame);
        let _ = fs::remove_file(&frame);
        result
    }

    fn ocr_request(
        &self,
        binary: &Path,
        models: &Path,
        frame: &Path,
    ) -> Result<Vec<OcrBlock>, ExecutionFailure> {
        let mut guard = self
            .ocr_child
            .lock()
            .map_err(|_| clean_failure(DomainError::new(ErrorCode::InternalError, "ocr lock")))?;
        if guard.is_none() {
            let mut child = Command::new(binary)
                .arg("--model-dir")
                .arg(models)
                .stdin(Stdio::piped())
                .stdout(Stdio::piped())
                .stderr(Stdio::null())
                .spawn()
                .map_err(io_failure)?;
            let stdin = child.stdin.take().ok_or_else(|| clean_failure(io_domain("ocr stdin")))?;
            let stdout = child.stdout.take().ok_or_else(|| clean_failure(io_domain("ocr stdout")))?;
            *guard = Some(OcrChild {
                child,
                stdin,
                stdout: BufReader::new(stdout),
            });
        }
        let engine = guard.as_mut().expect("ocr child just ensured");
        let request = serde_json::json!({"image_path": frame.to_string_lossy()}).to_string();
        let exchange = (|| -> std::io::Result<String> {
            engine.stdin.write_all(request.as_bytes())?;
            engine.stdin.write_all(b"\n")?;
            engine.stdin.flush()?;
            let mut line = String::new();
            if engine.stdout.read_line(&mut line)? == 0 {
                return Err(std::io::Error::new(
                    std::io::ErrorKind::UnexpectedEof,
                    "ocr engine closed stdout",
                ));
            }
            Ok(line)
        })();
        let line = match exchange {
            Ok(line) => line,
            Err(error) => {
                // Engine died or wedged: drop it so the next request respawns cleanly.
                if let Some(mut dead) = guard.take() {
                    let _ = dead.child.kill();
                    let _ = dead.child.wait();
                }
                return Err(io_failure(error));
            }
        };
        parse_ocr_response(&line)
    }
}

impl<C> VisualPrimitivePort for MagiskVisualPort<C>
where
    C: CapabilityPort + Clone,
{
    fn display(
        &self,
        execution: &AdmittedExecution,
        display_id: Option<i32>,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualDisplaySnapshot, ExecutionFailure> {
        claim.checkpoint().map_err(clean_failure)?;
        if execution.executor.provider != ProviderToken::MagiskNative {
            return Err(stale("Magisk display admission has a different provider"));
        }
        if let Some(id) = display_id {
            let status = self
                .helper
                .virtual_display(serde_json::json!({"operation": "virtual_display_status"}))
                .map_err(clean_failure)?;
            return virtual_snapshot(&status, Some(id));
        }
        let display: contract::DisplayGeometry =
            serde_json::from_value(self.helper.display_snapshot().map_err(clean_failure)?)
                .map_err(|_| {
                    clean_failure(DomainError::new(
                        ErrorCode::IoError,
                        "framework display snapshot is invalid",
                    ))
                })?;
        Ok(VisualDisplaySnapshot {
            display_generation: geometry_generation(&display),
            display,
            display_id: None,
        })
    }

    fn capture_image(
        &self,
        execution: &AdmittedExecution,
        display: &VisualDisplaySnapshot,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualEncodedImage, ExecutionFailure> {
        claim.checkpoint().map_err(clean_failure)?;
        if execution.executor.provider != ProviderToken::MagiskNative {
            return Err(stale("Magisk image admission has a different provider"));
        }
        self.capture_root(execution, display, claim)
    }

    fn observe_hierarchy(
        &self,
        execution: &AdmittedExecution,
        display: &VisualDisplaySnapshot,
        _observation_id: &contract::UuidV4,
        max_nodes: u32,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualHierarchySnapshot, ExecutionFailure> {
        claim.checkpoint().map_err(clean_failure)?;
        if execution.executor.provider != ProviderToken::MagiskNative {
            return Err(stale("Magisk hierarchy admission has a different provider"));
        }
        if let Some(display_id) = display.display_id {
            // The shadow screen now has a real hierarchy: the child dumps the windows on
            // that display, so nodes, foreground package and target resolution work there
            // exactly as on display 0. The proof still names the display itself, not the
            // hierarchy hash — coordinate input is bound to the display id and generation,
            // which the provider revalidates against the live virtual display immediately
            // before injecting.
            let xml = self.dump_hierarchy(execution, Some(display_id), claim)?;
            let mut snapshot =
                parse_privileged_hierarchy(&xml, max_nodes, display.clone())
                    .map_err(clean_failure)?;
            snapshot.proof = VisualSceneProof::VirtualDisplay {
                display_id,
                display_generation: display.display_generation,
            };
            return Ok(snapshot);
        }
        let xml = self.dump_hierarchy(execution, None, claim)?;
        parse_privileged_hierarchy(&xml, max_nodes, display.clone()).map_err(clean_failure)
    }

    fn display_control(
        &self,
        execution: &AdmittedExecution,
        action: VisualDisplayControl,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualDisplayControlResult, ExecutionFailure> {
        claim.checkpoint().map_err(clean_failure)?;
        if execution.executor.provider != ProviderToken::MagiskNative {
            return Err(stale("Magisk display control admission has a different provider"));
        }
        // Destroy releases the shadow task's anti-freeze exemption even when the
        // helper destroy itself fails; a Status reporting no live display reaps an
        // exemption left behind by a crashed daemon or dead helper.
        let is_destroy = matches!(action, VisualDisplayControl::Destroy);
        let is_status = matches!(action, VisualDisplayControl::Status);
        let request = match action {
            VisualDisplayControl::Create {
                width,
                height,
                density_dpi,
            } => serde_json::json!({
                "operation": "virtual_display_create",
                "width": width, "height": height, "density_dpi": density_dpi,
            }),
            VisualDisplayControl::Destroy => {
                serde_json::json!({"operation": "virtual_display_destroy"})
            }
            VisualDisplayControl::Status => {
                serde_json::json!({"operation": "virtual_display_status"})
            }
        };
        let status = self.helper.virtual_display(request);
        if is_destroy {
            self.antifreeze.release(&execution.execution_id, claim);
        }
        let status = status.map_err(clean_failure)?;
        let exists = status.get("exists").and_then(|v| v.as_bool()).unwrap_or(false);
        if is_status && !exists {
            self.antifreeze
                .reconcile_no_display(&execution.execution_id, claim);
        }
        Ok(VisualDisplayControlResult {
            exists,
            display: if exists {
                Some(virtual_snapshot(&status, None)?)
            } else {
                None
            },
            reason: None,
        })
    }

    fn ocr_image(
        &self,
        execution: &AdmittedExecution,
        image: &VisualEncodedImage,
        claim: &LocalExecutionClaim,
    ) -> Result<Vec<OcrBlock>, ExecutionFailure> {
        claim.checkpoint().map_err(clean_failure)?;
        if execution.executor.provider != ProviderToken::MagiskNative {
            return Err(stale("Magisk OCR admission has a different provider"));
        }
        self.ocr_blocks(image)
    }

    fn transform(
        &self,
        execution: &AdmittedExecution,
        source: VisualTransformSource,
        region: Option<Region>,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualEncodedImage, ExecutionFailure> {
        claim.checkpoint().map_err(clean_failure)?;
        if execution.executor.provider != ProviderToken::MagiskNative {
            return Err(stale("Magisk visual transform has a different provider"));
        }
        let source = self.open_transform_source(execution, source, claim)?;
        // The helper runs as root, so it reads the open source through this process's descriptor.
        let path = PathBuf::from(format!(
            "/proc/{}/fd/{}",
            std::process::id(),
            std::os::fd::AsRawFd::as_raw_fd(&source)
        ));
        self.helper_image(execution, &path, region)
    }

    fn interact(
        &self,
        execution: &AdmittedExecution,
        request: VisualInteractionRequest,
        claim: &LocalExecutionClaim,
    ) -> Result<(), ExecutionFailure> {
        claim.checkpoint().map_err(clean_failure)?;
        if execution.executor.provider != ProviderToken::MagiskNative {
            return Err(stale("Magisk visual interaction provider is invalid"));
        }
        self.interact_root(execution, request, claim)
    }
}

impl<C> MagiskVisualPort<C>
where
    C: CapabilityPort + Clone,
{
    fn capture_root(
        &self,
        execution: &AdmittedExecution,
        display: &VisualDisplaySnapshot,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualEncodedImage, ExecutionFailure> {
        if display.display_id.is_some() {
            return self.capture_virtual(execution, display, claim);
        }
        self.capture_png(execution, display, claim)
    }

    fn capture_virtual(
        &self,
        execution: &AdmittedExecution,
        display: &VisualDisplaySnapshot,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualEncodedImage, ExecutionFailure> {
        let mut temporary = ExecutionTempFile::create(
            &self.canonical_base,
            &execution.execution_id,
            "visual-virtual.jpg",
        )
        .map_err(clean_failure)?;
        let result = (|| {
            self.helper
                .virtual_display(serde_json::json!({
                    "operation": "virtual_display_screenshot",
                    "path": temporary.path.to_string_lossy(),
                }))
                .map_err(clean_failure)?;
            let bytes = temporary.read_bounded(PNG_LIMIT).map_err(clean_failure)?;
            Ok(VisualEncodedImage {
                bytes,
                format: ImageFormat::Jpeg,
                width: display.display.width,
                height: display.display.height,
                captured_display: Some(display.clone()),
            })
        })();
        finish_temp(temporary, result)
    }

    fn capture_png(
        &self,
        execution: &AdmittedExecution,
        display: &VisualDisplaySnapshot,
        claim: &LocalExecutionClaim,
    ) -> Result<VisualEncodedImage, ExecutionFailure> {
        let mut temporary = ExecutionTempFile::create(
            &self.canonical_base,
            &execution.execution_id,
            "visual-frame.png",
        )
        .map_err(clean_failure)?;
        let result = (|| {
            self.root.run_visual(
                &execution.execution_id,
                VisualRootPrimitive::ScreenshotPng,
                Some(temporary.writer()),
                claim,
            )?;
            let bytes = temporary.read_bounded(PNG_LIMIT).map_err(clean_failure)?;
            let (width, height) = runtime::png_dimensions(&bytes).map_err(clean_failure)?;
            if width != display.display.width || height != display.display.height {
                return Err(clean_failure(DomainError::new(
                    ErrorCode::StaleAuthority,
                    "PNG screen capture display changed",
                )));
            }
            let encoded = self.helper_image(execution, &temporary.path, None)?;
            if encoded.width != width || encoded.height != height {
                return Err(clean_failure(DomainError::new(
                    ErrorCode::IoError,
                    "compressed screen capture changed image dimensions",
                )));
            }
            Ok(VisualEncodedImage {
                captured_display: Some(display.clone()),
                ..encoded
            })
        })();
        finish_temp(temporary, result)
    }

    fn dump_hierarchy(
        &self,
        execution: &AdmittedExecution,
        display_id: Option<i32>,
        claim: &LocalExecutionClaim,
    ) -> Result<Vec<u8>, ExecutionFailure> {
        let path = PathBuf::from(format!(
            "/data/local/tmp/droidbridge-ui-{}.xml",
            execution.execution_id.as_str()
        ));
        remove_if_present(&path).map_err(clean_failure)?;
        let run = self.root.run_visual(
            &execution.execution_id,
            VisualRootPrimitive::HierarchyDump {
                output: path.clone(),
                jar: self.framework_jar.clone(),
                display_id,
            },
            None,
            claim,
        );
        let read = match run {
            Ok(()) => open_no_follow(&path)
                .and_then(|mut file| read_bounded(&mut file, 8 * 1_024 * 1_024))
                .map_err(clean_failure),
            Err(failure) => Err(failure),
        };
        let cleanup = remove_if_present(&path);
        match (read, cleanup) {
            (Ok(bytes), Ok(())) => Ok(bytes),
            (Err(failure), Ok(())) => Err(failure),
            (_, Err(_)) => Err(ExecutionFailure {
                error: DomainError::new(ErrorCode::IoError, "privileged hierarchy cleanup failed"),
                cleanup_verified: false,
            }),
        }
    }

    fn verify_root_foreground(
        &self,
        execution: &AdmittedExecution,
        expected_package: Option<&str>,
        display_id: Option<i32>,
        claim: &LocalExecutionClaim,
    ) -> Result<(), ExecutionFailure> {
        let Some(expected_package) = expected_package else {
            return Ok(());
        };
        let display = self.display(execution, display_id, claim)?;
        let current_scene =
            parse_privileged_hierarchy(&self.dump_hierarchy(execution, display_id, claim)?, 1, display)
                .map_err(clean_failure)?;
        runtime::verify_foreground_package(&current_scene, expected_package).map_err(clean_failure)
    }

    fn interact_root(
        &self,
        execution: &AdmittedExecution,
        request: VisualInteractionRequest,
        claim: &LocalExecutionClaim,
    ) -> Result<(), ExecutionFailure> {
        let primitive = match request {
            VisualInteractionRequest::Coordinate {
                observation_id: _,
                operation,
                from_x,
                from_y,
                to_x,
                to_y,
                duration_ms,
                display,
                display_id,
                proof,
                target,
            } => {
                if let Some(display_id) = display_id {
                    // The helper injects onto whichever virtual display it currently holds, so
                    // revalidate the observed display is still that one before dispatching: a
                    // destroyed/recreated shadow screen must answer STALE_REFERENCE, never
                    // silently receive a tap aimed at its predecessor.
                    let status = self
                        .helper
                        .virtual_display(serde_json::json!({
                            "operation": "virtual_display_status"
                        }))
                        .map_err(clean_failure)?;
                    let current = virtual_snapshot(&status, Some(display_id)).map_err(|_| {
                        clean_failure(runtime::visual_stale(runtime::STALE_DISPLAY))
                    })?;
                    verify_virtual_display(&current, &display, &proof)?;
                    let request = virtual_inject_request(
                        display_id,
                        &operation,
                        from_x,
                        from_y,
                        to_x,
                        to_y,
                        duration_ms,
                    )?;
                    self.helper.virtual_display(request).map_err(clean_failure)?;
                    return Ok(());
                }
                let current_display = self.display(execution, None, claim)?;
                if current_display != display {
                    return Err(clean_failure(runtime::visual_stale(runtime::STALE_DISPLAY)));
                }
                let current_scene = parse_privileged_hierarchy(
                    &self.dump_hierarchy(execution, None, claim)?,
                    target.as_ref().map_or(1, |target| target.max_nodes),
                    display.clone(),
                )
                .map_err(clean_failure)?;
                runtime::verify_coordinate_scene(
                    &current_scene,
                    &proof,
                    &operation,
                    from_x,
                    from_y,
                    target.as_ref(),
                )
                .map_err(clean_failure)?;
                match operation.as_str() {
                    "tap" => VisualRootPrimitive::Tap {
                        x: from_x,
                        y: from_y,
                    },
                    "long_press" => VisualRootPrimitive::LongPress {
                        x: from_x,
                        y: from_y,
                    },
                    "swipe" => VisualRootPrimitive::Swipe {
                        from_x,
                        from_y,
                        to_x: to_x.ok_or_else(|| invalid_interaction("swipe x is missing"))?,
                        to_y: to_y.ok_or_else(|| invalid_interaction("swipe y is missing"))?,
                        duration_ms: duration_ms
                            .ok_or_else(|| invalid_interaction("swipe duration is missing"))?,
                    },
                    _ => {
                        return Err(clean_failure(DomainError::new(
                            ErrorCode::Unsupported,
                            "visual coordinate operation is unsupported",
                        )));
                    }
                }
            }
            VisualInteractionRequest::FocusedText {
                text,
                expected_package,
                display_id,
            } => {
                if let Some(display_id) = display_id {
                    // A virtual display has no `input text` route: that command types into
                    // display 0 only. Text always goes by clipboard paste, with the paste key
                    // injected through the helper so it carries the virtual display's id.
                    // Revalidate the shadow screen is still live first: a destroyed/recreated
                    // display must answer STALE_REFERENCE, never silently receive text aimed
                    // at its predecessor.
                    self.display(execution, Some(display_id), claim).map_err(|_| {
                        clean_failure(runtime::visual_stale(runtime::STALE_DISPLAY))
                    })?;
                    self.verify_root_foreground(
                        execution,
                        expected_package.as_deref(),
                        Some(display_id),
                        claim,
                    )?;
                    if text.len() > 8_192 || text.contains('\0') {
                        return Err(clean_failure(DomainError::new(
                            ErrorCode::Unsupported,
                            "root focused text exceeds the input command representation",
                        )));
                    }
                    return self.paste_text(execution, text, Some(display_id), claim);
                }
                self.verify_root_foreground(execution, expected_package.as_deref(), None, claim)?;
                if text.len() > 8_192 || text.contains('\0') {
                    return Err(clean_failure(DomainError::new(
                        ErrorCode::Unsupported,
                        "root focused text exceeds the input command representation",
                    )));
                }
                if !input_text_delivers(&text) {
                    return self.paste_text(execution, text, None, claim);
                }
                VisualRootPrimitive::Text(text)
            }
            VisualInteractionRequest::Key {
                key_code,
                meta_state,
                expected_package,
                display_id,
            } => {
                if let Some(display_id) = display_id {
                    self.helper.virtual_display(serde_json::json!({
                        "operation": "virtual_display_inject",
                        "kind": "key",
                        "key_code": key_code,
                        "display_id": display_id,
                    })).map_err(clean_failure)?;
                    return Ok(());
                }
                self.verify_root_foreground(execution, expected_package.as_deref(), None, claim)?;
                let modifiers = meta_modifier_keys(meta_state).filter(|_| key_code >= 0);
                match modifiers {
                    Some(keys) if keys.is_empty() => VisualRootPrimitive::Key(key_code),
                    Some(mut keys) => {
                        keys.push(key_code);
                        VisualRootPrimitive::KeyCombination(keys)
                    }
                    None => {
                        return Err(clean_failure(DomainError::new(
                            ErrorCode::Unsupported,
                            "root key input cannot represent the requested meta state",
                        )));
                    }
                }
            }
            VisualInteractionRequest::Node { .. } => {
                return Err(stale("privileged XML does not own actionable nodes"));
            }
        };
        self.root
            .run_visual(&execution.execution_id, primitive, None, claim)
    }

    /// Delivers text `input text` cannot type (anything beyond printable ASCII) by pasting it:
    /// the previous text clip is saved, the text is written marked sensitive so keyboards keep it
    /// out of clipboard previews and history, `KEYCODE_PASTE` is injected and waited for, and
    /// the previous clip is put back (or the clipboard cleared when it held no text). On a
    /// virtual display the paste key goes through the helper, which stamps the event with that
    /// display's id; a root `input keyevent` would land on display 0 instead.
    fn paste_text(
        &self,
        execution: &AdmittedExecution,
        text: String,
        display_id: Option<i32>,
        claim: &LocalExecutionClaim,
    ) -> Result<(), ExecutionFailure> {
        let _serialized = CLIPBOARD_PASTE.lock().map_err(|_| {
            clean_failure(DomainError::new(
                ErrorCode::InternalError,
                "clipboard paste lock failed",
            ))
        })?;
        let previous = self
            .helper
            .clipboard("read", &serde_json::json!({}), claim)
            .and_then(|value| {
                runtime::decode_clipboard_read(&serde_json::to_vec(&value).map_err(|_| {
                    DomainError::new(ErrorCode::InternalError, "clipboard read encoding failed")
                })?)
            })
            .map_err(clean_failure)?;
        self.helper
            .clipboard(
                "write",
                &serde_json::json!({"text": text, "sensitive": true}),
                claim,
            )
            .map_err(clean_failure)?;
        let pasted = match display_id {
            Some(display_id) => self
                .helper
                .virtual_display(virtual_paste_key_request(display_id))
                .map(|_| ())
                .map_err(clean_failure),
            None => self.root.run_visual(
                &execution.execution_id,
                VisualRootPrimitive::Key(KEYCODE_PASTE),
                None,
                claim,
            ),
        };
        let restored = match previous {
            Some(previous) => {
                self.helper
                    .clipboard("write", &serde_json::json!({"text": previous}), claim)
            }
            None => self
                .helper
                .clipboard("clear", &serde_json::json!({}), claim),
        };
        match (pasted, restored) {
            (Err(failure), _) => Err(failure),
            (Ok(()), Ok(_)) => Ok(()),
            // The text reached the editor; the caller must not retry it, but must learn the
            // clipboard still holds it.
            (Ok(()), Err(_)) => Err(clean_failure(DomainError::new(
                ErrorCode::ExecutionFailed,
                "text was pasted but the previous clipboard could not be restored",
            ))),
        }
    }

    /// Encodes the image at [source] as the bounded JPEG the visual result carries, in the root
    /// framework helper.
    fn helper_image(
        &self,
        execution: &AdmittedExecution,
        source: &Path,
        region: Option<Region>,
    ) -> Result<VisualEncodedImage, ExecutionFailure> {
        let output = ExecutionTempFile::create(
            &self.canonical_base,
            &execution.execution_id,
            "visual-encoded.jpg",
        )
        .map_err(clean_failure)?;
        let result = (|| {
            let wire = self
                .helper
                .image_transform(source, &output.path, region.as_ref())
                .map_err(clean_failure)?;
            let field = |name: &str| {
                wire.get(name)
                    .and_then(serde_json::Value::as_u64)
                    .ok_or_else(|| {
                        clean_failure(DomainError::new(
                            ErrorCode::IoError,
                            "framework image result is invalid",
                        ))
                    })
            };
            let (width, height, size) = (field("width")?, field("height")?, field("size")?);
            let mut file = open_no_follow(&output.path).map_err(clean_failure)?;
            let bytes = read_bounded(&mut file, PNG_LIMIT).map_err(clean_failure)?;
            if bytes.len() as u64 != size {
                return Err(clean_failure(DomainError::new(
                    ErrorCode::IoError,
                    "visual image size is invalid",
                )));
            }
            runtime::validate_encoded_bytes(ImageFormat::Jpeg, &bytes).map_err(clean_failure)?;
            Ok(VisualEncodedImage {
                bytes,
                format: ImageFormat::Jpeg,
                width: u32::try_from(width).map_err(|_| {
                    clean_failure(DomainError::new(
                        ErrorCode::IoError,
                        "framework image width is invalid",
                    ))
                })?,
                height: u32::try_from(height).map_err(|_| {
                    clean_failure(DomainError::new(
                        ErrorCode::IoError,
                        "framework image height is invalid",
                    ))
                })?,
                captured_display: None,
            })
        })();
        finish_temp(output, result)
    }

    fn open_transform_source(
        &self,
        execution: &AdmittedExecution,
        source: VisualTransformSource,
        claim: &LocalExecutionClaim,
    ) -> Result<File, ExecutionFailure> {
        let file = match source {
            VisualTransformSource::ImmutableArtifact(bytes) => {
                let temporary = ExecutionTempFile::create(
                    &self.canonical_base,
                    &execution.execution_id,
                    "visual-source.image",
                )
                .map_err(clean_failure)?;
                temporary.writer().write_all(&bytes).map_err(io_failure)?;
                temporary.persist_for_read().map_err(clean_failure)?
            }
            VisualTransformSource::ContentUri(value) => {
                crate::content::open_content_image(&self.content, execution, value, claim)
                    .map_err(clean_failure)?
            }
            VisualTransformSource::Path {
                path: value,
                executor: admitted_executor,
            } => {
                let target = FileTarget {
                    target_type: FileTargetType::Path,
                    value,
                };
                let call = FilesystemCall::Inspect(FilesystemInspectInput {
                    target: target.clone(),
                    recursive: false,
                    max_depth: 1,
                    max_entries: 200,
                });
                let capability = self.capabilities.current().map_err(clean_failure)?;
                let executor =
                    resolve_filesystem_executor(&capability, &MagiskVisualPathPreflight, &call)
                        .map_err(clean_failure)?
                        .ok_or_else(|| {
                            clean_failure(DomainError::new(
                                ErrorCode::Unsupported,
                                "visual path source has no filesystem executor",
                            ))
                        })?;
                if ExecutorRecord::from(&executor) != admitted_executor {
                    return Err(stale("visual path source executor changed after admission"));
                }
                open_no_follow(Path::new(&target.value)).map_err(clean_failure)?
            }
        };
        claim.checkpoint().map_err(clean_failure)?;
        Ok(file)
    }
}

struct MagiskVisualPathPreflight;

impl FilesystemPreflightPort for MagiskVisualPathPreflight {
    fn preflight(
        &self,
        _candidate: FilesystemCandidate,
        _call: &FilesystemCall,
    ) -> Result<Preflight, DomainError> {
        Ok(Preflight::Unknown)
    }
}

pub(crate) struct ExecutionTempFile {
    path: PathBuf,
    writer: Option<File>,
}

impl ExecutionTempFile {
    pub(crate) fn create(
        base: &Path,
        execution_id: &contract::UuidV4,
        name: &str,
    ) -> Result<Self, DomainError> {
        let directory = scratch_root(base)?.join(execution_id.as_str());
        fs::create_dir_all(&directory).map_err(io_error)?;
        let path = directory.join(name);
        let file = OpenOptions::new()
            .create_new(true)
            .read(true)
            .write(true)
            .mode(0o600)
            .open(&path)
            .map_err(io_error)?;
        fs::set_permissions(&path, fs::Permissions::from_mode(0o600)).map_err(io_error)?;
        Ok(Self {
            path,
            writer: Some(file),
        })
    }

    pub(crate) fn writer(&self) -> &File {
        self.writer
            .as_ref()
            .expect("visual temp writer remains open")
    }

    fn read_bounded(&mut self, limit: usize) -> Result<Vec<u8>, DomainError> {
        let mut writer = self.writer.take().ok_or_else(|| {
            DomainError::new(ErrorCode::InternalError, "visual temp writer is closed")
        })?;
        writer.seek(SeekFrom::Start(0)).map_err(io_error)?;
        read_bounded(&mut writer, limit)
    }

    pub(crate) fn persist_for_read(mut self) -> Result<File, DomainError> {
        let mut writer = self.writer.take().ok_or_else(|| {
            DomainError::new(ErrorCode::InternalError, "visual source writer is closed")
        })?;
        writer.flush().map_err(io_error)?;
        writer.sync_all().map_err(io_error)?;
        drop(writer);
        let reader = open_no_follow(&self.path)?;
        self.cleanup()?;
        Ok(reader)
    }

    fn cleanup(&mut self) -> Result<(), DomainError> {
        self.writer.take();
        match fs::remove_file(&self.path) {
            Ok(()) => {}
            Err(error) if error.kind() == std::io::ErrorKind::NotFound => {}
            Err(error) => return Err(io_error(error)),
        }
        if let Some(parent) = self.path.parent() {
            let _ = fs::remove_dir(parent);
        }
        Ok(())
    }
}

impl Drop for ExecutionTempFile {
    fn drop(&mut self) {
        let _ = self.cleanup();
    }
}

/// The root path has no display-change callback. Its geometry names the display state instead, so
/// an observation and an interaction agree exactly when the display they saw is the same.
fn virtual_snapshot(
    status: &serde_json::Value,
    expected_id: Option<i32>,
) -> Result<VisualDisplaySnapshot, ExecutionFailure> {
    let exists = status.get("exists").and_then(|v| v.as_bool()).unwrap_or(false);
    let id = status.get("display_id").and_then(|v| v.as_i64()).unwrap_or(-1) as i32;
    if !exists || id < 0 || expected_id.is_some_and(|want| want != id) {
        return Err(clean_failure(DomainError::new(
            ErrorCode::CapabilityUnavailable,
            "virtual display is not live",
        )));
    }
    let width = status.get("width").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
    let height = status.get("height").and_then(|v| v.as_u64()).unwrap_or(0) as u32;
    let display = contract::DisplayGeometry {
        width,
        height,
        rotation: 0,
        density_dpi: Some(440),
    };
    Ok(VisualDisplaySnapshot {
        display_generation: geometry_generation(&display) ^ (id as u64 + 1),
        display,
        display_id: Some(id),
    })
}

/// The live virtual display must be exactly the one the caller observed, proof included;
/// anything else is a stale reference the caller resolves by observing again.
fn verify_virtual_display(
    current: &VisualDisplaySnapshot,
    observed: &VisualDisplaySnapshot,
    proof: &VisualSceneProof,
) -> Result<(), ExecutionFailure> {
    let proof_matches = matches!(
        proof,
        VisualSceneProof::VirtualDisplay {
            display_id,
            display_generation,
        } if Some(*display_id) == observed.display_id
            && *display_generation == observed.display_generation
    );
    if current == observed && proof_matches {
        Ok(())
    } else {
        Err(clean_failure(runtime::visual_stale(
            runtime::STALE_DISPLAY,
        )))
    }
}

/// Builds the helper inject request for a paste key on the shadow screen. The helper stamps
/// the key event with the display id it holds and refuses when it no longer matches, so the
/// paste lands in the virtual display's focused editor, never display 0's.
fn virtual_paste_key_request(display_id: i32) -> serde_json::Value {
    serde_json::json!({
        "operation": "virtual_display_inject",
        "kind": "key",
        "key_code": KEYCODE_PASTE,
        "display_id": display_id,
    })
}

/// Builds the helper inject request for a coordinate operation on the shadow screen. The
/// display id travels with it so the helper itself refuses if it no longer holds that display;
/// a long press holds the touch instead of collapsing into a tap.
fn virtual_inject_request(
    display_id: i32,
    operation: &str,
    from_x: u32,
    from_y: u32,
    to_x: Option<u32>,
    to_y: Option<u32>,
    duration_ms: Option<u64>,
) -> Result<serde_json::Value, ExecutionFailure> {
    let (kind, duration_ms) = match operation {
        "tap" => ("tap", 60),
        "long_press" => ("tap", 600),
        "swipe" => ("swipe", duration_ms.unwrap_or(300)),
        _ => {
            return Err(clean_failure(DomainError::new(
                ErrorCode::Unsupported,
                "virtual coordinate operation is unsupported",
            )));
        }
    };
    Ok(serde_json::json!({
        "operation": "virtual_display_inject",
        "kind": kind,
        "display_id": display_id,
        "x": from_x, "y": from_y,
        "x2": to_x.unwrap_or(from_x), "y2": to_y.unwrap_or(from_y),
        "duration_ms": duration_ms,
    }))
}

fn geometry_generation(display: &contract::DisplayGeometry) -> u64 {
    (u64::from(display.width) << 31)
        | (u64::from(display.height) << 16)
        | (u64::from((display.rotation / 90) & 3) << 14)
        | u64::from(display.density_dpi.unwrap_or(0).min(0x3FFF))
}

fn finish_temp<T>(
    mut temporary: ExecutionTempFile,
    result: Result<T, ExecutionFailure>,
) -> Result<T, ExecutionFailure> {
    match (result, temporary.cleanup()) {
        (Ok(value), Ok(())) => Ok(value),
        (Err(failure), Ok(())) => Err(failure),
        (_, Err(error)) => Err(ExecutionFailure {
            error,
            cleanup_verified: false,
        }),
    }
}

fn open_no_follow(path: &Path) -> Result<File, DomainError> {
    let file = OpenOptions::new()
        .read(true)
        .custom_flags(libc::O_CLOEXEC | libc::O_NOFOLLOW)
        .open(path)
        .map_err(io_error)?;
    if !file.metadata().map_err(io_error)?.is_file() {
        return Err(io_domain("visual source is not a regular file"));
    }
    Ok(file)
}

fn read_bounded(file: &mut File, limit: usize) -> Result<Vec<u8>, DomainError> {
    let mut bytes = Vec::new();
    file.take((limit as u64) + 1)
        .read_to_end(&mut bytes)
        .map_err(io_error)?;
    if bytes.len() > limit {
        return Err(DomainError::new(
            ErrorCode::ResourceLimit,
            "visual stream exceeds its bound",
        ));
    }
    Ok(bytes)
}

fn remove_if_present(path: &Path) -> Result<(), DomainError> {
    match fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(io_error(error)),
    }
}

/// The scratch root every visual execution writes through, owned by whoever created it. Both hosts
/// share it, so a root host that creates it must hand it to the store's owner: the app identity
/// cannot chown a root-owned directory, and every app-hosted transform would then fail EACCES until
/// someone deleted the directory by hand.
fn scratch_root(base: &Path) -> Result<PathBuf, DomainError> {
    let scratch = base.join("tmp");
    fs::create_dir_all(&scratch).map_err(io_error)?;
    let owner = fs::metadata(base).map_err(io_error)?;
    let current = fs::metadata(&scratch).map_err(io_error)?;
    if (current.uid(), current.gid()) == (owner.uid(), owner.gid()) {
        return Ok(scratch);
    }
    chown(&scratch, Some(owner.uid()), Some(owner.gid())).map_err(io_error)?;
    fs::set_permissions(&scratch, fs::Permissions::from_mode(0o700)).map_err(io_error)?;
    Ok(scratch)
}

fn cleanup_visual_temps(base: &Path) {
    let Ok(entries) = fs::read_dir(base.join("tmp")) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let Ok(metadata) = fs::symlink_metadata(&path) else {
            continue;
        };
        if !metadata.is_dir() || metadata.file_type().is_symlink() {
            continue;
        }
        for name in [
            "visual-frame.raw",
            "visual-frame.png",
            "visual-source.image",
        ] {
            let _ = fs::remove_file(path.join(name));
        }
        let _ = fs::remove_dir(path);
    }
}

fn invalid_interaction(reason: &'static str) -> ExecutionFailure {
    clean_failure(DomainError::invalid(reason))
}

fn clean_failure(error: DomainError) -> ExecutionFailure {
    ExecutionFailure {
        error,
        cleanup_verified: true,
    }
}

fn io_failure(error: std::io::Error) -> ExecutionFailure {
    clean_failure(io_error(error))
}

fn stale(reason: &'static str) -> ExecutionFailure {
    clean_failure(DomainError::new(ErrorCode::StaleAuthority, reason))
}

fn io_domain(reason: &'static str) -> DomainError {
    DomainError::new(ErrorCode::IoError, reason)
}

fn io_error(error: std::io::Error) -> DomainError {
    DomainError::os(ErrorCode::IoError, "visual file operation failed", &error)
}

/// Parses one ocr-ppocr response line: {"blocks":[{"text","bounds":[x,y,w,h],"confidence"}]}.
fn parse_ocr_response(line: &str) -> Result<Vec<OcrBlock>, ExecutionFailure> {
    let value: serde_json::Value = serde_json::from_str(line).map_err(|_| {
        clean_failure(DomainError::new(
            ErrorCode::IoError,
            "ocr engine returned invalid JSON",
        ))
    })?;
    if value.get("error").is_some() {
        return Err(clean_failure(DomainError::new(
            ErrorCode::IoError,
            "ocr engine reported an error",
        )));
    }
    let mut blocks = Vec::new();
    if let Some(items) = value.get("blocks").and_then(|v| v.as_array()) {
        for item in items {
            let text = item
                .get("text")
                .and_then(|v| v.as_str())
                .unwrap_or_default()
                .to_owned();
            let bounds = item.get("bounds").and_then(|v| v.as_array());
            let (x, y, w, h) = match bounds {
                Some(b) if b.len() == 4 => (
                    b[0].as_i64().unwrap_or(0) as i32,
                    b[1].as_i64().unwrap_or(0) as i32,
                    b[2].as_i64().unwrap_or(0) as i32,
                    b[3].as_i64().unwrap_or(0) as i32,
                ),
                _ => continue,
            };
            if text.is_empty() || w <= 0 || h <= 0 {
                continue;
            }
            blocks.push(OcrBlock {
                text,
                bounds: NodeBounds {
                    left: x,
                    top: y,
                    right: x + w,
                    bottom: y + h,
                },
                confidence: item
                    .get("confidence")
                    .and_then(|v| v.as_f64())
                    .unwrap_or(0.0) as f32,
            });
        }
    }
    Ok(blocks)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn virtual_display(display_id: i32, generation: u64) -> VisualDisplaySnapshot {
        VisualDisplaySnapshot {
            display: contract::DisplayGeometry {
                width: 1080,
                height: 2340,
                rotation: 0,
                density_dpi: Some(440),
            },
            display_generation: generation,
            display_id: Some(display_id),
        }
    }

    #[test]
    fn virtual_paste_key_request_targets_the_observed_display() {
        let request = virtual_paste_key_request(42);
        assert_eq!(request["operation"], "virtual_display_inject");
        assert_eq!(request["kind"], "key");
        assert_eq!(request["key_code"], KEYCODE_PASTE);
        assert_eq!(request["display_id"], 42);
    }

    #[test]
    fn virtual_tap_request_targets_the_observed_display() {
        let request = virtual_inject_request(42, "tap", 100, 200, None, None, None).unwrap();
        assert_eq!(request["operation"], "virtual_display_inject");
        assert_eq!(request["kind"], "tap");
        assert_eq!(request["display_id"], 42);
        assert_eq!(request["x"], 100);
        assert_eq!(request["y"], 200);
        assert_eq!(request["duration_ms"], 60);

        let long_press =
            virtual_inject_request(42, "long_press", 100, 200, None, None, None).unwrap();
        assert_eq!(long_press["kind"], "tap");
        assert_eq!(long_press["duration_ms"], 600);

        let swipe = virtual_inject_request(42, "swipe", 1, 2, Some(3), Some(4), Some(250)).unwrap();
        assert_eq!(swipe["kind"], "swipe");
        assert_eq!(swipe["x2"], 3);
        assert_eq!(swipe["y2"], 4);
        assert_eq!(swipe["duration_ms"], 250);

        assert!(virtual_inject_request(42, "pinch", 1, 2, None, None, None).is_err());
    }

    #[test]
    fn virtual_inject_requires_the_observed_display_to_still_be_live() {
        let observed = virtual_display(42, 7);
        let proof = VisualSceneProof::VirtualDisplay {
            display_id: 42,
            display_generation: 7,
        };
        assert!(verify_virtual_display(&observed, &observed, &proof).is_ok());

        // Recreated shadow screen (new id or new generation) is stale, not a tap target.
        for current in [virtual_display(43, 7), virtual_display(42, 8)] {
            let failure = verify_virtual_display(&current, &observed, &proof).unwrap_err();
            assert_eq!(failure.error.code, ErrorCode::StaleReference);
        }
        // A hierarchy proof never authorizes virtual-display injection.
        let hierarchy_proof = VisualSceneProof::Privileged {
            hierarchy_sha256: "a".repeat(64),
        };
        let failure = verify_virtual_display(&observed, &observed, &hierarchy_proof).unwrap_err();
        assert_eq!(failure.error.code, ErrorCode::StaleReference);
    }
}
