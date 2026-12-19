package com.droidbridge.root

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavKey
import com.droidbridge.ui.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * v4.7 real search (was a fake box that opened the private channel):
 * filters the actual destinations on this device — the private-channel
 * session (with its last-message preview), every settings page, and the
 * files under /sdcard/Muse工作区. Tapping a result really navigates.
 */
private data class SearchHit(
    val iconRes: Int,
    val title: String,
    val subtitle: String,
    val destination: NavKey?,
)

@Composable
internal fun SearchPage(onBack: () -> Unit, open: (NavKey) -> Unit) {
    val context = LocalContext.current
    val palette = LocalMuseAppearance.current.palette
    var query by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }

    LaunchedEffect(Unit) {
        hits = withContext(Dispatchers.IO) {
            val preview = lastChatPreview(context)
            val base = mutableListOf(
                SearchHit(
                    R.drawable.ic_chat, "Muse",
                    preview.ifEmpty { "端到端加密 · 与 Muse 直连" }, PrivateChannel,
                ),
                SearchHit(R.drawable.ic_verified_user, "能力清单", "节点状态与待处理项", Capabilities),
                SearchHit(R.drawable.ic_smart_toy, "智能体连接", "本地 MCP 连接状态", AgentConnections),
                SearchHit(R.drawable.ic_bug_report, "诊断", "导出诊断信息", Diagnostics),
                SearchHit(R.drawable.ic_storage, "数据", "运行时数据与清理", Data),
                SearchHit(R.drawable.ic_info, "关于", "版本与开源许可", About),
            )
            SettingPage.entries.forEach { page ->
                base += SearchHit(
                    R.drawable.ic_nav_settings, "设置 · ${page.title}", page.subtitle,
                    SettingDetail(page.name),
                )
            }
            listOf("收件", "发件", "归档").forEach { sub ->
                File("/sdcard/Muse工作区/$sub").listFiles()
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(50)
                    ?.forEach { file ->
                        base += SearchHit(
                            R.drawable.ic_description, file.name,
                            "资源库 · $sub · ${file.length() / 1024} KB", Data,
                        )
                    }
            }
            base
        }
    }

    val filtered = if (query.isBlank()) hits else hits.filter {
        it.title.contains(query, ignoreCase = true) || it.subtitle.contains(query, ignoreCase = true)
    }

    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        // v6.3：顶栏玻璃直通屏幕顶（与聊天页同一块画布），状态栏区域不另起底色条。
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .exclude(WindowInsets.statusBars),
        topBar = {
            MuseTopBar(
                title = "搜索",
                subtitle = "会话 · 设置 · 资源库文件",
                navigationIconRes = R.drawable.ic_arrow_back,
                navigationDescription = "返回",
                onNavigation = onBack,
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
            MuseInput(
                value = query,
                onValueChange = { query = it },
                label = "搜索会话 / 设置 / 文件",
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("search:input"),
            )
            Spacer(Modifier.size(12.dp))
            if (filtered.isEmpty()) {
                Text(
                    if (hits.isEmpty()) "正在索引…" else "没有找到「$query」",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.subText,
                    modifier = Modifier.padding(8.dp),
                )
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(filtered, key = { it.title + it.subtitle }) { hit ->
                    SettingsGroup {
                        MuseRow(
                            hit.iconRes, hit.title, subtitle = hit.subtitle, divider = false,
                        ) { hit.destination?.let(open) }
                    }
                }
                item { Spacer(Modifier.size(28.dp)) }
            }
        }
    }
}
