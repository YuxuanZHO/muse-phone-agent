package com.droidbridge.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v7.0.5 截图问题1（顶栏上方多一个空白框）回归钉：
 * dock 开（顶部悬浮胶囊，默认）= 状态栏通屏玻璃带（MuseStatusBarBlurBar）
 * 不绘制——胶囊只悬在顶栏行上方，状态栏区域不该再有第二块通屏面；dock 关
 * （通屏玻璃条）= 状态栏带照常垫底。纯函数 + 源码级门禁（JVM 可跑）。
 */
class V705TopBarTest {

    private fun src(name: String): String {
        val f = File("src/main/java/com/droidbridge/root/$name")
        return f.takeIf { it.exists() }?.readText()
            ?: File("../src/main/java/com/droidbridge/root/$name").readText()
    }

    @Test
    fun statusBarBand_visibleOnlyWhenDockTopBarOff() {
        // dock 开 = 悬浮大胶囊：通屏状态栏带整体隐藏（顶部空框去掉）。
        assertFalse(statusBarBandVisibleWithDock(true))
        // dock 关 = 通屏玻璃条：状态栏带仍需垫底，不回退 v6.3/v7.0 口径。
        assertTrue(statusBarBandVisibleWithDock(false))
    }

    @Test
    fun statusBarBlurBar_hidesBeforeComposingGlassBox() {
        val s = src("DesignSystem.kt")
        assertTrue(
            "MuseStatusBarBlurBar 必须在组合 LiquidGlassBox 前按 dock 开关提前返回",
            s.contains("if (!statusBarBandVisibleWithDock(LocalMuseAppearance.current.settings.dockStyleTopBar)) return"),
        )
        val fn = s.indexOf("fun MuseStatusBarBlurBar(")
        val guard = s.indexOf("statusBarBandVisibleWithDock", fn)
        val box = s.indexOf("LiquidGlassBox(", fn)
        assertTrue("找到 MuseStatusBarBlurBar 声明", fn >= 0)
        assertTrue("守卫应在 LiquidGlassBox 之前（零尺寸零绘制）", guard in fn until box)
    }

    @Test
    fun topBarCapsuleGeometry_andStatusBarPins_untouched() {
        // 只隐藏第二块通屏面；悬浮胶囊几何与既有 blur 口径不回退。
        val geo = dockTopBarGeometry(true)
        assertTrue(geo.horizontalMarginDp == 12f)
        assertTrue(geo.topMarginDp == 6f)
        assertTrue(geo.cornerRadiusDp == 28f)
        assertTrue(statusBarBlurBarHeightDp() == 56f)
        assertTrue(statusBarBlurRadiusDp() == 22f)
    }
}
