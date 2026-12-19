package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.0 小任务5 模糊系统开关组合逻辑回归钉（纯函数，JVM 可跑）：
 * 覆盖「导航栏/底栏模糊」「悬浮底栏」「液态玻璃」「导航栏悬停」四开关的
 * 组合口径——
 * · barHazeAllowed：贴边条真实 backdrop 模糊只在 hazeBars+navBarBlur 同开
 *   时允许；panel（抽屉/对话框）不受 navBarBlur 管辖（防透字底线）。
 * · bottomBarGeometry：悬浮胶囊 / 悬停 / 通栏三态几何互不覆盖
 *   （floatBottomBar 优先于 navBarHover）。
 * · chatListBottomPadDp：悬停把列表底部留白收窄 36dp（listExtraPadDp 负值
 *   生效点），默认 0 不改变 v6.8 口径。
 * · museGlassEdgeSheen：液态玻璃开关关时卡片退回普通 outline 描边。
 * · liquidGlassBlurRadius / museGlassFrostAlpha：玻璃强度→模糊半径映射，
 *   挡字底线（frosted 遮罩）不随主题深浅翻转走极端。
 */
class V70BlurSystemTest {

    // ── barHazeAllowed：四开关组合里的「导航栏/底栏模糊」生效点 ──

    @Test
    fun barHazeAllowed_allSixCombinations() {
        // 贴边条（panel=false）：hazeBars（玻璃面）与 navBarBlur（本开关）
        // 都开才挂真模糊。
        assertTrue(barHazeAllowed(false, hazeBars = true, navBarBlur = true))
        // navBarBlur 单独开没有玻璃层 → 保持不透明实底，不许半透透字冒充。
        assertFalse(barHazeAllowed(false, hazeBars = false, navBarBlur = true))
        // hazeBars 单独开（v6.9 老口径）：条仍是玻璃面（glassLayerMode 层），
        // 但本开关关时不新增贴边条 blur 许可变化——barHazeAllowed 只组合两开关。
        assertFalse(barHazeAllowed(false, hazeBars = true, navBarBlur = false))
        assertFalse(barHazeAllowed(false, hazeBars = false, navBarBlur = false))
        // 抽屉/对话框 panel=true 不受 navBarBlur 管辖（防透字底线归 v6.5）。
        assertTrue(barHazeAllowed(true, hazeBars = false, navBarBlur = false))
        assertTrue(barHazeAllowed(true, hazeBars = true, navBarBlur = false))
    }

    // ── bottomBarGeometry：悬浮底栏 / 导航栏悬停 / 通栏三态 ──

    @Test
    fun bottomBarGeometry_floatingHoverDocked_dontCollide() {
        val floating = bottomBarGeometry(floatBottomBar = true, navBarHover = true)
        val hover = bottomBarGeometry(floatBottomBar = false, navBarHover = true)
        val docked = bottomBarGeometry(floatBottomBar = false, navBarHover = false)
        // 悬浮：贴边脱离 + 圆角胶囊 + 阴影（与贴边两态的区别在 margin/圆角/阴影，
        // 悬浮态的列表垫高走 bottomMarginDp，listExtraPadDp 为 0——不双扣）。
        assertTrue(floating.horizontalMarginDp > 0f && floating.bottomMarginDp > 0f)
        assertTrue(floating.cornerRadiusDp >= 24f && floating.shadowDp > 0f)
        assertEquals(0f, floating.listExtraPadDp, 0.0001f)
        // 悬停：栏体样式与通栏一致（贴边、无圆角、无阴影），只收窄留白。
        assertEquals(docked.horizontalMarginDp, hover.horizontalMarginDp, 0.0001f)
        assertEquals(docked.cornerRadiusDp, hover.cornerRadiusDp, 0.0001f)
        assertEquals(docked.shadowDp, hover.shadowDp, 0.0001f)
        // 悬停与通栏的区别只在 listExtraPadDp：再减 36dp → 内容滚到栏体下。
        assertEquals(docked.listExtraPadDp - 36f, hover.listExtraPadDp, 0.0001f)
        // floatBottomBar 开时 hover 维度不生效（悬浮胶囊几何优先）。
        assertEquals(
            bottomBarGeometry(floatBottomBar = true, navBarHover = false),
            bottomBarGeometry(floatBottomBar = true, navBarHover = true),
        )
    }

