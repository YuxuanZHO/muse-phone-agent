package com.droidbridge.root

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6.3 液态玻璃材质回归钉（纯函数单测，不依赖 Context/Compose 运行时）：
 * - 折射/高光共用的每角圆角口径（Kyant lens()/highlight 的 cornerRadii）；
 * - 模糊半径映射与统一材质默认参数；
 * - 玻璃面白名单：材质只允许五个面使用（编译期由 LiquidGlassBox 调用点保证，
 *   这里钉住回退枚举与样式默认值不被悄悄改掉）。
 */
class LiquidGlassTest {

    private val density1 = Density(1f)
    private val density2 = Density(2f)

    @Test
    fun cornerRadii_uniformRoundedCorners() {
        val radii = cornerRadiiFor(
            RoundedCornerShape(16.dp),
            IntSize(100, 200),
            LayoutDirection.Ltr,
            density2,
        )
        // 16dp × density 2 = 32px，四角一致。
        assertEquals(4, radii.size)
        radii.forEach { assertEquals(32f, it, 0.001f) }
    }

    @Test
    fun cornerRadii_mixedDrawerCorners() {
        // 抽屉形状：左侧方角、右侧 16dp 圆角。
        val shape = RoundedCornerShape(
            topStart = 0.dp, bottomStart = 0.dp, topEnd = 16.dp, bottomEnd = 16.dp,
        )
        val radii = cornerRadiiFor(shape, IntSize(300, 800), LayoutDirection.Ltr, density1)
        assertEquals(0f, radii[0], 0.001f) // 左上
        assertEquals(16f, radii[1], 0.001f) // 右上
        assertEquals(16f, radii[2], 0.001f) // 右下
        assertEquals(0f, radii[3], 0.001f) // 左下
    }

    @Test
    fun cornerRadii_rtlSwapsStartEnd() {
        val shape = RoundedCornerShape(
            topStart = 0.dp, bottomStart = 0.dp, topEnd = 16.dp, bottomEnd = 16.dp,
        )
        val radii = cornerRadiiFor(shape, IntSize(300, 800), LayoutDirection.Rtl, density1)
        assertEquals(16f, radii[0], 0.001f) // RTL 下左上取 topEnd
        assertEquals(0f, radii[1], 0.001f)
        assertEquals(0f, radii[2], 0.001f)
        assertEquals(16f, radii[3], 0.001f)
    }

    @Test
    fun cornerRadii_clampedToHalfMinDimension() {
        // 24dp 圆角装进 20px 高的条带：钳制到 minDimension/2 = 10px。
        val radii = cornerRadiiFor(
            RoundedCornerShape(24.dp),
            IntSize(200, 20),
            LayoutDirection.Ltr,
            density1,
        )
        radii.forEach { assertEquals(10f, it, 0.001f) }
    }

    @Test
    fun cornerRadii_nonCornerShapeFallsBackToCircle() {
        val radii = cornerRadiiFor(
            CircleShape,
            IntSize(40, 40),
            LayoutDirection.Ltr,
            density1,
        )
        radii.forEach { assertEquals(20f, it, 0.001f) }
    }

    @Test
    fun blurRadius_followsGlassStrength() {
        // v6.5：22..40dp 真模糊（低档也要糊开 16sp 正文）。
        assertEquals(22f, liquidGlassBlurRadius(0f).value, 0.001f)
        assertEquals(32.8f, liquidGlassBlurRadius(0.6f).value, 0.001f)
        assertEquals(40f, liquidGlassBlurRadius(1f).value, 0.001f)
    }

    @Test
    fun styleDefaults_matchKyantParams() {
        // Kyant Highlight 默认：0.5dp 线宽、45°、falloff 1、白 0.5；
        // 折射带 10dp、位移 6dp（865 克制值，带宽大于位移）。
        val style = LiquidGlassStyle(blurRadius = 20.dp, darkTint = Color.Black)
        // v6.4：高光描边统一 1dp 细亮线（规范「1dp light highlight stroke」）。
        assertEquals(1f, style.highlightWidth.value, 0.001f)
        assertEquals(45f, style.highlightAngleDeg, 0.001f)
        assertEquals(1f, style.highlightFalloff, 0.001f)
        // 高光色 alpha 量化到 8bit（0x80 = 128/255 ≈ 0.502）。
        assertEquals(0.5, style.highlightColor.alpha.toDouble(), 0.01)
        assertEquals(10f, style.refractionHeight.value, 0.001f)
        assertEquals(6f, style.refractionAmount.value, 0.001f)
        assertTrue(style.refractionAmount < style.refractionHeight)
        assertEquals(0.45f, style.tintAlpha, 0.001f)
    }

    @Test
    fun highlightLayer_clippedToShape_noOverflow() {
        // v7.0.9：白色输入框高光描边左右溢出——高光层必须按 shape clip，
        // 描边外半圈/模糊外扩被裁掉，只在轮廓内侧保留高光。
        val src = runCatching { java.io.File("src/main/java/com/droidbridge/root/LiquidGlass.kt").readText() }
            .getOrElse {
                java.io.File("../src/main/java/com/droidbridge/root/LiquidGlass.kt").readText()
            }
        val fn = src.indexOf("private fun LiquidGlassHighlight(")
        assertTrue("LiquidGlassHighlight 源码存在", fn >= 0)
        val body = src.substring(fn)
        assertTrue(
            "高光层必须 clip(shape) 后绘制，防止描边/模糊溢出胶囊轮廓",
            body.contains("modifier.clip(shape).drawWithCache"),
        )
    }

    @Test
    fun fallbackCoversAllSurfaces() {
        // 三种退路各有归属：Tint（顶栏/输入栏/引用条）、Ground（抽屉）、
        // OpaqueSurface（对话框）；增删退路时此处先响。
        assertEquals(3, LiquidGlassFallback.entries.size)
        assertTrue(LiquidGlassFallback.entries.containsAll(
            listOf(
                LiquidGlassFallback.Tint,
                LiquidGlassFallback.Ground,
                LiquidGlassFallback.OpaqueSurface,
            ),
        ))
    }
}
