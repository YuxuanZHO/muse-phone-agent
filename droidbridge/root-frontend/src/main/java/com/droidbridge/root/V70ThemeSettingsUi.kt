package com.droidbridge.root

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * v7.0 小任务3：主题设置页（SukiSU Ultra 截图布局）。
 *
 * 分组与截图逐项对应：顶部手机预览图 → 颜色 → 背景 → 背景外观 → 首页 →
 * 首页状态卡 → 主题包 → 模糊 → 手势与缩放 → 模块描述行数。
 * 每个开关/滑杆都直接调 [ThemeSettings] 的 update* 方法（muse_theme
 * SharedPreferences 持久化 + mutableState 实时刷新），无假开关。
 *
 * 归属后续小任务的入口（本任务只接状态字段/占位，见 V70-TASK3-REPORT）：
 * 壁纸真实显示/取色（小任务4）、模糊真实生效（小任务5）、预测性返回等手势
 * 真实接入（小任务7，开关字段已接）、首页定制深层实现（小任务8）、
 * 主题包导入导出与商店（小任务9）。
 */
@Composable
internal fun V70AppearanceSection(settings: ThemeSettings, modifier: Modifier = Modifier) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()

    // v7.0 对话框状态（单开）。
    var dialog by remember { mutableStateOf<V70Dialog?>(null) }

    // v7.0 小任务9：本地预设商店数量（真读私有目录 theme_packages/ + 内置），
    // 导入结果消息（成功/失败真实反馈，不冒充）。
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    // v7.1.1 任务D：自定义背景图选图结果反馈（成功/失败都如实显示，不冒充）。
    var bgPickMessage by remember { mutableStateOf<String?>(null) }
    // v7.1.1 任务D：两个 ActivityResult launcher 都定义在 V70AppearanceSection
    // 顶层（无条件组合作用域，不在 if/对话框/循环内）——Compose 要求
    // rememberLauncherForActivityResult 每次组合都按同一顺序调用，放在这里
    // 可避免设置页重组或主题包卡片隐藏时注册顺序变化导致的 IllegalStateException。
    val requestWallpaperPermission =
        rememberWallpaperPermissionRequest { MuseWallpaperCache.invalidate() }
    val customWallpaperPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri: android.net.Uri? ->
        if (uri == null) {
            bgPickMessage = "未选择图片"
            return@rememberLauncherForActivityResult
        }
        // 回调在主线程；真实 IO（打开 content URI + 复制到私有目录）放到
        // Dispatchers.IO，失败走 runCatching 落回提示，不崩溃。
        coroutineScope.launch {
            val copied = runCatching {
                withContext(Dispatchers.IO) {
                    val dir = context.filesDir
                    val dest = java.io.File(dir, "custom_wallpaper.jpg")
                    val tmp = java.io.File(dir, "custom_wallpaper.jpg.tmp")
                    val input = context.contentResolver.openInputStream(uri)
                        ?: error("openInputStream 返回 null")
                    input.use { ins ->
                        java.io.FileOutputStream(tmp).use { out -> ins.copyTo(out) }
                    }
                    if (tmp.length() <= 0L) error("empty image")
                    if (dest.exists() && !dest.delete()) error("cannot replace old wallpaper")
                    if (!tmp.renameTo(dest)) {
                        tmp.copyTo(dest, overwrite = true)
                        tmp.delete()
                    }
                    true
                }
            }.getOrNull() == true
            if (copied) {
                // 成功：切到 custom 并失效壁纸缓存（与系统壁纸路径同一失效入口）。
                settings.updateBgSource("custom")
                MuseWallpaperCache.invalidate()
                bgPickMessage = "已设为自定义背景"
            } else {
                runCatching { java.io.File(context.filesDir, "custom_wallpaper.jpg.tmp").delete() }
                bgPickMessage = "选图失败：图片无法读取，背景保持不变"
            }
        }
    }
    var storeTick by remember { mutableStateOf(0) }
    val themeStoreCount = remember(storeTick) {
        ThemePackageStore.list(context).size + localThemePresets().size
    }
    var importMessage by remember { mutableStateOf<String?>(null) }

    // v7.0.2 崩溃修复（V701-CRASH3）：本页由 SettingDetailPage 的外层
    // Column(Modifier.verticalScroll)（SettingsUi.kt:268-270）承载滚动；
    // 这里再叠一层 verticalScroll 会让内层滚动容器在外层无限高度约束下
    // 测量 → IllegalStateException "Vertically scrollable component was
    // measured with an infinity maximum height constraints"（MIX4 + Mi 10 Pro
    // 两节点 7.0.1 dropbox 堆栈实锤，点「外观」即崩）。改为纯 Column，
    // 滚动只交给外层一处。
    Column(modifier = modifier) {
        // ── 顶部手机预览图：实时反映 颜色/背景/模糊/缩放/行数 当前设置 ──
        V70PhonePreview(settings = settings, modifier = Modifier.fillMaxWidth())

        // ── 颜色 ──
        V70GroupCard("颜色") {
            V70ValueRow(
                title = "主题模式",
                subtitle = "跟随系统 / 浅色 / 深色",
                value = settings.themeMode.label,
                tag = "v70:theme-mode",
                onClick = { haptic(); settings.cycleThemeMode() },
            )
            V70Divider()
            V70SwitchRow(
                title = "启用 Monet 颜色",
                subtitle = "从系统动态取色（随主题 / 开 / 关）",
                checked = settings.monetMode != MonetMode.OFF && monetResolvesDynamicColor(settings.monetMode, settings.themeId),
                onChecked = { haptic(); settings.updateMonetMode(if (it) MonetMode.ON else MonetMode.OFF) },
                tag = "v70:monet",
            )
            V70Divider()
            V70ValueRow(
                title = "自定义配色与图像效果",
                subtitle = "主题 · 强调色 · 圆角 · 玻璃模糊强度",
                value = "›",
                tag = "v70:custom-colors",
                onClick = { dialog = V70Dialog.CustomColors },
            )
        }

        // ── 背景 ──
        V70GroupCard("背景") {
            // v7.1.2 壁纸权限申请修复：部分 ROM 强制校验存储读权限
            //（peekDrawable SecurityException/null → 开关开了却一直渐变）。
            // 开 = 先弹运行时申请；拒绝也照常持久化开关，但壁纸如实回退
            // 渐变（不假图冒充）；授权后失效缓存重读，立即出真壁纸。
            // requestWallpaperPermission 已提升到 V70AppearanceSection 顶层
            // 无条件定义（见上），这里只调用。
            V70SwitchRow(
                title = "使用系统桌面壁纸",
                subtitle = "以桌面壁纸作为背景",
                checked = settings.wallpaperBars,
                onChecked = {
                    haptic()
                    // v7.1.1 任务D：开关与 bgSource 保持同一口径——开=系统壁纸，
                    // 关=回到流光（当前是自定义图片时不覆盖用户选择）。
                    if (it) {
                        settings.updateBgSource("system")
                        requestWallpaperPermission()
                    } else {
                        if (settings.bgSource == "system") settings.updateBgSource("flow")
                        else settings.updateWallpaperBars(false)
                    }
                },
                tag = "v70:wallpaper-bars",
            )
            V70Divider()
            // v7.1.1 任务D：背景来源三选一（流光 flow / 系统壁纸 system /
            // 自定义图片 custom）。选中态 accent 高亮；点 system 时申请壁纸
            // 读权限；选完立即 updateBgSource 持久化并驱动地面层切换。
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                V70BgSourceChip(
                    label = "流光",
                    selected = settings.bgSource == "flow",
                    tag = "v70:bg-source-flow",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic()
                        bgPickMessage = null
                        settings.updateBgSource("flow")
                    },
                )
                V70BgSourceChip(
                    label = "系统壁纸",
                    selected = settings.bgSource == "system",
                    tag = "v70:bg-source-system",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic()
                        bgPickMessage = null
                        settings.updateBgSource("system")
                        requestWallpaperPermission()
                    },
                )
                V70BgSourceChip(
                    label = "自定义图片",
                    selected = settings.bgSource == "custom",
                    tag = "v70:bg-source-custom",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        haptic()
                        bgPickMessage = null
                        settings.updateBgSource("custom")
                    },
                )
            }
            V70Divider()
            // v7.1.1 任务D：自定义选图行。GetContent("image/*") 选图 → IO
            // 复制到 filesDir/custom_wallpaper.jpg → 成功切 custom + 失效缓存；
            // 失败仅提示，不崩、不改当前背景。
            V70ValueRow(
                title = "自定义背景图片",
                subtitle = bgPickMessage ?: if (settings.bgSource == "custom") {
                    "已选自定义图片，点击可重新选择"
                } else {
                    "从相册选择图片作为背景"
                },
                value = "选择 ›",
                tag = "v70:bg-custom-pick",
                onClick = {
                    bgPickMessage = null
                    runCatching { customWallpaperPicker.launch("image/*") }
                        .onFailure { bgPickMessage = "无法打开图片选择器" }
                },
            )
            V70Divider()
            V70SwitchRow(
                title = "从背景图取色",
                subtitle = "取壁纸主色生成配色",
                checked = settings.wallpaperColors,
                onChecked = {
                    haptic()
                    settings.updateWallpaperColors(it)
                    if (it) requestWallpaperPermission()
                },
                tag = "v70:wallpaper-colors",
            )
        }

        // ── 背景外观 ──
        V70GroupCard("背景外观") {
            V70PercentSliderRow(
                title = "卡片不透明度",
                subtitle = "列表卡片与状态卡的填充不透明度",
                value = settings.cardOpacity,
                range = CARD_OPACITY_MIN..CARD_OPACITY_MAX,
                onValueChange = { settings.updateCardOpacity(it) },
                tag = "v70:card-opacity",
            )
            V70Divider()
            V70PercentSliderRow(
                title = "背景模糊",
                subtitle = "背景图层的真实模糊强度",
                value = settings.bgBlur,
                range = 0f..1f,
                onValueChange = { settings.updateBgBlur(it) },
                tag = "v70:bg-blur",
            )
            V70Divider()
            // 遮罩：-1..1，负=更亮（白遮罩）正=更暗（黑遮罩），0 居中。
            V70ScrimSliderRow(
                value = settings.bgScrim,
                onValueChange = { settings.updateBgScrim(it) },
                tag = "v70:bg-scrim",
            )
        }

        // ── 首页 ──
        V70GroupCard("首页") {
            V70ValueRow(
                title = "应用图标",
                subtitle = when (settings.homeAppIcon) {
                    HomeAppIcon.DEFAULT -> "默认 · Muse节点 ›"
                    HomeAppIcon.ALT -> "星空 ›"
                },
                value = if (settings.homeAppIcon == HomeAppIcon.DEFAULT) "默认" else "星空",
                tag = "v70:home-icons",
                onClick = { dialog = V70Dialog.HomeIcons },
            )
            V70Divider()
            V70ValueRow(
                title = "界面文本自定义",
                subtitle = "替换首页与模块的默认文案",
                value = if (settings.homeTextOverrides.isEmpty()) "未设置 ›" else "${settings.homeTextOverrides.size} 项 ›",
                tag = "v70:home-text",
                onClick = { dialog = V70Dialog.TextOverrides },
            )
            V70Divider()
            V70SwitchRow(
                title = "显示完整状态",
                subtitle = "状态卡显示会话与消息明细，关=精简一行",
                checked = settings.showFullStatus,
                onChecked = { haptic(); settings.updateShowFullStatus(it) },
                tag = "v70:show-full-status",
            )
            V70Divider()
            V70SwitchRow(
                title = "隐藏主页警告",
                subtitle = "隐藏断连横幅等警告展示（状态与日志不受影响）",
                checked = settings.hideHomeWarnings,
                onChecked = { haptic(); settings.updateHideHomeWarnings(it) },
                tag = "v70:hide-home-warnings",
            )
        }

        // ── 首页状态卡 ──
        V70GroupCard("首页状态卡") {
            V70ValueRow(
                title = "状态卡背景图",
                subtitle = if (settings.homeStatusCardImage.isBlank()) "未设置 ›" else "已设置 ›",
                value = "›",
                tag = "v70:status-card-image",
                onClick = { dialog = V70Dialog.StatusCardImage },
            )
            V70Divider()
            V70ValueRow(
                title = "状态卡贴纸",
                subtitle = if (settings.homeStatusStickers.isEmpty()) {
                    "未设置 · 最多${HOME_STATUS_STICKER_MAX}个"
                } else {
                    "${settings.homeStatusStickers.size}/${HOME_STATUS_STICKER_MAX} 个"
                },
                value = "›",
                tag = "v70:status-stickers",
                onClick = { dialog = V70Dialog.Stickers },
            )
        }

        // ── 主题包（v7.0 隐藏：用户决定主题包/商店先不出包，代码保留，
        // 置 V70_SHOW_THEME_PACKAGE_CARD = true 即可恢复，见 V70-HIDE-THEMEPKG-REPORT.md）──
        if (V70_SHOW_THEME_PACKAGE_CARD) {
            V70GroupCard("主题包") {
            V70ValueRow(
                title = "主题商店",
                subtitle = if (themeStoreCount > 0) "${themeStoreCount} 个本地预设（含内置）" else "内置预设 · 本地",
                value = "›",
                tag = "v70:theme-store",
                onClick = { dialog = V70Dialog.ThemeStore },
            )
            V70Divider()
            V70ValueRow(
                title = "导入主题包",
                subtitle = importMessage ?: "从 JSON 文件导入",
                value = "›",
                tag = "v70:theme-import",
                onClick = { dialog = V70Dialog.ThemeImport },
            )
            V70Divider()
            V70ValueRow(
                title = "导出主题包",
                subtitle = "导出当前外观为 JSON 文件",
                value = "›",
                tag = "v70:theme-export",
                onClick = { dialog = V70Dialog.ThemeExport },
            )
            V70Divider()
            V70ValueRow(
                title = "制作自定义主题",
                subtitle = "保存当前外观为本地预设",
                value = "›",
                tag = "v70:theme-make",
                onClick = { dialog = V70Dialog.ThemeMake },
            )
            V70Divider()
            V70ValueRow(
                title = "恢复默认",
                subtitle = "数值项回 v7.0 默认",
                value = "›",
                tag = "v70:theme-reset",
                onClick = { dialog = V70Dialog.ConfirmReset },
            )
            V70ValueRow(
                title = "清除全部外观",
                subtitle = "连主题与开关也回默认",
                value = "›",
                tag = "v70:theme-clear",
                onClick = { dialog = V70Dialog.ConfirmClear },
            )
            }
        }

        // ── 模糊 ──
        V70GroupCard("模糊") {
            V70SwitchRow(
                title = "启用导航栏和底栏模糊效果",
                subtitle = "导航栏区域与底栏玻璃模糊（小任务5）",
                checked = settings.navBarBlur,
                onChecked = { haptic(); settings.updateNavBarBlur(it) },
                tag = "v70:nav-bar-blur",
            )
            V70Divider()
            V70SwitchRow(
                title = "悬浮底栏",
                subtitle = "类 Apple 风格悬浮胶囊输入栏",
                checked = settings.floatBottomBar,
                onChecked = { haptic(); settings.updateFloatBottomBar(it) },
                tag = "v70:float-bottom-bar",
            )
            V70Divider()
            V70SwitchRow(
                title = "液态玻璃",
                subtitle = "悬浮底栏的折射/高光层",
                checked = settings.liquidGlass,
                onChecked = { haptic(); settings.updateLiquidGlass(it) },
                tag = "v70:liquid-glass",
            )
            V70Divider()
            V70SwitchRow(
                title = "顶栏/底栏玻璃面",
                subtitle = "玻璃模糊面（关 = 不透明表面，与底栏模糊分层）",
                checked = settings.hazeBars,
                onChecked = { haptic(); settings.updateHazeBars(it) },
                tag = "v70:haze-bars",
            )
            V70Divider()
            V70SwitchRow(
                title = "导航栏悬停",
                subtitle = "悬浮底栏的悬停抬升效果（小任务5）",
                checked = settings.navBarHover,
                onChecked = { haptic(); settings.updateNavBarHover(it) },
                tag = "v70:nav-bar-hover",
            )
            V70Divider()
            V70SwitchRow(
                title = "顶部悬浮状态胶囊",
                subtitle = "顶部 Muse在线状态栏改为巨大悬浮玻璃胶囊（iPhone Dock 底栏风格）",
                checked = settings.dockStyleTopBar,
                onChecked = { haptic(); settings.updateDockStyleTopBar(it) },
                tag = "v711:dock-top-bar",
            )
        }

        // ── 手势 ──
        V70GroupCard("手势") {
            V70SwitchRow(
                title = "预测性返回手势",
                subtitle = "系统返回手势进度实时跟手预览上一页",
                checked = settings.predictiveBack,
                onChecked = { haptic(); settings.updatePredictiveBack(it) },
                tag = "v70:predictive-back",
            )
            V70Divider()
            V70SwitchRow(
                title = "模仿返回手势",
                subtitle = "返回时页面横移滑出（预测性返回关时生效）",
                checked = settings.horizontalBack,
                onChecked = { haptic(); settings.updateHorizontalBack(it) },
                tag = "v70:horizontal-back",
            )
            V70Divider()
            V70SwitchRow(
                title = "页面切换手势（边缘触发）",
                subtitle = "从屏幕边缘横滑切换页面",
                checked = settings.pageSwipe,
                onChecked = { haptic(); settings.updatePageSwipe(it) },
                tag = "v70:page-swipe",
            )
        }

        // ── 界面缩放 ──
        V70GroupCard("界面缩放") {
            V70ScaleRow(
                value = settings.uiScale,
                onValueChange = { settings.updateUiScale(it) },
            )
        }

        // ── 模块描述 ──
        V70GroupCard("模块描述") {
            V70IntSliderRow(
                title = "模块描述最大行数",
                subtitle = "首页模块卡描述文字的行数上限",
                value = settings.moduleDescLines,
                range = MODULE_DESC_MAX_LINES_MIN..MODULE_DESC_MAX_LINES_MAX,
                unit = "行",
                onValueChange = { settings.updateModuleDescLines(it) },
                tag = "v70:module-desc-lines",
            )
        }

        Spacer(Modifier.size(8.dp))
    }

    when (val d = dialog) {
        V70Dialog.CustomColors -> V70CustomColorsDialog(settings) { dialog = null }
        V70Dialog.TextOverrides -> V70TextOverridesDialog(settings) { dialog = null }
        V70Dialog.Stickers -> V70StickersDialog(settings) { dialog = null }
        V70Dialog.HomeIcons -> V70HomeIconsDialog(settings) { dialog = null }
        V70Dialog.StatusCardImage -> V70StatusCardImageDialog(settings) { dialog = null }
        V70Dialog.ThemeStore -> V70ThemeStoreDialog(
            settings = settings,
            context = context,
            onDismiss = { dialog = null },
            onChanged = { storeTick += 1 },
        )
        V70Dialog.ThemeImport -> V70ThemeImportDialog(
            settings = settings,
            context = context,
            onMessage = { importMessage = it },
            onDismiss = { dialog = null },
        )
        V70Dialog.ThemeExport -> V70ThemeExportDialog(settings) { dialog = null }
        V70Dialog.ThemeMake -> V70ThemeMakeDialog(
            settings = settings,
            context = context,
            onDismiss = { dialog = null },
            onChanged = { storeTick += 1 },
        )
        V70Dialog.ConfirmReset -> V70ConfirmDialog(
            title = "恢复默认",
            text = "卡片不透明度、背景模糊/遮罩、界面缩放、贴纸与文本覆盖等数值项将回到 v7.0 默认值。",
            onConfirm = { settings.resetAppearance(); dialog = null },
            onDismiss = { dialog = null },
        )
        V70Dialog.ConfirmClear -> V70ConfirmDialog(
            title = "清除全部外观",
            text = "主题、颜色模式、Monet、界面风格与全部开关/滑杆将回到出厂默认，不可撤销。",
            onConfirm = { settings.clearAllAppearance(); dialog = null },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
}

/** v7.0 主题包组卡片显示开关（false = 隐藏，代码保留可随时恢复）。 */
private const val V70_SHOW_THEME_PACKAGE_CARD = false

private enum class V70Dialog { CustomColors, TextOverrides, Stickers, HomeIcons, StatusCardImage, ThemeStore, ThemeImport, ThemeExport, ThemeMake, ConfirmReset, ConfirmClear }

// ─────────────────────────── v7.0 小任务9：主题包对话框 ───────────────────────────

/**
 * 当前外观 → 主题包快照（真实导出/制作口径：所有可持久化外观字段全部进包，
 * 与 applyThemePackage 一一对应，导入后能完整还原）。
 */
internal fun currentThemePackage(settings: ThemeSettings, name: String): MuseThemePackage =
    MuseThemePackage(
        version = THEME_PACKAGE_VERSION,
        name = normalizeThemePackageName(name),
        theme = settings.themeId.name,
        themeMode = settings.themeMode.name,
        uiStyle = settings.uiStyle.name,
        monetMode = settings.monetMode.name,
        navBarHover = settings.navBarHover,
        hazeBars = settings.hazeBars,
        floatBottomBar = settings.floatBottomBar,
        liquidGlass = settings.liquidGlass,
        predictiveBack = settings.predictiveBack,
        horizontalBack = settings.horizontalBack,
        pageSwipe = settings.pageSwipe,
        navBarBlur = settings.navBarBlur,
        wallpaperBars = settings.wallpaperBars,
        wallpaperColors = settings.wallpaperColors,
        cardOpacity = settings.cardOpacity,
        bgBlur = settings.bgBlur,
        bgScrim = settings.bgScrim,
        uiScale = settings.uiScale,
        cornerRadius = settings.cornerRadius,
        blur = settings.blur,
        accentArgb = settings.accentArgb,
        moduleDescLines = settings.moduleDescLines,
        homeStatusCardImage = settings.homeStatusCardImage.ifBlank { null },
        homeStatusStickers = settings.homeStatusStickers.takeIf { it.isNotEmpty() },
        homeTextOverrides = settings.homeTextOverrides.takeIf { it.isNotEmpty() },
    )

/** 本地预设列表项（内置与已保存统一展示口径）。 */
private data class PresetEntry(val pkg: MuseThemePackage, val builtin: Boolean)

/**
 * 主题商店：内置预设 + 本地已保存预设，点「应用」走 applyThemePackage
 * （真实改状态并持久化）；本地预设可删除（真删文件）。
 */
@Composable
private fun V70ThemeStoreDialog(
    settings: ThemeSettings,
    context: android.content.Context,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    // 真实目录读取（打开对话框时读一次；应用/删除后 onChanged 刷新数量徽标）。
    var saved by remember { mutableStateOf(ThemePackageStore.list(context)) }
    val entries = remember(saved) {
        // 重名时本地已保存的覆盖内置同款展示。
        val builtin = localThemePresets().filter { b -> saved.none { it.name == b.name } }
        (builtin.map { PresetEntry(it, builtin = true) } + saved.map { PresetEntry(it, builtin = false) })
            .sortedBy { it.pkg.name }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("主题商店") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "全部预设为本机内置或本地保存，无对外连接。应用即真实改主题状态并持久化。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
                if (entries.isEmpty()) {
                    Text("暂无预设", style = MaterialTheme.typography.bodyMedium, color = palette.subText)
                }
                entries.forEach { entry ->
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.accent.copy(alpha = 0.06f))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                entry.pkg.name + if (entry.builtin) " ·内置" else "",
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.text,
                            )
                            Text(
                                themePackageSummary(entry.pkg),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.subText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            "应用",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.accent,
                            modifier = Modifier
                                .clickable {
                                    haptic()
                                    settings.applyThemePackage(entry.pkg)
                                    onChanged()
                                }
                                .padding(horizontal = 10.dp)
                                .testTag("v70:preset-apply-${entry.pkg.name}"),
                        )
                        if (!entry.builtin) {
                            Text(
                                "删除",
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.danger,
                                modifier = Modifier
                                    .clickable {
                                        haptic()
                                        // 真实删除本地预设文件；列表刷新。
                                        ThemePackageStore.delete(context, entry.pkg.name)
                                        saved = ThemePackageStore.list(context)
                                        onChanged()
                                    }
                                    .padding(horizontal = 10.dp)
                                    .testTag("v70:preset-delete-${entry.pkg.name}"),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/** 预设摘要（一行关键设置，纯函数口径）。 */
private fun themePackageSummary(pkg: MuseThemePackage): String {
    val theme = pkg.theme?.let { t ->
        runCatching { MuseThemeId.valueOf(t).title }.getOrDefault(t)
    } ?: "主题不变"
    val mode = pkg.themeMode?.let { m ->
        runCatching { ThemeMode.valueOf(m).label }.getOrDefault(m)
    } ?: ""
    val opacity = pkg.cardOpacity?.let { " · 卡${(it * 100).toInt()}%" } ?: ""
    return "$theme $mode$opacity"
}

/**
 * 导入主题包：系统文件选择器选 JSON → 读 bytes → 解码校验 → 全部通过才
 * applyThemePackage（失败给出真实原因，不改任何状态、不冒充成功）。
 */
@Composable
private fun V70ThemeImportDialog(
    settings: ThemeSettings,
    context: android.content.Context,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    // 对话框内即时反馈（解析/校验结果），同时写回入口 subtitle。
    var result by remember { mutableStateOf<String?>(null) }
    var imported by remember { mutableStateOf<MuseThemePackage?>(null) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri: android.net.Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()?.toString(Charsets.UTF_8)
        if (text.isNullOrBlank()) {
            result = "导入失败：文件无法读取"; imported = null
            onMessage("上次导入失败")
            return@rememberLauncherForActivityResult
        }
        val pkg = runCatching { decodeThemePackage(text) }.getOrNull()
        if (pkg == null || !validateThemePackage(pkg)) {
            result = "导入失败：JSON 格式或版本不符合主题包协议（version=1）"
            imported = null
            onMessage("上次导入失败")
            return@rememberLauncherForActivityResult
        }
        imported = pkg
        result = "已读取「${pkg.name}」，点「应用」生效。"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导入主题包") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "选择一个由本 App 导出的主题包 JSON 文件（version=1）。校验通过才允许应用。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
                result?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (imported != null) palette.accent else palette.danger,
                    )
                }
                TextButton(onClick = {
                    haptic()
                    picker.launch("application/json")
                }) { Text("选择 JSON 文件") }
                imported?.let { pkg ->
                    TextButton(onClick = {
                        haptic()
                        // 真实应用：applyThemePackage 内部再校验一次（check）。
                        runCatching { settings.applyThemePackage(pkg) }
                            .onSuccess {
                                result = "已应用「${pkg.name}」，全部外观字段已生效并持久化。"
                                onMessage("已导入「${pkg.name}」")
                            }
                            .onFailure {
                                result = "应用失败：${it.message ?: "未知错误"}"
                                onMessage("上次导入失败")
                            }
                    }) { Text("应用") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/**
 * 导出主题包：系统 CreateDocument 写 JSON（真实文件落盘，用户可选保存位置）。
 * 内容 = currentThemePackage 快照（全部外观字段），写出失败如实提示。
 */
@Composable
private fun V70ThemeExportDialog(settings: ThemeSettings, onDismiss: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    val context = LocalContext.current
    var name by remember { mutableStateOf("Muse主题") }
    var done by remember { mutableStateOf<String?>(null) }
    val writer = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: android.net.Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        // 真实导出：写的是「选择保存位置那一刻」的最新快照（含当时的外观）。
        val snapshot = currentThemePackage(settings, snapshotNameHolder)
        done = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(encodeThemePackage(snapshot).toByteArray(Charsets.UTF_8))
            } ?: error("无法打开输出流")
            "已导出「${snapshot.name}」"
        }.fold(
            onSuccess = { it },
            onFailure = { "导出失败：${it.message ?: "未知错误"}" },
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("导出主题包") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "导出当前全部外观（主题/颜色/背景/模糊/手势/首页定制）为 JSON，可用文件管理器保存或分享。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("主题包名称", style = MaterialTheme.typography.bodySmall) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("v70:export-name"),
                )
                done?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent) }
                TextButton(onClick = {
                    haptic()
                    snapshotNameHolder = normalizeThemePackageName(name)
                    writer.launch("${normalizeThemePackageName(name)}$THEME_PACKAGE_FILE_EXT")
                }) { Text("选择保存位置") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/** 导出名传给 CreateDocument 回调的桥（Compose 回调无法直接捕获最新局部值）。 */
internal var snapshotNameHolder: String = "Muse主题"

/**
 * 制作自定义主题：输入名称 → 当前外观存为本地预设（真写
 * files/theme_packages/<名>.json，重名覆盖并提示），商店立即可见。
 */
@Composable
private fun V70ThemeMakeDialog(
    settings: ThemeSettings,
    context: android.content.Context,
    onDismiss: () -> Unit,
    onChanged: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    var name by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("制作自定义主题") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "以当前全部外观设置为内容，保存为本地预设（私有目录 theme_packages/，不上传）。重名覆盖。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
                androidx.compose.material3.OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("主题名称", style = MaterialTheme.typography.bodySmall) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("v70:make-name"),
                )
                result?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = palette.accent) }
                TextButton(onClick = {
                    haptic()
                    val finalName = normalizeThemePackageName(
                        name.ifBlank { "自定义 ${MuseThemeId.entries.indexOf(settings.themeId) + 1}" },
                    )
                    val pkg = currentThemePackage(settings, finalName)
                    if (!validateThemePackage(pkg)) {
                        result = "保存失败：当前外观校验未通过"
                        return@TextButton
                    }
                    val existed = ThemePackageStore.exists(context, finalName)
                    val saved = ThemePackageStore.save(context, pkg)
                    result = if (saved != null) {
                        onChanged()
                        "已保存为本地预设「$saved」${if (existed) "（覆盖同名）" else ""}"
                    } else {
                        "保存失败：无法写入本地预设文件"
                    }
                }) { Text("保存为本地预设") }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

// ─────────────────────────── 手机预览图 ───────────────────────────

/**
 * 顶部手机预览图：一块圆角“手机屏”，实时反映当前 ThemeSettings——
 * · 颜色：画布渐变 + 光斑取自当前 palette（主题/模式/Monet/强调色已含在内）
 * · 壁纸：wallpaperBars 开时预览底切为真实系统桌面壁纸（共用
 *   rememberSystemWallpaperBitmap，与 App 背景层同一路径；失败退回渐变）
 * · 遮罩/模糊：v70BgScrimAlpha 遮罩层 + 模糊条按 bgBlur 提高不透明度模拟
 * · 卡片不透明度：museCardFillAlphaV70 × cardOpacity
 * · 缩放：预览内字号/间距乘 uiScale；模块描述行数按 moduleDescLines 截断
 * · 底栏：floatBottomBar 开=悬浮胶囊，关=通栏；顶栏 hazeBars 关=不透明
 */
@Composable
private fun V70PhonePreview(settings: ThemeSettings, modifier: Modifier = Modifier) {
    val palette = LocalMuseAppearance.current.palette
    val context = LocalContext.current
    val s = settings.uiScale
    // v7.0 小任务4：壁纸真实显示走与 App 背景层共用的
    // [rememberSystemWallpaperBitmap]（降采样缓存、失败回退渐变），
    // 不再是单独一套 WallpaperManager 读取路径。
    val wallpaperBitmap = rememberSystemWallpaperBitmap(settings.wallpaperBars)
    Box(
        modifier
            .padding(horizontal = 4.dp, vertical = 8.dp)
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(20.dp))
            .border(1.dp, palette.outline, RoundedCornerShape(20.dp))
            .apply {
                if (wallpaperBitmap == null) background(Brush.verticalGradient(listOf(palette.bgTop, palette.bgBottom)))
            }
            .testTag("v70:preview"),
    ) {
        if (wallpaperBitmap != null) {
            Image(
                bitmap = wallpaperBitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            // 主题光斑（palette.blobs：center fraction × color × alpha）。
            Canvas(Modifier.fillMaxSize()) {
                palette.blobs.forEach { (center, color, alpha) ->
                    val r = size.minDimension * 0.55f
                    drawCircle(color.copy(alpha = alpha), radius = r, center = Offset(size.width * center.x, size.height * center.y))
                }
            }
        }
        // 背景遮罩（v70BgScrimAlpha：负白正黑）。
        val scrim = v70BgScrimAlpha(settings.bgScrim)
        Box(Modifier.fillMaxSize().background(scrim.first.copy(alpha = scrim.second * 0.7f)))
        Column(Modifier.fillMaxSize()) {
            // 状态栏 + 顶栏条：v7.0 小任务6 与 App 同一口径——状态栏带
            // （预览上半 12dp）与顶栏条真实 blur 由 statusBarBlurAllowed
            // (= barHazeAllowed 贴边条口径) 控制：开 = 半透玻璃 + 同一
            // museGlassFrostAlphaFor 遮罩系数，bgBlur 越高“发白”越明显；
            // 关 = 不透明卡面色（不许半透透字冒充模糊）。
            val blurAllowed = statusBarBlurAllowed(settings.hazeBars, settings.navBarBlur)
            val barFill = if (blurAllowed) {
                palette.card.copy(alpha = (0.30f + settings.bgBlur * 0.3f).coerceAtMost(0.6f))
            } else {
                palette.card.copy(alpha = 1f)
            }
            // 状态栏带（预览里 10dp 窄条，模拟 App 状态栏 inset 区域的
            // blur 带；挡字遮罩用同一 museGlassFrostAlphaFor 系数）。
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .background(
                        if (blurAllowed) {
                            palette.card.copy(
                                alpha = museGlassFrostAlpha(palette.dark),
                            )
                        } else {
                            palette.card
                        },
                    ),
            )
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(28.dp)
                    .background(barFill),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // v7.0 小任务8：图标选中态在预览真实反映。主图标背景是
                    // 暖炭色圆 + 星空备选是同一背景 + 白色星点弦月前景
                    // （用 Canvas 画同形示意；真实资源见 drawable/）。
                    val altIcon = settings.homeAppIcon == HomeAppIcon.ALT
                    Canvas(Modifier.size(14.dp)) {
                        drawCircle(androidx.compose.ui.graphics.Color(0xFF1A1C1F))
                        if (altIcon) {
                            // 弦月（两圆 evenOdd 差形）+ 星点，同 ic_launcher_foreground_alt。
                            drawCircle(
                                Color.White,
                                radius = size.minDimension * 0.24f,
                                center = Offset(size.width * 0.5f, size.height * 0.42f),
                            )
                            drawCircle(
                                Color(0xFF1A1C1F),
                                radius = size.minDimension * 0.20f,
                                center = Offset(size.width * 0.60f, size.height * 0.38f),
                            )
                            drawCircle(
                                Color.White.copy(alpha = 0.7f),
                                radius = size.minDimension * 0.05f,
                                center = Offset(size.width * 0.62f, size.height * 0.68f),
                            )
                        } else {
                            // 默认「M」字母缩样（主图标前景语义）。
                            drawCircle(
                                Color.White.copy(alpha = 0.85f),
                                radius = size.minDimension * 0.03f,
                                center = Offset(size.width * 0.35f, size.height * 0.62f),
                            )
                            drawCircle(
                                Color.White.copy(alpha = 0.85f),
                                radius = size.minDimension * 0.03f,
                                center = Offset(size.width * 0.65f, size.height * 0.62f),
                            )
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        settings.customText("Muse节点"),
                        fontSize = 12.sp * s,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            // 两张模块卡：模拟首页模块列表。
            repeat(2) { i ->
                val cardAlpha = museCardFillAlphaV70(palette.dark, palette.cardAlpha, settings.blur, palette.glass, settings.cardOpacity)
                Column(
                    Modifier
                        .padding(horizontal = 12.dp * s)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(palette.defaultRadius.dp * s))
                        .background(palette.card.copy(alpha = cardAlpha))
                        .padding(10.dp * s),
                ) {
                    Text(
                        // v7.0 小任务8：预览模块标题与 App 侧同一 customText 口径
                        //（App 侧命中点 = 设置页组标题，见 SettingsUi）。
                        settings.customText(if (i == 0) "连接与诊断" else "节点与 Key 池"),
                        fontSize = 13.sp * s,
                        fontWeight = FontWeight.SemiBold,
                        color = palette.text,
                    )
                    Text(
                        "这是模块描述文字，最大行数由下方滑杆控制（当前 ${settings.moduleDescLines} 行）。",
                        fontSize = 11.sp * s,
                        color = palette.subText,
                        maxLines = settings.moduleDescLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            // ── v7.0 小任务8：状态卡预览 ──
            // 与 App 侧 HomeStatusCard 共用同一 ThemeSettings 字段与同一
            // statusCardImageBitmap 缓存路径：背景图/贴纸/完整状态三定制项
            // 在预览里真实呈现（检查开关效果不需退回聊天页）。连接状态
            // 预览固定画「在线」（示意；真实状态以聊天页状态卡为准）。
            V70StatusCardPreview(settings = settings)
            Spacer(Modifier.weight(1f))
            // 底栏：悬浮胶囊 vs 通栏（bottomBarGeometry 同一纯函数，悬停
            // 收窄留白、通栏贴边；navBarBlur 开 = 半透玻璃模拟，关 = 实底）。
            val geo = bottomBarGeometry(settings.floatBottomBar, settings.navBarHover)
            if (settings.floatBottomBar) {
                Box(
                    Modifier
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(50))
                        .background(palette.card.copy(alpha = if (settings.liquidGlass) 0.55f else 0.85f))
                        .border(1.dp, palette.outline, RoundedCornerShape(50)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("输入栏", fontSize = 10.sp * s, color = palette.subText)
                }
            } else {
                // 通栏：悬停开时左右不再贴满（悬停=栏体悬浮、内容从下滚过）。
                Box(
                    Modifier
                        .padding(horizontal = geo.horizontalMarginDp.dp)
                        .fillMaxWidth()
                        .height(26.dp)
                        .clip(RoundedCornerShape(geo.cornerRadiusDp.dp))
                        .background(palette.card.copy(alpha = if (barHazeAllowed(false, settings.hazeBars, settings.navBarBlur)) 0.6f else 1f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("输入栏", fontSize = 10.sp * s, color = palette.subText)
                }
            }
            Spacer(Modifier.height(6.dp))
            // v7.0 小任务6 抽屉层级隔离预览：与 App 同一公式——面板挡字
            // 遮罩 museDrawerPanelMaskAlpha（v7.1.1：深 0.45 / 浅 0.35）+ 抽屉 scrim
            // museDrawerScrimAlpha（深 0.70 / 浅 0.55）。面板左贴边（模拟
            // 抽屉 300dp 中预览比例的部分宽度），面板外是 scrim 压暗的主区。
            Row(Modifier.weight(1f).fillMaxWidth().height(30.dp)) {
                // 面板外：主聊天区被抽屉 scrim 压暗（同一 scrim 公式）。
                Box(
                    Modifier.weight(0.35f).fillMaxHeight()
                        .background(
                            (if (palette.dark) Color.Black else Color(0xFFFAF8F5))
                                .copy(alpha = museDrawerScrimAlpha(palette.dark)),
                        ),
                )
                // 抽屉面板：挡字遮罩（同一 museDrawerPanelMaskAlpha 公式）
                // 叠在卡面色上，右缘 1dp 高光边模拟 16dp 圆角玻璃缘。
                Box(
                    Modifier.weight(0.65f).fillMaxHeight()
                        .clip(RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 8.dp, bottomEnd = 8.dp))
                        .background(
                            palette.card.copy(alpha = museDrawerPanelMaskAlpha(palette.dark)),
                        )
                        .border(
                            1.dp,
                            palette.outline,
                            RoundedCornerShape(topStart = 0.dp, bottomStart = 0.dp, topEnd = 8.dp, bottomEnd = 8.dp),
                        ),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        "抽屉",
                        fontSize = 10.sp * s,
                        color = palette.text,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

// ─────────────────────────── 行与滑杆组件 ───────────────────────────

/**
 * v7.0 小任务8：设置页预览里的状态卡缩样（宽卡一行版）。
 * 与 App 侧 HomeStatusCard 共用同一 ThemeSettings 字段与同一
 * statusCardImageBitmap（背景图）/homeStatusStickers（贴纸）/
 * showFullStatus（完整状态）——同一状态、同一渲染要素，只把布局
 * 压扁进预览高度。真实状态数据（会话/消息数）来自聊天页，预览画
 * 示意值并标注「预览」，不冒充真数据。
 */
@Composable
private fun V70StatusCardPreview(settings: ThemeSettings, modifier: Modifier = Modifier) {
    val palette = LocalMuseAppearance.current.palette
    val context = LocalContext.current
    val cardAlpha = museCardFillAlphaV70(palette.dark, palette.cardAlpha, settings.blur, palette.glass, settings.cardOpacity)
    val bgBitmap = remember(settings.homeStatusCardImage) {
        if (settings.homeStatusCardImage.isBlank()) null
        else statusCardImageBitmap(context, settings.homeStatusCardImage)
    }
    Box(
        modifier.padding(horizontal = 12.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(palette.defaultRadius.dp))
            .testTag("v70:preview-status-card"),
    ) {
        if (bgBitmap != null) {
            Image(
                bitmap = bgBitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
            // 与 App 侧同口径的文字可读性遮罩（深色渐变）。
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(alpha = 0.25f), Color.Black.copy(alpha = 0.55f)),
                    ),
                ),
            )
        }
        Column(
            Modifier.background(palette.card.copy(alpha = if (bgBitmap != null) 0.35f else cardAlpha))
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    settings.customText("节点状态"),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box(Modifier.size(6.dp).clip(CircleShape).background(palette.ok, CircleShape))
                Spacer(Modifier.width(4.dp))
                Text("在线 · 预览", fontSize = 9.sp, color = palette.ok)
            }
            if (settings.showFullStatus) {
                Text(
                    "会话：预览 · 消息：2 条",
                    fontSize = 9.sp,
                    color = palette.subText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (settings.homeStatusStickers.isNotEmpty()) {
                Row(
                    Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    settings.homeStatusStickers.take(HOME_STATUS_STICKER_MAX).forEach { sticker ->
                        Box(
                            Modifier.clip(RoundedCornerShape(50))
                                .background(palette.accent.copy(alpha = 0.20f))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                sticker,
                                fontSize = 8.sp,
                                color = palette.text,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}


/**
 * v7.1.1 任务D：背景来源三选一按钮（流光 / 系统壁纸 / 自定义图片）。
 * 选中态：accent 文字 + 淡 accent 底 + accent 描边；未选：subText + 普通描边。
 */
@Composable
private fun V70BgSourceChip(
    label: String,
    selected: Boolean,
    tag: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    Box(
        modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) palette.accent.copy(alpha = 0.18f) else palette.card.copy(alpha = 0.5f))
            .border(1.dp, if (selected) palette.accent else palette.outline, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) palette.accent else palette.subText,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun V70GroupCard(title: String, content: @Composable ColumnScopeAlias.() -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = palette.text,
            modifier = Modifier.padding(start = 4.dp, bottom = 6.dp),
        )
        MuseCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) { content() }
        }
    }
}

/** Column 内容占位（避免额外 import androidx.compose.foundation.layout.ColumnScope）。 */
internal typealias ColumnScopeAlias = androidx.compose.foundation.layout.ColumnScope

@Composable
private fun V70Divider() {
    val palette = LocalMuseAppearance.current.palette
    HorizontalDivider(color = palette.subText.copy(alpha = 0.12f))
}

@Composable
private fun V70ValueRow(
    title: String,
    subtitle: String,
    value: String,
    tag: String,
    divider: Boolean = true,
    onClick: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    Column(Modifier.fillMaxWidth().clickable { haptic(); onClick() }.testTag(tag)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.text)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.subText)
            }
            Text(value, style = MaterialTheme.typography.bodyMedium, color = palette.subText)
        }
        if (divider) V70Divider()
    }
}

@Composable
private fun V70SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
    tag: String,
) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.text)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.subText)
        }
        androidx.compose.material3.Switch(
            checked = checked,
            onCheckedChange = { haptic(); onChecked(it) },
            colors = androidx.compose.material3.SwitchDefaults.colors(
                checkedTrackColor = palette.accent,
                checkedThumbColor = Color.White,
                checkedBorderColor = palette.accent,
            ),
            modifier = Modifier.testTag(tag),
        )
    }
}

/** 百分比滑杆行（0..1 显示为 0–100%，带当前值）。 */
@Composable
private fun V70PercentSliderRow(
    title: String,
    subtitle: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    tag: String,
) {
    val palette = LocalMuseAppearance.current.palette
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(tag)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.text)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.subText)
            }
            Text("${uiScalePercent(value)}%", style = MaterialTheme.typography.bodyMedium, color = palette.accent)
        }
        androidx.compose.material3.Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
            ),
        )
    }
}