    // ── chatListBottomPadDp：悬停收窄留白的生效点 ──

    @Test
    fun chatListBottomPad_extraPadNarrowsByHoverGeometry() {
        val ime = 800
        val nav = 120
        val density = 2.5f
        val base = chatListBottomPadDp(ime, nav, density)
        val hoverGeo = bottomBarGeometry(false, true)
        assertTrue(hoverGeo.listExtraPadDp < 0f)
        val hoverPad = chatListBottomPadDp(ime, nav, density, hoverGeo.listExtraPadDp)
        // 悬停把底部留白收窄 36dp（listExtraPadDp=-72 vs 通栏 -36）。
        assertEquals(hoverGeo.listExtraPadDp, (hoverPad - base).toFloat(), 0.0001f)
        assertEquals(-72f, hoverGeo.listExtraPadDp, 0.0001f)
        // 默认参数（listExtraPadDp=0）不动 v6.8 口径。
        assertEquals(base, chatListBottomPadDp(ime, nav, density, 0f))
        assertEquals(base, chatListBottomPadDp(ime, nav, density))
        // 悬浮态 listExtraPadDp=0：垫高只走 bottomMarginDp，不双扣。
        assertEquals(base, chatListBottomPadDp(ime, nav, density, bottomBarGeometry(true, false).listExtraPadDp))
    }

    // ── museGlassEdgeSheen：液态玻璃卡片边缘光泽 ──

    @Test
    fun glassEdgeSheen_offReturnsNull_onGivesThreeBandAlphas() {
        assertNull(museGlassEdgeSheen(false, dark = true))
        assertNull(museGlassEdgeSheen(false, dark = false))
        val dark = museGlassEdgeSheen(true, dark = true)!!
        val light = museGlassEdgeSheen(true, dark = false)!!
        // 三段渐变：上缘高光 > 中段近透明，下缘微反光但不压过顶缘。
        assertTrue(dark.topAlpha > dark.midAlpha)
        assertTrue(dark.topAlpha > dark.bottomAlpha)
        assertTrue(light.topAlpha > light.midAlpha)
        // 全部落在可见但不糊字的范围。
        listOf(dark, light).forEach {
            assertTrue(it.topAlpha in 0f..1f && it.midAlpha in 0f..1f && it.bottomAlpha in 0f..1f)
        }
    }

    // ── 玻璃强度 → 模糊半径 / 遮罩口径（挡字底线不冒充） ──

    @Test
    fun glassBlurRadius_andFrost_keepLegibilityFloor() {
        assertEquals(22f, liquidGlassBlurRadius(0f).value, 0.0001f)
        assertEquals(40f, liquidGlassBlurRadius(1f).value, 0.0001f)
        assertTrue(liquidGlassBlurRadius(0.5f).value in 22f..40f)
        assertEquals(0.62f, museGlassFrostAlpha(dark = true), 0.0001f)
        assertEquals(0.55f, museGlassFrostAlpha(dark = false), 0.0001f)
        // 面板比胶囊更实（浅色 1.30×），深色钉在层级常量上。
        assertTrue(museGlassFrostAlphaFor(true, false) > museGlassFrostAlphaFor(false, false))
        assertEquals(DARK_GLASS_PANEL_TINT_ALPHA, museGlassTintAlphaFor(true, true), 0.0001f)
        assertEquals(DARK_GLASS_TINT_ALPHA, museGlassTintAlphaFor(false, true), 0.0001f)
    }
}
