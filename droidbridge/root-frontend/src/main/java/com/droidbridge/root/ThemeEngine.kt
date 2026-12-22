package com.droidbridge.root

import android.app.Activity
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.foundation.Image
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R
import dev.chrisbanes.haze.hazeSource

/**
 * Muse v4 multi-theme engine. Five built-in themes (approved 2026-12-10, palettes mapped from
 * ui-preview/render_themes.py), switchable in settings, with adjustable corner radius, glass
 * blur strength and accent color. Glass is static/card-level only (translucent fill + highlight
 * border over a gradient ground) so the Snapdragon 865 never pays for realtime blur.
 */
enum class MuseThemeId(val title: String, val subtitle: String) {
    LIQUID_GLASS("① 液态玻璃 · 深色", "LSPosed/SukiSU 式克制玻璃"),
    MIUIX_MONET("② Miuix / Monet · 浅色", "HyperOS 式动态取色 · 大圆角"),
    MATERIAL_YOU("③ Material You · 极简纯净", "色调容器 · 无阴影 · 药丸指示器"),
    AMOLED("④ AMOLED · 纯黑", "纯黑省电 · 发丝描边 · 微光状态"),
    WALLPAPER("⑤ 壁纸取色 · 自定义背景", "壁纸作底 · 强调色随壁纸提取"),
}

/** v6.8 界面风格双切换：Miuix（HyperOS 风偏好组件包一层 MiuixTheme）或
 *  Material（原生 M3 组件色，Miuix 组件退回默认主题色）。纯前端切换，
 *  实际影响 Miuix 组件的配色来源（见 OssUi.kt MuseOssUiProvider）。 */
enum class UiStyleMode(val label: String) {
    MIUIX("Miuix"),
    MATERIAL("Material"),
}

/** v7.0 启用 Monet 颜色（截图开关）：随主题=只有 Monet 主题走动态取色；
 *  开=任何主题都从系统 Monet 取色；关=任何主题都不走动态取色。 */
enum class MonetMode(val label: String) {
    FOLLOW("随"),
    ON("开"),
    OFF("关"),
}

/** Monet 是否对该主题生效（纯函数，可单测）：FOLLOW 只在 Monet 双主题生效。 */
fun monetResolvesDynamicColor(mode: MonetMode, themeId: MuseThemeId): Boolean = when (mode) {
    MonetMode.ON -> true
    MonetMode.OFF -> false
    MonetMode.FOLLOW -> themeId == MuseThemeId.MIUIX_MONET || themeId == MuseThemeId.MATERIAL_YOU
}

/** 浅色/深色模式：跟随系统（默认）或强制浅色/深色。纯前端升级：不新增主题，只给五个既有主题配浅/深双生。 */
enum class ThemeMode(val label: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色"),
}

/** v6.8 界面缩放范围（LSPosed 式 85%–115%）。 */
const val UI_SCALE_MIN = 0.85f
const val UI_SCALE_MAX = 1.15f
const val UI_SCALE_DEFAULT = 1f

/** v6.8 界面缩放显示口径（纯函数，可单测）：0.85→"85%"，1→"100%"，1.15→"115%"。 */
fun uiScalePercent(scale: Float): Int = (scale * 100 + 0.5f).toInt()

// ── v7.0 SukiSU Ultra 主题设置（真实生效路径见各字段注释；纯函数在下方）──

/** 状态卡贴纸上限（截图口径：未设置 · 最多5个）。 */
const val HOME_STATUS_STICKER_MAX = 5

/** 贴纸单条文案上限（超长截断，不破状态卡布局）。 */
const val HOME_STATUS_STICKER_TEXT_MAX = 24

/** 贴纸文案归一化（纯函数，可单测）：trim → 空白剔除 → 截断到上限。
 *  [HOME_STATUS_STICKER_MAX] 上限钳制由 [ThemeSettings.updateHomeStatusStickers]
 *  的 take 完成（同口径），本函数只管单条文案。 */
fun normalizeHomeSticker(text: String): String =
    text.trim().take(HOME_STATUS_STICKER_TEXT_MAX)

/** 自定义文本回退口径（纯函数，可单测）：覆盖值 trim 后为空 = 回退默认文案
 *  （空文本不破布局）；非空 = 替换（超长截断到 [HOME_TEXT_OVERRIDE_MAX]，
 *  显示端另有 maxLines 兜底，不破布局）。 */
const val HOME_TEXT_OVERRIDE_MAX = 40
fun resolveCustomText(default: String, override: String?): String {
    val trimmed = override?.trim().orEmpty()
    if (trimmed.isEmpty() || trimmed == default) return default
    return trimmed.take(HOME_TEXT_OVERRIDE_MAX)
}

/**
 * v7.0 小任务8：无 settings 参数的 Composable 里的界面文本自定义辅助——
 * 从 [LocalMuseAppearance] 取 ThemeSettings 走 [ThemeSettings.customText]
 * 同一覆盖口径（key=默认文案），避免每个调用点穿透传参。
 * composition 外（无 Provider）安全回退默认文案，不抛异常。
 */
@Composable
fun v70HomeText(default: String): String =
    LocalMuseAppearance.current.settings.customText(default)

/** v7.0 小任务8 应用图标选项。 */
enum class HomeAppIcon(val key: String, val label: String) {
    DEFAULT("default", "默认"),
    ALT("alt", "星空"),
}

/** 主入口与备选 alias 的组件类名（包内相对名；RootApplication 同包可拼）。 */
const val HOME_ICON_MAIN_COMPONENT = "com.droidbridge.root.MainActivity"
const val HOME_ICON_ALT_COMPONENT = "com.droidbridge.root.HomeIconAlt"

/** 图标切换判定（纯函数，可单测）：恰好一个入口组件启用——
 *  选 DEFAULT = 主入口启用、alias 禁用；选 ALT = 反之。
 *  只做判定不改系统状态（真实启用/禁用在 updateHomeAppIcon）。 */
fun homeAppIconComponents(selected: HomeAppIcon): Pair<Boolean, Boolean> =
    if (selected == HomeAppIcon.DEFAULT) true to false else false to true

/** 状态卡背景图降采样上限（最长边 px；壁纸同口径量级，避免大图内存问题）。 */
const val HOME_STATUS_CARD_IMAGE_MAX_DIM = 1440

/** 状态卡背景图文件名合法性（纯函数，可单测）：只允许安全文件名
 *  （字母数字下划线连点，不含路径分隔符），防止越出 appearance 目录。 */
fun isSafeStatusCardImageName(name: String): Boolean =
    name.isNotBlank() && name.length <= 64 && name.matches(Regex("[A-Za-z0-9_.-]+"))

/** 卡片不透明度范围：60% 默认（截图口径），10%–100%。 */
const val CARD_OPACITY_DEFAULT = 0.6f
const val CARD_OPACITY_MIN = 0.1f
const val CARD_OPACITY_MAX = 1.0f

/** 背景模糊范围：30% 默认（截图口径），映射 0..48dp 真模糊（v7.0BgBlurRadius）。 */
const val BG_BLUR_DEFAULT = 0.3f

/**
 * 背景模糊 0..1 → 真模糊半径（纯函数，可单测）：0→0dp（不模糊）、
 * 0.3→14.4dp、1→48dp。走 Modifier.blur（背景图层真模糊）。
 */
fun v70BgBlurRadius(fraction: Float): Dp = (fraction.coerceIn(0f, 1f) * 48f).dp

/**
 * 背景遮罩 -1..1 → 遮罩黑/白不透明度（纯函数，可单测）：
 * 负值=更亮（白遮罩 alpha=|值|×0.6），正值=更暗（黑遮罩 alpha=值×0.6），
 * 0=无遮罩。截图口径 -33% → 白 19.8%。
 */
fun v70BgScrimAlpha(value: Float): Pair<Color, Float> =
    if (value < 0f) Color.White to (-value).coerceIn(0f, 1f) * 0.6f
    else Color.Black to value.coerceIn(0f, 1f) * 0.6f

/** 遮罩滑杆范围（截图 -33%），存储口径 -1..1。 */
const val BG_SCRIM_DEFAULT = -0.33f

/** 界面缩放默认 100%（截图口径）；v6.8 已有 85–115 范围，保留。 */

/**
 * v7.0 小任务7：界面缩放真实密度公式（纯函数，可单测）。缩放系数 s 作用
 * 全局 Density 的密度与字体缩放两路（dp 与 sp 同乘 s，整个 App 的尺寸与
 * 字号一起缩），系统字体缩放（fontScale）不受影响、只被 s 相乘叠加：
 *   density' = density × s
 *   fontScale' = fontScale × s
 * 系统 insets（状态栏/导航栏像素）由 LocalWindowInfo 提供、不缩放——
 * 状态栏模糊栏 56dp 是 dp 值，随 s 一起缩放（56×s），inset 像素不变，
 * 高 inset 机型余量按 V70-TASK6 第九节口径不变，本任务不顺手加补偿。
 */
data class MuseUiScaleDensity(val density: Float, val fontScale: Float)
fun museUiScaleDensity(density: Float, fontScale: Float, scale: Float): MuseUiScaleDensity {
    val s = scale.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
    return MuseUiScaleDensity(density * s, fontScale * s)
}

/** 模块描述最大行数：截图 4 行，范围 1..10。 */
const val MODULE_DESC_MAX_LINES_DEFAULT = 4
const val MODULE_DESC_MAX_LINES_MIN = 1
const val MODULE_DESC_MAX_LINES_MAX = 10
fun moduleDescMaxLines(value: Int): Int = value.coerceIn(MODULE_DESC_MAX_LINES_MIN, MODULE_DESC_MAX_LINES_MAX)

/** 页面切换手势触发区（边缘触发宽度，dp）：截图「页面切换手势（边缘触发）」。 */
const val PAGE_SWIPE_EDGE_DP = 24f
/** 页面切换手势位移阈值（全宽占比）：超过即完成切换，纯函数可单测。 */
const val PAGE_SWIPE_COMMIT_FRACTION = 0.35f
fun pageSwipeShouldCommit(offsetFraction: Float): Boolean = offsetFraction >= PAGE_SWIPE_COMMIT_FRACTION

/** 主题包 JSON 格式版本（导入/导出校验用）。 */
const val THEME_PACKAGE_VERSION = 1

/** v7.0 主题包（纯数据，JSON 读写见 ThemePackage.kt；无凭据，只有外观）。 */
data class MuseThemePackage(
    val version: Int,
    val name: String,
    val theme: String? = null,
    val themeMode: String? = null,
    val uiStyle: String? = null,
    val monetMode: String? = null,
    val navBarHover: Boolean? = null,
    val hazeBars: Boolean? = null,
    val floatBottomBar: Boolean? = null,
    val liquidGlass: Boolean? = null,
    val predictiveBack: Boolean? = null,
    val horizontalBack: Boolean? = null,
    val pageSwipe: Boolean? = null,
    val navBarBlur: Boolean? = null,
    val wallpaperBars: Boolean? = null,
    val wallpaperColors: Boolean? = null,
    val cardOpacity: Float? = null,
    val bgBlur: Float? = null,
    val bgScrim: Float? = null,
    val uiScale: Float? = null,
    val cornerRadius: Float? = null,
    val blur: Float? = null,
    val accentArgb: Int? = null,
    val moduleDescLines: Int? = null,
    val homeStatusCardImage: String? = null,
    val homeStatusStickers: List<String>? = null,
    val homeTextOverrides: Map<String, String>? = null,
)

/** 导出前校验（纯函数，可单测）：版本=1、名字非空、数值全部在范围内。 */
fun validateThemePackage(pkg: MuseThemePackage): Boolean =
    pkg.version == THEME_PACKAGE_VERSION &&
        pkg.name.isNotBlank() &&
        (pkg.cardOpacity == null || pkg.cardOpacity in CARD_OPACITY_MIN..CARD_OPACITY_MAX) &&
        (pkg.bgBlur == null || pkg.bgBlur in 0f..1f) &&
        (pkg.bgScrim == null || pkg.bgScrim in -1f..1f) &&
        (pkg.uiScale == null || pkg.uiScale in UI_SCALE_MIN..UI_SCALE_MAX) &&
        // -1 = 跟随主题默认（UI 重置/内置预设的真实取值），其余须在 8..40。
        (pkg.cornerRadius == null || pkg.cornerRadius == -1f || pkg.cornerRadius in 8f..40f) &&
        (pkg.blur == null || pkg.blur in 0f..1f) &&
        (pkg.moduleDescLines == null || moduleDescMaxLines(pkg.moduleDescLines) == pkg.moduleDescLines) &&
        (pkg.homeStatusStickers == null || pkg.homeStatusStickers.size <= HOME_STATUS_STICKER_MAX)

/** v6.9 玻璃分层（纯函数，可单测）：模糊与液态玻璃是两个独立开关——
 *  两开=真模糊+折射高光；只模糊=磨砂无折射；只液态=折射高光无 backdrop 模糊；
 *  两关=不透明实面。任一开关变化都改变渲染层，不再互相冒充。 */
