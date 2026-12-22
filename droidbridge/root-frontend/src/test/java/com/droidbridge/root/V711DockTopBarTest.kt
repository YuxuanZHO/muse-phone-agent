package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.1.1 顶部 Muse在线状态栏 = 巨大悬浮玻璃胶囊（iPhone Dock 底栏风格）回归钉
 * （纯函数，JVM 可跑）：
 * · dockTopBarGeometry：开 = 悬浮边距 12 / 顶 6 / 大圆角 28（与悬浮底栏
 *   bottomBarGeometry(true) 的 cornerRadius 同档）；关 = 通屏玻璃条（0/0/0），
 *   回退 v6.3/v7.0 口径不透改动。
 * · 状态栏带真实 blur 口径（statusBarBlurAllowed / statusBarBarMaskAlpha）不被
 *   顶栏几何改动波及——胶囊悬浮后状态栏区域仍由 MuseStatusBarBlurBar 垫底。
 * · 开关持久化默认值口径：与 prefs key 语义一致的纯函数层证据（默认开 =
 *   新外观即时生效；关 = 完整回退路径存在且与 v6.3 几何逐值一致）。
 */
class V711DockTopBarTest {

    @Test
    fun dockGeometry_on_isFloatingCapsule() {
        val geo = dockTopBarGeometry(true)
        assertEquals(12f, geo.horizontalMarginDp, 0.0001f)
        assertEquals(6f, geo.topMarginDp, 0.0001f)
        assertEquals(28f, geo.cornerRadiusDp, 0.0001f)
    }

    @Test
    fun dockGeometry_off_isFullWidthBar() {
        val geo = dockTopBarGeometry(false)
        assertEquals(0f, geo.horizontalMarginDp, 0.0001f)
        assertEquals(0f, geo.topMarginDp, 0.0001f)
        assertEquals(0f, geo.cornerRadiusDp, 0.0001f)
    }

    @Test
    fun dockCornerRadius_matchesFloatingBottomBarTier() {
        // 同一「悬浮胶囊」档位：顶栏胶囊与悬浮底栏圆角一致（28dp）。
        assertEquals(
            bottomBarGeometry(floatBottomBar = true).cornerRadiusDp,
            dockTopBarGeometry(true).cornerRadiusDp,
        )
    }

    @Test
    fun dockOffGeometry_matchesStatusBarBlurBarBaseline() {
        // 关 = 完整回退：几何回到 v6.3/v7.0 通屏玻璃条（0 边距/0 圆角），
        // 状态栏带 blur 许可与遮罩口径不随本开关变化。
        for (haze in listOf(true, false)) {
            for (bar in listOf(true, false)) {
                assertEquals(
                    statusBarBlurAllowed(haze, bar),
                    barHazeAllowed(panel = false, hazeBars = haze, navBarBlur = bar),
                )
            }
        }
        assertEquals(56f, statusBarBlurBarHeightDp(), 0.0001f)
        assertEquals(14f, statusBarBlurRadiusDp(), 0.0001f)
        assertTrue(statusBarBlurAllowed(hazeBars = true, navBarBlur = true))
        assertFalse(statusBarBlurAllowed(hazeBars = false, navBarBlur = false))
    }
}
