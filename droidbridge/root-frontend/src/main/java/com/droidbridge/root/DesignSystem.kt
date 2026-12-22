package com.droidbridge.root

import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.launch
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.text.TextStyle
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.droidbridge.ui.R
import top.yukonga.miuix.kmp.preference.ArrowPreference

/**
 * v4.7 design system (UI P0): the single component vocabulary for every
 * root-frontend screen. Five themes only swap the palette/radius in
 * [LocalMuseAppearance]; screens must not reach for raw Card / OutlinedButton /
 * OutlinedTextField / TopAppBar any more — use MuseTopBar / MuseCard /
 * MuseRow / MuseButton / MuseInput / MuseBubble so a theme change (and the
 * liquid-glass look) actually reaches every page.
 */

/** The one top bar: menu/back affordance + title/subtitle + actions, palette-tinted, no Material elevation.
 * v6.3：液态玻璃面（LiquidGlassBox）直通屏幕顶——玻璃层在 statusBarsPadding
 * 之外，状态栏区域只有玻璃、没有任何独立底色条；图标深浅由 MuseThemeProvider
 * 按 palette.dark 自动切换（浅色深图标、深色浅图标）。
 *
 * v7.0 小任务6：状态栏高斯模糊栏。状态栏带独立走 [MuseStatusBarBlurBar]：
 * blur 许可复用小任务5的 [barHazeAllowed]（panel=false 贴边条口径，
 * hazeBars+navBarBlur 同开才挂真 blur），关时退回不透明卡面色，
 * 不许半透透字冒充模糊；顶栏胶囊本体仍是既有 LiquidGlassBox 玻璃面。
 * v7.1.2：跟随「顶部悬浮状态胶囊」开关（dockStyleTopBar）——开=悬浮
 * 大胶囊（dockTopBarGeometry），关=通屏玻璃条；聊天页 MinimalChatTopBar
 * 同口径，全站顶栏一体。 */
@Composable
fun MuseTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    navigationIconRes: Int? = null,
    navigationDescription: String? = null,
    onNavigation: (() -> Unit)? = null,
    onTitleClick: (() -> Unit)? = null,
    statusOk: Boolean? = null,
    avatarLabel: String? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    // v7.1.2 设置胶囊顶栏：MuseTopBar（全站二级页/设置页顶栏）与聊天页
    // MinimalChatTopBar 同吃 dockStyleTopBar 开关——dock 开 = 悬浮大胶囊
    // （左右 12dp 悬浮、顶 6dp、圆角 28dp，胶囊内 statusBarsPadding），
    // 关 = v6.3/v7.0 通屏玻璃条逐值还原。几何口径走同一纯函数
    // [dockTopBarGeometry]，不再两套硬编码。
    // v7.0 小任务6：状态栏带独立在胶囊玻璃面之下（zIndex 0 < 1），滚到状态
    // 栏区域下的底层内容先被这条真实 blur + 遮罩隔离；顶栏胶囊只管自己的行。
    MuseStatusBarBlurBar(Modifier.fillMaxWidth().zIndex(0f))
    val dockGeo = dockTopBarGeometry(appearance.settings.dockStyleTopBar)
    LiquidGlassBox(
        shape = RoundedCornerShape(dockGeo.cornerRadiusDp.dp),
        modifier = modifier.fillMaxWidth().zIndex(1f)
            .padding(
                start = dockGeo.horizontalMarginDp.dp,
                end = dockGeo.horizontalMarginDp.dp,
                top = dockGeo.topMarginDp.dp,
            ),
    ) {
    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (navigationIconRes != null && onNavigation != null) {
            IconButton(onClick = onNavigation) {
                Icon(
                    painterResource(navigationIconRes),
                    contentDescription = navigationDescription ?: title,
                    tint = palette.text,
                )
            }
        } else if (avatarLabel != null) {
            // Telegram-style chat header: gradient avatar disc before name/status.
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(42.dp).clip(CircleShape)
                    .background(Brush.linearGradient(listOf(palette.accent, palette.accent2)), CircleShape),
            ) {
                Text(avatarLabel, color = Color.White, fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleMedium)
                if (statusOk == true) {
                    Box(Modifier.align(Alignment.BottomEnd).size(11.dp).clip(CircleShape)
                        .background(palette.ok, CircleShape)
                        .border(2.dp, palette.bgBottom, CircleShape))
                }
            }
            Spacer(Modifier.size(11.dp))
        } else {
            Spacer(Modifier.size(12.dp))
        }
        Column(
            Modifier.weight(1f).then(
                if (onTitleClick != null) Modifier.clickable { onTitleClick() } else Modifier,
            ),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.text,
                maxLines = 1,
                )
                if (statusOk != null) {
                    Spacer(Modifier.size(8.dp))
                    Box(
                        Modifier.size(9.dp).clip(CircleShape)
                            .background(if (statusOk) palette.ok else palette.danger, CircleShape),
                    )
                }
                if (onTitleClick != null) {
                    Icon(
                        painterResource(R.drawable.ic_chevron_right),
                        contentDescription = "切换模式",
                        tint = palette.faint,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.subText,
                    maxLines = 1,
                )
            }
        }
        actions()
    }
    }
}

