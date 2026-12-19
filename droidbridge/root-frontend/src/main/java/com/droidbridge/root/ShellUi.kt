package com.droidbridge.root

import androidx.activity.compose.BackHandler
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.navigation3.runtime.NavEntryDecorator
import androidx.navigation3.runtime.NavKey
import com.droidbridge.ui.R
import com.droidbridge.ui.client.CapabilityAction
import com.droidbridge.ui.client.CapabilityRow
import com.droidbridge.ui.client.CapabilityRowState
import com.droidbridge.ui.client.ClientState
import com.droidbridge.ui.client.settledCapabilityStates
import com.droidbridge.ui.common.CapabilityListItem

/**
 * v6.1 product shell：聊天就是首页，没有主导航。
 * 打开 App 即主聊天对话框（PrivateChannelScreen / AiChatScreen）；
 * 设置、自动化任务、连接与诊断一律是抽屉入口或二级页（见 RootUi 的
 * Settings / Automations pushed routes），不在主界面占导航位。
 * v4.1 的 3 tab 底栏（聊天/许愿机/我的）随许愿机下线一并移除：
 * 底栏色块是主界面最大的割裂源，抽屉接管全部导航。
 */
internal const val PAGE_SLIDE_MILLIS = 300

/** Pages keep a readable line length on wide windows such as a landscape phone; the page ground fills the rest. */
internal val READABLE_PAGE_WIDTH = 720.dp

/** The primary shell spans the window so its navigation rail stays at the edge; it bounds each tab page itself. */
internal const val FULL_WIDTH_ENTRY = "droidbridge.full_width"

internal val ReadableWidthDecorator = NavEntryDecorator<NavKey> { entry ->
    if (entry.metadata[FULL_WIDTH_ENTRY] == true) entry.Content() else ReadableWidth { entry.Content() }
}

@Composable
internal fun ReadableWidth(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = READABLE_PAGE_WIDTH).fillMaxHeight()) { content() }
    }
}

/** A child page slides in from the right over the page that stays beneath it. */
internal val PushTransition = ContentTransform(
    targetContentEnter = slideInHorizontally(tween(PAGE_SLIDE_MILLIS)) { width -> width },
    // Fully opaque for the whole slide, so the parent stays visible beneath the incoming page.
    initialContentExit = fadeOut(tween(PAGE_SLIDE_MILLIS), targetAlpha = 1f),
    targetContentZIndex = 1f,
)

/** Going back slides the child page out to the right, uncovering the page beneath. */
internal val PopTransition = ContentTransform(
    targetContentEnter = EnterTransition.None,
    initialContentExit = slideOutHorizontally(tween(PAGE_SLIDE_MILLIS)) { width -> width },
    targetContentZIndex = -1f,
)

/**
 * v6.9 预测性返回真动画口径（纯函数，可单测）：progress 为系统手势进度
 * （BackEvent.progress，0=刚摸边，1=松手完成）。当前页随进度右移+缩小+
 * 淡出，上一页从左侧小幅位移+放大预览；取消手势时 NavDisplay 的
 * SeekableTransitionState 反向 seek 回 0，即回弹。过渡常量与此口径一致：
 * 当前页 slideOut 全宽（seek 到 progress 处即右移 progress×全宽的动画帧，
 * 视觉位移由 scale/alpha 共同收束）、scaleOut→0.92、fadeOut；
 * 上一页 slideIn 自 -1/8 宽、scaleIn 自 0.96、fadeIn。
 * 全部 tween+LinearEasing 可寻址，禁止 spring 冒充跟手。
 */
data class PredictiveBackTransform(
    val currentScale: Float,
    val currentAlpha: Float,
    val previousScale: Float,
    val previousTranslationFraction: Float,
    val previousAlpha: Float,
)
fun predictiveBackTransform(progress: Float): PredictiveBackTransform {
    val p = progress.coerceIn(0f, 1f)
    return PredictiveBackTransform(
        currentScale = 1f - 0.08f * p,
        currentAlpha = 1f - 0.25f * p,
        previousScale = 0.96f + 0.04f * p,
        previousTranslationFraction = -0.125f * (1f - p),
        previousAlpha = 0.6f + 0.4f * p,
    )
}

/** v6.9 返回过渡分流（纯函数，可单测）：预测开关只管跟手预览，
 *  横移开关只管普通返回；两者互不冒充。 */
enum class BackTransitionKind { PREDICTIVE_PREVIEW, NO_PREVIEW, HORIZONTAL_POP, FADE_POP }
fun predictiveTransitionKind(predictiveBack: Boolean): BackTransitionKind =
    if (predictiveBack) BackTransitionKind.PREDICTIVE_PREVIEW else BackTransitionKind.NO_PREVIEW
fun popTransitionKind(horizontalBack: Boolean): BackTransitionKind =
    if (horizontalBack) BackTransitionKind.HORIZONTAL_POP else BackTransitionKind.FADE_POP

/**
 * v7.0 小任务7：模仿返回手势（SukiSU 语义）真分流（纯函数，可单测）。
 * 模仿返回 = 返回时的横移滑出过渡（PushTransition/PopTransition）——模仿的是
 * iOS/SukiSU「页面从边缘滑出」的返回动作，不跟手、是一次性过渡动画；
 * 预测性返回 = 系统 predictive back 手势进度实时驱动 seek 的跟手预览
 * （PredictivePopTransition，见 predictiveBackTransform）。两者效果不同，
 * 组合优先级：预测性返回开 = 跟手预览接管（跟手 > 模仿过渡）；
 * 都关 = 无预览直接淡出。
 */