enum class GlassLayerMode { LIQUID_BLUR, FROSTED_BLUR, LIQUID_ONLY, SOLID }
fun glassLayerMode(hazeBars: Boolean, liquidGlass: Boolean): GlassLayerMode = when {
    hazeBars && liquidGlass -> GlassLayerMode.LIQUID_BLUR
    hazeBars -> GlassLayerMode.FROSTED_BLUR
    liquidGlass -> GlassLayerMode.LIQUID_ONLY
    else -> GlassLayerMode.SOLID
}

/** v6.9 悬浮/通栏底栏几何（纯函数，可单测，dp 口径）。
 *  v7.0 小任务5 增加 [navBarHover] 维度：悬停只收窄列表底部留白（listExtraPad
 *  再减 36dp），栏体样式不变——「悬停」是让内容从栏体下滚过（模糊隔离），
 *  不是把底栏变成悬浮胶囊（那是 floatBottomBar 的事，两开关几何互不覆盖：
 *  floatBottomBar 开时 hover 维度不生效，组合见报告）。 */
data class BottomBarGeometry(
    val horizontalMarginDp: Float,
    val bottomMarginDp: Float,
    val cornerRadiusDp: Float,
    val listExtraPadDp: Float,
    val shadowDp: Float,
)
fun bottomBarGeometry(floatBottomBar: Boolean, navBarHover: Boolean = false): BottomBarGeometry = when {
    floatBottomBar -> BottomBarGeometry(12f, 10f, 28f, 0f, 10f)
    // 悬停：左右仍贴边、无圆角无阴影（样式与通栏一致），但列表底部留白
    // 再收 36dp——消息从栏体下滚过，透字由 navBarBlur/hazeBars 的真实
    // backdrop 模糊隔离（不叠第二层遮罩，见报告第三节）。
    navBarHover -> BottomBarGeometry(0f, 0f, 0f, -72f, 0f)
    else -> BottomBarGeometry(0f, 0f, 0f, -36f, 0f)
}

/** v7.0 小任务5 贴边条 backdrop 模糊许可（纯函数，可单测）：
 *  「启用导航栏和底栏模糊效果」（navBarBlur）与「顶栏/底栏玻璃面」
 *  （hazeBars）都开才给顶栏/底栏/输入栏挂真实 Haze 模糊——navBarBlur 单独
 *  开无法产生模糊面（无 hazeBars 就没有玻璃层），此时条保持不透明实底，
 *  不许「开关看着开了、界面却半透透字」。抽屉/对话框 panel=true 不受
 *  navBarBlur 管辖（抽屉防透字底线归 v6.5 口径）。
 */
fun barHazeAllowed(panel: Boolean, hazeBars: Boolean, navBarBlur: Boolean): Boolean =
    panel || (hazeBars && navBarBlur)

/** v7.0 小任务6 状态栏高斯模糊栏高度（纯函数，可单测）：随导航栏悬停口径
 *  同一 56dp 基准（避免又一套 dp 口径）。状态栏 inset 区域整条都被这条
 *  blur 带盖住，下层内容滚进来只剩柔光。 */
fun statusBarBlurBarHeightDp(): Float = 56f

/** v7.0 小任务6 状态栏带 blur 半径（纯函数，可单测）：钉在玻璃口径下限
 *  22dp（liquidGlassBlurRadius(0f)）——状态栏带只需把文字糊到不成字，
 *  不随玻璃强度滑杆抖动，减少每帧 pass 重排。 */
fun statusBarBlurRadiusDp(): Float = 14f // v7.1.4 跟随 liquidGlassBlurRadius(0)

/**
 * v7.0.5 截图问题1（顶栏上方多一个空白框）纯函数口径：状态栏通屏带
 * （MuseStatusBarBlurBar）与顶栏胶囊叠放的许可。dock 关 = 通屏玻璃条，
 * 状态栏带必须垫在下面（原 v7.0 小任务6 口径，透明区域不许露主题地面
 * 渐变）；dock 开 = 悬浮大胶囊，胶囊只悬在顶栏行上方，状态栏区域本来
 * 就不该再有第二块通屏面——通屏带叠上去就是截图里那个「顶部空框」，
 * 整体隐藏（不是透明占位）。不透改动：statusBarBlurBarHeightDp(56f)、
 * statusBarBlurRadiusDp(22f)、statusBarBlurAllowed 全部原样。
 */
fun statusBarBandVisibleWithDock(dockStyleTopBar: Boolean): Boolean = !dockStyleTopBar

/** v7.1.1 顶部悬浮大胶囊几何（纯函数，可单测，dp 口径，iPhone Dock 底栏
 *  风格换算到顶栏）：dock 开 = 左右悬浮边距 12dp / 顶部离屏 6dp / 大圆角
 *  28dp（与悬浮底栏 cornerRadius 同档）；dock 关 = 通屏玻璃条（边距 0、
 *  顶 0、圆角 0），回退 v6.3/v7.0 口径。 */
data class DockTopBarGeometry(
    val horizontalMarginDp: Float,
    val topMarginDp: Float,
    val cornerRadiusDp: Float,
    /** v7.0.2 截图问题2：手势导航区多垫层的可见高度（dp）。dock 开 =
     *  0（不再叠层，横线消失，仅聊天列表底部保留同值透明间距）；dock 关 =
     *  0（通屏条口径不变，本字段仅服务于悬浮胶囊的间距钉子）。 */
    val gestureInsetOverlapDp: Float = 0f,
)

fun dockTopBarGeometry(dockStyle: Boolean): DockTopBarGeometry =
    if (dockStyle) DockTopBarGeometry(12f, 6f, 28f, gestureInsetOverlapDp = 0f)
    else DockTopBarGeometry(0f, 0f, 0f, gestureInsetOverlapDp = 0f)

// ── v7.1.3 节点状态卡折叠进 dock 胶囊（纯函数口径，可单测）──────────────

/**
 * v7.1.3 折叠动作目标态（纯函数，可单测）：点 dock 胶囊上的状态药丸，
 * 折叠 = 展开状态卡（iOS 组件口径：点小组件是「放大回完整卡」），
 * 再点 = 折叠回胶囊。当前折叠 → true（展开），已展开 → false（折叠）。
 */
fun statusCardNextExpanded(currentlyExpanded: Boolean): Boolean = !currentlyExpanded

/** v7.1.3 折叠/展开弹簧动画参数（纯函数，可单测，iOS 桌面组件上下切换口径）：
 *  dampingRatio 0.85f（轻微过冲、落位有生命感不弹跳打摆）+
 *  stiffness 320f（中刚度、280ms 级到达，快而不急）。
 *  轻弹簧会给状态卡展开留一点「长出来」的弹性，重弹簧像硬切——钉中间档。 */
data class MuseFoldSpringSpec(val dampingRatio: Float, val stiffness: Float)

fun foldSpringSpec(): MuseFoldSpringSpec = MuseFoldSpringSpec(dampingRatio = 0.85f, stiffness = 320f)

/** v7.1.3 dock 胶囊内状态药丸文案（纯函数，可单测）：
 *  只挂真实状态一句话（「连接中/在线/离线」）+ 展开态箭头指示；
 *  不编造指标，文案源与状态卡状态文字同一口径（checking→连接中、
 *  connected→在线、else→离线）。 */
fun dockStatusPillLabel(checking: Boolean, connected: Boolean, expanded: Boolean): String {
    val status = when {
        checking -> "连接中"
        connected -> "在线"
        else -> "离线"
    }
    return if (expanded) "收起 $status" else "节点状态 · $status"
}

/** v7.0 小任务5 卡片玻璃模式（纯函数，可单测）：MuseCard 承载正文，只在
 *  有玻璃主题底 + 用户把卡片不透明度压低到 0.7 以下（明确要玻璃感）才挂
 *  Haze backdrop 模糊；「液态玻璃」开再叠高光光泽边。浅色玻璃卡的填充
 *  不透明度有 museCardFillAlphaV70 的 0.15 可读底线兜底，透字由模糊隔离。
 */
enum class MuseCardGlassMode { LIQUID, FROSTED, SOLID }
fun museCardGlassMode(cardOpacity: Float, blur: Float, glass: Boolean, liquidGlass: Boolean): MuseCardGlassMode {
    if (!glass || cardOpacity > 0.7f) return MuseCardGlassMode.SOLID
    return if (liquidGlass) MuseCardGlassMode.LIQUID else MuseCardGlassMode.FROSTED
}

/** v7.0 小任务5 液态玻璃卡片边缘光泽三段 alpha（纯函数，可单测）：
 *  上缘高光 → 中段近透明 → 下缘微反光（液态玻璃的「光从边缘绕过去」感，
 *  等效实现：高光描边渐变，不是真折射——真折射着色器只挂在
 *  LiquidGlassBox 五个玻璃面上，卡片正文层不做折射 pass）。开关关返回
 *  null，卡片退回普通 outline 描边。 */
data class GlassEdgeSheen(val topAlpha: Float, val midAlpha: Float, val bottomAlpha: Float)
fun museGlassEdgeSheen(liquidGlassEnabled: Boolean, dark: Boolean): GlassEdgeSheen? =
    if (!liquidGlassEnabled) null
    else if (dark) GlassEdgeSheen(0.35f, 0.06f, 0.18f)
    else GlassEdgeSheen(0.55f, 0.10f, 0.30f)

/** v6.9 双风格质感口径（纯函数，可单测）：Miuix 大圆角分组卡，
 *  Material 较小圆角色调容器；行组件分流见 DesignSystem/SettingsUi。 */
data class UiStyleTokens(val cardRadiusDp: Float, val rowVerticalPadDp: Float, val switchAccent: Boolean)
fun uiStyleTokens(style: UiStyleMode): UiStyleTokens = when (style) {
    UiStyleMode.MIUIX -> UiStyleTokens(24f, 14f, true)
    UiStyleMode.MATERIAL -> UiStyleTokens(16f, 10f, false)
}

private val LIGHT_THEMES = setOf(MuseThemeId.MIUIX_MONET, MuseThemeId.MATERIAL_YOU)
private val DARK_THEMES = setOf(MuseThemeId.LIQUID_GLASS, MuseThemeId.AMOLED, MuseThemeId.WALLPAPER)

/** 深色主题的浅色双生（同气质最接近的浅色主题）。纯函数，可单测。 */
fun lightTwinOf(id: MuseThemeId): MuseThemeId = when (id) {
    MuseThemeId.LIQUID_GLASS, MuseThemeId.WALLPAPER -> MuseThemeId.MIUIX_MONET
    MuseThemeId.AMOLED -> MuseThemeId.MATERIAL_YOU
    else -> id
}

/** 浅色主题的深色双生。纯函数，可单测。 */
fun darkTwinOf(id: MuseThemeId): MuseThemeId = when (id) {
    MuseThemeId.MIUIX_MONET -> MuseThemeId.LIQUID_GLASS
    MuseThemeId.MATERIAL_YOU -> MuseThemeId.AMOLED
    else -> id
}

/**
 * 模式 + 系统深色 → 实际生效的主题 id。纯函数，可单测：
 * SYSTEM 看系统；LIGHT/DARK 强制双生；已是目标明暗的主题保持不变。
 */
fun effectiveThemeId(themeId: MuseThemeId, mode: ThemeMode, systemDark: Boolean): MuseThemeId =
    when (mode) {
        ThemeMode.LIGHT -> if (themeId in LIGHT_THEMES) themeId else lightTwinOf(themeId)
        ThemeMode.DARK -> if (themeId in DARK_THEMES) themeId else darkTwinOf(themeId)
        ThemeMode.SYSTEM -> if (systemDark) {
            if (themeId in DARK_THEMES) themeId else darkTwinOf(themeId)
        } else {
            if (themeId in LIGHT_THEMES) themeId else lightTwinOf(themeId)
        }
    }

data class MusePalette(
    val id: MuseThemeId,
    val dark: Boolean,
    val glass: Boolean,
    val bgTop: Color,
    val bgBottom: Color,
    val blobs: List<Triple<Offset, Color, Float>>, // center (fraction), color, alpha
    val card: Color,
    val cardAlpha: Float,
    val outline: Color,
    val text: Color,
    val subText: Color,
    val faint: Color,
    val accent: Color,
    val accent2: Color,
    val ok: Color,
    val danger: Color,
    val defaultRadius: Float,
)

private fun c(r: Int, g: Int, b: Int) = Color(r, g, b)

// ---- v6.4 深色四层（L0 画布 / L1 内容 / L2 玻璃胶囊 / L3 抽屉与对话框）----
// 三层共用的暗色令牌集中在这里，五个主题各自只换 bg 与强调色；
// 浅色侧沿用原 palette（cardAlpha=1），浅/深切换不留旧色块。
// 亮 度顺序必须 L0 < L1 < L2 < L3，由 MuseDarkHierarchyTest 钉住。

/** L0 画布：近黑，微蓝紫调；只有液态玻璃主题带一点冷色，其余中性。 */
internal fun darkCanvasTop(): Color = c(11, 12, 16) // #0B0C10
internal fun darkCanvasBottom(): Color = c(9, 10, 14) // #090A0E