/** v6.3：museGlassBar 已删除——玻璃面统一走 LiquidGlassBox（LiquidGlass.kt），
 * 顶栏/输入栏/抽屉/引用条/对话框五个面共用同一材质；其他面不许挂玻璃。 */

/**
 * v6.1 越界阻尼回弹：列表滑到顶/底再拖时，内容跟随手指做阻尼位移
 * （越界量只取 35%，钳制 ±56dp），松手后弹簧回正；正常滚动零开销
 * （越界量为零时不动）。实现是外层 NestedScrollConnection +
 * graphicsLayer 位移：不碰 LazyColumn 内部滚动、不抢 fling，低端机
 * 只多一个 Animatable；reverseLayout 的聊天流同样适用（符号按越界
 * 方向泛化处理，不假设列表正向）。
 */
@Composable
fun Modifier.museBounceOverscroll(
    maxOffsetDp: Float = 56f,
    /** v6.6：可选地把当前回弹位移（px，含符号）报告给调用方。聊天流用它
     *  在 drawWithContent 里做绘制层位移（渐隐带钉在屏幕坐标，越界时消息
     *  在玻璃带下缘淡出而不是滑进状态栏），layout/graphicsLayer 不再动。 */
    bounceOffsetPx: MutableState<Float>? = null,
): Modifier {
    val density = LocalDensity.current
    val maxPx = with(density) { maxOffsetDp.dp.toPx() }
    val offset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    val bounceSpring = spring<Float>(dampingRatio = 0.72f, stiffness = 380f)
    val connection = remember(maxPx) {
        object : NestedScrollConnection {
            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (source == NestedScrollSource.UserInput) dragging = true
                var next = offset.value
                if (available.y != 0f) {
                    // 越界量：只取 35%，钳制在 ±maxPx 内。
                    next = (next + available.y * 0.35f).coerceIn(-maxPx, maxPx)
                } else if (consumed.y != 0f && next != 0f) {
                    // 往回滚：先把回弹量卸掉（只朝 0 的方向卸，不反向）。
                    val unwound = next + consumed.y * 0.5f
                    if (kotlin.math.abs(unwound) < kotlin.math.abs(next)) next = unwound
                }
                if (next != offset.value) {
                    val target = next
                    scope.launch { offset.snapTo(target) }
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                dragging = false
                if (offset.value != 0f) offset.animateTo(0f, bounceSpring)
                return Velocity.Zero
            }
        }
    }
    // 无 fling 的松手（轻拖后停住）：拖动结束后无新的滚动事件，
    // 靠这里把残留位移弹回 0；拖动中不触发。
    LaunchedEffect(dragging) {
        if (!dragging && offset.value != 0f) offset.animateTo(0f, bounceSpring)
    }
    // v6.6：位移上报（含弹簧回正全程），调用方可做绘制层位移。
    LaunchedEffect(bounceOffsetPx) {
        snapshotFlow { offset.value }.collect { bounceOffsetPx?.value = it }
    }
    return this
        .nestedScroll(connection)
        .graphicsLayer { translationY = offset.value }
}

/**
 * v7.1.2 step3：玻璃触按反馈统一口径（可单测纯函数）。按下时内容缩到
 * [museGlassPressScale]（默认 0.97），松手用弹簧回弹（MediumBouncy/Medium
 * 口径，跟 museBounceOverscroll 的 spring 家族同语言）；纯函数
 * [museGlassPressTargetScale] 负责按下→目标缩放映射（enabled=false 或
 * pressed=false 都回 1f），方便单测。高亮提亮走一层白色 hairline overlay，
 * 按下才淡入，不碰语义/点击/haptics——不新增第二个 clickable，只消费
 * 既有 clickable 暴露在 [interactionSource] 里的按压状态。
 */
/** 按下→目标缩放（纯函数，可单测）：禁用或未按住时恒 1f（不缩放）。 */
fun museGlassPressTargetScale(pressed: Boolean, enabled: Boolean, pressedScale: Float = MUSE_GLASS_PRESS_SCALE): Float =
    if (pressed && enabled) pressedScale else 1f

/** v7.1.2 step3：玻璃面按压默认缩到 0.97（够感知、不夸张）。 */
const val MUSE_GLASS_PRESS_SCALE = 0.97f

