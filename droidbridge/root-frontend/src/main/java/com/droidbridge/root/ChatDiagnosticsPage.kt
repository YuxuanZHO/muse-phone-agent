package com.droidbridge.root

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbridge.ui.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 聊天诊断页（商业级打磨，Route C 流 3）：
 * - 隧道状态：复用既有 TunnelStatusBlock（日志已脱敏，不含 key/token），
 *   本页只加人话标题/说明与重连指引，不碰隧道逻辑；
 * - root 回显：固定命令 `echo muse-root-ok; id -u`，只看回显与 uid，
 *   不输出路径、不输出凭据；失败只给人话 + 重新检测，不贴原始报错；
 * - 会话统计：会话数 / 各会话消息条数 / 当前会话；
 * - 版本与复制摘要：摘要只有状态与计数，没有任何密钥、token、auth key。
 *
 * 样式（COMMERCIAL-UI-SPEC §1–2）：卡片 16dp 圆角 + 轻阴影（不用硬边框）、
 * 组间距 12dp、正文 16sp / 行高 1.4、只用 palette 颜色。
 * 本页不展示任何密钥、token、auth key、完整隧道参数、凭据路径。
 */
@Composable
fun ChatDiagnosticsPage(
    controller: ChatController,
    versionName: String,
    /** 合并时可接通：跳到「设置 → Tailscale 隧道」重新保存 auth key。未接通时只显示文字指引。 */
    onOpenTunnelSettings: (() -> Unit)? = null,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var probeResult by remember { mutableStateOf<RootProbeResult?>(controller.rootProbe) }
    var probing by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    // 模型池诊断（KeyPoolDiagnostics.kt）：baseUrl 取本机 agent-config.json，
    // 进页拉一次快照；自检/故障转移测试随后刷新。
    var poolBaseUrl by remember { mutableStateOf(DEFAULT_POOL_BASE_URL) }
    var poolSnapshot by remember { mutableStateOf<PoolSnapshot?>(null) }
    var poolChecking by remember { mutableStateOf(false) }
    var poolCheckNote by remember { mutableStateOf<String?>(null) }
    var poolFailover by remember { mutableStateOf<PoolFailoverResult?>(null) }
    var failoverRunning by remember { mutableStateOf(false) }
    var probingKeyId by remember { mutableStateOf<String?>(null) }
    // v7.1.6 P1-3：闹钟健康自检（非锁定页入口；notifications/全屏意图/精确闹钟/
    // 勿扰/白名单/已注册数/语音索引/隔离区/全屏链路完整性）。
    var alarmHealth by remember { mutableStateOf<List<HealthItem>?>(null) }
    var healthChecking by remember { mutableStateOf(false) }
    val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        val baseUrl = withContext(Dispatchers.IO) { readAgentPoolBaseUrl() }
        poolBaseUrl = baseUrl
        poolSnapshot = fetchPoolSnapshot(baseUrl)
    }
    LaunchedEffect(Unit) {
        healthChecking = true
        alarmHealth = withContext(Dispatchers.IO) { collectAlarmHealth(appContext) }
        healthChecking = false
    }
    val palette = LocalMuseAppearance.current.palette

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        // v6.3：顶栏玻璃直通屏幕顶（与聊天页同一块画布），状态栏区域不另起底色条。
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .exclude(WindowInsets.statusBars),
        topBar = {
            MuseTopBar(
                title = v70HomeText("连接与诊断"),
                subtitle = "隧道 · root 回显 · 会话统计 · 模型池（不含密钥）",
                navigationIconRes = R.drawable.ic_arrow_back,
                navigationDescription = "返回",
                onNavigation = onBack,
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.size(4.dp))
            DiagnosticsCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiagnosticsSectionTitle("隧道连接")
                    Text(
                        "「已加入」就是能正常聊天；「加入中」是正在连，等一会儿就好；" +
                            "「加入失败」时侧车会自动重试，不用重启手机。",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.subText,
                    )
                    // 状态标题行由 TunnelStatusBlock 自带（人话：「隧道状态：已加入/加入中…/
                    // 加入失败…」），本页不另起一套状态判断——隧道实时状态只在锁定的
                    // TunnelStatusBlock 内部可读，这里读不到，见合并事项。
                    TunnelStatusBlock()
                    Text(
                        "连不上时：先确认手机 VPN 已关闭，侧车会自动重试；" +
                            "也可以去「设置 → Tailscale 隧道」重新保存 auth key，" +
                            "约 10 秒后自动应用，不用重启手机。" +
                            "点上面「刷新状态」可重新读取最新状态。",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.subText,
                        modifier = Modifier.testTag("diagnostics:reconnect-note"),
                    )
                    if (onOpenTunnelSettings != null) {
                        MuseButton(
                            onClick = onOpenTunnelSettings,
                            modifier = Modifier.testTag("diagnostics:reconnect"),
                        ) { Text("去设置里重新连接") }
                    }
                }
            }
            DiagnosticsCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiagnosticsSectionTitle("root 回显")
                    Text(
                        "固定命令 echo + id -u，只验证 root 通不通、uid 是不是 0，不读任何文件、不带用户数据。",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.subText,
                    )
                    Text(
                        when {
                            probing -> "检测中…"
                            probeResult == null -> "尚未检测"
                            probeResult!!.ok -> "✓ root 可用，uid=0（${probeResult!!.latencyMs}ms）"
                            else -> "✗ root 没通，请检查 root 授权后重新检测（${probeResult!!.latencyMs}ms）"
                        },
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = when {
                            probeResult == null || probing -> palette.subText
                            probeResult!!.ok -> palette.ok
                            else -> palette.danger
                        },
                        modifier = Modifier.testTag("diagnostics:root-result"),
                    )
                    if (probeResult != null && !probeResult!!.ok && !probing) {
                        Text(
                            "可能的原因：SukiSU 里没给本应用 root 权限，或者 root 服务暂时没响应。" +
                                "去 SukiSU 里确认本应用已允许 root，然后点下面「重新检测」。",
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                            color = palette.subText,
                        )
                    }
                    MuseButton(
                        onClick = {
                            probing = true
                            scope.launch {
                                controller.probeRoot(force = true)
                                probeResult = controller.rootProbe
                                probing = false
                            }
                        },
                        enabled = !probing,
                        modifier = Modifier.testTag("diagnostics:root-probe"),
                    ) {
                        Text(
                            when {
                                probing -> "检测中…"
                                probeResult != null && !probeResult!!.ok -> "重新检测"
                                else -> "测试 root 回显"
                            },
                        )
                    }
                }
            }
            DiagnosticsCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiagnosticsSectionTitle("会话统计")
                    Text(
                        "会话：${controller.sessions.size} 个（主会话 1 个云端同步，其余仅本机）",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.text,
                    )
                    Text(
                        "消息总数：${controller.sessions.sumOf { controller.messageCount(it.id) }} 条",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.text,
                    )
                    Text(
                        "当前会话：${controller.activeSessionTitle}",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.text,
                    )
                    Text(
                        "版本：$versionName",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.text,
                    )
                    MuseButton(
                        onClick = {
                            val summary = buildString {
                                appendLine("Muse节点 · 聊天诊断摘要")
                                appendLine("版本：$versionName")
                                appendLine(
                                    "root 回显：" + when {
                                        probeResult == null -> "未检测"
                                        probeResult!!.ok -> "可用 uid=0（${probeResult!!.latencyMs}ms）"
                                        else -> "不可用"
                                    },
                                )
                                appendLine("会话：${controller.sessions.size} 个")
                                appendLine("消息总数：${controller.sessions.sumOf { controller.messageCount(it.id) }} 条")
                                appendLine(
                                    "模型池：" + when {
                                        poolSnapshot == null -> "未获取"
                                        poolSnapshot!!.keys.isNotEmpty() ->
                                            "Key ${poolSnapshot!!.keys.count { it.enabled }}/" +
                                                "${poolSnapshot!!.keys.size} 启用，" +
                                                "${poolSnapshot!!.keys.count { it.status == PoolKeyStatus.OK }} 正常"
                                        else -> "端点 ${poolSnapshot!!.endpoints.size} 个（未上报逐 Key 明细）"
                                    },
                                )
                                poolFailover?.let {
                                    appendLine("故障转移：${it.verdict.label}")
                                }
                            }
                            clipboard.setText(AnnotatedString(summary))
                            copied = true
                        },
                        modifier = Modifier.testTag("diagnostics:copy-summary"),
                    ) { Text(if (copied) "已复制" else "复制诊断摘要") }
                    if (copied) {
                        Text(
                            "摘要只有状态与计数，没有任何密钥、token 或 auth key。",
                            style = MaterialTheme.typography.bodySmall, color = palette.subText,
                        )
                    }
                }
            }
            DiagnosticsCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DiagnosticsSectionTitle("闹钟健康自检")
                    Text(
                        "到点能不能响、会不会翻屏、语音与隔离区状态——缺权限/缺环直接点名，不静默。",
                        style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                        color = palette.subText,
                    )
                    val items = alarmHealth
                    if (items == null) {
                        Text(
                            if (healthChecking) "检测中…" else "尚未检测",
                            style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                            color = palette.subText,
                        )
                    } else {
                        items.forEach { item ->
                            Text(
                                (if (item.ok) "✓ " else "✗ ") + item.detail,
                                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 22.4.sp),
                                color = if (item.ok) palette.ok else palette.danger,
                                modifier = Modifier.testTag("diagnostics:alarm-health-${item.key}"),
                            )
                        }
                    }
                    MuseButton(
                        onClick = {
                            if (healthChecking) return@MuseButton
                            healthChecking = true
                            scope.launch {
                                alarmHealth = withContext(Dispatchers.IO) { collectAlarmHealth(appContext) }
                                healthChecking = false
                            }
                        },
                        enabled = !healthChecking,
                        modifier = Modifier.testTag("diagnostics:alarm-health-refresh"),
                    ) { Text(if (healthChecking) "检测中…" else "重新自检") }
                }
            }
            KeyPoolDiagnosticsSection(
                snapshot = poolSnapshot,
                checking = poolChecking,
                checkNote = poolCheckNote,
                onRunSelfCheck = {
                    if (poolChecking || failoverRunning) return@KeyPoolDiagnosticsSection
                    poolChecking = true
                    scope.launch {
                        val result = runFullPoolSelfCheck(poolBaseUrl)
                        poolCheckNote = result.summaryText
                        poolSnapshot = fetchPoolSnapshot(poolBaseUrl)
                        poolChecking = false
                    }
                },
                failover = poolFailover,
                failoverRunning = failoverRunning,
                onRunFailoverTest = {
                    if (poolChecking || failoverRunning) return@KeyPoolDiagnosticsSection
                    failoverRunning = true
                    scope.launch {
                        poolFailover = runFailoverTest(poolBaseUrl)
                        poolSnapshot = fetchPoolSnapshot(poolBaseUrl)
                        failoverRunning = false
                    }
                },
                onProbeKey = { keyId ->
                    if (probingKeyId != null || poolChecking || failoverRunning) {
                        return@KeyPoolDiagnosticsSection
                    }
                    probingKeyId = keyId
                    scope.launch {
                        val updated = probeSinglePoolKey(poolBaseUrl, keyId)
                        val snap = poolSnapshot ?: fetchPoolSnapshot(poolBaseUrl)
                        poolSnapshot = when {
                            updated == null -> snap
                            snap == null -> PoolSnapshot(
                                authFailed = false,
                                lastLivenessOk = null,
                                endpoints = emptyList(),
                                keys = listOf(updated),
                            )
                            snap.keys.any { it.id == keyId } -> snap.copy(
                                keys = snap.keys.map { if (it.id == keyId) updated else it },
                            )
                            else -> snap.copy(keys = snap.keys + updated)
                        }
                        if (updated == null) {
                            poolCheckNote = "Key $keyId 这次没测出结果，等会儿再试。"
                        }
                        probingKeyId = null
                    }
                },
                probingKeyId = probingKeyId,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "本页不展示任何密钥、token、auth key 或完整隧道参数；复制的摘要也只有状态与计数。",
                style = MaterialTheme.typography.bodySmall,
                color = palette.faint,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            Spacer(Modifier.size(28.dp))
        }
    }
}

/**
 * 本页卡片（规范 §2：16dp 圆角）：不用 MuseCard——它跟主题 radius 走且带
 * 1dp 全透明度 outline 描边，不符合「描边 alpha ≤ 0.35 或改用轻阴影」；
 * 这里固定 16dp + 轻阴影，不描边。
 */
@Composable
private fun DiagnosticsCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .shadow(1.dp, shape, clip = false)
            .clip(shape)
            // v7.1.2 step3：本页卡片底色走公共玻璃口径 museCardFillAlphaV70，
// 不再直接用 palette.cardAlpha（浅色恒 0.62/深色 0.68 的统一玻璃基准）。
.background(palette.card.copy(alpha = museCardFillAlphaV70(palette.dark, palette.cardAlpha, 0.6f, palette.glass, 1f)), shape),
    ) { content() }
}

/** 本页组标题（规范 §2：标题 20sp 半粗）。 */
@Composable
private fun DiagnosticsSectionTitle(title: String) {
    val palette = LocalMuseAppearance.current.palette
    Text(
        title,
        style = MaterialTheme.typography.titleMedium.copy(
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        ),
        color = palette.text,
    )
}
