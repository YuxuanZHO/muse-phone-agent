package com.droidbridge.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v6.1：许愿机已下线（自然语言许愿入口、wishes.json / wish-requests.jsonl
 * 读写一并移除；守护进程侧不再有新愿望写入，旧文件留置磁盘不主动删除）。
 * 定时任务改由聊天里直接吩咐 + 抽屉「自动化任务」二级页管理（见
 * AutomationsRoute）。本文件只剩设备配对（PairingSection）。
 */



/**
 * 配对码：像 WiFi 密码一样连接。生成 6 位码（5 分钟有效）写入守护进程
 * state/pairing.json(600)；云端 POST /pair 提交正确码即完成配对——配对码
 * 本身就是批准（码只在本机显示、由主人念给 Muse），不再指纹确认。
 * 守护进程烧码后经加密隧道把当前令牌回传一次，并置 paired=true，
 * 这里轮询到后显示成功。不用再粘贴 auth key / 令牌。
 */
internal const val PAIRING_PATH = "/data/adb/droidbridge/muse-phone-agent/pairing.json"

@Composable
internal fun PairingSection(modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(code) {
        if (code == null) return@LaunchedEffect
        // Poll for the daemon's paired flag until the 5-minute code expires.
        repeat(200) {
            if (withContext(Dispatchers.IO) { readPairingPaired() }) {
                message = "配对成功，Muse 已连接"
                code = null
                return@LaunchedEffect
            }
            delay(1500)
        }
        if (code != null) {
            message = "配对码已过期，请重新生成"
            code = null
        }
    }

    MuseCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("配对码连接", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                "隧道已连接时，像连 WiFi 一样：生成 6 位配对码告诉 Muse，输入正确即配对成功，令牌自动同步，不用粘贴令牌，也不用指纹确认。若隧道未连接，请先在下方粘贴一次 Tailscale auth key。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            code?.let {
                Text(
                    it.chunked(3).joinToString(" "),
                    style = MaterialTheme.typography.displayMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("pairing:code"),
                )
                Text("5 分钟内有效 · 把这串数字告诉 Muse，输入正确即配对成功", style = MaterialTheme.typography.bodySmall)
            }
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MuseButton(style = MuseButtonStyle.Filled, onClick = {
                    scope.launch {
                        val generated = withContext(Dispatchers.IO) { generatePairingCode() }
                        code = generated
                        message = if (generated == null) "生成失败，请授予 root 后重试" else null
                    }
                }, modifier = Modifier.testTag("pairing:generate")) {
                    Text(if (code == null) "生成配对码" else "重新生成")
                }
                if (code != null) {
                    MuseButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { cancelPairingCode() }
                            code = null
                            message = "已取消配对，配对码作废"
                        }
                    }) { Text("取消") }
                }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        }
    }
}

internal fun generatePairingCode(): String? = try {
    val code = (100000 + java.security.SecureRandom().nextInt(900000)).toString()
    val expires = System.currentTimeMillis() + 5 * 60 * 1000
    val json = "{\"code\":\"$code\",\"expires_ms\":$expires,\"attempts\":0,\"pending\":false,\"approved\":false,\"rejected\":false,\"paired\":false}"
    val dir = PAIRING_PATH.substringBeforeLast('/')
    val process = ProcessBuilder("su", "-c", "mkdir -p '$dir' && cat > '$PAIRING_PATH' && chmod 600 '$PAIRING_PATH'")
        .redirectErrorStream(false).start()
    process.outputStream.bufferedWriter().use { it.write(json) }
    if (process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0) code else null
} catch (_: Throwable) { null }

internal fun readPairingPaired(): Boolean = try {
    val process = ProcessBuilder("su", "-c", "cat '$PAIRING_PATH' 2>/dev/null")
        .redirectErrorStream(true).start()
    process.outputStream.close()
    val out = process.inputStream.bufferedReader().use { it.readText() }
    process.waitFor(10, TimeUnit.SECONDS)
    out.contains("\"paired\":true")
} catch (_: Throwable) { false }

/** Burn the current code so it can no longer be submitted. */
internal fun cancelPairingCode(): Boolean = try {
    val command = "sed -i 's/\"expires_ms\":[0-9]*/\"expires_ms\":0/' '$PAIRING_PATH'"
    val process = ProcessBuilder("su", "-c", command).redirectErrorStream(false).start()
    process.outputStream.close()
    process.waitFor(15, TimeUnit.SECONDS) && process.exitValue() == 0
} catch (_: Throwable) { false }
