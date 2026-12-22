package com.droidbridge.root

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R

/**
 * v6.2 回复 UI（Element X 式独立引用条，不往输入框塞 `>` 原文）：
 * - 输入栏上方的 [ReplyPreviewBar]：回复对象 + 摘要 + 右侧关闭 ×；
 *   只挂 replyToId + 摘要，输入框正文保持干净；
 * - 气泡上方的 [ReplyQuoteCard]：已发消息自带的独立引用卡，点按跳回原消息。
 */

/** 输入栏上方的引用预览条：左 accent 竖线 + 回复对象/摘要 + 关闭。 */
@Composable
fun ReplyPreviewBar(
    senderLabel: String,
    summary: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    // v6.2：关闭键给一记轻触（系统触感关/省电模式时静默，见 Haptics.kt）。
    val haptic = rememberMuseHaptics()
    val shape = RoundedCornerShape(12.dp)
    // v6.3：引用预览条是五个玻璃面之一——液态玻璃（Haze 模糊 + Kyant
    // 折射/高光），不再是半透明卡片 + 描边。
    LiquidGlassBox(
        shape = shape,
        modifier = modifier.fillMaxWidth(),
    ) {
    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .testTag("chat:reply-preview"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 左侧 accent 竖线：引用卡的视觉标记。
        Box(
            Modifier.size(width = 3.dp, height = 28.dp)
                .clip(RoundedCornerShape(50))
                .background(palette.accent),
        )
        Spacer(Modifier.size(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "回复 $senderLabel",
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
                maxLines = 1,
            )
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = palette.subText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            "×",
            style = MaterialTheme.typography.titleLarge,
            color = palette.faint,
            modifier = Modifier
                .clickable { haptic(); onClose() }
                .padding(horizontal = 4.dp)
                .testTag("chat:reply-preview:close"),
        )
    }
    }
}

/** 气泡上方的独立引用卡：点按跳回原消息。 */
@Composable
fun ReplyQuoteCard(
    senderLabel: String,
    summary: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalMuseAppearance.current.palette
    val shape = RoundedCornerShape(10.dp)
    // v7.1.2 step3：引用卡玻璃按压反馈（行为不变）。
    val pressInteraction = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth()
            .museGlassPress(pressInteraction)
            .clip(shape)
            .background(palette.subText.copy(alpha = 0.10f), shape)
            .clickable(
                interactionSource = pressInteraction,
                indication = null,
            ) { onClick() }
            .padding(horizontal = 10.dp, vertical = 7.dp)
            .testTag("chat:quote-card"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(width = 3.dp, height = 26.dp)
                .clip(RoundedCornerShape(50))
                .background(palette.accent),
        )
        Spacer(Modifier.size(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                senderLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
                maxLines = 1,
            )
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = palette.subText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            painterResource(R.drawable.ic_chevron_right),
            contentDescription = "跳到原消息",
            tint = palette.faint,
            modifier = Modifier.size(18.dp),
        )
    }
}