/** 背景遮罩滑杆行：-33% 等，两端标注「更亮 / 更暗」。 */
@Composable
private fun V70ScrimSliderRow(value: Float, onValueChange: (Float) -> Unit, tag: String) {
    val palette = LocalMuseAppearance.current.palette
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(tag)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("背景遮罩", style = MaterialTheme.typography.bodyLarge, color = palette.text)
                Text("负值更亮（白遮罩），正值更暗（黑遮罩）", style = MaterialTheme.typography.bodySmall, color = palette.subText)
            }
            Text("${(value * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium, color = palette.accent)
        }
        androidx.compose.material3.Slider(
            value = value.coerceIn(-1f, 1f),
            onValueChange = onValueChange,
            valueRange = -1f..1f,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
            ),
        )
        Row(Modifier.fillMaxWidth()) {
            Text("更亮", style = MaterialTheme.typography.labelSmall, color = palette.faint)
            Spacer(Modifier.weight(1f))
            Text("更暗", style = MaterialTheme.typography.labelSmall, color = palette.faint)
        }
    }
}

/** 整数滑杆行（模块描述行数 1–10，步进）。 */
@Composable
private fun V70IntSliderRow(
    title: String,
    subtitle: String,
    value: Int,
    range: IntRange,
    unit: String,
    onValueChange: (Int) -> Unit,
    tag: String,
) {
    val palette = LocalMuseAppearance.current.palette
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag(tag)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = palette.text)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.subText)
            }
            Text("$value $unit", style = MaterialTheme.typography.bodyMedium, color = palette.accent)
        }
        androidx.compose.material3.Slider(
            value = value.toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            steps = (range.last - range.first - 1).coerceAtLeast(0),
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
            ),
        )
    }
}

