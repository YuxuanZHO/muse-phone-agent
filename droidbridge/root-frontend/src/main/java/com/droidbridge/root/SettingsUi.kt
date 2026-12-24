package com.droidbridge.root

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch

/**
 * v4.7 settings (UI P1): the settings home is rows only — every form lives on
 * its own secondary page ([SettingDetailPage], pushed as a NavKey so it gets
 * exactly one MuseTopBar with a back arrow), instead of stacked cards.
 */
internal enum class SettingPage(val title: String, val subtitle: String) {
    Agent("模型", "渠道 · 默认模型 · 连接"),
    Mcp("Skill 能力", "远程工具服务 · 按需发现"),
    Trust("权限 · 设备信任", "角色 · 冻结 · 已配对设备"),
    Appearance("外观", "明暗模式 · 圆角 · 玻璃模糊 · 强调色"),
    Pairing("设备配对", "6 位配对码 · 输入正确即配对"),
    Tailscale("Tailscale 隧道", "auth key · 加入状态 · 日志"),
    Update("检查更新", "GitHub Releases · 可选 · 不强制升级"),
}

/**
 * v6.2 设置首页：只 4 组，行只进二级页、不堆表单。
 * 1) 连接与诊断——能力/智能体连接/诊断/聊天诊断 + 私密频道（直通 Muse）；
 * 2) 节点与 Key 池——本地智能体（Key/模型/自检）、设备配对、Tailscale 隧道，
 *    Skill 与资源库收进下方可折叠次级卡；
 * 3) 外观与安全——明暗模式、设备信任、应用锁与三项系统快捷入口（已精简文案）；
 * 4) 数据与关于——运行时数据清理 + 版本。
 * 组间距/左右边距全页统一（20dp 组距、16dp 边距），标题与卡片一套层级。
 */
