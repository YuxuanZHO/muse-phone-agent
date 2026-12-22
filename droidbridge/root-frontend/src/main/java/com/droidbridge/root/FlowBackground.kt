package com.droidbridge.root

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 流光背景：多层多色径向渐变光斑缓慢漂移。
 * 深色主题用高饱和冷色光斑叠加提亮，浅色主题用柔和粉彩光斑。
 */
private data class FlowBlob(
    val color: Color,
    val radiusFraction: Float,
    val baseX: Float,
    val baseY: Float,
    val ampX: Float,
    val ampY: Float,
    val phase: Float,
    val speed: Float,
    val timeIndex: Int = 0,
)

private val DarkBlobs = listOf(
    FlowBlob(Color(0xFF6C4DFF), 0.62f, 0.18f, 0.16f, 0.16f, 0.12f, 0.0f, 1.0f, 0),
    FlowBlob(Color(0xFF00C2FF), 0.58f, 0.86f, 0.22f, 0.14f, 0.14f, 1.4f, 0.8f, 1),
    FlowBlob(Color(0xFFFF4FA3), 0.52f, 0.72f, 0.82f, 0.16f, 0.12f, 2.6f, 1.2f, 2),
    FlowBlob(Color(0xFF26E0A8), 0.48f, 0.22f, 0.78f, 0.14f, 0.15f, 3.7f, 0.9f, 1),
    FlowBlob(Color(0xFFFFB84D), 0.40f, 0.50f, 0.48f, 0.20f, 0.16f, 4.9f, 0.65f, 2),
)

private val LightBlobs = listOf(
    FlowBlob(Color(0xFFB7A6FF), 0.64f, 0.16f, 0.14f, 0.16f, 0.12f, 0.0f, 1.0f, 0),
    FlowBlob(Color(0xFFA6E4FF), 0.60f, 0.86f, 0.20f, 0.14f, 0.14f, 1.4f, 0.8f, 1),
    FlowBlob(Color(0xFFFFB7D9), 0.54f, 0.74f, 0.84f, 0.16f, 0.12f, 2.6f, 1.2f, 2),
    FlowBlob(Color(0xFFB2F2DC), 0.50f, 0.20f, 0.80f, 0.14f, 0.15f, 3.7f, 0.9f, 1),
    FlowBlob(Color(0xFFFFE0A3), 0.42f, 0.50f, 0.46f, 0.20f, 0.16f, 4.9f, 0.65f, 2),
)

@Composable
fun FlowBackground(
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    // v7.1.4 转场减负：流光降帧到约 15fps。此前 infiniteTransition 每帧
    // 全屏重绘 5 层径向渐变，Haze 源每帧失效、所有玻璃面每帧重模糊，
    // 是转场卡顿主因。慢漂移 15fps 肉眼无差，Haze 只在流光帧更新。
    var elapsedSec by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = System.nanoTime()
        while (true) {
            delay(66L)
            val now = System.nanoTime()
            elapsedSec += (now - last) / 1_000_000_000f
            last = now
        }
    }

    val blobs = if (darkTheme) DarkBlobs else LightBlobs
    val baseColor = if (darkTheme) Color(0xFF0B0D13) else Color(0xFFF6F5FA)
    val blobAlpha = if (darkTheme) 0.55f else 0.62f
    val blendMode = if (darkTheme) BlendMode.Screen else BlendMode.SrcOver

    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(color = baseColor)

        val shortSide = min(size.width, size.height)
        // 状态只在 draw 阶段读：15fps 只重绘 Canvas，不重组。
        val e = elapsedSec
        val times = floatArrayOf(
            e * (2.0 * PI).toFloat() / 24f,
            e * (2.0 * PI).toFloat() / 31f,
            e * (2.0 * PI).toFloat() / 41f,
        )

        for (blob in blobs) {
            val t = times[blob.timeIndex % times.size] * blob.speed + blob.phase
            val cx = size.width * (blob.baseX + blob.ampX * sin(t))
            val cy = size.height * (blob.baseY + blob.ampY * cos(t * 0.8f + blob.phase * 0.6f))
            val center = Offset(cx, cy)
            val radius = shortSide * blob.radiusFraction
            val colored = blob.color.copy(alpha = blobAlpha)
            val brush = Brush.radialGradient(
                colors = listOf(colored, colored.copy(alpha = blobAlpha * 0.45f), Color.Transparent),
                center = center,
                radius = radius,
            )
            drawRect(
                brush = brush,
                topLeft = Offset.Zero,
                size = size,
                blendMode = blendMode,
            )
        }
    }
}