/**
 * v7.1.2 step3：玻璃触按反馈公共修饰符。挂在既有 clickable 玻璃面
 * （MuseCard/MuseRow/MuseButton/MuseCircleButton/胶囊行等）外侧：
 * - 按下 graphicsLayer scale → [museGlassPressTargetScale]（pivot 居中），
 *   弹簧 dampingRatio MediumBouncy / stiffness Medium，松手回弹；
 * - 按下时叠一层白色高光（alpha 0.08），玻璃“被按亮”，不遮内容。
 * 开销：每个面一个 Animatable + 一个 overlay alpha，动画只在按压变化时跑。
 * 不加第二个 clickable，也不改点击/长按/haptics 行为。
 */
@Composable
fun Modifier.museGlassPress(
    interactionSource: MutableInteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = MUSE_GLASS_PRESS_SCALE,
): Modifier {
    val pressed = interactionSource.collectIsPressedAsState()
    val scale = remember { Animatable(1f) }
    // v7.1.2 step3：回弹弹簧口径——MediumBouncy 阻尼 + Medium 刚度，与
    // museBounceOverscroll 的 spring 家族同一手感语言。
    val pressSpring = spring<Float>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMedium,
    )
    LaunchedEffect(pressed.value) {
        scale.animateTo(
            museGlassPressTargetScale(pressed.value, enabled, pressedScale),
            pressSpring,
        )
    }
    return this
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
            // v7.1.4 去掉 alpha=0.999 强制图层（每行一层，转场合成负担）
        }
        .museGlassPressHighlight(pressed.value, enabled)
}

/** v7.1.2 step3：按压白色高光 overlay（玻璃提亮，不遮内容），私有实现。 */
@Composable
private fun Modifier.museGlassPressHighlight(pressed: Boolean, enabled: Boolean): Modifier {
    val highlight = remember { Animatable(0f) }
    LaunchedEffect(pressed) {
        highlight.animateTo(if (pressed && enabled) 1f else 0f, spring(stiffness = Spring.StiffnessMedium))
    }
    if (highlight.value <= 0.01f) return this
    return this.drawWithContent {
        drawContent()
        drawRect(Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.10f * highlight.value), Color.Transparent)))
    }
}

/** A grouped rounded card in the current theme (glass = translucent + highlight border). */
@Composable
fun MuseCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    // v6.9 双风格真切换：Miuix 大圆角分组卡 / Material 较小圆角色调容器，
    // 圆角口径走 uiStyleTokens 纯函数；用户圆角滑杆在 Miuix 下仍叠加。
    val styleTokens = uiStyleTokens(appearance.settings.uiStyle)
    val cardRadius = if (appearance.settings.uiStyle == UiStyleMode.MIUIX) {
        maxOf(appearance.radiusDp, styleTokens.cardRadiusDp)
    } else {
        styleTokens.cardRadiusDp
    }
    val shape = RoundedCornerShape(cardRadius.dp)
    // v6.4：L1 卡片深色下必须不透明（1.0），玻璃主题也不再半透——
    // 卡片是承载文字的层级，不是玻璃面；半透卡在深色下会透光斑、发脏。
    // v7.0：卡片不透明度滑杆真实生效（截图 60%），深色底线 0.15。
    // v7.1.2：深浅统一半透明玻璃（浅 ~0.62 / 深 ~0.68 基准），blur/cardOpacity
    // 滑杆仍生效，museCardFillAlpha 保可读下限；描边改白色高光+细边。
    val alpha = museCardFillAlphaV70(palette.dark, palette.cardAlpha, appearance.blur, palette.glass, appearance.settings.cardOpacity)
    val highlight = if (palette.dark) Color.White.copy(alpha = 0.30f) else Color.White.copy(alpha = 0.78f)
    val edge = palette.outline
    Box(
        modifier
            .clip(shape)
            .background(palette.card.copy(alpha = alpha), shape)
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        highlight,
                        edge,
                        highlight.copy(alpha = highlight.alpha * 0.55f),
                    ),
                ),
                shape,
            ),
    ) { content() }
}

/**
 * 卡片填充不透明度（纯函数，可单测）：
 * v7.1.2 深浅统一半透明玻璃——深色不再恒 1.0，浅色非玻璃主题不再恒 cardAlpha；
 * blur 越强卡片越透（模糊隔离透字），结果收敛到可读区间（下限 0.45，上限
 * 深 0.75 / 浅 0.72），避免 0.9+ 假玻璃或透到看不清。cardAlpha 仍是主题基准
 * （浅 ~0.62 / 深 ~0.68），museCardFillAlphaV70 再乘 cardOpacity 滑杆。
 */
