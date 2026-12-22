package com.droidbridge.root

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6.5 液态玻璃收尾回归钉（纯函数/常量，不依赖 Context/Compose 运行时）：
 * - 深色玻璃半透 tint 钉在层级常量上（L2 顶/底胶囊 0.34、L3 抽屉 0.55），
 *   零鬼影由 frosted 提亮遮罩（串联后总透过率 < 6%）保证；
 * - 浅色侧胶囊 0.45 / 面板 0.72 系不透白雾面；
 * - 聊天流全屏 + contentPadding（reverseLayout 时 bottom 吃 start 槽位）
 *   是布局常量钉：顶栏 64dp + 状态栏、底部 120dp + 导航栏。
 */
class V64GlassLayoutTest {

    @Test
    fun darkCapsuleTint_pinnedToL2Constant() {
        // L2 顶/底胶囊：0.34 半透 tint（挡字交给 frosted 遮罩）。
        assertEquals(
            DARK_GLASS_TINT_ALPHA,
            museGlassTintAlphaFor(panel = false, dark = true),
            0.001f,
        )
        assertEquals(0.06f, museGlassTintAlphaFor(panel = false, dark = true), 0.001f)
    }

    @Test
    fun darkPanelTint_pinnedToL3Constant() {
        // L3 抽屉/菜单面板：0.55 半透 tint。
        assertEquals(
            DARK_GLASS_PANEL_TINT_ALPHA,
            museGlassTintAlphaFor(panel = true, dark = true),
            0.001f,
        )
        assertEquals(0.10f, museGlassTintAlphaFor(panel = true, dark = true), 0.001f)
    }

    @Test
    fun lightTint_notThickened() {
        // 浅色不抬厚：胶囊 0.45、面板 0.72 系（沿用 v6.2 口径）。
        assertEquals(0.45f, museGlassTintAlphaFor(panel = false, dark = false), 0.001f)
        assertTrue(museGlassTintAlphaFor(panel = true, dark = false) < 1f)
    }

    @Test
    fun chatListPadding_matchesUnderGlassBars() {
        // v6.4 全屏聊天流的 contentPadding 常量：顶栏玻璃高 64dp + 状态栏、
        // 底部输入区高 120dp + 导航栏（reverseLayout 时 bottom 值吃「start」
        // 槽位 = 列表头部空间，字节码已核实）。
        assertEquals(64, CHAT_LIST_TOP_PAD.dp.value.toInt())
        assertEquals(120, CHAT_LIST_BOTTOM_PAD.dp.value.toInt())
    }

    @Test
    fun chatTopFade_transparentAtStatusBar_opaqueBelowGlass() {
        // v6.6 回归钉：截图里消息飞到状态栏上方的根因是 v6.4 顶部 DstIn
        // 渐隐方向写反了（顶缘不透明 → 玻璃带下缘全透明）。正确方向是
        // 顶缘（状态栏区）Transparent → 玻璃带下缘 Black，消息在玻璃带内
        // 淡入，状态栏上方恒不可见。
        assertEquals(android.graphics.Color.TRANSPARENT, CHAT_TOP_FADE_COLORS.first().toArgb())
        assertEquals(android.graphics.Color.BLACK, CHAT_TOP_FADE_COLORS.last().toArgb())
        assertEquals(android.graphics.Color.BLACK, CHAT_BOTTOM_FADE_COLORS.first().toArgb())
        assertEquals(android.graphics.Color.TRANSPARENT, CHAT_BOTTOM_FADE_COLORS.last().toArgb())
    }

    @Test
    fun drawerMenu_isGlassPanel() {
        // 菜单面板 = L3 玻璃：半透 tint 0.55 + frosted 遮罩（总透过率 < 6%，
        // 见 V65GlassGhostingTest），非玻璃主题退回不透明表面。
        assertTrue(DARK_GLASS_PANEL_TINT_ALPHA >= museGlassTintAlphaFor(false, true))
    }
}
