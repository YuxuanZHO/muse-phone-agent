package com.droidbridge.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


internal fun lastChatPreview(context: android.content.Context): String = try {
    val file = java.io.File(context.filesDir, "chat/messages.jsonl")
    if (!file.exists()) "" else {
        val last = file.readLines().lastOrNull { it.isNotBlank() } ?: ""
        org.json.JSONObject(last).optString("text")
    }
} catch (_: Exception) {
    ""
}

@Composable
internal fun LibraryPage(openData: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    var listing by remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(Unit) {
        listing = withContext(Dispatchers.IO) {
            listOf("收件", "发件", "归档").flatMap { sub ->
                val dir = java.io.File("/sdcard/Muse工作区/$sub")
                val files = dir.listFiles()?.sortedByDescending { it.lastModified() } ?: emptyList()
                listOf("【$sub】${files.size} 个文件") + files.take(20).map {
                    "  ${it.name} · ${it.length() / 1024} KB"
                }
            }
        }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("/sdcard/Muse工作区 · 文件传输通道收发",
                style = MaterialTheme.typography.bodySmall, color = palette.subText,
                modifier = Modifier.padding(start = 4.dp))
        }
        item {
            MuseCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (listing.isEmpty()) Text("工作区为空", color = palette.subText)
                    listing.forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.text) }
                }
            }
        }
        item {
            SettingsGroup {
                SettingRow(R.drawable.ic_storage, "运行时数据", subtitle = "数据与清理", divider = false) { openData() }
            }
        }
        item { Spacer(Modifier.size(28.dp)) }
    }
}

/** Five built-in themes + corner radius / blur / accent adjustments, applied live. */


/** Red danger-zone confirmation before destructive/irreversible actions.
 * v6.3：玻璃对话框（LiquidGlassDialog），与抽屉/顶栏同一材质；非玻璃主题
 * 退回不透明 M3 表面色（v6.2 的 AlertDialog 容器色）。 */
@Composable
internal fun DangerConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    // v6.2：确认键给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    LiquidGlassDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(LocalMuseAppearance.current.radiusDp.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleLarge, color = palette.danger)
        Spacer(Modifier.height(16.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = palette.text)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDismiss) { Text("取消") }
            TextButton(onClick = { haptic(); onDismiss(); onConfirm() }) {
                Text(confirmLabel, color = palette.danger)
            }
        }
    }
}