fun museCardFillAlpha(dark: Boolean, cardAlpha: Float, blur: Float, glass: Boolean): Float {
    val base = cardAlpha.coerceIn(0f, 1f)
    val b = blur.coerceIn(0f, 1f)
    val raw = if (glass) base * (1.20f - b * 0.50f) else base * (1.08f - b * 0.30f)
    val floor = if (dark) 0.06f else 0.30f
    val ceil = if (dark) 0.20f else 0.65f
    return raw.coerceIn(floor, ceil)
}

/**
 * v7.0 卡片不透明度滑杆（截图 60%）：在既有 [museCardFillAlpha] 口径上
 * 乘用户卡片不透明度（0.1..1）。深色不透明底线 0.15——卡片承载正文，
 * 再透也不许低于可读下限。纯函数，可单测。
 */
fun museCardFillAlphaV70(dark: Boolean, cardAlpha: Float, blur: Float, glass: Boolean, cardOpacity: Float): Float =
    (museCardFillAlpha(dark, cardAlpha, blur, glass) * (cardOpacity.coerceIn(CARD_OPACITY_MIN, CARD_OPACITY_MAX) / 0.6f))
        .coerceAtLeast(if (dark) 0.04f else 0.15f)

/** Section heading above a settings group (LSPosed/Magisk-manager style).
 * v6.2：组间距由设置页 LazyColumn 全页统一（20dp），标题只留底部 8dp，
 * 不再各自顶 20dp 造成组距不一。 */
@Composable
fun SettingsGroupTitle(title: String) {
    val palette = LocalMuseAppearance.current.palette
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = palette.subText,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 8.dp, bottom = 8.dp),
    )
}

/** One list/settings row: Miuix ArrowPreference (borrowed HyperOS-style
 *  preference component) with our icon tile as start action. v7.0.1：开关行
 *  不再走 Miuix SwitchPreference（真机 4-key LaunchedEffect 缺失闪退，
 *  见函数内修复注释），统一走 M3 Switch 行。 */
@Composable
fun MuseRow(
    iconRes: Int,
    title: String,
    subtitle: String? = null,
    value: String? = null,
    checked: Boolean? = null,
    danger: Boolean = false,
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val palette = LocalMuseAppearance.current.palette
    // v6.2：设置行点按/开关给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    // v7.1.2 step3：设置行按压缩放——M3 行的两个 clickable 共用同一
    // interactionSource，喂给 museGlassPress；Miuix ArrowPreference 走
    // miuix 组件内部按压态，不重复加缩放。触感/点击行为不变。
    val pressInteraction = remember { MutableInteractionSource() }
    val iconTile: @Composable () -> Unit = {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .padding(end = 14.dp)
                .size(38.dp)
                .clip(RoundedCornerShape(12.dp))
                .background((if (danger) palette.danger else palette.accent).copy(alpha = 0.16f)),
        ) {
            Icon(
                painterResource(iconRes),
                contentDescription = null,
                tint = if (danger) palette.danger else palette.accent,
                modifier = Modifier.size(21.dp),
            )
        }
    }
    // v6.9 Material 风格：M3 式行（图标块+标题/副标题+值/开关），
    // 不走 Miuix preference 组件；Miuix 风格保留 HyperOS 偏好行。
    if (LocalMuseAppearance.current.settings.uiStyle == UiStyleMode.MATERIAL) {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .museGlassPress(pressInteraction, onClick != null && checked == null)
                    .then(
                        if (onClick != null && checked == null) Modifier.clickable(
                            interactionSource = pressInteraction,
                            indication = null,
                        ) { haptic(); onClick() } else Modifier,
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                iconTile()
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) palette.danger else palette.text)
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.subText)
                    }
                }
                if (checked != null) {
                    Switch(checked = checked, onCheckedChange = { if (onClick != null) { haptic(); onClick() } })
                } else if (value != null) {
                    Text(value, style = MaterialTheme.typography.bodyMedium, color = palette.subText)
                    Text(" ›", style = MaterialTheme.typography.bodyMedium, color = palette.faint)
                } else if (onClick != null) {
                    Text("›", style = MaterialTheme.typography.titleMedium, color = palette.faint)
                }
            }
            if (divider) {
                HorizontalDivider(
                    color = palette.subText.copy(alpha = 0.14f),
                    modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                )
            }
        }
        return
    }
    // v7.0.1 外观闪退修复：Miuix SwitchPreference 的开关实现落在
    // miuix-ui 的 basic.Switch，其内部调 Compose 4-key LaunchedEffect 重载
    // （(Object,Object,Object,Object,Function2,Composer,int)）；打包的
    // androidx compose-runtime 1.12.0 只有 1/2/3-key 与 vararg 重载，真机
    // 进入任一 Miuix 开关行即 NoSuchMethodError 崩溃（堆栈实锤：
    // ei0.LaunchedEffect 4-key 缺失，nt2=SwitchKt.Switch）。在本仓库锁定
    // 的 compose BOM/miuix 0.9.5-rc05 组合下无解（4-key 重载属 runtime 1.13+），
    // 开关行统一走下方 Material M3 行（真实开关、持久化、无 Miuix 开关路径）；
    // 箭头行仍保留 Miuix ArrowPreference（不经过该崩溃路径）。
    if (checked != null) {
        Column {
            Row(
                Modifier.fillMaxWidth()
                    .museGlassPress(pressInteraction, onClick != null)
                    .then(
                        if (onClick != null) Modifier.clickable(
                            interactionSource = pressInteraction,
                            indication = null,
                        ) { haptic(); onClick() } else Modifier,
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                iconTile()
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.bodyLarge, color = if (danger) palette.danger else palette.text)
                    if (subtitle != null) {
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = palette.subText)
                    }
                }
                Switch(checked = checked, onCheckedChange = { if (onClick != null) { haptic(); onClick() } })
            }
            if (divider) {
                HorizontalDivider(
                    color = palette.subText.copy(alpha = 0.14f),
                    modifier = Modifier.padding(start = 68.dp, end = 16.dp),
                )
            }
        }
        return
    }
    Column {
        // v7.0.1：checked != null 的开关行已在上方统一走 M3 行（Miuix
        // SwitchPreference 踩 4-key LaunchedEffect 缺失，见上方修复注释），
        // 这里只剩箭头行 ArrowPreference（不经过崩溃路径）。
        ArrowPreference(
            title = title,
            summary = subtitle,
            startAction = iconTile,
            endActions = {
                if (value != null) {
                    Text(value, style = MaterialTheme.typography.bodyMedium, color = palette.subText)
                }
            },
            onClick = onClick?.let { orig -> { haptic(); orig() } },
        )
        if (divider) {
            HorizontalDivider(
                color = palette.subText.copy(alpha = 0.14f),
                modifier = Modifier.padding(start = 68.dp, end = 16.dp),
            )
        }
    }
}