/** L1 卡片/气泡：比 L0 亮一档，不透明，干净承载高对比正文。 */
internal fun darkCardSurface(): Color = c(24, 26, 32) // #181A20

/** L1 正文/次要/弱化文字：近白三档，保证深色下对比度。 */
internal fun darkText(): Color = c(242, 243, 247)
internal fun darkSubText(): Color = c(168, 174, 188)
internal fun darkFaint(): Color = c(126, 133, 150)

/** L2 顶/底玻璃胶囊的合成底：比 L1 亮，但比 L3 抽屉低一档。 */
internal fun darkGlassSurface(): Color = c(30, 32, 40) // #1E2028

/** L3 抽屉/对话框底：四层里最亮的一档（近黑画布上仍不刺眼）。 */
internal fun darkElevatedSurface(): Color = c(36, 39, 48) // #242730

internal fun darkOutline(): Color = Color.White.copy(alpha = 0.14f)

/** v7.1.2 浅色卡片细边：可见的淡紫描边（不再 0.10 近乎不可见 / Transparent）。 */
internal fun lightOutline(): Color = c(120, 100, 200).copy(alpha = 0.28f)

/** v7.1.2 卡片玻璃填充基准透明度：浅色 ~0.62、深色 ~0.68（配合 museCardFillAlpha 保可读）。 */
internal const val LIGHT_CARD_ALPHA = 0.48f
internal const val DARK_CARD_ALPHA = 0.12f

private fun basePalette(id: MuseThemeId): MusePalette = when (id) {
    MuseThemeId.LIQUID_GLASS -> MusePalette(
        id, dark = true, glass = true,
        // v6.4：L0 近黑画布（#0B0C10）；光斑只做极淡的冷暖偏移，不抬底。
        bgTop = darkCanvasTop(), bgBottom = darkCanvasBottom(),
        blobs = listOf(
            Triple(Offset(0.9f, -0.05f), c(109, 84, 246), 0.50f),
            Triple(Offset(-0.15f, 0.32f), c(0, 150, 199), 0.30f),
            Triple(Offset(0.95f, 1.02f), c(214, 84, 150), 0.22f),
        ),
        card = Color.White, cardAlpha = DARK_CARD_ALPHA, outline = darkOutline(),
        text = darkText(), subText = darkSubText(), faint = darkFaint(),
        accent = c(132, 112, 255), accent2 = c(0, 180, 216), ok = c(52, 227, 154),
        danger = c(255, 107, 107), defaultRadius = 26f,
    )
    MuseThemeId.MIUIX_MONET -> MusePalette(
        id, dark = false, glass = false,
        bgTop = c(238, 235, 252), bgBottom = c(224, 232, 250), blobs = listOf(
            Triple(Offset(0.95f, -0.02f), c(150, 130, 255), 0.30f),
            Triple(Offset(-0.1f, 0.45f), c(110, 190, 240), 0.24f),
            Triple(Offset(0.85f, 1.02f), c(240, 160, 200), 0.20f),
        ),
        card = Color.White, cardAlpha = LIGHT_CARD_ALPHA, outline = lightOutline(),
        text = c(28, 26, 40), subText = c(110, 105, 135), faint = c(155, 150, 175),
        accent = c(103, 80, 220), accent2 = c(150, 110, 255), ok = c(22, 163, 110),
        danger = c(214, 48, 49), defaultRadius = 28f,
    )
    MuseThemeId.MATERIAL_YOU -> MusePalette(
        id, dark = false, glass = false,
        bgTop = c(244, 242, 255), bgBottom = c(232, 238, 252), blobs = listOf(
            Triple(Offset(0.9f, 0f), c(160, 145, 255), 0.22f),
            Triple(Offset(0f, 0.9f), c(130, 200, 245), 0.18f),
        ),
        card = c(240, 236, 250), cardAlpha = LIGHT_CARD_ALPHA, outline = lightOutline(),
        text = c(29, 27, 36), subText = c(105, 100, 120), faint = c(150, 145, 165),
        accent = c(88, 72, 196), accent2 = c(88, 72, 196), ok = c(20, 140, 95),
        danger = c(186, 26, 26), defaultRadius = 24f,
    )
    MuseThemeId.AMOLED -> MusePalette(
        id, dark = true, glass = false,
        // v6.1：去纯黑（规范 §1 禁大面积纯黑），近黑底仍省电。
        // v6.4：与 L0 画布同一近黑层级，只比液态玻璃少一层冷调。
        bgTop = c(11, 11, 13), bgBottom = darkCanvasBottom(), blobs = listOf(
            Triple(Offset(0.9f, -0.05f), c(90, 70, 200), 0.18f),
        ),
        card = Color.White, cardAlpha = DARK_CARD_ALPHA, outline = darkOutline(),
        text = darkText(), subText = darkSubText(), faint = darkFaint(),
        accent = c(139, 120, 255), accent2 = c(64, 224, 190), ok = c(64, 224, 170),
        danger = c(255, 107, 107), defaultRadius = 24f,
    )
    MuseThemeId.WALLPAPER -> MusePalette(
        id, dark = true, glass = true,
        // v6.4：壁纸主题同样先把画布压到近黑（#0B0C10 家族），壁纸图与
        // 光斑只作为画布上的颜色，不参与层级；L1 文字因此始终高对比。
        bgTop = c(16, 12, 24), bgBottom = darkCanvasBottom(),
        blobs = listOf(
            Triple(Offset(0.82f, 0.02f), c(255, 138, 76), 0.50f),
            Triple(Offset(0.05f, 0.30f), c(236, 72, 153), 0.38f),
            Triple(Offset(0.9f, 0.95f), c(124, 58, 237), 0.42f),
            Triple(Offset(0.1f, 1.0f), c(14, 116, 233), 0.34f),
        ),
        card = Color.White, cardAlpha = DARK_CARD_ALPHA, outline = darkOutline(),
        text = darkText(), subText = c(224, 200, 198), faint = c(184, 160, 172),
        accent = c(255, 138, 76), accent2 = c(236, 72, 153), ok = c(74, 240, 180),
        danger = c(255, 120, 120), defaultRadius = 26f,
    )
}

/** Accent presets offered in settings; 0 = follow the theme (Monet / wallpaper extraction). */
val ACCENT_PRESETS: List<Pair<String, Color>> = listOf(
    "紫罗兰" to c(124, 102, 250),
    "湖蓝" to c(0, 150, 199),
    "玫红" to c(236, 72, 153),
    "蜜橙" to c(255, 138, 76),
    "薄荷" to c(20, 184, 140),
    "靛蓝" to c(63, 81, 220),
)

/**
 * Persisted appearance choices; plain SharedPreferences, no credentials involved.
 * v6.8：主构造函数直接收 [SharedPreferences]（单测可注入内存假实现）；
 * [ThemeSettings]（Context）次构造委托到同一个 "muse_theme" prefs 文件。
 */

/** 纯 Kotlin JSON 字符串数组编解码（不依赖 org.json；Android stub 也可 JVM 单测）。 */
internal fun encodeStringList(values: List<String>): String =
    values.joinToString(",", "[", "]") { "\"${McpJson.escape(it)}\"" }

/** 纯 Kotlin JSON 扁平字符串 map 编解码（不依赖 org.json；插入序即输出序）。 */
internal fun encodeStringMap(values: Map<String, String>): String =
    values.entries.joinToString(",", "{", "}") { "\"${McpJson.escape(it.key)}\":\"${McpJson.escape(it.value)}\"" }

private fun skipSpaces(s: String, i: Int): Int {
    var j = i
    while (j < s.length && s[j].isWhitespace()) j += 1
    return j
}

/** 纯 Kotlin 解析 ["a","b"] 形式字符串数组；解析失败抛 IllegalArgumentException。 */
internal fun decodeStringList(json: String): List<String> {
    var i = skipSpaces(json, 0)
    if (i >= json.length || json[i] != '[') throw IllegalArgumentException("not a JSON array")
    i += 1
    val out = mutableListOf<String>()
    while (true) {
        i = skipSpaces(json, i)
        if (i < json.length && json[i] == ']') return out
        if (i >= json.length || json[i] != '"') throw IllegalArgumentException("expected string")
        val parsed = parseJsonString(json, i) ?: throw IllegalArgumentException("bad string")
        out.add(parsed.first); i = parsed.second
        i = skipSpaces(json, i)
        if (i < json.length && json[i] == ',') { i += 1; continue }
        if (i < json.length && json[i] == ']') return out
        throw IllegalArgumentException("expected , or ]")
    }
}

/** 纯 Kotlin 解析 {"k":"v"} 形式扁平字符串 map。 */
internal fun decodeStringMap(json: String): Map<String, String> {
    var i = skipSpaces(json, 0)
    if (i >= json.length || json[i] != '{') throw IllegalArgumentException("not a JSON object")
    i += 1
    val out = linkedMapOf<String, String>()
    while (true) {
        i = skipSpaces(json, i)
        if (i < json.length && json[i] == '}') return out
        if (i >= json.length || json[i] != '"') throw IllegalArgumentException("expected key")
        val key = parseJsonString(json, i) ?: throw IllegalArgumentException("bad key")
        i = skipSpaces(json, key.second)
        if (i >= json.length || json[i] != ':') throw IllegalArgumentException("expected :")
        i = skipSpaces(json, i + 1)
        if (i >= json.length || json[i] != '"') throw IllegalArgumentException("expected value")
        val value = parseJsonString(json, i) ?: throw IllegalArgumentException("bad value")
        out[key.first] = value.first; i = value.second
        i = skipSpaces(json, i)
        if (i < json.length && json[i] == ',') { i += 1; continue }
        if (i < json.length && json[i] == '}') return out
        throw IllegalArgumentException("expected , or }")
    }
}

/** 解析从 index 起的 JSON 字符串字面量，返回（内容, 结束后下一个 index）。
 *  v7.0 小任务9：改为 internal——主题包 JSON 解码（ThemePackage.kt）复用
 *  同一字符串解析口径，避免第二套转义实现（同为模块内工具函数，无行为变化）。 */
internal fun parseJsonString(s: String, start: Int): Pair<String, Int>? {
    if (start >= s.length || s[start] != '"') return null
    val sb = StringBuilder()
    var i = start + 1
    while (i < s.length) {
        val ch = s[i]
        if (ch == '"') return sb.toString() to (i + 1)
        if (ch == '\\' && i + 1 < s.length) {
            // 只处理 McpJson.escape 能产出的转义（\\ \" \n \r \t \uXXXX），
            // 逐个消费，不整段 substring 丢给 unescape（那会把后续字符吞进
            // 转义判断、长度错位——v7.0 小任务9 修复：含引号/反斜杠的名字
            // 此前解码即错乱，decode 报 missing name）。
            when (s[i + 1]) {
                'u' -> {
                    val hex = s.substring(i + 2, (i + 6).coerceAtMost(s.length))
                    val code = hex.toIntOrNull(16) ?: return null
                    sb.append(code.toChar()); i += 6
                }
                '"' -> { sb.append('"'); i += 2 }
                '\\' -> { sb.append('\\'); i += 2 }
                '/' -> { sb.append('/'); i += 2 }
                'n' -> { sb.append('\n'); i += 2 }
                'r' -> { sb.append('\r'); i += 2 }
                't' -> { sb.append('\t'); i += 2 }
                'b' -> { sb.append('\b'); i += 2 }
                'f' -> { sb.append('\u000C'); i += 2 }
                else -> return null
            }
            continue
        }
        sb.append(ch); i += 1
    }
    return null
}

class ThemeSettings internal constructor(private val prefs: android.content.SharedPreferences) {
    constructor(context: Context) : this(
        context.getSharedPreferences("muse_theme", Context.MODE_PRIVATE),
    ) {
        settingsContext = context.applicationContext
        refreshHomeStatusCardImages()
    }

    var themeId by mutableStateOf(
        runCatching { MuseThemeId.valueOf(prefs.getString("theme", null) ?: "") }
            .getOrDefault(MuseThemeId.LIQUID_GLASS),
    )
        private set
    /** Corner radius in dp; -1 follows the theme default. */
    var cornerRadius by mutableFloatStateOf(prefs.getFloat("radius", -1f).let { if (it < 0f) -1f else it.coerceIn(8f, 40f) })
        private set
    /** Glass blur strength 0..1 (static approximation: blob/card translucency). */
    var blur by mutableFloatStateOf(prefs.getFloat("blur", 0.6f).coerceIn(0f, 1f))
        private set
    /** Accent override ARGB; 0 follows theme/Monet/wallpaper. */
    var accentArgb by mutableIntStateOf(prefs.getInt("accent", 0))
        private set
    /** 浅色/深色模式：SYSTEM 跟随系统（默认），LIGHT/DARK 强制双生主题。 */
    var themeMode by mutableStateOf(
        runCatching { ThemeMode.valueOf(prefs.getString("theme_mode", null) ?: "") }
            .getOrDefault(ThemeMode.SYSTEM),
    )
        private set