@Composable
internal fun GroupedSettingsPage(
    themeSettings: ThemeSettings,
    checking: Boolean,
    pendingSetup: Int,
    agentSummary: String?,
    versionName: String,
    open: (androidx.navigation3.runtime.NavKey) -> Unit,
) {
    val context = LocalContext.current
    // v7.1.2 step3：设置流挂 hazeSource——设置页顶栏胶囊（MuseTopBar →
    // LiquidGlassBox）的 backdrop 模糊现在采到滚过的设置行本体，
    // 与聊天页同一套「条下内容实时采样」口径。
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp)
            .museHazeSource()
            .museBounceOverscroll(),
        contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // 1) 连接与诊断。组标题走 settings.customText（v7.0 小任务8
        // 界面文本自定义：默认文案为 key，命中覆盖即替换，留空回退默认）。
        item {
            SettingsGroupBlock(themeSettings.customText("连接与诊断")) {
                MuseRow(
                    R.drawable.ic_verified_user, "能力清单",
                    subtitle = when {
                        pendingSetup > 0 -> "还有 $pendingSetup 项待处理"
                        checking -> "检测中…"
                        else -> "全部就绪"
                    },
                ) { open(Capabilities) }
                MuseRow(
                    R.drawable.ic_smart_toy, "智能体连接",
                    subtitle = agentSummary ?: "检测中…",
                ) { open(AgentConnections) }
                MuseRow(
                    R.drawable.ic_bug_report, "诊断",
                    subtitle = "导出诊断信息",
                ) { open(Diagnostics) }
                MuseRow(
                    R.drawable.ic_terminal, "聊天诊断",
                    subtitle = "隧道 · root 回显 · 会话统计 · 模型池",
                ) { open(ChatDiagnostics) }
                var alarmMode by remember { mutableStateOf(loadAlarmMode(context)) }
                var alarmSwitchHint by remember { mutableStateOf<String?>(null) }
                MuseRow(
                    R.drawable.ic_bug_report, "闹钟模式",
                    subtitle = alarmSwitchHint ?: when (alarmMode) {
                        AlarmMode.SYSTEM_CLOCK -> "系统时钟（点击切换到来电闹钟）"
                        AlarmMode.CALL -> "来电闹钟（点击切换到系统时钟）"
                    },
                ) {
                    val target = if (alarmMode == AlarmMode.SYSTEM_CLOCK) {
                        AlarmMode.CALL
                    } else {
                        AlarmMode.SYSTEM_CLOCK
                    }
                    val result = performAlarmModeSwitch(context, target)
                    alarmMode = result.activeMode
                    alarmSwitchHint = if (result.success) {
                        null
                    } else {
                        "切换失败已回滚：${result.failedAlarmIds.joinToString()}"
                    }
                }
                MuseRow(
                    R.drawable.ic_chat, "通知状态",
                    subtitle = notificationStatusHint(currentNotificationStatus(context)),
                ) { open(Diagnostics) }
                MuseRow(
                    R.drawable.ic_chat, "Muse",
                    subtitle = "端到端加密", divider = false,
                ) { open(PrivateChannel) }
            }
        }
        // 2) 节点与 Key 池。（标题同走界面文本自定义）
        item {
            SettingsGroupBlock(themeSettings.customText("节点与 Key 池")) {
                MuseRow(
                    R.drawable.ic_smart_toy, SettingPage.Agent.title,
                    subtitle = SettingPage.Agent.subtitle,
                ) { open(SettingDetail(SettingPage.Agent.name)) }
                MuseRow(
                    R.drawable.ic_lan, SettingPage.Pairing.title,
                    subtitle = "6 位配对码",
                ) { open(SettingDetail(SettingPage.Pairing.name)) }
                MuseRow(
                    R.drawable.ic_wifi, SettingPage.Tailscale.title,
                    subtitle = "auth key · 加入状态", divider = false,
                ) { open(SettingDetail(SettingPage.Tailscale.name)) }
            }
        }
        // 2) 次级（可折叠）：Skill 与资源库。
        item {
            SecondarySettingsGroup("Skill 与资源库") {
                MuseRow(
                    R.drawable.ic_extension, SettingPage.Mcp.title,
                    subtitle = "远程工具服务",
                ) { open(SettingDetail(SettingPage.Mcp.name)) }
                MuseRow(
                    R.drawable.ic_apps, "资源库",
                    subtitle = "工作区文件", divider = false,
                ) { open(Library) }
            }
        }
        // 3) 外观与安全。
        item {
            SettingsGroupBlock("外观与安全") {
                MuseRow(
                    R.drawable.ic_palette, SettingPage.Appearance.title,
                    subtitle = "明暗：${themeSettings.themeMode.label} · 预览与全特性",
                ) { open(SettingDetail(SettingPage.Appearance.name)) }
                MuseRow(
                    R.drawable.ic_verified_user, SettingPage.Trust.title,
                    subtitle = "角色 · 冻结 · 已配对设备",
                ) { open(SettingDetail(SettingPage.Trust.name)) }
                MuseRow(
                    R.drawable.ic_key, "应用锁",
                    subtitle = "危险操作才验证",
                ) {
                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS))
                }
                MuseRow(R.drawable.ic_notifications_off, "通知", subtitle = "系统设置中管理") {
                    context.startActivity(
                        android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName),
                    )
                }
                // v7.1 通知快捷回复 + Muse 气泡：真实开关（ThemeSettings 持久化，
                // 生效点 = MuseNotifier.notifyReply 的 RemoteInput 动作与 BubbleMetadata）。
                MuseRow(
                    R.drawable.ic_notifications_off,
                    "通知快捷回复",
                    subtitle = "Muse 回消息时弹通知，可在通知栏直接回复",
                    checked = themeSettings.notifyShortReplies,
                ) {
                    themeSettings.updateNotifyShortReplies(!themeSettings.notifyShortReplies)
                }
                MuseRow(
                    R.drawable.ic_notifications_off,
                    "Muse 气泡",
                    subtitle = "允许通知以悬浮气泡打开会话（还需系统允许气泡）",
                    checked = themeSettings.museBubbles,
                    divider = false,
                ) {
                    themeSettings.updateMuseBubbles(!themeSettings.museBubbles)
                }
            }
        }
        // 4) 数据与关于。
        item {
            SettingsGroupBlock("数据与关于") {
                MuseRow(R.drawable.ic_storage, "数据", subtitle = "运行时数据与清理") { open(Data) }
                MuseRow(
                    R.drawable.ic_system_update, "检查更新",
                    subtitle = "当前 v$versionName · 可选，不会强制升级",
                ) { open(SettingDetail(SettingPage.Update.name)) }
                MuseRow(
                    R.drawable.ic_info, "关于",
                    subtitle = "Muse节点 v$versionName", divider = false,
                ) { open(About) }
            }
        }
    }
}