/** Back-compat name; new code should call [MuseRow]. */
@Composable
fun SettingRow(
    iconRes: Int,
    title: String,
    subtitle: String? = null,
    value: String? = null,
    checked: Boolean? = null,
    danger: Boolean = false,
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
) = MuseRow(iconRes, title, subtitle, value, checked, danger, divider, onClick)

@Composable
fun SettingsGroup(content: @Composable () -> Unit) {
    MuseCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

/** Vertical breathing room between groups inside a settings page. */
@Composable
fun GroupSpacer() = Spacer(Modifier.height(4.dp))

enum class MuseButtonStyle { Filled, Tonal, Outline, Danger }

/** Pill button in the current palette; replaces raw Button/OutlinedButton in root screens. */
@Composable
fun MuseButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: MuseButtonStyle = MuseButtonStyle.Tonal,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    // v6.2：按键点按给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    val shape = RoundedCornerShape(50)
    val (container, contentColor) = when (style) {
        MuseButtonStyle.Filled -> palette.accent to Color.White
        MuseButtonStyle.Tonal -> palette.accent.copy(alpha = 0.16f) to palette.accent
        MuseButtonStyle.Outline -> Color.Transparent to palette.text
        MuseButtonStyle.Danger -> palette.danger.copy(alpha = 0.16f) to palette.danger
    }
    val alpha = if (enabled) 1f else 0.45f
    // v7.1.2 step3：玻璃按钮按压缩放——把 interactionSource 交给
    // museGlassPress（不加第二个 clickable，触感/点击行为不变）。
    val pressInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .museGlassPress(pressInteraction, enabled)
            .clip(shape)
            .background(container.copy(alpha = container.alpha * alpha), shape)
            .then(
                if (style == MuseButtonStyle.Outline) {
                    Modifier.border(1.dp, palette.outline.copy(alpha = alpha), shape)
                } else {
                    Modifier
                },
            )
            .clickable(
                interactionSource = pressInteraction,
                indication = null,
                enabled = enabled,
            ) { haptic(); onClick() }
            .padding(horizontal = 18.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides contentColor.copy(alpha = alpha),
            ) { content() }
        }
    }
}

/** Rounded, palette-tinted text field; replaces raw OutlinedTextField in root screens. */
@Composable
fun MuseInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = singleLine,
        visualTransformation = visualTransformation,
        shape = RoundedCornerShape((appearance.radiusDp * 0.7f).dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = palette.accent,
            unfocusedBorderColor = palette.outline,
            focusedLabelColor = palette.accent,
            unfocusedLabelColor = palette.subText,
            focusedTextColor = palette.text,
            unfocusedTextColor = palette.text,
            cursorColor = palette.accent,
        ),
        modifier = modifier,
    )
}

