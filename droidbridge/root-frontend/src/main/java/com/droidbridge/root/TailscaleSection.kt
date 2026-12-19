package com.droidbridge.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The absolute path the sidecar reads the Tailscale auth key from; it polls the file every ~10s. */
internal const val TAILSCALE_AUTHKEY_PATH = "/data/adb/droidbridge/muse-phone-agent/tailscale-authkey"

/** The auth keys are long-but-bounded provider tokens; anything far outside this is a paste error. */
internal const val TAILSCALE_AUTHKEY_MAX_LENGTH = 4096

internal enum class TailscaleAuthKeyStatus { Unknown, Set, NotSet, Unreadable }

internal sealed interface TailscaleSaveResult {
    data object Success : TailscaleSaveResult
    data class Invalid(val message: String) : TailscaleSaveResult
}

/**
 * A one-field section to hand the Tailscale auth key to the root daemon. The key is written with
 * `su` under `/data/adb`, which only a root shell can reach, so the normal app sandbox cannot do it.
 * The key travels over the su process's stdin — never through the command line — so it stays out of
 * the process list and log lines.
 */
@Composable
internal fun TailscaleAuthKeySection(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var authKey by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf(TailscaleAuthKeyStatus.Unknown) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { status = withContext(Dispatchers.IO) { probeTailscaleAuthKey() } }

    MuseCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "Tailscale 隧道",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                "去 login.tailscale.com 注册账号 → Settings → Keys 生成 auth key，粘贴到下面保存，约 10 秒后自动应用，不用重启手机",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseInput(
                value = authKey,
                onValueChange = { authKey = it },
                label = "Auth key",
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth().testTag("tailscale:authkey"),
            )
            MuseButton(
                onClick = {
                    if (saving) return@MuseButton
                    val key = authKey.trim()
                    when (val validation = validateTailscaleAuthKey(key)) {
                        is TailscaleSaveResult.Invalid -> {
                            message = validation.message
                            messageIsError = true
                        }
                        else -> {
                            saving = true
                            message = null
                            scope.launch {
                                val ok = withContext(Dispatchers.IO) { saveTailscaleAuthKey(key) }
                                if (ok) {
                                    status = TailscaleAuthKeyStatus.Set
                                    authKey = ""
                                    message = "已保存，约 10 秒后自动应用，不用重启；下方可看加入状态"
                                    messageIsError = false
                                } else {
                                    message = "保存失败，请在 SukiSU/Magisk 中给本 App 授予 root 权限后重试"
                                    messageIsError = true
                                }
                                saving = false
                            }
                        }
                    }
                },
                enabled = !saving,
                modifier = Modifier.testTag("tailscale:save"),
            ) {
                Text(if (saving) "保存中…" else "保存")
            }
            Text(
                statusText(status),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("tailscale:status"),
            )
            message?.let { text ->
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("tailscale:message"),
                )
            }
            TunnelStatusBlock()
        }
    }
}

internal fun statusText(status: TailscaleAuthKeyStatus): String = when (status) {
    TailscaleAuthKeyStatus.Set -> "状态：已设置"
    TailscaleAuthKeyStatus.NotSet -> "状态：未设置"
    TailscaleAuthKeyStatus.Unreadable -> "状态：未设置或无法读取（需 root 授权）"
    TailscaleAuthKeyStatus.Unknown -> "状态：检测中…"
}

/** Trimmed input must be a plain token: bounded length, no embedded whitespace. */
internal fun validateTailscaleAuthKey(key: String): TailscaleSaveResult = when {
    key.isEmpty() -> TailscaleSaveResult.Invalid("auth key 不能为空")
    key.length > TAILSCALE_AUTHKEY_MAX_LENGTH -> TailscaleSaveResult.Invalid("auth key 太长，请检查是否粘贴完整")
    key.any { it.isWhitespace() } -> TailscaleSaveResult.Invalid("auth key 不能包含空白字符")
    else -> TailscaleSaveResult.Success
}

/** True when the key file exists and holds a non-empty value; false when it is missing or empty. */
internal fun probeTailscaleAuthKey(): TailscaleAuthKeyStatus = try {
    val result = runSuRead()
    when {
        result == null -> TailscaleAuthKeyStatus.Unreadable
        result == "SET" -> TailscaleAuthKeyStatus.Set
        result == "UNSET" -> TailscaleAuthKeyStatus.NotSet
        else -> TailscaleAuthKeyStatus.Unreadable
    }
} catch (_: Throwable) {
    TailscaleAuthKeyStatus.Unreadable
}

/**
 * Reads the key's presence through `su`, printing only a state word. The path is a fixed constant,
 * so the command line carries no user data.
 */
internal fun runSuRead(): String? {
    val command = "[ -s '$TAILSCALE_AUTHKEY_PATH' ] && echo SET || echo UNSET"
    val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
    return try {
        process.outputStream.close()
        val output = process.inputStream.bufferedReader().use { it.readText() }.trim()
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            null
        } else if (process.exitValue() == 0) {
            output.lineSequence().lastOrNull { it == "SET" || it == "UNSET" }
        } else {
            null
        }
    } finally {
        if (process.isAlive) process.destroyForcibly()
    }
}

/**
 * Creates the directory and writes the key from stdin, then restricts it to mode 600. The key never
 * appears in an argument list; it is delivered as the su child's standard input.
 */
internal fun saveTailscaleAuthKey(key: String): Boolean = try {
    val dir = TAILSCALE_AUTHKEY_PATH.substringBeforeLast('/')
    val command =
        "mkdir -p '$dir' && cat > '$TAILSCALE_AUTHKEY_PATH' && chmod 600 '$TAILSCALE_AUTHKEY_PATH'"
    val process = ProcessBuilder("su", "-c", command).redirectErrorStream(false).start()
    process.outputStream.bufferedWriter().use { writer ->
        // Exactly the key, no trailing newline, so the file holds the token verbatim.
        writer.write(key)
    }
    val finished = process.waitFor(20, TimeUnit.SECONDS)
    if (!finished) process.destroyForcibly()
    finished && process.exitValue() == 0
} catch (_: Throwable) {
    false
}

