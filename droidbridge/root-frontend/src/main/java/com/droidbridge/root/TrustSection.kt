package com.droidbridge.root

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TrustSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var role by remember { mutableStateOf("executor") }
    var frozen by remember { mutableStateOf(false) }
    var devices by remember { mutableStateOf<List<Triple<String, String, Boolean>>>(emptyList()) }
    var message by remember { mutableStateOf<String?>(null) }
    var dangerConfirm by remember { mutableStateOf<Triple<String, String, () -> Unit>?>(null) }

    fun refresh() {
        scope.launch {
            val parsed = withContext(Dispatchers.IO) { readTrust() }
            role = parsed.first; frozen = parsed.second; devices = parsed.third
        }
    }
    LaunchedEffect(Unit) { refresh() }

    fun biometric(title: String, onOk: () -> Unit) {
        val activity = context as? Activity
        if (activity == null) { message = "无法调起验证"; return }
        BiometricPrompt.Builder(activity)
            .setTitle(title)
            .setSubtitle("验证身份后继续")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_STRONG or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            )
            .build()
            .authenticate(
                CancellationSignal(), activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) = onOk()
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        message = errString?.toString() ?: "验证失败"
                    }
                },
            )
    }

    fun persist(newRole: String, newFrozen: Boolean, newDevices: List<Triple<String, String, Boolean>>, okText: String) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { writeTrust(newRole, newFrozen, newDevices) }
            message = if (ok) okText else "保存失败，请授予 root 后重试"
            if (ok) refresh()
        }
    }

    MuseCard(modifier = modifier) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("设备信任", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                "本机角色：${if (role == "owner") "主人 · 可下令" else "备用节点 · 仅执行"}" +
                    if (frozen) " · 已冻结（指令通道暂停）" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            devices.forEach { (name, devRole, approved) ->
                androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "$name · ${when (devRole) { "owner" -> "主人"; "executor" -> "仅执行"; else -> "待批准" }}",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                    if (!approved) MuseButton(onClick = {
                        biometric("批准设备 $name") {
                            persist(role, frozen, devices.map {
                                if (it.first == name) Triple(name, "executor", true) else it
                            }, "设备 $name 已批准为仅执行节点")
                        }
                    }) { Text("指纹批准") }
                    MuseButton(onClick = {
                        dangerConfirm = Triple(
                            "移除设备 $name？",
                            "移除后该设备将失去节点信任，需要重新批准才能加入。",
                        ) {
                            biometric("移除设备 $name") {
                                persist(role, frozen, devices.filterNot { it.first == name }, "设备 $name 已移除")
                            }
                        }
                    }) { Text("移除", color = LocalMuseAppearance.current.palette.danger) }
                }
            }
            if (devices.isEmpty()) Text("暂无其他设备", style = MaterialTheme.typography.bodySmall)
            androidx.compose.foundation.layout.Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                MuseButton(onClick = {
                    biometric(if (role == "owner") "设为备用节点" else "设为主机（主人）") {
                        persist(if (role == "owner") "executor" else "owner", frozen, devices, "本机角色已更新")
                    }
                }) { Text(if (role == "owner") "设为备用节点" else "设为主机") }
                MuseButton(onClick = {
                    if (frozen) {
                        biometric("解冻指令通道") {
                            persist(role, false, devices, "已解冻")
                        }
                    } else {
                        dangerConfirm = Triple(
                            "冻结全部指令通道？",
                            "冻结后本地智能体与自动化任务将暂停执行，直到你手动解冻。",
                        ) {
                            biometric("冻结全部指令通道") {
                                persist(role, true, devices, "已冻结，智能体/自动化任务暂停执行")
                            }
                        }
                    }
                }, modifier = Modifier.testTag("trust:freeze")) {
                    Text(
                        if (frozen) "解冻" else "远程冻结",
                        color = if (frozen) LocalMuseAppearance.current.palette.text
                        else LocalMuseAppearance.current.palette.danger,
                    )
                }
                MuseButton(onClick = { refresh() }) { Text("刷新") }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            dangerConfirm?.let { (title, body, action) ->
                DangerConfirmDialog(
                    title = title, body = body, confirmLabel = "确认",
                    onConfirm = action, onDismiss = { dangerConfirm = null },
                )
            }
        }
    }
}

internal const val TRUST_PATH = "$AGENT_STATE_DIR/trust.json"

/** Returns (role, frozen, devices[name, role, approved]) from trust.json. */
internal fun readTrust(): Triple<String, Boolean, List<Triple<String, String, Boolean>>> {
    val text = suRead(TRUST_PATH)
    val role = Regex(""""role"\s*:\s*"(owner|executor)"""").find(text)?.groupValues?.get(1) ?: "executor"
    val frozen = text.contains(""""frozen": true""") || text.contains(""""frozen":true""")
    val devices = Regex("""\{[^{}]*\}""").findAll(text).mapNotNull { match ->
        val entry = match.value
        val name = Regex(""""name"\s*:\s*"([^"]*)"""").find(entry)?.groupValues?.get(1) ?: return@mapNotNull null
        val devRole = Regex(""""role"\s*:\s*"([^"]*)"""").find(entry)?.groupValues?.get(1) ?: "pending"
        Triple(name, devRole, entry.contains(""""approved": true""") || entry.contains(""""approved":true"""))
    }.toList()
    return Triple(role, frozen, devices)
}

internal fun writeTrust(role: String, frozen: Boolean, devices: List<Triple<String, String, Boolean>>): Boolean {
    val devJson = devices.joinToString(",") { (name, devRole, approved) ->
        """{"name":"$name","role":"$devRole","approved":$approved}"""
    }
    return suWrite600(TRUST_PATH, """{"role":"$role","frozen":$frozen,"devices":[$devJson]}""")
}