fun mimicBackTransitionKind(predictiveBack: Boolean, mimicBack: Boolean): BackTransitionKind =
    when {
        predictiveBack -> BackTransitionKind.PREDICTIVE_PREVIEW
        mimicBack -> BackTransitionKind.HORIZONTAL_POP
        else -> BackTransitionKind.FADE_POP
    }

/** v6.9 预测性返回过渡：跟手 seek 预览上一页（见 predictiveBackTransform）。 */
internal val PredictivePopTransition = ContentTransform(
    targetContentEnter = slideInHorizontally(tween(350, easing = LinearEasing)) { width -> -width / 8 } +
        scaleIn(tween(350, easing = LinearEasing), initialScale = 0.96f) +
        fadeIn(tween(350, easing = LinearEasing), initialAlpha = 0.6f),
    initialContentExit = slideOutHorizontally(tween(350, easing = LinearEasing)) { width -> width } +
        scaleOut(tween(350, easing = LinearEasing), targetScale = 0.92f) +
        fadeOut(tween(350, easing = LinearEasing), targetAlpha = 0.75f),
    targetContentZIndex = -1f,
)

/** v6.9 预测开关关：手势拖动无预览，松手直接返回（无横移无缩放）。 */
internal val NoPreviewPopTransition = ContentTransform(
    targetContentEnter = EnterTransition.None,
    initialContentExit = ExitTransition.None,
    targetContentZIndex = -1f,
)

/** v6.8 横移返回手势关掉后的过渡：不横移，进出都淡入淡出。 */
internal val FadePushTransition = ContentTransform(
    targetContentEnter = fadeIn(tween(PAGE_SLIDE_MILLIS)),
    initialContentExit = fadeOut(tween(PAGE_SLIDE_MILLIS)),
    targetContentZIndex = 1f,
)
internal val FadePopTransition = ContentTransform(
    targetContentEnter = EnterTransition.None,
    initialContentExit = fadeOut(tween(PAGE_SLIDE_MILLIS)),
    targetContentZIndex = -1f,
)

/** A row in one of these states is still being determined; it asks for nothing yet and is not done. */
internal val checkingCapabilityStates = setOf(CapabilityRowState.Starting, CapabilityRowState.Connecting)

@Composable
internal fun PrimaryShell(
    backToHome: Boolean,
    page: @Composable () -> Unit,
) {
    // Back：主聊天是根，返回即双击退出（抽屉打开时由 ModalNavigationDrawer
    // 自己先消费返回键关抽屉，见 ChatDrawer；二级页由 NavDisplay 的 onBack
    // 处理）。无顶栏、无底栏：聊天页自带极简顶栏与输入栏，外壳不再叠加
    // 任何色块或边距，整屏只有主题底色 + 内容。
    val context = androidx.compose.ui.platform.LocalContext.current
    var lastBackAt by remember { mutableStateOf(0L) }
    BackHandler(enabled = backToHome) {
        val now = System.currentTimeMillis()
        if (now - lastBackAt < 2000L) {
            (context as? android.app.Activity)?.finish()
        } else {
            lastBackAt = now
            android.widget.Toast.makeText(context, "再按一次退出", android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        // v6.3：外壳不吃状态栏 insets——聊天页顶栏玻璃直通屏幕顶，
        // 状态栏区域只有玻璃、没有独立底色条；导航栏 insets 保留，
        // 输入栏仍抬在手势条之上。
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .exclude(WindowInsets.statusBars),
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            ReadableWidth { page() }
        }
    }
}

/** Every capability fact of this device, each with the step it still needs, if any. */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun CapabilitiesScreen(
    rows: List<CapabilityRow>,
    clientState: ClientState,
    recheck: () -> Unit,
    onAction: (CapabilityAction) -> Unit,
    embedded: Boolean = false,
    onBack: () -> Unit,
) {
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { recheck() }
    val refreshing = (clientState as? ClientState.Available)?.refreshing == true
    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.testTag("route:Capabilities"),
        // v6.3：顶栏玻璃直通屏幕顶（与聊天页同一块画布），状态栏区域不另起底色条。
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets
            .exclude(WindowInsets.statusBars),
        topBar = {
            // Embedded in the shell tab the shell MuseTopBar is the only bar;
            // as a pushed route this screen owns its single MuseTopBar.
            if (!embedded) {
                MuseTopBar(
                    title = stringResource(R.string.capabilities_title),
                    navigationIconRes = R.drawable.ic_arrow_back,
                    navigationDescription = stringResource(R.string.capabilities_title),
                    onNavigation = onBack,
                )
            }
        },
    ) { padding ->
        val pending = rows.filter { it.action != null && it.state !in settledCapabilityStates }
        LazyColumn(modifier = Modifier.fillMaxSize().padding(padding)) {
            item(key = "capabilities:summary") {
                val waiting = rows.any { it.state in checkingCapabilityStates }
                Text(
                    when {
                        pending.isNotEmpty() ->
                            pluralStringResource(R.plurals.capabilities_remaining, pending.size, pending.size)
                        waiting -> stringResource(R.string.capabilities_checking)
                        else -> stringResource(R.string.capabilities_all_set)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("capabilities:summary"),
                )
            }
            itemsIndexed(rows, key = { _, row -> row.key }) { index, row ->
                CapabilityListItem(
                    row = row,
                    refreshing = index == 0 && refreshing,
                    emphasized = row.key == pending.firstOrNull()?.key,
                ) { row.action?.let(onAction) }
                if (index != rows.lastIndex) HorizontalDivider()
            }
        }
    }
}

