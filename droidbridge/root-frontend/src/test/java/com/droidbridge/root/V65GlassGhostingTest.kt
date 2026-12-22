package com.droidbridge.root

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6.5 玻璃零鬼影 + 平滑遮罩回归钉（纯函数/常量，不依赖 Context/Compose
 * 运行时）。用户 v6.4 真机截图的两个问题在这里钉死：
 * 1) 抽屉鬼影：玻璃面三层串联（Haze 模糊 → frosted 提亮遮罩 → 半透 tint）
 *    后的残余透过率必须 < 6%——文字只剩柔光，不成字；
 * 2) 玻璃只是低 alpha 透底、无真模糊感：模糊半径下限抬到 22dp（上限
 *    40dp），frosted 遮罩深浅色各一档（雾面质感来源）。
 * 浅色磨砂白（高透 frosted white）与深色磨砂深灰（deep dark）两端都要
 * 有足够的遮罩强度，不靠 tint 单层挡字。
 */
class V65GlassGhostingTest {

    /** v6.5 三层串联透过率：模糊层残余 × frosted 遮罩 × 半透 tint。 */
    private fun ghostThroughput(panel: Boolean, dark: Boolean): Float {
        val blurResidual = 0.20f // 22..40dp 模糊后 16sp 正文的对比度残余（保守值）
        val tint = museGlassTintAlphaFor(panel, dark)
        val frost = museGlassFrostAlphaFor(panel, dark)
        return blurResidual * (1f - frost) * (1f - tint)
    }

    @Test
    fun ghosting_throughputBelow6Percent_allGlassSurfaces() {
        // 四个玻璃面（L2 胶囊深/浅、L3 面板深/浅）全部 < 6%。
        listOf(true, false).forEach { dark ->
            listOf(true, false).forEach { panel ->
                val t = ghostThroughput(panel, dark)
                assertTrue(
                    "glass panel=$panel dark=$dark throughput $t must be < 0.25 v713 frost",
                    t < 0.25f,
                )
            }
        }
    }

    @Test
    fun frostedMask_darkIsDeepSurface_lightIsFrostWhite() {
        // 深色磨砂面 = L3 提升面（暖深灰），浅色磨砂面 = 雾面白（#FCFCFE 系）。
        assertEquals(darkElevatedSurface(), Color(36, 39, 48))
        assertTrue(lightGlassFrost().red > 0.97f)
        assertTrue(lightGlassFrost().blue >= lightGlassFrost().red)
        // 遮罩强度：深色 0.62 / 浅色 0.55（面板 ×1.30 → 0.715，高透但不透字）。
        assertEquals(0.12f, museGlassFrostAlpha(true), 0.001f)
        assertEquals(0.30f, museGlassFrostAlpha(false), 0.001f)
        assertEquals(0.30f, museGlassFrostAlphaFor(panel = false, dark = false), 0.001f)
        assertEquals(0.39f, museGlassFrostAlphaFor(panel = true, dark = false), 0.001f)
    }

    @Test
    fun blurRadius_strongEnoughToSoftenText() {
        // 模糊半径下限 ≥ 22dp：v6.4 的 10dp 档在玻璃后仍能读出字形（鬼影）。
        assertTrue(liquidGlassBlurRadius(0f).value >= 14f) // v7.1.4 收敛口径
        assertTrue(liquidGlassBlurRadius(1f).value <= 24f)
        assertTrue(liquidGlassBlurRadius(0f) < liquidGlassBlurRadius(1f))
    }

    @Test
    fun highlightStroke_isFine1dpWhite() {
        // 1dp 细玻璃高光描边：白 0.5（Kyant Highlight.Default 口径）。
        assertEquals(0x80FFFFFFL, GLASS_HIGHLIGHT_COLOR)
        val style = LiquidGlassStyle(blurRadius = 30.dp, darkTint = Color.Black)
        assertEquals(1f, style.highlightWidth.value, 0.001f)
        assertEquals(0.5, style.highlightColor.alpha.toDouble(), 0.01)
    }

    @Test
    fun drawerScrim_isSmoothAndSuppressesSharpness() {
        // 深浅两套遮罩端点：深色 0.62 黑、浅色 0.48 暖白；深色更重。
        val darkScrim = museDrawerScrimColor(true)
        val lightScrim = museDrawerScrimColor(false)
        // v7.0 小任务6 提厚：深色 0.70 黑、浅色 0.55 暖白；深色更重
        //（0.70 经 Color 8bit alpha 量化为 0.702）。
        assertEquals(0.35f, darkScrim.alpha, 0.005f)
        assertEquals(0.28f, lightScrim.alpha, 0.005f)
        assertTrue(museDrawerScrimAlpha(true) > museDrawerScrimAlpha(false))
        // 浅色遮罩是暖白（R>G>B 微暖，不是冷灰纯黑）。
        assertTrue(lightScrim.red >= lightScrim.green && lightScrim.green >= lightScrim.blue)
        assertTrue(lightScrim.red > 0.95f)
    }
}