    // ── v6.8 LSPosed 式界面特性（全部真实生效或明确退回，禁止假开关）──
    /** 界面风格：Miuix（MiuixTheme 包裹偏好组件）/ Material（原生 M3 色）。 */
    var uiStyle by mutableStateOf(
        runCatching { UiStyleMode.valueOf(prefs.getString("ui_style", null) ?: "") }
            .getOrDefault(UiStyleMode.MIUIX),
    )
        private set
    /** 顶栏/底栏玻璃模糊开关：关 = 玻璃面退回同色系不透明表面（真实影响
     *  LiquidGlassBox 的 glassAvailable，见 LiquidGlass.kt）。 */
    var hazeBars by mutableStateOf(prefs.getBoolean("haze_bars", true))
        private set
    /** 悬浮底栏开关：开 = 输入栏悬浮胶囊（左右 10dp 悬浮边距 + 列表垫高）；
     *  关 = 输入栏通到左右屏边（通栏底栏），列表底部垫高相应减小。 */
    var floatBottomBar by mutableStateOf(prefs.getBoolean("float_bottom_bar", true))
        private set
    /** v6.9 液态玻璃开关（对齐 LSPosed 主题页）：管折射/高光层，
     *  与 hazeBars（backdrop 模糊）独立分层，见 glassLayerMode。 */
    var liquidGlass by mutableStateOf(prefs.getBoolean("liquid_glass", true))
        private set
    /** 预测性返回手势开关：开 = NavDisplay 用系统预测性返回过渡（predictivePop）；
     *  关 = 返回直接滑动退出、不播预测动画。持久化 + 实际接返回过渡。 */
    var predictiveBack by mutableStateOf(prefs.getBoolean("predictive_back", true))
        private set
    /** 横移返回手势开关：开 = 返回时二级页横向滑出（PushTransition/PopTransition）；
     *  关 = 返回直接淡出、无横移。持久化 + 实际接导航过渡。 */
    var horizontalBack by mutableStateOf(prefs.getBoolean("horizontal_back", true))
        private set
    /** 界面缩放（0.85..1.15）：真实作用于全局 Density（dp 与字号一起缩放），
     *  在 MuseThemeProvider 里包一层 LocalDensity。 */
    var uiScale by mutableFloatStateOf(prefs.getFloat("ui_scale", 1f).coerceIn(UI_SCALE_MIN, UI_SCALE_MAX))
        private set

    // ── v7.0 SukiSU Ultra 主题设置（全部真实生效 + 持久化，禁止假开关）──
    /** 首页状态卡背景图文件名（app files/appearance/ 下；空=未设置）。 */
    var homeStatusCardImage by mutableStateOf(prefs.getString("home_status_card_image", null) ?: "")
        private set
    /** 状态卡贴纸（最多 5 个，每项一句文案）。 */
    var homeStatusStickers by mutableStateOf(
        runCatching { decodeStringList(prefs.getString("home_status_stickers", "[]") ?: "[]") }
            .getOrDefault(emptyList()),
    )
        private set
    /** 界面文本自定义（key=默认文案，value=替换文案；命中即替换）。 */
    var homeTextOverrides by mutableStateOf(
        runCatching { decodeStringMap(prefs.getString("home_text_overrides", "{}") ?: "{}") }
            .getOrDefault(emptyMap()),
    )
        private set
    /** 背景来源：flow=流光（默认）/ system=系统壁纸 / custom=自定义图片。 */
    var bgSource by mutableStateOf(prefs.getString("bg_source", if (prefs.getBoolean("wallpaper_bars", false)) "system" else "flow") ?: "flow")
        private set
    /** 背景使用系统桌面壁纸开关（真实显示 WallpaperManager 桌面壁纸）。 */
    var wallpaperBars by mutableStateOf(prefs.getBoolean("wallpaper_bars", false))
        private set
    /** 从背景图取色开关（取壁纸主色生成配色，覆盖强调色来源）。 */
    var wallpaperColors by mutableStateOf(prefs.getBoolean("wallpaper_colors", false))
        private set
    /** 卡片不透明度 0.1..1.0（截图 60%）：真实作用于全部 MuseCard 填充。 */
    var cardOpacity by mutableFloatStateOf(
        prefs.getFloat("card_opacity", CARD_OPACITY_DEFAULT).coerceIn(CARD_OPACITY_MIN, CARD_OPACITY_MAX),
    )
        private set
    /** 背景模糊 0..1（截图 30%）：真实 blur 背景图层（v70BgBlurRadius）。 */
    var bgBlur by mutableFloatStateOf(prefs.getFloat("bg_blur", BG_BLUR_DEFAULT).coerceIn(0f, 1f))
        private set
    /** 背景遮罩 -1..1（截图 -33%）：负=更亮白遮罩，正=更暗黑遮罩（v70BgScrimAlpha）。 */
    var bgScrim by mutableFloatStateOf(prefs.getFloat("bg_scrim", BG_SCRIM_DEFAULT).coerceIn(-1f, 1f))
        private set
    /** 启用导航栏和底栏模糊效果开关（独立于 hazeBars：管导航栏区域模糊）。 */
    var navBarBlur by mutableStateOf(prefs.getBoolean("nav_bar_blur", true))
        private set
    /** 页面切换手势（边缘触发横滑切换页面）开关。 */
    var pageSwipe by mutableStateOf(prefs.getBoolean("page_swipe", true))
        private set
    /** 显示完整状态开关（关闭=首页状态卡只显示简短一行）。 */
    var showFullStatus by mutableStateOf(prefs.getBoolean("show_full_status", true))
        private set
    /** 隐藏主页警告开关（隐藏隧道断连等警告横幅）。 */
    var hideHomeWarnings by mutableStateOf(prefs.getBoolean("hide_home_warnings", false))
        private set
    /** 模块描述最大行数 1..10（截图 4 行）。 */
    var moduleDescLines by mutableIntStateOf(
        moduleDescMaxLines(prefs.getInt("module_desc_lines", MODULE_DESC_MAX_LINES_DEFAULT)),
    )
        private set

    // ── v7.1 通知快捷回复（Muse 回消息弹通知，通知栏可直接回复 + 气泡）──
    /** 快捷回复通知开关：开 = Muse 回消息时弹「带快捷回复动作」的通知；
     *  关 = 回到 v6.x 普通通知（仍提醒、不能直接在通知栏回话）。 */
    var notifyShortReplies by mutableStateOf(prefs.getBoolean("notify_short_replies", true))
        private set
    /** Muse 气泡开关：开 = 允许系统把该会话通知升级为气泡（Bubbles，Android 11+，
     *  用户还需在系统通知设置里允许「气泡」）；关 = 不挂 BubbleMetadata。 */
    var museBubbles by mutableStateOf(prefs.getBoolean("muse_bubbles", true))
        private set

    /** 导航栏悬停开关（截图「导航栏悬停」）。 */
    var navBarHover by mutableStateOf(prefs.getBoolean("nav_bar_hover", false))
        private set

    // ── v7.1.1 顶部 Muse在线状态栏 = 巨大悬浮玻璃胶囊（iPhone Dock 底栏风格）──
    /** 顶栏胶囊风格开关：开 = 顶栏从「通屏玻璃条」改为悬浮大胶囊（左右
     *  悬浮边距 + 大圆角 + 胶囊内 statusBarsPadding，状态栏区域仍由底下
     *  [MuseStatusBarBlurBar] 真实高斯模糊垫底，类 iPhone Dock 底栏的
     *  悬浮玻璃质感）；关 = 回退 v6.3/v7.0 通屏玻璃条口径。真实影响
     *  MinimalChatTopBar / MuseTopBar 的几何（dockTopBarGeometry 纯函数）。 */
    var dockStyleTopBar by mutableStateOf(prefs.getBoolean("dock_style_top_bar", true))
        private set

    // ── v7.0 小任务8：首页定制（应用图标 / 状态卡背景图；其余字段任务2已建）──
    /** 应用图标选择（default=主入口 / alt=备选 alias「星空」）。真实切换：
     *  [updateHomeAppIcon] → PackageManager setComponentEnabledSetting
     *  （MainActivity 主入口与 .HomeIconAlt alias 恰好一开一关），同时
     *  持久化到 prefs（重启后保持 + 设置页选中态真实反映）。 */
    var homeAppIcon by mutableStateOf(
        runCatching { HomeAppIcon.valueOf(prefs.getString("home_app_icon", null) ?: "") }
            .getOrDefault(HomeAppIcon.DEFAULT),
    )
        private set
    /** 状态卡背景图候选（settingsHomeImageCandidates 读取，见文件侧辅助）。 */
    var homeStatusCardImages: List<String> = emptyList()
        private set

    /** v7.0 启用 Monet 颜色开关（截图口径）：随/开/关。 */
    var monetMode by mutableStateOf(
        runCatching { MonetMode.valueOf(prefs.getString("monet_mode", null) ?: "") }
            .getOrDefault(MonetMode.FOLLOW),
    )
        private set

    fun updateNavBarHover(enabled: Boolean) {
        navBarHover = enabled
        prefs.edit().putBoolean("nav_bar_hover", enabled).apply()
    }

    /** v7.1.1 顶部悬浮胶囊开关（真实影响顶栏几何，持久化）。 */
    fun updateDockStyleTopBar(enabled: Boolean) {
        dockStyleTopBar = enabled
        prefs.edit().putBoolean("dock_style_top_bar", enabled).apply()
    }

    fun updateMonetMode(mode: MonetMode) {
        monetMode = mode
        prefs.edit().putString("monet_mode", mode.name).apply()
    }

    // ── v7.0 小任务8：首页定制更新方法（真实生效 + 持久化）────────────

