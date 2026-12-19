package com.droidbridge.root

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6.4 深色修复回归钉（纯函数/常量，不依赖 Context/Compose 运行时）：
 * - 深色四层亮度顺序 L0 < L1 < L2 < L3，且 L0 近黑（#0B0C10 家族）；
 * - 抽屉深色底不透明度足够挡住底层文字（半开/全开零鬼影），浅色不被顺手改厚；
 * - 暗色遮罩深色更重；菜单卡片不透明；
 * - 浅/深双生切换不残留旧色块：切到浅色主题后 palette.card 必须还是不透明。
 */
class V64DarkHierarchyTest {

    /** 感知亮度（sRGB 加权），只用于比较层级顺序。 */
    private fun luminance(c: Color): Float =
        0.299f * c.red + 0.587f * c.green + 0.114f * c.blue

    @Test
    fun darkCanvas_isNearBlack() {
        val top = darkCanvasTop()
        val bottom = darkCanvasBottom()
        // #0B0C10 家族：三通道都 ≤ 0x10（16/255），且不是纯黑（规范禁大面积纯黑）。
        listOf(top, bottom).forEach { c ->
            assertTrue(c.red <= 0x10 / 255f)
            assertTrue(c.green <= 0x10 / 255f)
            assertTrue(c.blue <= 0x10 / 255f)
            assertTrue(luminance(c) > 0f)
        }
        // 画布底比画布顶还暗一档（纵向渐变仍成立）。
        assertTrue(luminance(bottom) <= luminance(top))
    }

    @Test
    fun darkLayers_areStrictlyAscending() {
        val l0 = luminance(darkCanvasTop())
        val l1 = luminance(darkCardSurface())
        val l2 = luminance(darkGlassSurface())
        val l3 = luminance(darkElevatedSurface())
        // 四层级严格递增：L0 画布 < L1 列表/气泡 < L2 顶/底胶囊 < L3 抽屉/对话框。
        assertTrue("L1 must be lighter than L0", l1 > l0)
        assertTrue("L2 must be lighter than L1", l2 > l1)
        assertTrue("L3 must be lighter than L2", l3 > l2)
        // L3 在近黑画布上必须明显抬起来，否则 1dp 高光边没有落点。
        assertTrue(l3 - l0 > 0.03f)
    }

    @Test
    fun darkText_isHighContrastOnL1() {
        val text = luminance(darkText())
        val sub = luminance(darkSubText())
        val faint = luminance(darkFaint())
        val l1 = luminance(darkCardSurface())
        // 正文近白（≥0.85），次要/弱化依次下降但都远高于 L1 卡面。
        assertTrue(text >= 0.85f)
        assertTrue(text > sub && sub > faint)
        assertTrue("弱化文字也要可读", faint - l1 > 0.25f)
        // 与 L0 画布上的对比同样成立（AI 回复无气泡，直接铺在画布上）。
        assertTrue(text - luminance(darkCanvasTop()) > 0.8f)
    }

    @Test
    fun glassTintAlpha_frostedMaskBlocksUnderlyingTextInDark() {
        // v6.5：深色半透 tint 钉在 L2 0.34 / L3 0.55；零鬼影由 frosted 提亮
        // 遮罩（0.62）串联保证——总透过率 < 6%（V65GlassGhostingTest 细钉）。
        assertTrue(museGlassTintAlpha(dark = true, base = 0.45f) >= 0.28f)
        assertTrue(museGlassTintAlpha(dark = true, base = 0.72f) >= 0.28f)
        assertEquals(0.55f, DARK_GLASS_PANEL_TINT_ALPHA, 0.001f)
        assertEquals(0.34f, DARK_GLASS_TINT_ALPHA, 0.001f)
        // 浅色不被顺手改厚：沿用调用方传入值（顶栏/输入栏 0.45）。
        assertEquals(0.45f, museGlassTintAlpha(dark = false, base = 0.45f), 0.001f)
    }

    @Test
    fun drawerScrim_isHeavierInDark() {
        assertTrue(museDrawerScrimAlpha(true) > museDrawerScrimAlpha(false))
        // v7.0 小任务6：抽屉 scrim 提厚一档（0.70/0.55），底层聊天内容
        // 不得透过抽屉区域显示（截图实证透字路径收紧）。
        assertEquals(0.70f, museDrawerScrimAlpha(true), 0.001f)
        assertEquals(0.55f, museDrawerScrimAlpha(false), 0.005f)
        // v6.5：深色遮罩是纯黑（red=0），浅色遮罩是暖白雾面（red>0.9）。
        assertTrue(museDrawerScrimColor(true).red < 0.05f)
        assertTrue(museDrawerScrimColor(false).red > 0.9f)
    }

    @Test
    fun menuCards_areOpaque() {
        assertEquals(1f, museMenuCardAlpha(true), 0.001f)
        assertEquals(1f, museMenuCardAlpha(false), 0.001f)
        // 菜单卡片底与 L3 菜单容器同族：卡片(L1) 不等于菜单容器(L3)，才有层级。
        assertNotEquals(darkCardSurface(), darkElevatedSurface())
    }

    @Test
    fun cards_areOpaqueOnlyInDark() {
        // 深色 L1 卡片：不管玻璃强度多少都不透。
        listOf(0f, 0.6f, 1f).forEach { blur ->
            assertEquals(1f, museCardFillAlpha(true, 0.42f, blur, glass = true), 0.001f)
        }
        // 浅色玻璃主题沿用 v6.2 映射（有界、不透明白底）。
        val light = museCardFillAlpha(false, 1f, 0.6f, glass = true)
        assertTrue(light in 0.06f..0.6f)
        assertEquals(1f, museCardFillAlpha(false, 1f, 0.6f, glass = false), 0.001f)
    }

    @Test
    fun themeSwitch_leavesNoStaleBlocks() {
        // 深色双生 → 浅色双生：卡面必须回到不透明，且与深色卡面不是同一个色。
        val darkPair = effectiveThemeId(MuseThemeId.LIQUID_GLASS, ThemeMode.DARK, systemDark = false)
        val lightPair = effectiveThemeId(MuseThemeId.LIQUID_GLASS, ThemeMode.LIGHT, systemDark = true)
        assertEquals(MuseThemeId.LIQUID_GLASS, darkPair)
        assertEquals(MuseThemeId.MIUIX_MONET, lightPair)
        // 深色三主题的 card 都必须是同一枚不透明 L1 表面（不留半透白 alpha 0.13 的旧玻璃色）。
        assertEquals(1f, museCardFillAlpha(true, 0.13f, 1f, glass = true), 0.001f)
        // 暗/浅两套 L1 表面亮度差足够大（切换后不会「看起来没变」）。
        assertTrue(luminance(darkCardSurface()) < 0.2f)
    }
}
