package com.droidbridge.root

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * v6.2 左滑回复：交互结构照搬 element-hq/element-x-android 的
 * TimelineItemRow swipe-to-reply（onSwipeToReply 回调 + 位移在
 * layout 阶段读，不逐帧重组；见其 d503c4f7 “Read the swipe-to-reply
 * offset in the layout phase instead of during composition”）：
 *
 * - 行内位移存在 Animatable 里，Modifier.offset { IntOffset(...) }
 *   在 layout 阶段读值；底层露出一枚回复图标，透明度/缩放跟随
 *   triggerProgress（0..1）；
 * - detectHorizontalDragGestures：手指跟到触发距离（64dp）前 1:1，
 *   过后阻尼（超出部分只取 1/3），上限 96dp；越过触发距离给一记
 *   轻触（Haptics.kt 门禁：系统触感关/省电模式时静默），松手时
 *   若在触发距离外触发 onReply，否则 200ms 弹回原位；
 * - 只向左消费：向右的拖动一律不消费，竖向滚动与抽屉右滑不受影响；
 *   从屏幕左边缘 24dp 内起的拖动属于抽屉，不触发回复。
 *
 * 方向与 Element X 不同：Element X 是右滑回复，本 App 按任务要求
 * 用左滑（气泡向左滑出，图标从右侧空隙露出）。
 */

/** 触发距离：跟手 1:1 到这里即“armed”，给轻触。 */
const val SWIPE_TO_REPLY_TRIGGER_DP = 64f

/** 位移上限：过触发距离后阻尼，最多到这里。 */
const val SWIPE_TO_REPLY_MAX_DP = 96f

/** 松手弹回时长。 */
const val SWIPE_TO_REPLY_SNAP_BACK_MS = 200

/** 左边缘归抽屉的宽度：从这里起的拖动不触发回复。 */
const val SWIPE_TO_REPLY_EDGE_ZONE_DP = 24f

/** 左滑位移（纯函数，可单测）：触发距离内 1:1 跟手，过后超出部分只取 1/3，
 * 钳制在 [-max, 0]。已在触发距离外时，本次拖动也只取 1/3——不能把
 * 已阻尼过的位置再按整段重算，否则越拖反而往回弹。 */
fun dampedSwipeOffset(current: Float, dragAmount: Float, triggerPx: Float, maxPx: Float): Float {
    val next = current + dragAmount
    if (next >= -triggerPx) return next.coerceIn(-maxPx, 0f)
    return if (current >= -triggerPx) {
        // 本次拖动刚越过触发点：先 1:1 走到触发点，超出部分取 1/3。
        (-triggerPx + (next + triggerPx) / 3f).coerceIn(-maxPx, 0f)
    } else {
        // 已在触发距离外：本次拖动只取 1/3。
        (current + dragAmount / 3f).coerceIn(-maxPx, 0f)
    }
}

/** 松手时是否触发回复（纯函数，可单测）：位移达到触发距离即触发。 */
fun swipeShouldTrigger(offset: Float, triggerPx: Float): Boolean = -offset >= triggerPx

/** 一次左滑回复的位移状态；每条消息各持一份（rememberSwipeToReplyState）。 */
class SwipeToReplyState(triggerPx: Float, maxPx: Float, val edgeZonePx: Float) {
    val triggerPx = triggerPx
    val maxPx = maxPx
    val offsetX = Animatable(0f)

    /** 当前触发进度 0..1（只应在 layout/draw 阶段读，如 graphicsLayer/offset lambda）。 */
    val triggerProgress: Float get() = (-offsetX.value / triggerPx).coerceIn(0f, 1f)

    /** 本次拖动是否从左边缘抽屉区起（是则不触发回复）。 */
    var edgeSwipe by mutableStateOf(false)

    /** 容器左缘在窗口中的 x（onGloballyPositioned 回填）。 */
    var containerWindowX by mutableFloatStateOf(0f)
}

@Composable
fun rememberSwipeToReplyState(): SwipeToReplyState {
    val density = LocalDensity.current
    return remember(density) {
        SwipeToReplyState(
            triggerPx = with(density) { SWIPE_TO_REPLY_TRIGGER_DP.dp.toPx() },
            maxPx = with(density) { SWIPE_TO_REPLY_MAX_DP.dp.toPx() },
            edgeZonePx = with(density) { SWIPE_TO_REPLY_EDGE_ZONE_DP.dp.toPx() },
        )
    }
}