/** 界面缩放滑杆行：85%–115%，每 5% 一档。 */
@Composable
private fun V70ScaleRow(value: Float, onValueChange: (Float) -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("v70:ui-scale")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("界面缩放", style = MaterialTheme.typography.bodyLarge, color = palette.text)
                Text("调整全局显示比例（真实作用全局 Density）", style = MaterialTheme.typography.bodySmall, color = palette.subText)
            }
            Text("${uiScalePercent(value)}%", style = MaterialTheme.typography.bodyMedium, color = palette.accent)
        }
        androidx.compose.material3.Slider(
            value = value.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX),
            onValueChange = onValueChange,
            valueRange = UI_SCALE_MIN..UI_SCALE_MAX,
            steps = 5,
            colors = androidx.compose.material3.SliderDefaults.colors(
                thumbColor = palette.accent,
                activeTrackColor = palette.accent,
            ),
        )
        Row(Modifier.fillMaxWidth()) {
            Text("85%", style = MaterialTheme.typography.labelSmall, color = palette.faint)
            Spacer(Modifier.weight(1f))
            Text("100%", style = MaterialTheme.typography.labelSmall, color = palette.faint)
            Spacer(Modifier.weight(1f))
            Text("115%", style = MaterialTheme.typography.labelSmall, color = palette.faint)
        }
    }
}

