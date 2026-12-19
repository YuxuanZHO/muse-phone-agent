package com.droidbridge.root

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * v4.7 tunnel status block: the sidecar writes a status JSON (joining/joined/
 * failed + reason + last retry) next to the auth key; this reads it plus the
 * tail of the sidecar log through `su` (both live under /data/adb, outside the
 * app sandbox) so a broken tunnel is diagnosable from the app instead of
 * blind. Log lines are credential-redacted before display/copy.
 */
private const val TUNNEL_STATE_DIR = "/data/adb/droidbridge/muse-phone-agent"
private const val TUNNEL_STATUS_PATH = "$TUNNEL_STATE_DIR/tailscale-status.json"
private const val TUNNEL_LOG_PATH = "$TUNNEL_STATE_DIR/tailscale-sidecar.log"
private const val TUNNEL_LOG_TAIL_LINES = 30
private const val TUNNEL_POLL_MILLIS = 10_000L

private data class TunnelSnapshot(
    val state: String?,
    val hostname: String?,
    val ips: List<String>,
    val reason: String?,
    val attempt: Int,
    val lastRetryAt: String?,
    val updatedAt: String?,
    val logTail: List<String>,
    val readable: Boolean,
)

private val EMPTY_SNAPSHOT = TunnelSnapshot(null, null, emptyList(), null, 0, null, null, emptyList(), false)