/** 左滑手势（Element X 结构）：只向左消费，向右一律不消费。 */
fun Modifier.swipeToReply(state: SwipeToReplyState, onReply: () -> Unit): Modifier = composed {
    val scope = rememberCoroutineScope()
    val haptic = rememberMuseHaptics()
    var hapticArmed by remember { mutableStateOf(false) }
    this
        .onGloballyPositioned { state.containerWindowX = it.positionInWindow().x }
        // 位移在 layout 阶段读：60fps 拖动不重组行内容（Element X d503c4f7 同款）。
        .offset { IntOffset(state.offsetX.value.roundToInt(), 0) }
        .pointerInput(state) {
            detectHorizontalDragGestures(
                onDragStart = { start ->
                    // 左边缘 24dp 是抽屉的地盘：从那里起的拖动不触发回复；
                    // 右滑本就不消费（见 onHorizontalDrag），抽屉照常打开。
                    state.edgeSwipe =
                        state.containerWindowX + start.x < state.edgeZonePx
                    hapticArmed = false
                },
                onDragCancel = {
                    scope.launch {
                        state.offsetX.animateTo(0f, tween(SWIPE_TO_REPLY_SNAP_BACK_MS))
                    }
                },
                onDragEnd = {
                    if (!state.edgeSwipe &&
                        swipeShouldTrigger(state.offsetX.value, state.triggerPx)
                    ) {
                        onReply()
                    }
                    scope.launch {
                        state.offsetX.animateTo(0f, tween(SWIPE_TO_REPLY_SNAP_BACK_MS))
                    }
                },
                onHorizontalDrag = { change, dragAmount ->
                    if (state.edgeSwipe) return@detectHorizontalDragGestures
                    if (dragAmount < 0f) {
                        change.consume()
                        val next = dampedSwipeOffset(
                            state.offsetX.value, dragAmount, state.triggerPx, state.maxPx,
                        )
                        if (!hapticArmed && -next >= state.triggerPx) {
                            hapticArmed = true
                            haptic()
                        }
                        scope.launch { state.offsetX.snapTo(next) }
                    } else if (state.offsetX.value < 0f) {
                        // 向右回拖：只收回位移，不消费——抽屉边缘右滑与列表滚动照常。
                        val next = (state.offsetX.value + dragAmount).coerceAtMost(0f)
                        scope.launch { state.offsetX.snapTo(next) }
                    }
                    // 向右且无位移：不消费，抽屉/列表照常。
                },
            )
        }
}

/**
 * 左滑回复容器：底层回复图标（右端）+ 可左滑的内容。
 * [alignment] 决定内容贴哪边：自己消息贴右（CenterEnd），对方贴左（CenterStart）。
 */
@Composable
fun SwipeReplyContainer(
    alignment: Alignment,
    onReply: () -> Unit,
    content: @Composable () -> Unit,
) {
    val state = rememberSwipeToReplyState()
    val palette = LocalMuseAppearance.current.palette
    Box(Modifier.fillMaxWidth(), contentAlignment = alignment) {
        // 底层图标：气泡左滑时从右侧空隙露出，随进度淡入放大。
        Icon(
            painterResource(R.drawable.ic_replay),
            contentDescription = "回复",
            tint = palette.accent,
            modifier = Modifier.align(Alignment.CenterEnd)
                .padding(end = 16.dp)
                .graphicsLayer {
                    val p = state.triggerProgress
                    alpha = p
                    scaleX = 0.6f + 0.4f * p
                    scaleY = 0.6f + 0.4f * p
                },
        )
        Box(Modifier.swipeToReply(state, onReply)) { content() }
    }
}


/**
 * v7.0 页面切换手势（边缘触发横滑切换页面）：二级页从屏幕左/右边缘
 * PAGE_SWIPE_EDGE_DP 内起手横滑，累计位移超过全宽 PAGE_SWIPE_COMMIT_FRACTION
 * （pageSwipeShouldCommit 纯函数）松手即 onCommit()（返回上一页）；
 * 未过阈值松手取消。非边缘起手的拖动不消费，列表滚动与抽屉不受影响。
 * 开关关=RootUi 不挂这个 Modifier（无手势），不是样子货。
 */
fun Modifier.pageSwipeGesture(onCommit: () -> Unit): Modifier = composed {
    val commitWidthPx = remember { mutableFloatStateOf(0f) }
    val dragFraction = remember { mutableFloatStateOf(0f) }
    val fromEdge = remember { mutableStateOf(false) }
    val edgePx = with(LocalDensity.current) { PAGE_SWIPE_EDGE_DP.dp.toPx() }
    Modifier
        .onGloballyPositioned { commitWidthPx.floatValue = it.size.width.toFloat() }
        .pointerInput(edgePx) {
            detectHorizontalDragGestures(
                onDragStart = { start ->
                    val w = commitWidthPx.floatValue
                    fromEdge.value = w > 0f && (start.x <= edgePx || start.x >= w - edgePx)
                    dragFraction.floatValue = 0f
                },
                onHorizontalDrag = { change, dragAmount ->
                    val w = commitWidthPx.floatValue
                    if (fromEdge.value && w > 0f) {
                        dragFraction.floatValue = (dragFraction.floatValue + dragAmount / w).coerceIn(-1f, 1f)
                        change.consume()
                    }
                },
                onDragEnd = {
                    val f = dragFraction.floatValue
                    dragFraction.floatValue = 0f
                    if (pageSwipeShouldCommit(kotlin.math.abs(f))) onCommit()
                },
                onDragCancel = { dragFraction.floatValue = 0f },
            )
        }
}