// ─────────────────────────── 对话框 ───────────────────────────

/** 自定义配色与图像效果：主题（5 选 1）+ 强调色 + 圆角/玻璃模糊强度。 */
@Composable
private fun V70CustomColorsDialog(settings: ThemeSettings, onDismiss: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义配色与图像效果") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("主题", style = MaterialTheme.typography.bodyMedium, color = palette.text)
                MuseSegmentedToggle(
                    options = MuseThemeId.entries.map { it.title.substringBefore(" ·") },
                    selectedIndex = MuseThemeId.entries.indexOf(settings.themeId),
                    onSelect = {
                        haptic()
                        runCatching { settings.updateTheme(MuseThemeId.entries[it]) }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("v70:theme-picker"),
                )
                Text("强调色", style = MaterialTheme.typography.bodyMedium, color = palette.text)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(34.dp).clip(CircleShape)
                            .background(palette.accent.copy(alpha = 0.25f), CircleShape)
                            .border(
                                if (settings.accentArgb == 0) 2.dp else 1.dp,
                                if (settings.accentArgb == 0) palette.accent else palette.outline,
                                CircleShape,
                            )
                            .clickable { haptic(); settings.updateAccent(null) },
                    ) { Text("随", style = MaterialTheme.typography.bodySmall, color = palette.text) }
                    ACCENT_PRESETS.forEach { (name, color) ->
                        Box(
                            modifier = Modifier.size(34.dp).clip(CircleShape)
                                .background(color, CircleShape)
                                .border(
                                    if (settings.accentArgb == color.toArgb()) 2.dp else 0.dp,
                                    palette.text, CircleShape,
                                )
                                .clickable { haptic(); settings.updateAccent(color) }
                                .testTag("v70:accent-$name"),
                        )
                    }
                }
                V70PercentSliderRow(
                    title = "圆角大小 ${(settings.cornerRadius.takeIf { it >= 0f } ?: palette.defaultRadius).toInt()}dp",
                    subtitle = "卡片圆角",
                    value = ((settings.cornerRadius.takeIf { it >= 0f } ?: palette.defaultRadius) - 8f) / 32f,
                    range = 0f..1f,
                    onValueChange = { settings.updateCornerRadius(8f + it * 32f) },
                    tag = "v70:radius",
                )
                V70PercentSliderRow(
                    title = "玻璃模糊强度 ${(settings.blur * 100).toInt()}%",
                    subtitle = "玻璃面静态近似强度",
                    value = settings.blur,
                    range = 0f..1f,
                    onValueChange = { settings.updateBlur(it) },
                    tag = "v70:blur-strength",
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/** 界面文本自定义：编辑首页常见文案覆盖（updateHomeTextOverrides 真实持久化）。 */
@Composable
private fun V70TextOverridesDialog(settings: ThemeSettings, onDismiss: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    val defaults = listOf("连接与诊断", "节点与 Key 池", "数据与关于", "Muse节点")
    var values by remember { mutableStateOf(defaults.associateWith { settings.customText(it) }) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("界面文本自定义") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "留空 = 使用默认文案；替换后首页与设置同步生效。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
                defaults.forEach { key ->
                    androidx.compose.material3.OutlinedTextField(
                        value = values[key].orEmpty(),
                        onValueChange = { values = values + (key to it) },
                        label = { Text(key, style = MaterialTheme.typography.bodySmall) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("v70:text-override-$key"),
                    )
                }
                Text(
                    "恢复默认文案：清空输入框后保存即回退默认。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // 真实保存：非空且 ≠ 默认 → 覆盖；空/等于默认 = 回退默认。
                settings.updateHomeTextOverrides(
                    values.filterValues { v -> v.isNotBlank() }.filterKeys { k -> values[k] != k },
                )
                onDismiss()
            }) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = {
                // 恢复默认：清空全部覆盖（App 下次组合即回默认文案）。
                settings.updateHomeTextOverrides(emptyMap())
                values = defaults.associateWith { "" }
            }) { Text("恢复默认") }
        },
    )
}