/**
 * Chat bubble: mine = accent gradient glass, right-aligned by the caller;
 * theirs = card-surface glass. Corner radius follows the theme, with the
 * tail corner tightened like Muse/WeChat bubbles.
 *
 * v7.1.2 step2a2：深浅两模式都是液态玻璃气泡——自己气泡 = accent 渐变
 * 半透明（alpha 0.72）+ 1dp 高光描边；对方气泡 = palette.card 按
 * museCardFillAlphaV70（卡片不透明度滑杆真实生效）+ 1dp 高光描边。
 * 不再是 mine 实色渐变 / theirs card alpha=1f 实块。
 */
@Composable
fun MuseBubble(
    mine: Boolean,
    modifier: Modifier = Modifier,
    tail: Boolean = true,
    content: @Composable () -> Unit,
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    // Telegram geometry: fixed 18dp corners (theme radius made capsules),
    // small 6dp tail corner only on the last bubble of a same-side group.
    val r = 18.dp
    val t = if (tail) 6.dp else r
    val shape = if (mine) {
        RoundedCornerShape(topStart = r, topEnd = r, bottomStart = r, bottomEnd = t)
    } else {
        RoundedCornerShape(topStart = r, topEnd = r, bottomStart = t, bottomEnd = r)
    }
    // 对方气泡玻璃底：沿用公共层卡片不透明度口径（含 cardOpacity 滑杆）。
    val theirsAlpha = museCardFillAlphaV70(
        palette.dark, palette.cardAlpha, appearance.blur, palette.glass,
        appearance.settings.cardOpacity,
    )
    val mineAlpha = 0.72f
    val highlight = if (palette.dark) Color.White.copy(alpha = 0.32f) else Color.White.copy(alpha = 0.78f)
    Box(
        modifier = modifier
            .shadow(1.dp, shape, clip = false)
            .clip(shape)
            .background(
                if (mine) {
                    Brush.linearGradient(
                        listOf(
                            palette.accent.copy(alpha = mineAlpha),
                            palette.accent2.copy(alpha = mineAlpha),
                        ),
                    )
                } else {
                    // v7.1.2 step2a2：对方气泡 = 半透明玻璃 card（不再 alpha=1f
                    // 实白）。浅色主题跟主题 card 色走，深色用同一玻璃口径。
                    SolidColor(palette.card.copy(alpha = theirsAlpha))
                },
                shape,
            )
            .border(
                1.dp,
                Brush.linearGradient(
                    listOf(
                        highlight,
                        palette.outline,
                        highlight.copy(alpha = highlight.alpha * 0.55f),
                    ),
                ),
                shape,
            )
            .padding(horizontal = 11.dp, vertical = 7.dp),
    ) { content() }
}

/** Small circular icon affordance (chat ＋ / send / voice) in the current palette. */
@Composable
fun MuseCircleButton(
    iconRes: Int,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filled: Boolean = false,
    enabled: Boolean = true,
    /** v7.1.2 step3：可选外部 interactionSource；不传则内部自建，按压
     *  状态喂给 [museGlassPress] 做缩放反馈（默认开，不传即生效）。 */
    interactionSource: MutableInteractionSource = remember { MutableInteractionSource() },
) {
    val palette = LocalMuseAppearance.current.palette
    val alpha = if (enabled) 1f else 0.4f
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .museGlassPress(interactionSource, enabled)
            .size(38.dp)
            .clip(CircleShape)
            .background(
                if (filled) palette.accent.copy(alpha = alpha)
                else palette.accent.copy(alpha = 0.14f * alpha),
                CircleShape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
            ) { onClick() },
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = description,
            tint = if (filled) Color.White.copy(alpha = alpha) else palette.accent.copy(alpha = alpha),
            modifier = Modifier.size(21.dp),
        )
    }
}

/**
 * Segmented two-or-more-way toggle (chat mode 接待员/直通 Muse, etc.):
 * pill track in card color, selected segment filled with accent.
 */