@Composable
internal fun TunnelStatusBlock(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf(EMPTY_SNAPSHOT) }
    var vpnActive by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    suspend fun refresh() {
        val snap = withContext(Dispatchers.IO) { readTunnelSnapshot() }
        snapshot = snap
        vpnActive = isVpnActive(context)
        loaded = true
    }

    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            delay(TUNNEL_POLL_MILLIS)
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HorizontalDivider()
        Text(
            tunnelStateText(snapshot, loaded),
            style = MaterialTheme.typography.bodyMedium,
            color = when (snapshot.state) {
                "joined" -> MaterialTheme.colorScheme.primary
                "failed" -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.testTag("tailscale:tunnel-state"),
        )
        tunnelDetailText(snapshot)?.let { detail ->
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("tailscale:tunnel-detail"),
            )
        }
        if (vpnActive && snapshot.state != "joined") {
            Text(
                "检测到 VPN 正在运行，隧道还没加入：先关 VPN，等几分钟会自动加入，不用重启手机。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("tailscale:vpn-hint"),
            )
        }
        if (snapshot.logTail.isNotEmpty()) {
            Text(
                "最近日志（最后 ${snapshot.logTail.size} 行）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                snapshot.logTail.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("tailscale:log"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MuseButton(
                onClick = { scope.launch { refresh() } },
                modifier = Modifier.testTag("tailscale:refresh"),
            ) { Text("刷新状态") }
            MuseButton(
                onClick = {
                    copyTunnelLog(context, snapshot)
                    copied = true
                },
                enabled = snapshot.readable,
                modifier = Modifier.testTag("tailscale:copy-log"),
            ) { Text(if (copied) "已复制" else "复制日志") }
        }
        if (copied) {
            Text(
                "日志已复制，可粘贴发给 Muse 排查（已自动隐藏密钥）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun tunnelStateText(snapshot: TunnelSnapshot, loaded: Boolean): String {
    if (!loaded) return "隧道状态：检测中…"
    if (!snapshot.readable) return "隧道状态：读不到（需 root 授权，或侧车还没运行过）"
    return when (snapshot.state) {
        "joined" -> "隧道状态：已加入" + (snapshot.hostname?.let { "（$it）" } ?: "")
        "joining" -> "隧道状态：加入中…（第 ${snapshot.attempt.coerceAtLeast(1)} 次尝试）"
        "restarting" -> "隧道状态：正在应用新 auth key，重新加入中…"
        "failed" -> "隧道状态：加入失败，退避重试中（第 ${snapshot.attempt.coerceAtLeast(1)} 次尝试）"
        "no_key" -> "隧道状态：未配置 auth key"
        else -> "隧道状态：未知（${snapshot.state ?: "无状态文件"}）"
    }
}

private fun tunnelDetailText(snapshot: TunnelSnapshot): String? {
    if (!snapshot.readable) return null
    val parts = mutableListOf<String>()
    if (snapshot.ips.isNotEmpty()) parts += "节点 IP：${snapshot.ips.joinToString(", ")}"
    snapshot.reason?.takeIf { it.isNotBlank() }?.let { parts += "失败原因：$it" }
    snapshot.lastRetryAt?.takeIf { it.isNotBlank() }?.let { parts += "最近重试：${formatTunnelTime(it)}" }
    snapshot.updatedAt?.takeIf { it.isNotBlank() }?.let { parts += "状态更新：${formatTunnelTime(it)}" }
    return parts.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

/** RFC3339 → "MM-dd HH:mm:ss" for display; unparseable values pass through. */
private fun formatTunnelTime(raw: String): String {
    val match = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})""").find(raw) ?: return raw
    val (_, month, day, hour, minute, second) = match.destructured
    return "$month-$day $hour:$minute:$second"
}

/** True when any current network is a VPN (needs ACCESS_NETWORK_STATE). */
@Suppress("DEPRECATION") // allNetworks: a VPN need not be the default/active network.
private fun isVpnActive(context: Context): Boolean = try {
    val manager = context.getSystemService(ConnectivityManager::class.java)
    manager?.allNetworks?.any { network ->
        manager.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    } ?: false
} catch (_: Throwable) {
    false
}

private fun copyTunnelLog(context: Context, snapshot: TunnelSnapshot) {
    val text = buildString {
        appendLine("Muse Phone Agent 隧道状态")
        appendLine(tunnelStateText(snapshot, loaded = true))
        tunnelDetailText(snapshot)?.let { appendLine(it) }
        appendLine("--- 最近日志（最后 ${snapshot.logTail.size} 行）---")
        snapshot.logTail.forEach { appendLine(it) }
    }
    try {
        context.getSystemService(ClipboardManager::class.java)
            ?.setPrimaryClip(ClipData.newPlainText("tailscale-log", redactTunnelSecrets(text)))
    } catch (_: Throwable) {
        // Clipboard unavailable; the on-screen log remains readable.
    }
}

private val TSKEY_REGEX = Regex("""tskey-[A-Za-z0-9_-]+""")
private val BEARER_REGEX = Regex("""(?i)(authorization|basic|bearer)\s+\S+""")

private fun redactTunnelSecrets(text: String): String =
    BEARER_REGEX.replace(TSKEY_REGEX.replace(text, "tskey-***"), "$1 ***")

/**
 * One `su` round-trip for status JSON + log tail, split by marker lines.
 * Paths are fixed constants, so the command line carries no user data.
 */
private fun readTunnelSnapshot(): TunnelSnapshot {
    val command =
        "echo __MUSE_STATUS__; cat '$TUNNEL_STATUS_PATH' 2>/dev/null; " +
            "echo __MUSE_LOG__; tail -n $TUNNEL_LOG_TAIL_LINES '$TUNNEL_LOG_PATH' 2>/dev/null"
    val output = try {
        val process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
        try {
            process.outputStream.close()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return EMPTY_SNAPSHOT
            }
            text
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    } catch (_: Throwable) {
        return EMPTY_SNAPSHOT
    }

    val statusPart = output.substringAfter("__MUSE_STATUS__", "")
        .substringBefore("__MUSE_LOG__").trim()
    val logPart = output.substringAfter("__MUSE_LOG__", "")
    val logTail = logPart.lines().map { redactTunnelSecrets(it.trimEnd()) }
        .filter { it.isNotBlank() }
    if (statusPart.isEmpty()) {
        // No status file yet (pre-v4.7 sidecar or never ran): still show log.
        return EMPTY_SNAPSHOT.copy(logTail = logTail, readable = logTail.isNotEmpty())
    }
    return try {
        val json = JSONObject(statusPart)
        val ips = json.optJSONArray("ips")?.let { array ->
            List(array.length()) { array.optString(it) }.filter { it.isNotBlank() }
        } ?: emptyList()
        TunnelSnapshot(
            state = json.optString("state").takeIf { it.isNotBlank() },
            hostname = json.optString("hostname").takeIf { it.isNotBlank() },
            ips = ips,
            reason = json.optString("reason").takeIf { it.isNotBlank() }
                ?.let { redactTunnelSecrets(it) },
            attempt = json.optInt("attempt", 0),
            lastRetryAt = json.optString("last_retry_at").takeIf { it.isNotBlank() },
            updatedAt = json.optString("updated_at").takeIf { it.isNotBlank() },
            logTail = logTail,
            readable = true,
        )
    } catch (_: Throwable) {
        EMPTY_SNAPSHOT.copy(logTail = logTail, readable = logTail.isNotEmpty())
    }
}