/**
 * v7.0 小任务8：应用图标选择对话框（真实切换）。
 * 选中 = settings.homeAppIcon（真实 PackageManager 组件状态读回后的持久化值，
 * 切换失败不会改变该字段）。DEFAULT = 主入口「默认」，ALT = alias「星空」。
 */
@Composable
private fun V70HomeIconsDialog(settings: ThemeSettings, onDismiss: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("应用图标") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "切换后桌面启动器显示对应图标与名称（默认=Muse节点；星空=备选图标）。个别启动器可能需要重启后才刷新。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
                HomeAppIcon.entries.forEach { option ->
                    val selected = settings.homeAppIcon == option
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (selected) palette.accent.copy(alpha = 0.14f)
                                else androidx.compose.ui.graphics.Color.Transparent,
                            )
                            .clickable {
                                haptic()
                                // 真实生效：PackageManager 恰好一开一关 +
                                // prefs 持久化（失败不落状态，不冒充成功）。
                                settings.updateHomeAppIcon(context, option)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                            .testTag("v70:home-icon-${option.key}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // 无 material-icons 依赖：自绘单选圈（选中=实心内点）。
                        Canvas(Modifier.size(16.dp)) {
                            drawCircle(
                                color = if (selected) palette.accent else palette.subText,
                                radius = size.minDimension / 2f,
                                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.5.dp.toPx()),
                            )
                            if (selected) {
                                drawCircle(palette.accent, radius = size.minDimension * 0.28f)
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(option.label, style = MaterialTheme.typography.bodyLarge, color = palette.text)
                            Text(
                                if (option == HomeAppIcon.DEFAULT) "默认启动器图标 · Muse节点" else "备选图标 · 星点弦月",
                                style = MaterialTheme.typography.bodySmall, color = palette.subText,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/**
 * v7.0 小任务8：状态卡背景图对话框（系统图片选择器 + 私有目录落盘）。
 * 选择 → contentResolver 读 bytes（真实 IO）→ saveHomeStatusCardImage
 * （降采样 ≤1440、JPEG 85 存 files/appearance/，不外传）；清除 =
 * clearHomeStatusCardImage（prefs 清空 + 文件删除）。
 */
@Composable
private fun V70StatusCardImageDialog(settings: ThemeSettings, onDismiss: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    val haptic = rememberMuseHaptics()
    val context = LocalContext.current
    // 系统图片选择器（复用 AiChatUi 同款 GetContent 合同；选择后读 bytes）。
    var pendingBytes by remember { mutableStateOf<ByteArray?>(null) }
    val picker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri: android.net.Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        pendingBytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
        }.getOrNull()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("状态卡背景图") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (pendingBytes != null) {
                    Text(
                        "已读取所选图片，点「应用」保存并生效。",
                        style = MaterialTheme.typography.bodySmall, color = palette.accent,
                    )
                }
                Text(
                    "图片只保存在本机应用私有目录（files/appearance/，降采样 ≤1440px），不上传、不外传；叠深色渐变遮罩保证文字可读。",
                    style = MaterialTheme.typography.bodySmall, color = palette.subText,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(onClick = {
                        haptic()
                        picker.launch("image/*")
                    }) { Text("选择图片") }
                    if (pendingBytes != null) {
                        TextButton(onClick = {
                            haptic()
                            val bytes = pendingBytes
                            pendingBytes = null
                            if (bytes != null) settings.saveHomeStatusCardImage(bytes)
                        }) { Text("应用") }
                    }
                }
                if (settings.homeStatusCardImage.isNotBlank()) {
                    TextButton(onClick = {
                        haptic()
                        pendingBytes = null
                        settings.clearHomeStatusCardImage()
                    }) { Text("清除（恢复默认）") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/** 状态卡贴纸：最多 5 条文案，add/remove 走 updateHomeStatusStickers。 */
@Composable
private fun V70StickersDialog(settings: ThemeSettings, onDismiss: () -> Unit) {
    val palette = LocalMuseAppearance.current.palette
    var draft by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("状态卡贴纸（最多 ${HOME_STATUS_STICKER_MAX} 个）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (settings.homeStatusStickers.isEmpty()) {
                    Text("未设置", style = MaterialTheme.typography.bodySmall, color = palette.subText)
                }
                settings.homeStatusStickers.forEachIndexed { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("• $s", style = MaterialTheme.typography.bodyMedium, color = palette.text, modifier = Modifier.weight(1f))
                        Text(
                            "删除",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.danger,
                            modifier = Modifier
                                .clickable { settings.updateHomeStatusStickers(settings.homeStatusStickers - s) }
                                .padding(horizontal = 8.dp)
                                .testTag("v70:sticker-remove-$i"),
                        )
                    }
                }
                if (settings.homeStatusStickers.size < HOME_STATUS_STICKER_MAX) {
                    androidx.compose.material3.OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        label = { Text("新增贴纸文案", style = MaterialTheme.typography.bodySmall) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("v70:sticker-draft"),
                    )
                    TextButton(onClick = {
                        if (draft.isNotBlank()) {
                            settings.updateHomeStatusStickers(settings.homeStatusStickers + draft)
                            draft = ""
                        }
                    }) { Text("添加") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

@Composable
private fun V70ConfirmDialog(title: String, text: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(text) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("确认") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