/** 一组设置：标题 + 一张卡片；组间距与左右边距由 LazyColumn 全页统一。 */
@Composable
private fun SettingsGroupBlock(title: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        SettingsGroupTitle(title)
        SettingsGroup { content() }
    }
}

/**
 * 次级可折叠卡：不常用的入口（Skill、资源库）默认收起，只留一行标题，
 * 点开展开行；展开/收起给一记轻触。
 */
@Composable
private fun SecondarySettingsGroup(title: String, content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    MuseCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable { haptic(); expanded = !expanded }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (expanded) "收起 ⌄" else "展开 ›",
                    style = MaterialTheme.typography.labelMedium,
                    color = palette.accent,
                )
            }
            if (expanded) {
                HorizontalDivider(
                    color = palette.subText.copy(alpha = 0.14f),
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                content()
            }
        }
    }
}

/** One settings form per page, single MuseTopBar, back returns to the rows. */
@Composable
internal fun SettingDetailPage(page: SettingPage, themeSettings: ThemeSettings, onBack: () -> Unit) {
    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        // v6.3：顶栏玻璃直通屏幕顶（与聊天页同一块画布），状态栏区域不另起底色条。
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .exclude(WindowInsets.statusBars),
        topBar = {
            MuseTopBar(
                title = page.title,
                subtitle = page.subtitle,
                navigationIconRes = R.drawable.ic_arrow_back,
                navigationDescription = "返回设置",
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
            when (page) {
                SettingPage.Agent -> ModelChannelsPage(onBack = onBack)
                SettingPage.Mcp -> McpServersSection(Modifier.fillMaxWidth())
                SettingPage.Trust -> TrustSection(Modifier.fillMaxWidth())
                // v7.0 小任务3：外观页改为 SukiSU Ultra 主题设置布局
                // （预览图 + 全分组开关/滑杆，全部接 ThemeSettings 状态模型）。
                SettingPage.Appearance -> V70AppearanceSection(themeSettings, Modifier.fillMaxWidth())
                SettingPage.Pairing -> PairingSection(Modifier.fillMaxWidth())
                SettingPage.Tailscale -> TailscaleAuthKeySection(Modifier.fillMaxWidth())
                // v7.1.6 第 6 项：GitHub 更新检查（可选，绝不强制；可关闭自动检查/跳过版本/稍后提醒）。
                SettingPage.Update -> UpdateSettingsSection(
                    versionName = BuildConfig.VERSION_NAME,
                    versionCode = BuildConfig.VERSION_CODE.toLong(),
                )
            }
            Spacer(Modifier.size(28.dp))
        }
    }
}

/**
 * v6.9 外观页对齐 LSPosed 主题设置页质感：大标题 + 一张大分组卡，
 * 行序/文案对齐截图（主题→模糊→悬浮底栏→液态玻璃→预测性返回→
 * 横移返回→界面缩放），每项真实生效（见 ThemeEngine/LiquidGlass/
 * ShellUi/RootUi 接线）；第二组放 Muse 自有项（界面风格/圆角/
 * 模糊强度/强调色）。双风格肉眼可辨：Miuix 大圆角卡+强调色开关+
 * 舒展行高，Material 较小圆角+M3 色调开关/滑杆+紧凑行高
 * （uiStyleTokens 纯函数）。外观页不用 Miuix preference 组件
 * （v6.8 闪退前科，堆栈未实锤，保留 v6.8.1 防崩措施：存档钳制+
 * MiuixTheme 恒包裹）；风格差异由卡片/行/控件配色真实呈现。
 */