@Composable
fun MuseSegmentedToggle(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    // v6.2：模式/主题切换给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            // v6.4：深色轨道用不透明 L1 底 + 1dp 淡亮描边（L2 胶囊语言）。
            .background(
                palette.card.copy(alpha = museCardFillAlpha(palette.dark, palette.cardAlpha, 0.6f, palette.glass)),
            )
            .border(1.dp, palette.outline, RoundedCornerShape(50))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            // v7.1.2 step3：分段玻璃胶囊按压反馈——自建 interactionSource
            // 喂给 museGlassPress，触感/回调行为不变。
            val pressInteraction = remember { MutableInteractionSource() }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .museGlassPress(pressInteraction)
                    .clip(RoundedCornerShape(50))
                    .background(if (selected) palette.accent else Color.Transparent)
                    .clickable(
                        interactionSource = pressInteraction,
                        indication = null,
                    ) {
                        if (index != selectedIndex) haptic()
                        onSelect(index)
                    }
                    .padding(vertical = 7.dp),
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (selected) Color.White else palette.subText,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Floating capsule chat input (24dp radius, translucent glass, soft shadow,
 * no hard outline): ＋ attach toggle, text field, gradient circular send.
 * No voice affordance (user 2026-12-11: voice invoked nothing, removed
 * rather than left as decoration).
 *
 * 流式呈现时 [streaming] 为真：发送键换成方形红色停止键（点按立刻出全文），
 * 输入框仍可编辑；多行自适应（BasicTextField maxLines=5 + animateContentSize）。
 */
@Composable
fun MuseChatInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    attachPanelOpen: Boolean,
    onToggleAttach: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    streaming: Boolean = false,
    onStop: (() -> Unit)? = null,
) {
    val appearance = LocalMuseAppearance.current
    val palette = appearance.palette
    // v6.2：发送/停止键给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    // v6.9 悬浮底栏几何（bottomBarGeometry 纯函数）：悬浮=大圆角胶囊+
    // 深阴影，消息从玻璃后透出；通栏=直角贴边无阴影。
    val barGeometry = bottomBarGeometry(appearance.settings.floatBottomBar)
    val shape = RoundedCornerShape(barGeometry.cornerRadiusDp.dp)
    // 悬浮胶囊：液态玻璃（Haze 模糊 + Kyant 折射/高光），无硬描边，
    // 靠轻阴影与玻璃底区分层级（商业规范 §1/§2）。
    LiquidGlassBox(
        shape = shape,
        // v6.4 L2：底部输入胶囊同样在胶囊层，永远盖住聊天流与列表。
        // v7.1.4：阴影层按同一 shape 裁（clip=true）——clip=false 时
        // Android elevation 阴影在浅色界面下不随圆角裁，底部两角露出
        // 方形阴影角（截图 1000018098_0_nlui.jpg）；玻璃内容层本来就在
        // LiquidGlassBox 内按同一 shape 裁剪，不受影响。
        modifier = modifier.animateContentSize(spring())
            .shadow(0.dp, shape, clip = true)
            .zIndex(1f),
    ) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .padding(horizontal = 5.dp, vertical = 4.dp),
        verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        // ＋ rotates into × while the attach panel is open (TG-style morph).
        Box(Modifier.rotate(if (attachPanelOpen) 45f else 0f)) {
            MuseCircleButton(
                iconRes = R.drawable.ic_add,
                description = if (attachPanelOpen) "收起附件面板" else "添加附件",
                onClick = onToggleAttach,
            )
        }
        Box(
            Modifier.weight(1f).padding(horizontal = 6.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) Text(placeholder, color = palette.faint,
                style = MaterialTheme.typography.bodyLarge)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = TextStyle(
                    color = palette.text,
                    fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                    lineHeight = MaterialTheme.typography.bodyLarge.lineHeight,
                ),
                cursorBrush = SolidColor(palette.accent),
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // Send key springs in only when there is text (no dead voice key).
        // Streaming: the send key is replaced by a square red stop key
        // (stop the local reveal and show the full reply at once; nothing
        // is lost). Send key is bright gradient whenever text is present.
        AnimatedVisibility(
            visible = value.isNotBlank() || (streaming && onStop != null),
            enter = scaleIn(spring(dampingRatio = 0.55f)) + fadeIn(),
            exit = scaleOut(spring()) + fadeOut(),
        ) {
            if (streaming && onStop != null) {
                val stopShape = RoundedCornerShape(12.dp)
                // v7.1.2 step3：停止键玻璃按压反馈（自建 source，行为不变）。
                val stopPress = remember { MutableInteractionSource() }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.museGlassPress(stopPress)
                        .size(38.dp).clip(stopShape)
                        .background(palette.danger, stopShape)
                        .clickable(
                            interactionSource = stopPress,
                            indication = null,
                        ) { haptic(); onStop() }
                        .testTag("chat:stop"),
                ) {
                    // Stop square, drawn (no stop icon in the drawable set).
                    Box(
                        Modifier.size(12.dp)
                            .background(Color.White, RoundedCornerShape(2.dp)),
                    )
                }
            } else {
                // v7.1.2 step3：发送键玻璃按压反馈（自建 source，行为不变）。
                val sendPress = remember { MutableInteractionSource() }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.museGlassPress(sendPress)
                        .size(38.dp).clip(CircleShape)
                        .background(Brush.linearGradient(listOf(palette.accent, palette.accent2)), CircleShape)
                        .clickable(
                            interactionSource = sendPress,
                            indication = null,
                        ) { haptic(); onSend() }
                        .testTag("chat:send"),
                ) {
                    Icon(
                        painterResource(R.drawable.ic_send),
                        contentDescription = "发送",
                        tint = Color.White,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
        }
    }
    }
}