    /** 应用图标切换（真实生效）：① prefs 持久化；② PackageManager
     *  setComponentEnabledSetting 恰好启用一个 LAUNCHER 入口——
     *  DEFAULT → 启用 MainActivity、禁用 .HomeIconAlt alias；
     *  ALT → 反之。桌面启动器收到组件变化广播后更换显示的图标/名称；
     *  主入口组件始终存在（只在开/关间切换），App 不会从桌面消失。
     *  切换成功后清启动器缓存不可靠（各 ROM 行为不一），报告如实标注
     *  「待真机验收：桌面图标刷新可能需重启启动器」。
     *  切换失败（runCatching）只落 prefs、状态回到失败前选择，不冒充成功。 */
    fun updateHomeAppIcon(context: Context, selection: HomeAppIcon) {
        val (mainOn, altOn) = homeAppIconComponents(selection)
        val pm = context.packageManager
        val pkg = context.packageName
        val main = android.content.ComponentName(pkg, HOME_ICON_MAIN_COMPONENT)
        val alt = android.content.ComponentName(pkg, HOME_ICON_ALT_COMPONENT)
        val ok = runCatching {
            pm.setComponentEnabledSetting(
                main,
                if (mainOn) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
            pm.setComponentEnabledSetting(
                alt,
                if (altOn) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                android.content.pm.PackageManager.DONT_KILL_APP,
            )
            // 真实核对：读回启用状态，与目标一致才算切换成功。
            pm.getComponentEnabledSetting(main) ==
                (if (mainOn) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED) &&
                pm.getComponentEnabledSetting(alt) ==
                (if (altOn) android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED)
        }.getOrDefault(false)
        if (!ok) return // 不落 prefs、不冒充成功（设置页选中态保持原选择）。
        homeAppIcon = selection
        prefs.edit().putString("home_app_icon", selection.name).apply()
    }

    /** 刷新状态卡背景图候选（appearance 目录实读；HomeUi/设置页展示用）。 */
    fun refreshHomeStatusCardImages() {
        homeStatusCardImages = settingsContext?.let { settingsHomeImageCandidates(it) } ?: emptyList()
    }

    /** 保存一张状态卡背景图（bytes 来自系统图片选择器）：私有目录
     *  files/appearance/ 下落盘（最长边降采样到 [HOME_STATUS_CARD_IMAGE_MAX_DIM]，
     *  JPEG 85，避免大图内存问题），成功后 updateHomeStatusCardImage 持久化文件名。
     *  无网络、不上传（bytes 只写本机私有目录）。 */
    fun saveHomeStatusCardImage(bytes: ByteArray) {
        val context = settingsContext ?: return
        val name = runCatching {
            val dir = java.io.File(context.filesDir, "appearance").apply { mkdirs() }
            // 同名覆盖旧图（同一张卡只保留一张生效图；旧文件被覆盖前先删，
            // 避免半写文件）。
            val target = java.io.File(dir, "status_card_${System.currentTimeMillis()}.jpg")
            val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: return
            val w = bitmap.width
            val h = bitmap.height
            val maxDim = HOME_STATUS_CARD_IMAGE_MAX_DIM
            val scaled = if (w > maxDim || h > maxDim) {
                val scale = maxDim.toFloat() / maxOf(w, h)
                android.graphics.Bitmap.createScaledBitmap(
                    bitmap,
                    (w * scale).toInt().coerceAtLeast(1),
                    (h * scale).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                bitmap
            }
            java.io.FileOutputStream(target).use { out ->
                scaled.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out)
            }
            if (scaled !== bitmap) bitmap.recycle()
            target.name
        }.getOrNull() ?: return
        updateHomeStatusCardImage(name)
        refreshHomeStatusCardImages()
    }

    /** 清除状态卡背景图（恢复默认：prefs 清空 + 私有目录文件删除 + 列表刷新）。 */
    fun clearHomeStatusCardImage() {
        val name = homeStatusCardImage
        updateHomeStatusCardImage("")
        settingsContext?.let { ctx ->
            runCatching {
                java.io.File(java.io.File(ctx.filesDir, "appearance"), name).delete()
            }
        }
        refreshHomeStatusCardImages()
    }

    fun updateHomeStatusCardImage(name: String) {
        homeStatusCardImage = name.trim()
        prefs.edit().putString("home_status_card_image", homeStatusCardImage).apply()
    }

    /** 贴纸更新：单条文案走 [normalizeHomeSticker]（trim+截断），上限
     *  [HOME_STATUS_STICKER_MAX] 钳制（超限明确丢弃尾部），持久化。 */
    fun updateHomeStatusStickers(list: List<String>) {
        homeStatusStickers = list.map { normalizeHomeSticker(it) }
            .filter { it.isNotBlank() }
            .take(HOME_STATUS_STICKER_MAX)
        prefs.edit().putString("home_status_stickers", encodeStringList(homeStatusStickers)).apply()
    }

    fun updateHomeTextOverrides(map: Map<String, String>) {
        homeTextOverrides = map.filterKeys { it.isNotBlank() }.mapValues { it.value.trim() }
        prefs.edit().putString("home_text_overrides", encodeStringMap(homeTextOverrides)).apply()
    }

    fun updateShowFullStatus(enabled: Boolean) {
        showFullStatus = enabled
        prefs.edit().putBoolean("show_full_status", enabled).apply()
    }

    fun updateHideHomeWarnings(enabled: Boolean) {
        hideHomeWarnings = enabled
        prefs.edit().putBoolean("hide_home_warnings", enabled).apply()
    }

    /** v7.1 通知快捷回复开关（真实生效点 = MuseNotifier.showReplyNotification）。 */
    fun updateNotifyShortReplies(enabled: Boolean) {
        notifyShortReplies = enabled
        prefs.edit().putBoolean("notify_short_replies", enabled).apply()
    }

    /** v7.1 Muse 气泡开关（真实生效点 = MuseNotifier.showReplyNotification 的
     *  BubbleMetadata；系统侧还需「允许气泡」权限，见 V71-NOTIFY-REPORT.md）。 */
    fun updateMuseBubbles(enabled: Boolean) {
        museBubbles = enabled
        prefs.edit().putBoolean("muse_bubbles", enabled).apply()
    }

    fun updateWallpaperBars(enabled: Boolean) {
        wallpaperBars = enabled
        prefs.edit().putBoolean("wallpaper_bars", enabled).apply()
    }

    /** 背景来源三选一：flow（流光）/ system（系统壁纸）/ custom（自定义图片）。
     *  同步 wallpaper_bars 布尔值兼容既有主题包/设置读取口径。 */
    fun updateBgSource(v: String) {
        bgSource = v
        prefs.edit().putString("bg_source", v).putBoolean("wallpaper_bars", v == "system").apply()
        wallpaperBars = (v == "system")
    }

    fun updateWallpaperColors(enabled: Boolean) {
        wallpaperColors = enabled
        prefs.edit().putBoolean("wallpaper_colors", enabled).apply()
    }

    fun updateCardOpacity(value: Float) {
        cardOpacity = value.coerceIn(CARD_OPACITY_MIN, CARD_OPACITY_MAX)
        prefs.edit().putFloat("card_opacity", cardOpacity).apply()
    }

    fun updateBgBlur(value: Float) {
        bgBlur = value.coerceIn(0f, 1f)
        prefs.edit().putFloat("bg_blur", bgBlur).apply()
    }

    fun updateBgScrim(value: Float) {
        bgScrim = value.coerceIn(-1f, 1f)
        prefs.edit().putFloat("bg_scrim", bgScrim).apply()
    }

    fun updateNavBarBlur(enabled: Boolean) {
        navBarBlur = enabled
        prefs.edit().putBoolean("nav_bar_blur", enabled).apply()
    }

    fun updatePageSwipe(enabled: Boolean) {
        pageSwipe = enabled
        prefs.edit().putBoolean("page_swipe", enabled).apply()
    }

    fun updateModuleDescLines(value: Int) {
        moduleDescLines = moduleDescMaxLines(value)
        prefs.edit().putInt("module_desc_lines", moduleDescLines).apply()
    }

    /** 文案替换：统一走 [resolveCustomText] 纯函数口径（空覆盖/超长/等于
     *  默认值都回退默认文案，可单测）。 */
    fun customText(default: String): String = resolveCustomText(default, homeTextOverrides[default])

    /** 应用一份已校验的主题包（真实改状态并持久化；null 字段跳过）。 */
    fun applyThemePackage(pkg: MuseThemePackage) {
        check(validateThemePackage(pkg)) { "invalid theme package" }
        pkg.theme?.let { runCatching { updateTheme(MuseThemeId.valueOf(it)) } }
        pkg.themeMode?.let { runCatching { updateThemeMode(ThemeMode.valueOf(it)) } }
        pkg.uiStyle?.let { runCatching { updateUiStyle(UiStyleMode.valueOf(it)) } }
        pkg.monetMode?.let { runCatching { updateMonetMode(MonetMode.valueOf(it)) } }
        pkg.navBarHover?.let { updateNavBarHover(it) }
        pkg.hazeBars?.let { updateHazeBars(it) }
        pkg.floatBottomBar?.let { updateFloatBottomBar(it) }
        pkg.liquidGlass?.let { updateLiquidGlass(it) }
        pkg.predictiveBack?.let { updatePredictiveBack(it) }
        pkg.horizontalBack?.let { updateHorizontalBack(it) }
        pkg.pageSwipe?.let { updatePageSwipe(it) }
        pkg.navBarBlur?.let { updateNavBarBlur(it) }
        pkg.wallpaperBars?.let { updateWallpaperBars(it) }
        pkg.wallpaperColors?.let { updateWallpaperColors(it) }
        pkg.cardOpacity?.let { updateCardOpacity(it) }
        pkg.bgBlur?.let { updateBgBlur(it) }
        pkg.bgScrim?.let { updateBgScrim(it) }
        pkg.uiScale?.let { updateUiScale(it) }
        pkg.cornerRadius?.let { updateCornerRadius(it) }
        pkg.blur?.let { updateBlur(it) }
        pkg.accentArgb?.let { updateAccent(if (it == 0) null else Color(it)) }
        pkg.moduleDescLines?.let { updateModuleDescLines(it) }
        pkg.homeStatusCardImage?.let { updateHomeStatusCardImage(it) }
        pkg.homeStatusStickers?.let { updateHomeStatusStickers(it) }
        pkg.homeTextOverrides?.let { updateHomeTextOverrides(it) }
    }

    /** 恢复默认外观（保留主题/开关选择，数值项回 v7.0 默认）。 */
    fun resetAppearance() {
        updateCardOpacity(CARD_OPACITY_DEFAULT)
        updateBgBlur(BG_BLUR_DEFAULT)
        updateBgScrim(BG_SCRIM_DEFAULT)
        updateUiScale(UI_SCALE_DEFAULT)
        updateCornerRadius(-1f)
        updateBlur(0.6f)
        updateAccent(null)
        updateWallpaperBars(false)
        updateWallpaperColors(false)
        updateNavBarBlur(true)
        updatePageSwipe(true)
        updateHomeStatusCardImage("")
        updateHomeStatusStickers(emptyList())
        updateHomeTextOverrides(emptyMap())
        updateModuleDescLines(MODULE_DESC_MAX_LINES_DEFAULT)
        updateShowFullStatus(true)
        updateHideHomeWarnings(false)
    }

    /** 清除全部外观（连主题与开关也回默认）。 */
    fun clearAllAppearance() {
        resetAppearance()
        updateTheme(MuseThemeId.LIQUID_GLASS)
        updateThemeMode(ThemeMode.SYSTEM)
        updateMonetMode(MonetMode.FOLLOW)
        updateUiStyle(UiStyleMode.MIUIX)
        updateNavBarHover(false)
        updateHazeBars(true)
        updateFloatBottomBar(true)
        updateLiquidGlass(true)
        updatePredictiveBack(true)
        updateHorizontalBack(true)
    }

    fun updateUiStyle(mode: UiStyleMode) {
        uiStyle = mode
        prefs.edit().putString("ui_style", mode.name).apply()
    }

    fun updateHazeBars(enabled: Boolean) {
        hazeBars = enabled
        prefs.edit().putBoolean("haze_bars", enabled).apply()
    }

    fun updateFloatBottomBar(enabled: Boolean) {
        floatBottomBar = enabled
        prefs.edit().putBoolean("float_bottom_bar", enabled).apply()
    }

    fun updateLiquidGlass(enabled: Boolean) {
        liquidGlass = enabled
        prefs.edit().putBoolean("liquid_glass", enabled).apply()
    }

    fun updatePredictiveBack(enabled: Boolean) {
        predictiveBack = enabled
        prefs.edit().putBoolean("predictive_back", enabled).apply()
    }

    fun updateHorizontalBack(enabled: Boolean) {
        horizontalBack = enabled
        prefs.edit().putBoolean("horizontal_back", enabled).apply()
    }

    fun updateUiScale(value: Float) {
        uiScale = value.coerceIn(UI_SCALE_MIN, UI_SCALE_MAX)
        prefs.edit().putFloat("ui_scale", uiScale).apply()
    }

    fun updateThemeMode(mode: ThemeMode) {
        themeMode = mode
        prefs.edit().putString("theme_mode", mode.name).apply()
    }

    /** 聊天顶栏快速切换：跟随系统 → 浅色 → 深色 → 跟随系统。 */
    fun cycleThemeMode() {
        updateThemeMode(
            when (themeMode) {
                ThemeMode.SYSTEM -> ThemeMode.LIGHT
                ThemeMode.LIGHT -> ThemeMode.DARK
                ThemeMode.DARK -> ThemeMode.SYSTEM
            },
        )
    }

    fun updateTheme(id: MuseThemeId) {
        themeId = id
        prefs.edit().putString("theme", id.name).apply()
    }

    fun updateCornerRadius(value: Float) {
        cornerRadius = value.coerceIn(8f, 40f)
        prefs.edit().putFloat("radius", cornerRadius).apply()
    }

    fun updateBlur(value: Float) {
        blur = value.coerceIn(0f, 1f)
        prefs.edit().putFloat("blur", blur).apply()
    }

    fun updateAccent(color: Color?) {
        accentArgb = color?.toArgb() ?: 0
        prefs.edit().putInt("accent", accentArgb).apply()
    }

    /** v7.0 小任务8：宿主 Context（文件存取/PackageManager 用；Context
     *  次构造注入，prefs 主构造（单测）为 null——文件/图标操作是纯
     *  Android 能力，单测只钉纯函数口径）。 */
    internal var settingsContext: Context? = null

    companion object {
        /** 状态卡背景图进程内缓存（单份降采样小图；app 与预览共用同一路径，
         *  无逐帧重算）。key=文件名+文件 lastModified（文件被覆盖时自动刷新）。 */
        internal var statusCardBitmapCache: Pair<String, android.graphics.Bitmap?>? = null
    }
}

/** 状态卡背景图所在私有目录（app files/appearance/，只存本机、不上传）。 */
fun settingsHomeImageDir(context: Context): java.io.File =
    java.io.File(context.filesDir, "appearance").apply { mkdirs() }

/** 状态卡背景图候选列表（实读 appearance 目录的 jpg/png 文件名，旧的在前）。 */
fun settingsHomeImageCandidates(context: Context): List<String> =
    runCatching {
        settingsHomeImageDir(context)
            .listFiles { f -> f.isFile && (f.name.endsWith(".jpg") || f.name.endsWith(".png")) }
            ?.sortedBy { it.lastModified() }
            ?.map { it.name }
            .orEmpty()
    }.getOrDefault(emptyList())

/** 读状态卡背景图（降采样 ≤[HOME_STATUS_CARD_IMAGE_MAX_DIM]，软件 ARGB_8888；
 *  进程内单份缓存：app 状态卡与设置页预览共用同一路径同一实例，文件被覆盖
 *  时按 lastModified 自动刷新）。失败/文件不存在 = null（调用方回退无图，
 *  不造假）。 */
fun statusCardImageBitmap(context: Context, name: String): android.graphics.Bitmap? {
    if (name.isBlank() || !isSafeStatusCardImageName(name)) return null
    val file = java.io.File(settingsHomeImageDir(context), name)
    if (!file.isFile) return null
    val stamp = runCatching { file.lastModified() }.getOrDefault(0L)
    val key = "$name@$stamp"
    ThemeSettings.statusCardBitmapCache?.let { (cachedKey, bmp) ->
        if (cachedKey == key && bmp != null) return bmp
    }
    val bmp = runCatching {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        var maxSide = maxOf(bounds.outWidth, bounds.outHeight)
        while (maxSide / (sample * 2) >= HOME_STATUS_CARD_IMAGE_MAX_DIM / 2) sample *= 2
        val opts = android.graphics.BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
        }
        android.graphics.BitmapFactory.decodeFile(file.absolutePath, opts)
            ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
    }.getOrNull()
    ThemeSettings.statusCardBitmapCache = key to bmp
    return bmp
}