@Composable
internal fun AppearanceSection(settings: ThemeSettings, modifier: Modifier = Modifier) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val tokens = uiStyleTokens(settings.uiStyle)
    // LSPosed 式大标题页头。
    Text(
        "主题设置",
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
        color = palette.text,
        modifier = modifier.padding(start = 4.dp, top = 8.dp, bottom = 4.dp),
    )
    MuseCard(modifier = modifier) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
            // 主题：右侧当前值，点按循环 跟随系统→浅色→深色，实时生效。
            Row(
                Modifier.fillMaxWidth()
                    .clickable { haptic(); settings.cycleThemeMode() }
                    .padding(vertical = tokens.rowVerticalPadDp.dp)
                    .testTag("appearance:theme-mode"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("主题", style = MaterialTheme.typography.bodyLarge, color = palette.text)
                    Text(
                        "选择应用的主题模式" +
                            if (settings.themeMode == ThemeMode.SYSTEM) {
                                " · 当前${if (systemDark) "深色" else "浅色"}"
                            } else {
                                ""
                            },
                        style = MaterialTheme.typography.bodySmall, color = palette.subText,
                    )
                }
                Text(
                    "${settings.themeMode.label} ⌄",
                    style = MaterialTheme.typography.bodyMedium, color = palette.subText,
                )
            }
            AppearanceDivider()
            MuseSwitchRow(
                title = "模糊",
                subtitle = "启用顶栏和底栏的模糊效果",
                checked = settings.hazeBars,
                onChecked = { settings.updateHazeBars(it) },
                tag = "appearance:haze-bars",
            )
            AppearanceDivider()
            MuseSwitchRow(
                title = "悬浮底栏",
                subtitle = "使用类 Apple 风格的悬浮底栏",
                checked = settings.floatBottomBar,
                onChecked = { settings.updateFloatBottomBar(it) },
                tag = "appearance:float-bottom-bar",
            )
            AppearanceDivider()
            MuseSwitchRow(
                title = "液态玻璃",
                subtitle = "启用悬浮底栏的液态玻璃效果",
                checked = settings.liquidGlass,
                onChecked = { settings.updateLiquidGlass(it) },
                tag = "appearance:liquid-glass",
            )
            AppearanceDivider()
            MuseSwitchRow(
                title = "预测性返回手势",
                subtitle = "启用对预测性返回手势的支持",
                checked = settings.predictiveBack,
                onChecked = { settings.updatePredictiveBack(it) },
                tag = "appearance:predictive-back",
            )
            AppearanceDivider()
            MuseSwitchRow(
                title = "横移返回手势",
                subtitle = "从屏幕边缘横移返回上一页",
                checked = settings.horizontalBack,
                onChecked = { settings.updateHorizontalBack(it) },
                tag = "appearance:horizontal-back",
            )
            AppearanceDivider()
            // 界面缩放：百分比行 + 带刻度滑杆（85/100/115），实时作用全局 Density。
            Row(
                Modifier.fillMaxWidth().padding(top = tokens.rowVerticalPadDp.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("界面缩放", style = MaterialTheme.typography.bodyLarge, color = palette.text)
                    Text(
                        "调整全局显示比例",
                        style = MaterialTheme.typography.bodySmall, color = palette.subText,
                    )
                }
                Text(
                    "${uiScalePercent(settings.uiScale)}% ›",
                    style = MaterialTheme.typography.bodyMedium, color = palette.subText,
                )
            }
            MuseScaleSlider(
                value = settings.uiScale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX),
                onValueChange = { settings.updateUiScale(it) },
                tag = "appearance:ui-scale",
            )
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Text("85%", style = MaterialTheme.typography.labelSmall, color = palette.faint)
                Spacer(Modifier.weight(1f))
                Text("100%", style = MaterialTheme.typography.labelSmall, color = palette.faint)
                Spacer(Modifier.weight(1f))
                Text("115%", style = MaterialTheme.typography.labelSmall, color = palette.faint)
            }
        }
    }
    Spacer(Modifier.size(16.dp))
    // 第二组：Muse 自有项。
    MuseCard(modifier = modifier) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("界面风格", style = MaterialTheme.typography.bodyLarge, color = palette.text)
            MuseSegmentedToggle(
                options = UiStyleMode.entries.map { it.label },
                selectedIndex = UiStyleMode.entries.indexOf(settings.uiStyle),
                onSelect = { settings.updateUiStyle(UiStyleMode.entries[it]) },
                modifier = Modifier.fillMaxWidth().testTag("appearance:ui-style"),
            )
            Text(
                "Miuix = HyperOS 风大圆角分组卡与强调色开关；Material = Material 3 色调容器与原生控件。切换后本页与设置行立即变样。",
                style = MaterialTheme.typography.bodySmall, color = palette.subText,
            )
            val radius = if (settings.cornerRadius >= 0f) settings.cornerRadius else palette.defaultRadius
            MuseSliderRow(
                title = "圆角大小 ${radius.toInt()}dp",
                value = radius.coerceIn(8f, 40f),
                onValueChange = { settings.updateCornerRadius(it) },
                valueRange = 8f..40f,
                tag = "appearance:radius",
            )
            MuseSliderRow(
                title = "玻璃模糊强度 ${(settings.blur * 100).toInt()}%",
                value = settings.blur.coerceIn(0f, 1f),
                onValueChange = { settings.updateBlur(it) },
                valueRange = 0f..1f,
                tag = "appearance:blur",
            )
            Text("强调色", style = MaterialTheme.typography.bodyLarge, color = palette.text)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(38.dp).clip(CircleShape)
                        .background(palette.accent.copy(alpha = 0.25f), CircleShape)
                        .border(
                            if (settings.accentArgb == 0) 2.dp else 1.dp,
                            if (settings.accentArgb == 0) palette.accent else palette.outline,
                            CircleShape,
                        )
                        .clickable { haptic(); settings.updateAccent(null) }
                        .testTag("appearance:accent-auto"),
                ) { Text("随", style = MaterialTheme.typography.bodySmall, color = palette.text) }
                ACCENT_PRESETS.forEach { (name, color) ->
                    Box(
                        modifier = Modifier.size(38.dp).clip(CircleShape)
                            .background(color, CircleShape)
                            .border(
                                if (settings.accentArgb == color.toArgb()) 2.dp else 0.dp,
                                palette.text, CircleShape,
                            )
                            .clickable { haptic(); settings.updateAccent(color) }
                            .testTag("appearance:accent-$name"),
                    )
                }
            }
            Text(
                "「随」= 跟随主题（Miuix/Material You 走 Monet 动态取色，壁纸主题随壁纸提取）",
                style = MaterialTheme.typography.bodySmall, color = palette.subText,
            )
        }
    }
}

