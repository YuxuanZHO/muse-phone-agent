package com.droidbridge.root

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.droidbridge.root.museCardFillAlpha
import com.droidbridge.ui.R

/** ＋ panel: four attachment actions as icon tiles, Muse-app style. */
@Composable
internal fun AttachPanel(
    onCamera: () -> Unit,
    onGallery: () -> Unit,
    onFile: () -> Unit,
) {
    val palette = LocalMuseAppearance.current.palette
    MuseCard(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            listOf(
                Triple(R.drawable.ic_camera, "拍照", onCamera),
                Triple(R.drawable.ic_image, "相册图片", onGallery),
                Triple(R.drawable.ic_attach_file, "文件", onFile),
            ).forEach { (icon, label, action) ->
                // v7.1.2 step3：附件玻璃按钮按压反馈（行为不变）。
                val pressInteraction = remember { MutableInteractionSource() }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.museGlassPress(pressInteraction)
                        .clickable(
                            interactionSource = pressInteraction,
                            indication = null,
                        ) { action() }.padding(horizontal = 8.dp)
                        .testTag("chat:attach:$label"),
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(52.dp).clip(CircleShape)
                            .background(palette.accent.copy(alpha = 0.16f), CircleShape),
                    ) {
                        Icon(
                            painterResource(icon),
                            contentDescription = label,
                            tint = palette.accent,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Text(label, style = MaterialTheme.typography.bodySmall, color = palette.text)
                }
            }
        }
    }
    Spacer(Modifier.size(2.dp))
}

/**
 * Telegram service-message pill: system/mode/date notices as a centered
 * translucent grey capsule instead of a full chat bubble.
 */
@Composable
internal fun MuseServicePill(text: String, modifier: Modifier = Modifier) {
    val palette = LocalMuseAppearance.current.palette
    Box(Modifier.fillMaxWidth().then(modifier), contentAlignment = Alignment.Center) {
        Box(
            Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                // v6.4：深色系统/日期胶囊改成 L2 胶囊（不透明 L1 底 + 1dp 淡亮描边），
                // 不再用半透黑叠在近黑画布上——那样胶囊既看不见又和 L1 文字糊在一起。
                // v7.1.2 step3：深色系统/日期胶囊也改成玻璃 L2 胶囊（沿用
                // museCardFillAlpha 公共口径 + 1dp 高光描边），不再 alpha=1f 实块。
                .background(
                    if (palette.dark)
                        palette.card.copy(
                            alpha = museCardFillAlpha(palette.dark, palette.cardAlpha, 0.6f, palette.glass),
                        )
                    else androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.14f),
                    androidx.compose.foundation.shape.RoundedCornerShape(50),
                )
                .then(
                    if (palette.dark) {
                        Modifier.border(
                            1.dp,
                            palette.outline,
                            androidx.compose.foundation.shape.RoundedCornerShape(50),
                        )
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.labelMedium,
                color = if (palette.dark) palette.subText else palette.text,
            )
        }
    }
}
