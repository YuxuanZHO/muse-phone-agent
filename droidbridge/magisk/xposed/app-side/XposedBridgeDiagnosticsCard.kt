package com.droidbridge.root

// WIRING (packaging time, coordinator — this file is standalone, no existing
// file was edited to add it):
//   1. Copy this file + XposedBridgeStatus.kt + XposedBridgeListener.kt into
//      droidbridge/root-frontend/src/main/java/com/droidbridge/root/.
//   2. In RootApplication.onCreate() add: XposedBridgeListener.start(this)
//      (RootApplication.kt is chmod-444 locked: coordinator applies this).
//   3. In ChatDiagnosticsPage.kt add one call (NOT a locked file):
//        XposedBridgeDiagnosticsCard(
//            status = XposedBridgeStatusStore.read(context),
//            onRefresh = { /* re-read status and recompose */ },
//        )
//      inside the diagnostics column, next to the tunnel section.
//   4. No new dependency, no new permission, no network. Test tags:
//      diagnostics:xposed-bridge / diagnostics:xposed-bridge-refresh.

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * LSPosed 桥接状态卡片（Module 3）。
 * 只读展示：不展示任何密钥/token，不贴原始报错，只给状态 + 人话说明 + 自查入口。
 * 颜色只用 COMMERCIAL-UI-SPEC.md 的 palette（无写死颜色；accent 底上的白字除外，
 * 本卡片未使用 accent 底，故无任何写死颜色）。
 */
@Composable
fun XposedBridgeDiagnosticsCard(
    status: XposedBridgeStatus,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    val (stateText, dotColor) = when (status.state) {
        XposedBridgeState.ACTIVE -> "活跃" to palette.ok
        XposedBridgeState.FUSED_OFF -> "总开关已关闭" to palette.danger
        XposedBridgeState.SCOPE_NOT_GRANTED -> "未见模块心跳" to palette.danger
    }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("diagnostics:xposed-bridge")
            .background(
                palette.card.copy(alpha = palette.cardAlpha),
                RoundedCornerShape(16.dp),
            )
            .border(
                1.dp,
                palette.outline.copy(alpha = 0.35f),
                RoundedCornerShape(16.dp),
            )
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .background(dotColor, CircleShape),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "LSPosed 桥接",
                fontSize = 20.sp,
                fontWeight = FontWeight.Medium,
                color = palette.text,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = stateText,
                fontSize = 16.sp,
                color = dotColor,
            )
        }
        Spacer(Modifier.height(12.dp))
        BridgeStatusRow("最近心跳", status.lastHelloText(), palette)
        BridgeStatusRow("已装触发器", "${status.hooksInstalled} 个", palette)
        if (status.lastProcess.isNotEmpty()) {
            BridgeStatusRow("最近来源", status.lastProcess, palette)
        }
        if (status.lastErrorCode.isNotEmpty()) {
            BridgeStatusRow("最近轻错码", status.lastErrorCode, palette)
        }
        BridgeStatusRow(
            "总开关",
            when (status.flagEnabled) {
                true -> "开"
                false -> "关"
                null -> if (status.flagReadable) "未知" else "未知（App 读不到，需 root 自查）"
            },
            palette,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            text = when (status.state) {
                XposedBridgeState.ACTIVE ->
                    "桥接正常。触发器只是轻提醒，真正的操作仍走影子屏通道；任一环节异常都会自动回退。"
                XposedBridgeState.FUSED_OFF ->
                    "总开关已关闭，所有触发器静默，全部任务走影子屏通道。开：su 下执行 toggle-bridge.sh on。"
                XposedBridgeState.SCOPE_NOT_GRANTED ->
                    "可能原因：LSPosed 里未给作用域、模块未加载、或总开关已关。root 自查：cat /data/local/tmp/muse-xposed-bridge.flag；LSPosed 管理器里确认作用域已勾选 system 与目标 App 后重启。"
            },
            fontSize = 16.sp,
            lineHeight = 22.sp,
            color = palette.subText,
        )
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "刷新",
                fontSize = 16.sp,
                color = palette.accent,
                modifier = Modifier
                    .testTag("diagnostics:xposed-bridge-refresh")
                    .clickable { onRefresh() }
                    .padding(4.dp),
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = "异常时自动回退影子屏",
                fontSize = 11.sp,
                color = palette.faint,
            )
        }
    }
}

@Composable
private fun BridgeStatusRow(
    label: String,
    value: String,
    palette: MusePalette,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 16.sp,
            color = palette.subText,
        )
        Spacer(Modifier.weight(1f))
        Text(
            text = value,
            fontSize = 16.sp,
            color = palette.text,
        )
    }
}