@Composable
private fun AppearanceDivider() {
    val palette = LocalMuseAppearance.current.palette
    HorizontalDivider(color = palette.subText.copy(alpha = 0.12f))
}

/**
 * v6.9 外观开关行：LSPosed 式标题+副标题+右侧开关，行高随风格
 * （Miuix 舒展 / Material 紧凑），开关开态 Miuix 用强调色、
 * Material 用 M3 默认色调——双风格在本页肉眼可辨。
 */
@Composable
private fun MuseSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    tag: String,
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    val haptic = rememberMuseHaptics()
    val tokens = uiStyleTokens(appearance.settings.uiStyle)
    Row(
        Modifier.fillMaxWidth().padding(vertical = tokens.rowVerticalPadDp.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.text)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.subText)
            }
        }
        if (tokens.switchAccent) {
            Switch(
                checked = checked,
                onCheckedChange = { haptic(); onChecked(it) },
                colors = androidx.compose.material3.SwitchDefaults.colors(
                    checkedTrackColor = palette.accent,
                    checkedThumbColor = androidx.compose.ui.graphics.Color.White,
                    checkedBorderColor = palette.accent,
                ),
                modifier = Modifier.testTag(tag),
            )
        } else {
            Switch(
                checked = checked,
                onCheckedChange = { haptic(); onChecked(it) },
                modifier = Modifier.testTag(tag),
            )
        }
    }
}

/** v6.9 界面缩放滑杆：85%–115% 带刻度步进（每 5% 一档，LSPosed 式）。 */
@Composable
private fun MuseScaleSlider(value: Float, onValueChange: (Float) -> Unit, tag: String) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    val clamped = value.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
    if (uiStyleTokens(appearance.settings.uiStyle).switchAccent) {
        Slider(
            value = clamped,
            onValueChange = onValueChange,
            valueRange = UI_SCALE_MIN..UI_SCALE_MAX,
            steps = 5,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
            ),
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    } else {
        Slider(
            value = clamped,
            onValueChange = onValueChange,
            valueRange = UI_SCALE_MIN..UI_SCALE_MAX,
            steps = 5,
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    }
}

/** 外观滑杆行，值先钳制防越界存档崩溃（v6.8.1 防崩保留）。 */
@Composable
private fun MuseSliderRow(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    tag: String,
) {
    val palette = LocalMuseAppearance.current.palette
    Column(Modifier.fillMaxWidth()) {
        Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.text)
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            modifier = Modifier.testTag(tag),
        )
    }
}