data class MuseAppearance(
    val palette: MusePalette,
    val radiusDp: Float,
    val blur: Float,
    val settings: ThemeSettings,
) {
    /**
     * v6.4 L3（抽屉/对话框）不透明表面：深色用暗色提升层，浅色用 palette.card。
     * 单点派生，抽屉与对话框只读这一个值，不允许各算一套（浅/深切换不留旧色块）。
     */
    val elevatedSurface: Color
        // v7.1.2: L3 panel/dialog surface is translucent glass (alpha 0.85),
        // never opaque solid white/black.
        get() = (if (palette.dark) Color.White else palette.card).copy(alpha = if (palette.dark) 0.14f else 0.55f)
}

val LocalMuseAppearance = staticCompositionLocalOf<MuseAppearance> {
    error("MuseAppearance not provided")
}

@Composable
fun rememberThemeSettings(): ThemeSettings {
    val context = LocalContext.current
    return remember { ThemeSettings(context.applicationContext) }
}

/** v7.0 壁纸位图显示用最长边（降采样上限，约束 blur/绘制的每帧开销）。 */
const val V70_WALLPAPER_BITMAP_MAX_DIM = 1440
/** v7.0 壁纸取色分析位图边长（量化聚类只需极小图）。 */
const val V70_WALLPAPER_ANALYSIS_DIM = 48

/**
 * v7.0 小任务7：系统壁纸位图缓存（进程内单例，背景层与预览图共用）。
 * · 缓存键 =「壁纸读取成功与否 + 降采样尺寸」，同键直接复用已解码位图；
 *   [invalidate] 置空后下一次读取重新走 WallpaperManager（失效重读）。
 * · v7.0.9 授权刷新修复：invalidate() 是普通对象字段，单独清缓存不会触发
 *   Compose 重组（权限授权回调只调 invalidate() 时，rememberSystemWallpaperBitmap
 *   的 remember 键不变 → 不重读，开关开了仍停渐变/旧 null）。现在 invalidate()
 *   同时递增可观察状态 [tick]（mutableIntStateOf），[rememberSystemWallpaperBitmap]
 *   的 remember 依赖 tick：授权回调/广播/回调/重试任一 invalidate 都会驱动重组重读。
 * · 失效触发：MuseThemeProvider 里注册的壁纸变更监听（见
 *   [rememberSystemWallpaperBitmap]，ACTION_WALLPAPER_CHANGED 广播 +
 *   WallpaperManager.FLAG_SYSTEM 的 wallpaperColors 回调，API 33+ 全可用）；
 *   以及权限授权回调 onGranted → [invalidate]（tick 变化驱动重读）。
 *   不是高频轮询，无对外连接。
 */
object MuseWallpaperCache {
    /** v7.0.9：可观察失效计数（Compose 状态）。任何 [invalidate] +1；读取方
     *  remember 依赖它即可在授权/壁纸变化后重组重读。 */
    var tick by mutableIntStateOf(0)
        private set

    @Volatile
    var cached: androidx.compose.ui.graphics.ImageBitmap? = null
        private set
    @Volatile
    var cachedMaxDim: Int = 0
        private set

    /** 壁纸变更/权限授权后置空缓存并 bump [tick]（触发 Compose 重组重读）。 */
    fun invalidate() {
        cached = null
        cachedMaxDim = 0
        tick += 1
    }

    fun load(context: Context, enabled: Boolean): androidx.compose.ui.graphics.ImageBitmap? {
        if (!enabled) return null
        cached?.let { return it }
        // v7.0.5 壁纸权限读取修复（截图问题3）：AOSP 系统服务读取路径
        // （getWallpaperFile → WallpaperManagerService.openFile，shell uid
        // 2000 或 system uid 才放行；普通 App uid=10xxx 直接 SecurityException）。
        // 该路径不吃 READ_EXTERNAL_STORAGE 授权（授权照旧 null → 开关开了
        // 却一直渐变），也不吃 setWallpaper 展示 wallpaper（那是自设壁纸，
        // 与系统桌面壁纸不是同一张）。真机路径 = 特权读取（service.sh 起
        // shell 0 重定向用户侧直读，bin/droidbridge WallpaperCommands 执行，
        // readWallpaperBitmap()，JVM 可单测的判定 + 解码纯函数都在），
        // 失败时回退本进程路径兜底（ROM 开放非 shell uid 时才非空）。
        val bitmap = runCatching { loadWallpaperBitmapPrivileged(context) }
            .getOrNull()
            ?: runCatching { loadWallpaperBitmapInProcess(context) }
            .getOrNull()
            ?: return null
        // 统一降采样 + 复制成软件位图（硬件位图 HW config 不能 getPixels 取色）。
        val maxDim = maxOf(bitmap.width, bitmap.height)
        val scaled = if (maxDim > V70_WALLPAPER_BITMAP_MAX_DIM) {
            val f = V70_WALLPAPER_BITMAP_MAX_DIM.toFloat() / maxDim
            android.graphics.Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * f).toInt().coerceAtLeast(1),
                (bitmap.height * f).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            bitmap
        }
        return scaled.copy(android.graphics.Bitmap.Config.ARGB_8888, false)?.asImageBitmap()?.also {
            cached = it
            cachedMaxDim = maxDim
        }
    }

    /**
     * v7.0.5 真机特权读取路径（用户侧直读，无弹窗、无 shell 授权依赖）：
     * service.sh 起 shell 0 重定向（live redirect 的 fixture 目录，与 droidbridge
     * config/config.json 的 service-redirected-fixture 通道同一套机制），用户侧
     * 直读 fixture 即拿到 bin/droidbridge（运行于 shell uid 2000，AOSP 放行
     * getWallpaperFile/peekDrawable）输出。判定走 canUseShellUidWallpaperPath
     * 纯函数（fixture 直读存在 = 通道在），解码走 wallpaperBitmapFromJpegBytes
     * 纯函数（单测钉住 JPEG 解码 + 失败返回 null 口径）。fixture 通道不在
     * （普通 App 安装、无 root/service.sh）→ 返回 null，走本进程兜底。
     */
    private fun loadWallpaperBitmapPrivileged(context: Context): android.graphics.Bitmap? {
        if (!canUseShellUidWallpaperPath(context)) return null
        val jpeg = readWallpaperRedirectedFixtureBytes(context) ?: return null
        return wallpaperBitmapFromJpegBytes(jpeg)
    }

    /**
     * v7.0.5 本进程兜底读取路径：仅当 ROM 对非 shell uid 也放行壁纸读取时
     * 才返回位图（peekDrawable/getDrawable）。AOSP 原生口径下普通 App uid
     * 直接 SecurityException → runCatching 吞掉返回 null（不假图冒充，
     * 如实回退渐变），真机权限修复由 loadWallpaperBitmapPrivileged 承担。
     */
    private fun loadWallpaperBitmapInProcess(context: Context): android.graphics.Bitmap? {
        android.util.Log.i(
            "MuseWallpaper",
            "inProcess: enter sdk=${android.os.Build.VERSION.SDK_INT}",
        )
        val wm = runCatching { WallpaperManager.getInstance(context) }.getOrElse { t ->
            android.util.Log.w(
                "MuseWallpaper",
                "inProcess: getInstance error ${t.javaClass.simpleName}: ${t.message}",
            )
            return null
        }
        val peek = try {
            wm.peekDrawable()
        } catch (t: Throwable) {
            android.util.Log.w(
                "MuseWallpaper",
                "inProcess: peekDrawable error ${t.javaClass.simpleName}: ${t.message}",
            )
            null
        }
        val drawable = peek ?: runCatching { wm.drawable }.getOrElse { t ->
            android.util.Log.w(
                "MuseWallpaper",
                "inProcess: drawable error ${t.javaClass.simpleName}: ${t.message}",
            )
            null
        }
        if (drawable == null) {
            android.util.Log.i(
                "MuseWallpaper",
                "inProcess: result null (peekDrawable=null drawable=null)",
            )
            return null
        }
        val bmp = runCatching {
            when (drawable) {
                is android.graphics.drawable.BitmapDrawable -> drawable.bitmap
                else -> {
                    val w = drawable.intrinsicWidth.coerceAtLeast(1)
                    val h = drawable.intrinsicHeight.coerceAtLeast(1)
                    val b = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
                    drawable.setBounds(0, 0, w, h)
                    drawable.draw(android.graphics.Canvas(b))
                    b
                }
            }
        }.getOrElse { t ->
            android.util.Log.w(
                "MuseWallpaper",
                "inProcess: decode error ${t.javaClass.simpleName}: ${t.message}",
            )
            return null
        }
        if (bmp == null) {
            android.util.Log.i(
                "MuseWallpaper",
                "inProcess: result null (drawable=${drawable.javaClass.simpleName} bitmap=null)",
            )
            return null
        }
        android.util.Log.i(
            "MuseWallpaper",
            "inProcess: result ${bmp.width}x${bmp.height} from ${drawable.javaClass.simpleName} (peek=${if (peek != null) "hit" else "null"})",
        )
        return bmp
    }
}

/** v7.0.5 壁纸特权读取：bin/droidbridge 输出的 JPEG 头（FFD8FF）。 */
internal val WALLPAPER_JPEG_MAGIC: IntArray = intArrayOf(0xFF, 0xD8, 0xFF)

/**
 * v7.0.5 壁纸 JPEG 字节解码（纯函数，JVM 可单测）：bin/droidbridge
 * （shell uid 2000，AOSP 放行 getWallpaperFile）base64 输出 → Bitmap。
 * 非 JPEG（头部不匹配/空/异常）返回 null，不抛异常——调用方如实回退
 * 渐变（不假图冒充）。
 */