// ---- v7.0 小任务6：状态栏高斯模糊栏 ----

/**
 * v7.0 小任务6 状态栏/顶栏高斯模糊参数（纯函数，可单测）。
 * blur 许可复用小任务5的 [barHazeAllowed]（panel=false 贴边条口径）：
 * hazeBars（玻璃面）与 navBarBlur（导航栏/底栏模糊）同开才给状态栏带挂
 * Haze 真 blur；只关一个 → 状态栏带退回不透明卡面色，不许半透透字冒充
 * 模糊。blur 半径沿用玻璃口径下限 22dp（liquidGlassBlurRadius(0f)），
 * 一带一次小 pass，不逐帧 CPU 重算。
 */
fun statusBarBlurAllowed(hazeBars: Boolean, navBarBlur: Boolean): Boolean =
    barHazeAllowed(panel = false, hazeBars = hazeBars, navBarBlur = navBarBlur)

/** 状态栏带高度：56dp 基准（ThemeEngine 纯函数），盖满状态栏 inset。 */
internal fun statusBarBlurBarHeight(): Dp = statusBarBlurBarHeightDp().dp

/** 状态栏带 blur 半径：22dp（ThemeEngine 纯函数，玻璃口径下限）。 */
internal fun statusBarBlurRadius(): Dp = statusBarBlurRadiusDp().dp

/**
 * 状态栏带挡字遮罩不透明度（纯函数，可单测）：沿 frosted 遮罩口径
 * （museGlassFrostAlphaFor 的 panel=false 档），blur 关时抬到 1f——
 * 不透明实底是「开关关」的合法退路，半透明透字不是。
 */
fun statusBarBarMaskAlpha(dark: Boolean, blurAllowed: Boolean): Float =
    if (blurAllowed) museGlassFrostAlpha(dark) else 1f

/**
 * 状态栏玻璃带：v7.0.2 起 = 与顶栏/底栏/输入胶囊**同一套**液态玻璃材质
 * （[LiquidGlassBox]：Haze backdrop blur + frosted 提亮遮罩 + 半透 tint，
 * 全部走 [rememberLiquidGlassStyle] 的统一参数口径）。
 *
 * 之前（v7.0 小任务6）：这条带自挂一套独立的高斯模糊带（自己的
 * HazeBlurStyle/frost/tint 叠层）；v7.1.1 顶栏改为悬浮玻璃胶囊后，胶囊
 * 本体（LiquidGlassBox 材质）与状态栏带（裸 blur 带材质）上下叠成两种
 * 质感——截图上「胶囊是玻璃、下面是高斯模糊」割裂。v7.0.2 统一为一种：
 * 整条状态栏带就是一块 LiquidGlassBox，参数与胶囊同一份，不再另起渲染层。
 *
 * blur 关（glassMode SOLID 或无 hazeState）时 LiquidGlassBox 自动退回
 * 不透明 fallback（OpaqueSurface），与胶囊的退路同一口径，不许半透透字。
 *
 * 高度/半径纯函数（statusBarBlurBarHeightDp / statusBarBlurRadiusDp）保留：
 * 回归钉与单测口径不透改动。
 */
@Composable
fun MuseStatusBarBlurBar(modifier: Modifier = Modifier) {
    // v7.0.5 截图问题1（顶栏上方多一个空白框）：状态栏带只在「顶部悬浮
    // 状态胶囊」关（通屏玻璃条口径）时绘制。dock 开 = 悬浮大胶囊，胶囊
    // 只悬在顶栏行上方，状态栏区域不该再有第二块通屏面——通屏带叠在
    // 胶囊之下就是截图里状态栏与胶囊之间的那个空白框。整体隐藏（
    // if-不组合，零尺寸零绘制），不是透明占位。高度/模糊/许可纯函数
    // （statusBarBlurBarHeightDp / statusBarBlurRadiusDp / statusBarBlurAllowed）
    // 全部不透改动，回归钉口径不变。
    if (!statusBarBandVisibleWithDock(LocalMuseAppearance.current.settings.dockStyleTopBar)) return
    LiquidGlassBox(
        shape = RoundedCornerShape(0.dp),
        fallback = LiquidGlassFallback.OpaqueSurface,
        modifier = modifier
            .fillMaxWidth()
            .height(statusBarBlurBarHeight()),
    ) { }
}
