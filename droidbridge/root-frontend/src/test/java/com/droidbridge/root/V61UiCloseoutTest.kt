package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6.1 UI 收尾回归钉：
 * - 许愿机下线：SettingPage 不再有 Wish 入口（设置页、抽屉、主导航
 *   均无许愿机；自动化任务走抽屉二级页）；
 * - 克制光斑：restrainedBlobAlpha 上限 0.32，随输入单调、不放大。
 * 纯函数单测，不依赖 Context/Compose，可在 JVM 单测里跑。
 */
class V61UiCloseoutTest {

    @Test
    fun settingPages_haveNoWishEntry() {
        val names = SettingPage.entries.map { it.name }
        assertFalse(names.contains("Wish"))
        assertTrue(names.containsAll(listOf("Agent", "Mcp", "Trust", "Appearance", "Pairing", "Tailscale")))
    }

    @Test
    fun restrainedBlobAlpha_capsAtPoint32() {
        // 最艳的壁纸光斑（0.62）满玻璃强度也不得超过 0.32。
        assertEquals(0.32f, restrainedBlobAlpha(0.62f, 1f), 0.001f)
        assertEquals(0.32f, restrainedBlobAlpha(1f, 1f), 0.001f)
    }

    @Test
    fun restrainedBlobAlpha_scalesDownAndKeepsZero() {
        assertEquals(0f, restrainedBlobAlpha(0f, 0.6f), 0.001f)
        // 液态玻璃主光斑 0.50、默认玻璃 0.6：约 0.255，远低于旧值 0.475。
        val v = restrainedBlobAlpha(0.50f, 0.6f)
        assertTrue(v > 0.20f && v < 0.30f)
        // 同一光斑，玻璃强度越高越亮，但始终单调有界。
        assertTrue(restrainedBlobAlpha(0.50f, 1f) > restrainedBlobAlpha(0.50f, 0f))
    }
}