fun wallpaperBitmapFromJpegBytes(bytes: ByteArray?): android.graphics.Bitmap? {
    if (bytes == null || bytes.size < 4) return null
    if (bytes[0].toInt() and 0xFF != WALLPAPER_JPEG_MAGIC[0] ||
        bytes[1].toInt() and 0xFF != WALLPAPER_JPEG_MAGIC[1] ||
        bytes[2].toInt() and 0xFF != WALLPAPER_JPEG_MAGIC[2]
    ) return null
    return runCatching {
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()
}

/**
 * v7.0.5 壁纸特权读取通道判定（纯函数，JVM 可单测）：shell-uid 直读通道
 * 由 service.sh 起（live redirect 的 fixture 目录，模块 service.sh 通道，
 * 与 droidbridge config/config.json 的 service-redirected-fixture 机制同一
 * 套）——fixture 直读路径存在 = 通道在 = canUse。普通 App 安装（无模块/
 * service.sh）fixture 不存在 → false，走本进程兜底（AOSP 原生口径下如实
 * 渐变）。fixture 存在性参数化（List），不碰 android OS API，JVM 可跑。
 */
fun canUseShellUidWallpaperPath(redirectedFixturePaths: List<Boolean>): Boolean =
    redirectedFixturePaths.isNotEmpty() && redirectedFixturePaths.all { it }

/** Compose 侧便捷重载：读 bin/droidbridge fixture 目录存在性。 */
fun canUseShellUidWallpaperPath(context: Context): Boolean =
    canUseShellUidWallpaperPath(
        listOf(
            runCatching {
                java.io.File(
                    context.filesDir.parentFile,
                    "fixture/service-redirected",
                ).isDirectory
            }.getOrDefault(false),
        ),
    )

/**
 * v7.0.5 读取 bin/droidbridge 输出的壁纸 JPEG（base64 单行文件）：
 * shell 0 侧 `droidbridge wallpaper get` 的输出由 service.sh live redirect
 * 落在 fixture 目录；用户侧直读，无弹窗。文件不存在/损坏 → null（如实回退）。
 */
fun readWallpaperRedirectedFixtureBytes(context: Context): ByteArray? = runCatching {
    val f = java.io.File(context.filesDir.parentFile, "fixture/service-redirected/wallpaper.jpg.b64")
    if (!f.isFile) return null
    val text = f.readText().trim()
    if (text.isEmpty()) return null
    android.util.Base64.decode(text, android.util.Base64.DEFAULT)
}.getOrNull()

/**
 * v7.1.2 壁纸权限申请修复（纯函数，JVM 可单测）：App 读系统壁纸
 * （peekDrawable/getWallpaperColors）在部分 ROM（MIUI/HyperOS 等）被
 * 强制校验存储读权限，缺权限时 peekDrawable 抛 SecurityException 或返回
 * null——壁纸开关「开了却一直渐变」假失效。申请口径：
 * · Android < 33（minSdk 之下，防御性保留）：READ_EXTERNAL_STORAGE。
 * · Android 33–（含 33+）：无官方壁纸读权限（官方口径 App 读系统壁纸
 *   无需运行时权限），不需要弹申请 → false；ROM 私有校验兜底由 Manifest
 *   声明承担（READ_EXTERNAL_STORAGE maxSdkVersion=32 不覆盖 33+）。
 * 返回「需要弹运行时权限申请」，不是「已授予」。
 */
fun museWallpaperPermissionNeeded(sdkInt: Int = android.os.Build.VERSION.SDK_INT): Boolean = true // v7.0.8 HyperOS 33+ 也校验媒体权限，必须主动申请

/** v7.1.2 壁纸权限申请修复：快照是否已授予（纯函数，可单测）。
 *  与 [museWallpaperPermissionNeeded] 配对：需要申请的权限才检查授予态。 */
fun museWallpaperPermissionGranted(
    checkSelfPermission: (String) -> Int,
    permission: String = "android.permission.READ_EXTERNAL_STORAGE",
): Boolean = checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED

/**
 * v7.1.2 壁纸权限申请修复：设置页壁纸开关打开时申请存储读权限（部分 ROM
 * 强制校验，见 [museWallpaperPermissionNeeded]），拒绝/不申请也不假开——
 * 开关状态照常持久化（与既有开关同口径），但壁纸位图读取会如实回退 null
 * → 渐变背景（不假图冒充）；授权后 [MuseWallpaperCache.invalidate] 失效
 * 重读，背景与预览图立即出真壁纸。
 */
@Composable
fun rememberWallpaperPermissionRequest(onGranted: () -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { result -> if (result.values.any { it }) onGranted() }
    return {
        if (museWallpaperPermissionNeeded()) {
            runCatching {
                launcher.launch(
                    if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(
                        "android.permission.READ_MEDIA_IMAGES",
                        "android.permission.READ_MEDIA_VIDEO",
                    ) else arrayOf("android.permission.READ_EXTERNAL_STORAGE")
                )
            }
        }
    }
}

/**
 * v7.0 小任务4：系统桌面壁纸位图读取（共用路径——App 背景层与设置页预览图
 * 同一实现，不再两套）。v7.0 小任务7：真实走 [MuseWallpaperCache]（降采样
 * 缓存 + 系统壁纸变更失效重读），壁纸更换后 App 背景与预览图自动刷新。
 * 读不到或异常返回 null——调用方回退现有渐变背景，不假图冒充。
 */
@Composable
fun rememberSystemWallpaperBitmap(enabled: Boolean): androidx.compose.ui.graphics.ImageBitmap? {
    val context = LocalContext.current
    // v7.0 小任务7：壁纸变更监听（失效重读触发器）。ACTION_WALLPAPER_CHANGED
    // 是系统保护广播，接收不到时退路 = wallpaperColors 回调（FLAG_SYSTEM，
    // API 33+ 全可用，App minSdk=33），双保险；两条都拿不到时维持
    // remember(enabled) 的进程内缓存（冷启动必刷新），不高频轮询。
    // v7.0.9 授权刷新修复：读取 MuseWallpaperCache.tick 可观察状态——权限授权
    // 回调只调 MuseWallpaperCache.invalidate() 也会递增 tick 触发重组重读。
    val wallpaperInvalidations = MuseWallpaperCache.tick
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                MuseWallpaperCache.invalidate()
            }
        }
        val registered = runCatching {
            context.applicationContext.registerReceiver(receiver, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED))
        }.isSuccess
        val observer: WallpaperManager.OnColorsChangedListener? = if (android.os.Build.VERSION.SDK_INT >= 33) {
            val listener = object : WallpaperManager.OnColorsChangedListener {
                override fun onColorsChanged(colors: android.app.WallpaperColors?, which: Int) {
                    if (which and WallpaperManager.FLAG_SYSTEM != 0) {
                        MuseWallpaperCache.invalidate()
                    }
                }
            }
            runCatching { WallpaperManager.getInstance(context).addOnColorsChangedListener(listener, android.os.Handler(context.mainLooper)) }
                .getOrNull()
            listener
        } else {
            null
        }
        onDispose {
            runCatching { context.applicationContext.unregisterReceiver(receiver) }
            observer?.let { runCatching { WallpaperManager.getInstance(context).removeOnColorsChangedListener(it) } }
        }
    }
    val bitmap = remember(enabled, wallpaperInvalidations) {
        MuseWallpaperCache.load(context, enabled)
    }
    // v7.0.6：fixture 生产者 60s 轮询，开关打开时文件可能还没写好，
    // 空结果不能缓存到冷启动。enabled 且为空时有限重试（5 次×3s）。
    LaunchedEffect(enabled, bitmap == null) {
        if (enabled && bitmap == null) {
            repeat(5) {
                kotlinx.coroutines.delay(3000)
                MuseWallpaperCache.invalidate()
                if (MuseWallpaperCache.load(context, true) != null) return@LaunchedEffect
            }
        }
    }
    return bitmap
}

/** v7.0 壁纸取色结果：主色 + 副色。 */
data class V70WallpaperColors(val primary: Color, val secondary: Color)

/**
 * v7.0 小任务4：壁纸主色提取（纯函数，JVM 可单测；平台 Palette 的等效实现）：
 * RGB 每通道量化到 16 级计票，桶内取平均色；得分 = 色桶票数 × 饱和度权重 ×
 * 亮度惩罚（压掉近黑/近白），最高分为主色；与主色距离足够的最高分桶为副色，
 * 不够则副色=主色。空像素返回 null（调用方降级）。
 */
fun v70WallpaperColorsFromPixels(pixels: IntArray): V70WallpaperColors? {
    if (pixels.isEmpty()) return null
    class Bucket { var count = 0; var r = 0; var g = 0; var b = 0 }
    val buckets = HashMap<Int, Bucket>(256)
    pixels.forEach { p ->
        val r = (p shr 16) and 0xFF
        val g = (p shr 8) and 0xFF
        val b = p and 0xFF
        val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
        buckets.getOrPut(key) { Bucket() }.let {
            it.count++; it.r += r; it.g += g; it.b += b
        }
    }
    fun bucketScore(count: Int, r: Float, g: Float, b: Float): Float {
        val max = maxOf(r, g, b); val min = minOf(r, g, b)
        val sat = if (max <= 0f) 0f else (max - min) / max
        val lum = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
        val lumFactor = if (lum < 0.08f || lum > 0.92f) 0.15f else 1f
        return count * (0.3f + sat * 0.7f) * lumFactor
    }
    val scored = buckets.map { (key, bk) ->
        val n = bk.count.toFloat()
        val r = bk.r / n; val g = bk.g / n; val b = bk.b / n
        Triple(bucketScore(bk.count, r, g, b), Color(r.toInt(), g.toInt(), b.toInt()), bk.count)
    }.sortedByDescending { it.first }
    if (scored.isEmpty()) return null
    val primary = scored[0].second
    fun dist(a: Color, c: Color): Float {
        val dr = a.red - c.red; val dg = a.green - c.green; val db = a.blue - c.blue
        return kotlin.math.sqrt(dr * dr + dg * dg + db * db)
    }
    val secondary = scored.firstOrNull {
        it.second != primary && dist(primary, it.second) > 0.25f
    }?.second ?: primary
    return V70WallpaperColors(primary, secondary)
}

/** 从（软件 ARGB_8888）位图取像素做主色提取；异常/空图返回 null。 */
fun v70WallpaperColorsFromBitmap(bitmap: android.graphics.Bitmap): V70WallpaperColors? = runCatching {
    val w = bitmap.width.coerceAtMost(V70_WALLPAPER_ANALYSIS_DIM)
    val h = bitmap.height.coerceAtMost(V70_WALLPAPER_ANALYSIS_DIM)
    val small = if (bitmap.width <= w && bitmap.height <= h) bitmap
    else android.graphics.Bitmap.createScaledBitmap(bitmap, w.coerceAtLeast(1), h.coerceAtLeast(1), true)
    val px = IntArray(small.width * small.height)
    small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
    v70WallpaperColorsFromPixels(px)
}.getOrNull()

