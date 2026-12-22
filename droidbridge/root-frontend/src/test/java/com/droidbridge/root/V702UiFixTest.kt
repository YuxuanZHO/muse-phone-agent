package com.droidbridge.root

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.0.2 截图三问题修复回归钉（纯函数，JVM 可跑）：
 *
 * 1) 顶栏胶囊材质割裂：v7.0.2 起状态栏带（MuseStatusBarBlurBar）走与
 *    顶/底胶囊同一套 LiquidGlassBox 液态玻璃材质，不再自挂第二套高斯
 *    模糊/遮罩参数。纯函数层证据：状态栏带的 blur 许可/遮罩/高度/半径
 *    口径仍存在且回归钉不透改动（实现层换材质不影响口径），几何与
 *    「悬浮胶囊」档位一致。
 *
 * 2) 手势导航区多一道横线：根因 = 悬浮胶囊（v7.1.1）之下还垫着一层
 *    手势导航条高度的可见带。dock 几何的 gestureInsetOverlapDp 钉在 0
 *    —— 不再叠层（透明间距给列表呼吸位，不画任何面）。
 *
 * 3) 白色主题输入胶囊多出两个角：根因 = 玻璃面的 frost/tint/highlight
 *    都带 shape，内容层没按 shape 裁（浅色下圆角处露直角像素）。
 *    cornerRadiiFor 对超尺寸半径 coerceAtMost(maxRadius) 钉住，折射
 *    着色器 uniform 不越界；圆角口径 = 悬浮胶囊同档 28dp。
 */
class V702UiFixTest {

    // ── 问题1：材质统一（状态栏带口径不透改动，胶囊档位一致） ──

    @Test
    fun statusBarBand_keepsExistingBlurGatePins() {
        // 口径函数保留：blur 许可与遮罩 alpha 语义不变（胶囊层实现换材质
        // 不动这些纯函数——单测口径证据）。
        assertTrue(statusBarBlurAllowed(hazeBars = true, navBarBlur = true))
        assertFalse(statusBarBlurAllowed(hazeBars = true, navBarBlur = false))
        assertFalse(statusBarBlurAllowed(hazeBars = false, navBarBlur = true))
        // blur 关 → 实底（alpha 1f），不许半透透字冒充模糊。
        assertEquals(1f, statusBarBarMaskAlpha(dark = false, blurAllowed = false), 0.0001f)
        // blur 开 → 与玻璃面同一 frosted 系数（浅 0.55 / 深 0.62）。
        assertEquals(museGlassFrostAlpha(dark = false), statusBarBarMaskAlpha(dark = false, blurAllowed = true), 0.0001f)
        assertEquals(museGlassFrostAlpha(dark = true), statusBarBarMaskAlpha(dark = true, blurAllowed = true), 0.0001f)
    }

    @Test
    fun statusBarBand_usesSameGlassMaterialConstants() {
        // 材质统一后的口径：状态栏带 blur 半径 = 玻璃口径下限 22dp
        // （liquidGlassBlurRadius(0f)），高度 56dp，与 v7.0 钉一致；
        // 浅/深 frosted 遮罩系数与 LiquidGlassBox 同一份 museGlassFrostAlpha。
        assertEquals(liquidGlassBlurRadius(0f).value, statusBarBlurRadiusDp().dp.value, 0.0001f)
        assertEquals(56f, statusBarBlurBarHeightDp(), 0.0001f)
        assertEquals(0.30f, museGlassFrostAlpha(false), 0.0001f)
        assertEquals(0.12f, museGlassFrostAlpha(true), 0.0001f)
    }

    // ── 问题2：手势导航区横线（不再叠层） ──

    @Test
    fun dockGeometry_noExtraGestureBandOverlap() {
        // 修复根因钉：悬浮胶囊之下不再垫手势导航条高度的可见带
        // （gestureInsetOverlapDp = 0）。dock 开/关都是 0。
        assertEquals(0f, dockTopBarGeometry(true).gestureInsetOverlapDp, 0.0001f)
        assertEquals(0f, dockTopBarGeometry(false).gestureInsetOverlapDp, 0.0001f)
    }

    @Test
    fun dockGeometry_on_keepsFloatingCapsulePins() {
        val geo = dockTopBarGeometry(true)
        assertEquals(12f, geo.horizontalMarginDp, 0.0001f)
        assertEquals(6f, geo.topMarginDp, 0.0001f)
        assertEquals(28f, geo.cornerRadiusDp, 0.0001f)
    }

    // ── 问题3：白色主题胶囊圆角（裁切与半径口径） ──

    @Test
    fun cornerRadiiFor_capsRadiusAtHalfMinDimension() {
        val density = Density(2f)
        val shape = RoundedCornerShape(28.dp)
        // 高度小于 2×半径的极端容器：半径必须被钳在半高，不再越界出角。
        val radii = cornerRadiiFor(
            shape,
            IntSize(400, 40),
            LayoutDirection.Ltr,
            density,
        )
        val capped = 40f / 2f
        radii.forEach { assertEquals(capped, it, 0.0001f) }
    }

    @Test
    fun cornerRadiiFor_capsule28dpMatchesFloatingBottomBarTier() {
        // 顶/底胶囊同一圆角档位（28dp），白色主题下两个玻璃面同口径裁切。
        assertEquals(
            bottomBarGeometry(floatBottomBar = true).cornerRadiusDp,
            dockTopBarGeometry(true).cornerRadiusDp,
        )
        assertEquals(28f, bottomBarGeometry(floatBottomBar = true).cornerRadiusDp, 0.0001f)
    }

    @Test
    fun cornerRadiiFor_nonCornerShape_fallsBackToHalfMinDimension() {
        val density = Density(2f)
        val radii = cornerRadiiFor(
            CircleShape,
            IntSize(200, 80),
            LayoutDirection.Ltr,
            density,
        )
        radii.forEach { assertEquals(40f, it, 0.0001f) }
    }

    @Test
    fun glassFrostAlpha_lightIsSofterThanDark() {
        // 白色主题观感钉：浅色 frosted 面比深色更亮更实（两个角修复后
        // 露出的直角像素不再由更透的面放大）。
        assertTrue(museGlassFrostAlpha(false) > museGlassFrostAlpha(true))
    }

    @Test
    fun lightGlassFrost_isNearWhiteFrost() {
        // 浅色磨砂面 = 冷白雾面 #FCFCFE（与截图白主题胶囊一致）。
        assertEquals(252f, lightGlassFrost().red * 255f, 0.5f)
        assertEquals(252f, lightGlassFrost().green * 255f, 0.5f)
        assertEquals(254f, lightGlassFrost().blue * 255f, 0.5f)
    }
}