/** Resolves the effective palette: theme base + Monet/wallpaper extraction + accent override. */
@Composable
private fun resolvePalette(
    settings: ThemeSettings,
    themeId: MuseThemeId = settings.themeId,
    wallpaperExtract: V70WallpaperColors? = null,
): MusePalette {
    val context = LocalContext.current
    val base = basePalette(themeId)
    // v7.0 启用 Monet 颜色（随/开/关）：先判 Monet 是否生效（FOLLOW 只在
    // Monet 双主题生效，ON=任何主题都取色，OFF=任何主题都不取色），
    // 再走壁纸取色（独立开关，优先级更高）→ Monet 动态取色 → 主题原配色。
    val monetOn = monetResolvesDynamicColor(settings.monetMode, themeId)
    val resolved = remember(themeId, settings.wallpaperColors, settings.monetMode, wallpaperExtract) {
        when {
            // v7.0 小任务4「从背景图取色」开关：任何主题都从壁纸主色生成配色。
            // 取色真实走 [v70WallpaperColorsFromBitmap]（MuseThemeProvider 统一
            // 读壁纸并传入 wallpaperExtract；getWallpaperColors 只作失败降级——
            // 两者都是壁纸色，不造假）。优先级取舍：取色 > Monet（取色是用户
            // 对壁纸的明确意图）；自定义强调色最高（settings.accentArgb 兜底
            // 在函数末尾覆盖 accent，保持既有模型不变）。开关关=回主题原配色。
            settings.wallpaperColors -> {
                val wc = wallpaperExtract ?: runCatching {
                    WallpaperManager.getInstance(context)
                        .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.let { c ->
                            V70WallpaperColors(
                                Color(c.primaryColor.toArgb()),
                                c.secondaryColor?.let { Color(it.toArgb()) } ?: Color(c.primaryColor.toArgb()),
                            )
                        }
                }.getOrNull()
                if (wc == null) base else {
                    // 配色生成：强调色取壁纸主/副色；背景与卡片向主色调轻推
                    // 15%（既保留主题明暗气质，又能看出壁纸色随取色开关变化）。
                    fun tint(c: Color, toward: Color): Color = Color(
                        (c.red * 0.85f + toward.red * 0.15f),
                        (c.green * 0.85f + toward.green * 0.15f),
                        (c.blue * 0.85f + toward.blue * 0.15f),
                        c.alpha,
                    )
                    base.copy(
                        accent = wc.primary, accent2 = wc.secondary,
                        bgTop = tint(base.bgTop, wc.primary),
                        bgBottom = tint(base.bgBottom, wc.primary),
                        card = tint(base.card, wc.primary),
                        outline = tint(base.outline, wc.primary),
                    )
                }
            }
            // Wallpaper: accent trio from WallpaperColors; the bitmap itself is
            // drawn as ground in MuseThemeProvider (peekDrawable, may be null
            // without permission -> gradient fallback, never a fake claim).
            themeId == MuseThemeId.WALLPAPER -> runCatching {
                val colors = WallpaperManager.getInstance(context)
                    .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                if (colors == null) base else base.copy(
                    accent = Color(colors.primaryColor.toArgb()),
                    accent2 = colors.secondaryColor?.let { Color(it.toArgb()) } ?: base.accent2,
                )
            }.getOrDefault(base)
            else ->
                // Monet 动态取色（随/开）：随=只在 Monet 双主题生效；开=任何
                // 主题都从系统 Monet 取色（深浅跟随 base.dark）；关=保持主题原配色。
                if (monetOn) runCatching {
                    val scheme = if (base.dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                    base.copy(
                        bgTop = scheme.background, bgBottom = scheme.surfaceContainerLow,
                        card = if (base.dark) Color.White else scheme.surfaceContainerLowest,
                        cardAlpha = if (base.dark) DARK_CARD_ALPHA else LIGHT_CARD_ALPHA,
                        outline = if (base.dark) darkOutline() else lightOutline(),
                        text = scheme.onBackground, subText = scheme.onSurfaceVariant,
                        faint = scheme.outline, accent = scheme.primary, accent2 = scheme.secondary,
                    )
                }.getOrDefault(base)
                else base
        }
    }
    return if (settings.accentArgb != 0) resolved.copy(accent = Color(settings.accentArgb)) else resolved
}

/** Real system wallpaper bitmap for the wallpaper theme; null when unavailable. */
@Composable
private fun rememberWallpaperBitmap(enabled: Boolean): androidx.compose.ui.graphics.ImageBitmap? =
    // v7.0 小任务4：与设置页预览图共用 [rememberSystemWallpaperBitmap]（降采样
    // 缓存），不再各写一套 WallpaperManager 读取路径。
    rememberSystemWallpaperBitmap(enabled)

/**
 * Applies the selected Muse theme over the whole app: Material3 color scheme + shapes are
 * derived from the palette so ui-common screens follow too, and the gradient/blob ground is
 * painted behind everything.
 */
@Composable
fun MuseThemeProvider(settings: ThemeSettings, content: @Composable () -> Unit) {
    // 浅色/深色模式：SYSTEM 跟随系统深色，否则强制浅/深双生主题。
    // 选择的主题 id 本身不变（设置页仍显示用户选的主题），只换生效的 palette。
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val effectiveId = effectiveThemeId(settings.themeId, settings.themeMode, systemDark)
    val wallpaper = rememberWallpaperBitmap(
        effectiveId == MuseThemeId.WALLPAPER || settings.wallpaperBars || settings.wallpaperColors,
    )
    // 自定义背景图：filesDir/custom_wallpaper.jpg；读取/解码失败返回 null，
    // 地面层回退流光背景（不崩溃、不假图冒充）。
    val context = LocalContext.current
    // v7.1.1 任务D：remember key 加入 MuseWallpaperCache.tick——选图成功后
    // UI 调 invalidate() 递增 tick，即使 bgSource 已是 custom 也会重读新文件
    // （同名 custom_wallpaper.jpg 覆盖后立即生效，不必来回切换来源）。
    val customWallpaper = remember(settings.bgSource, MuseWallpaperCache.tick) {
        if (settings.bgSource == "custom") {
            runCatching {
                val file = java.io.File(context.filesDir, "custom_wallpaper.jpg")
                if (file.isFile) {
                    android.graphics.BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
                } else {
                    null
                }
            }.getOrNull()
        } else {
            null
        }
    }
    // v7.0 小任务4 壁纸取色：只取 App 实际显示的那张壁纸（[rememberSystemWallpaperBitmap]
    // 结果），提取一次；不随卡片不透明度/模糊/遮罩滑杆重算。
    val wallpaperExtract = remember(settings.wallpaperColors, wallpaper) {
        if (!settings.wallpaperColors || wallpaper == null) null
        else v70WallpaperColorsFromBitmap(
            wallpaper.asAndroidBitmap(),
        )
    }
    val palette = resolvePalette(settings, effectiveId, wallpaperExtract)
    val radius = if (settings.cornerRadius >= 0f) settings.cornerRadius else palette.defaultRadius
    val appearance = MuseAppearance(palette, radius, settings.blur, settings)
    val cardColor = palette.card.copy(alpha = palette.cardAlpha)
    // v7.1.2：M3 表面不再 compositeOver 合成不透明——surface/surfaceContainer*
    // 直接用半透明玻璃卡色（浅色 ~0.62 / 深色 ~0.68），对话框/抽屉/菜单/
    // ListItem 等 M3 组件跟随玻璃口径，透出地面流光/壁纸，不再出现实白/实黑块。
    val cardSurface = cardColor
    // v6.2 真·沉浸式收尾（MainActivity 已调 enableEdgeToEdge()，锁文件不动）：
    // 状态栏/导航栏全透明、对比度强制关闭，图标深浅跟随 App 主题（浅色深图标、
    // 深色浅图标），而不是跟随系统——App 强制浅/深时系统判断是错的。
    val view = LocalView.current
    SideEffect {
        // v7.0.6 手势区蓝横真因：ComposeView.context 常是 ContextWrapper，
        // 直接 as? Activity 失败时整段 SideEffect 静默跳过，enableEdgeToEdge
        // 默认的导航栏对比度 scrim（靛蓝带）一直留在手势区。逐层解包。
        var ctx: Context? = view.context
        var activity: Activity? = null
        while (ctx != null) {
            if (ctx is Activity) { activity = ctx; break }
            ctx = (ctx as? android.content.ContextWrapper)?.baseContext
        }
        val window = activity?.window ?: return@SideEffect
        // v7.0.7 曾为规避 HyperOS/Android15 手势区自绘靛蓝 scrim 而把导航栏设成
        // 不透明画布色；v7.1.1 用户明确要求手势区透出壁纸/流光（同 v6.2 沉浸
        // 口径），因此导航栏恢复透明、window 背景改透明（不再垫画布色），
        // 状态栏保持透明。保留 contrast 强制关闭，但注意 HyperOS 仍可能在
        // 透明导航栏下自绘 scrim（真机若再出现蓝横，属系统 scrim 风险，需
        // 另行真机验收，不在本次用不透明底色兜底）。
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT),
        )
        window.isStatusBarContrastEnforced = false
        window.isNavigationBarContrastEnforced = false
        android.util.Log.i(
            "MuseTheme",
            "navBar transparent (v7.1.1 wallpaper/liquid reveal) dark=%s".format(palette.dark),
        )
        val controller = WindowCompat.getInsetsController(window, view)
        controller.isAppearanceLightStatusBars = !palette.dark
        controller.isAppearanceLightNavigationBars = !palette.dark
    }
    val scheme = if (palette.dark) {
        darkColorScheme(
            primary = palette.accent, onPrimary = Color.White,
            primaryContainer = palette.accent.copy(alpha = 0.28f), onPrimaryContainer = palette.text,
            secondary = palette.accent2, onSecondary = Color.White,
            background = palette.bgBottom, onBackground = palette.text,
            surface = palette.bgBottom, onSurface = palette.text,
            surfaceVariant = cardSurface, onSurfaceVariant = palette.subText,
            surfaceContainerLowest = cardSurface, surfaceContainerLow = cardSurface,
            surfaceContainer = cardSurface,
            // v6.4 L3：对话框/抽屉等 M3 提升面用暗色提升层，比 L1 卡片亮一档。
            surfaceContainerHigh = appearance.elevatedSurface,
            surfaceContainerHighest = appearance.elevatedSurface,
            outline = palette.faint, outlineVariant = palette.outline,
            error = palette.danger, onError = Color.White,
        )
    } else {
        lightColorScheme(
            primary = palette.accent, onPrimary = Color.White,
            primaryContainer = palette.accent.copy(alpha = 0.16f), onPrimaryContainer = palette.text,
            secondary = palette.accent2, onSecondary = Color.White,
            background = palette.bgTop, onBackground = palette.text,
            surface = palette.bgTop, onSurface = palette.text,
            surfaceVariant = cardSurface, onSurfaceVariant = palette.subText,
            surfaceContainerLowest = cardSurface, surfaceContainerLow = cardSurface,
            surfaceContainer = cardSurface,
            surfaceContainerHigh = appearance.elevatedSurface,
            surfaceContainerHighest = appearance.elevatedSurface,
            outline = palette.faint, outlineVariant = palette.outline,
            error = palette.danger, onError = Color.White,
        )
    }
    val shapes = Shapes(
        extraSmall = RoundedCornerShape((radius * 0.4f).dp),
        small = RoundedCornerShape((radius * 0.6f).dp),
        medium = RoundedCornerShape(radius.dp),
        large = RoundedCornerShape((radius * 1.15f).dp),
        extraLarge = RoundedCornerShape((radius * 1.3f).dp),
    )
    val typography = Typography(
        titleLarge = TextStyle(fontSize = 20.sp, lineHeight = 26.sp),
        bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 22.4.sp),
        bodyMedium = TextStyle(fontSize = 15.sp, lineHeight = 21.sp),
    )
    // v6.8 界面缩放：真实作用全局 Density（dp 与字号同缩放，85%–115%）。
    // v7.0 小任务7：公式统一收敛到 [museUiScaleDensity]（纯函数可单测），
    // 注入方式不变——在 MuseThemeProvider 里用 CompositionLocalProvider
    // 覆盖 LocalDensity，全 App 页面（顶栏/底栏/抽屉/状态栏模糊栏/聊天）
    // 一起缩放；statusBars/navigationBars insets 由 LocalWindowInfo 提供，
    // 不受 LocalDensity 缩放影响，安全栏区域不变。
    val currentDensity = LocalDensity.current
    val scaled = museUiScaleDensity(currentDensity.density, currentDensity.fontScale, settings.uiScale)
    val scaledDensity = if (scaled.density == currentDensity.density && scaled.fontScale == currentDensity.fontScale) {
        currentDensity
    } else {
        Density(density = scaled.density, fontScale = scaled.fontScale)
    }
    CompositionLocalProvider(
        LocalMuseAppearance provides appearance,
        LocalDensity provides scaledDensity,
    ) {
        MaterialTheme(colorScheme = scheme, shapes = shapes, typography = typography) {
            // Borrowed OSS UI: MiuixTheme + shared HazeState (OssUi.kt).
            MuseOssUiProvider {
                val hazeState = LocalMuseHazeState.current
                // v7.0.5 手势区蓝横线：外层先垫不透明底色，背景 blur 边缘
                // 不再露出透明窗口（桌面蓝色透进来形成底部横线）。
                Box(Modifier.fillMaxSize().background(palette.bgBottom)) {
                    // Page ground is the Haze source: bars/input blur what is
                    // actually beneath them instead of faking translucency.
                    Box(
                        Modifier.fillMaxSize().museGround(palette, settings.blur)
                            // v7.0 小任务4 背景模糊滑杆：真实 blur 整块背景图层。
                            // 源图已降采样（V70_WALLPAPER_BITMAP_MAX_DIM），且滑杆
                            // 只改 Modifier.blur 半径，不逐帧重算大图（GPU RenderEffect）。
                            .then(
                                if (settings.bgBlur > 0f) {
                                    Modifier.blur(v70BgBlurRadius(settings.bgBlur))
                                } else {
                                    Modifier
                                },
                            )
                            .then(if (hazeState != null) Modifier.hazeSource(hazeState) else Modifier),
                    ) {
                        when (settings.bgSource) {
                            "custom" -> {
                                if (customWallpaper != null) {
                                    Image(
                                        customWallpaper,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    FlowBackground(darkTheme = palette.dark)
                                }
                            }
                            "system" -> {
                                if (wallpaper != null) {
                                    Image(
                                        wallpaper,
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    FlowBackground(darkTheme = palette.dark)
                                }
                            }
                            else -> FlowBackground(darkTheme = palette.dark)
                        }
                        // v7.0 小任务4 背景遮罩滑杆（截图 -33%）：负=白遮罩更亮、
                        // 正=黑遮罩更暗，0=无遮罩（v70BgScrimAlpha 纯函数，与设置
                        // 页预览图同一公式 ×0.7）。壁纸显示但遮罩=0 时叠 0.45 黑
                        // scrim 保证文字可读（原行为，非假开关）。
                        val scrim = v70BgScrimAlpha(settings.bgScrim)
                        if (scrim.second > 0f) {
                            Box(Modifier.fillMaxSize().background(scrim.first.copy(alpha = scrim.second * 0.7f)))
                        } else if (wallpaper != null) {
                            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
                        }
                    }
                    content()
                    // v7.1.1 手势区透出壁纸/流光：地面层已 fillMaxSize 覆盖到
                    // 手势区，v7.0.7 的不透明底部兜底条会盖住壁纸/流光，已移除。
                }
            }
        }
    }
}

/** v6.1 克制光斑：色块透明度上限 0.32，亮度只随玻璃强度微调；纯函数，可单测。 */
fun restrainedBlobAlpha(alpha: Float, blur: Float): Float =
    (alpha * (0.30f + blur * 0.35f)).coerceIn(0f, 0.32f)

/**
 * v7.1.2 step3（条下内容实时采样）：把「滚动内容」也标记为 Haze 采样源。
 *
 * 此前唯一的 hazeSource 是页面地面（墙纸 + museGround 渐变），顶栏/底栏/
 * 输入胶囊的 LiquidGlassBox 虽然 blur 是真的，但采到的只有墙纸——消息
 * /设置行从玻璃面下滚过时，玻璃下并没有实时模糊它们。这里统一包一层
 * `hazeSource(LocalMuseHazeState)`：无 Haze（开关关/面板外）时是无操作
 * 修饰符，成本为零。挂在 museGround 之后的调用顺序是
 * 「地面 → 滚动内容 → 玻璃面」，采样栈天然分层。
 */
@Composable
fun Modifier.museHazeSource(): Modifier {
    val hazeState = LocalMuseHazeState.current
    return if (hazeState != null) this.then(Modifier.hazeSource(hazeState)) else this
}

/** Gradient ground + soft color blobs at their fractional centers; blur scales intensity. */
fun Modifier.museGround(palette: MusePalette, blur: Float): Modifier = this
    .background(Brush.verticalGradient(listOf(palette.bgTop, palette.bgBottom)))
    .drawBehind {
        // Subtle dot lattice over the gradient (TG wallpaper micro-texture).
        val dot = if (palette.dark) Color.White.copy(alpha = 0.02f)
            else palette.accent.copy(alpha = 0.03f)
        val step = 26f
        var y = step / 2
        var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) step / 2 else step
            while (x < size.width) {
                drawCircle(dot, radius = 1.6f, center = Offset(x, y))
                x += step
            }
            y += step; row++
        }
        palette.blobs.forEach { (center, col, alpha) ->
            val radius = size.maxDimension * 0.75f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        col.copy(alpha = restrainedBlobAlpha(alpha, blur)),
                        Color.Transparent,
                    ),
                    center = Offset(size.width * center.x, size.height * center.y),
                    radius = radius,
                ),
                radius = radius,
                center = Offset(size.width * center.x, size.height * center.y),
            )
        }
    }

// Components (MuseCard/MuseRow/...) live in DesignSystem.kt; this file only owns palette/theme state.
