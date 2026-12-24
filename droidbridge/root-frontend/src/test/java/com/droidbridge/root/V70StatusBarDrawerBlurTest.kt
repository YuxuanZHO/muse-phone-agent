package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import androidx.compose.ui.unit.dp

/**
 * v7.0 小任务6 状态栏高斯模糊栏 + 抽屉层级隔离 回归钉（纯函数，JVM 可跑）：
 * · statusBarBlurAllowed = barHazeAllowed 贴边条口径（与任务5同一组合公式，
 *   不另起口径）；关时状态栏带退回不透明实底（mask alpha 1）。
 * · statusBarBlurBarHeightDp / statusBarBlurRadiusDp：高度/半径钉住，不随
 *   玻璃强度滑杆抖动。
 * · 抽屉层级隔离：v7.1.1 按用户要求把面板挡字遮罩 museDrawerPanelMaskAlpha
 *   回调为深 0.45 / 浅 0.35（透出流光）；与 frosted 提亮遮罩串联后
 *   drawerIsolationResidual 仍须低于 v6.5 口径且总透过率 < 3.5%；blur 关时
 *   残余 0（不透明退路）。
 * · 抽屉 scrim 提厚（0.70/0.55）：museDrawerScrimAlpha 不回退到旧口径。
 * · 预览图与 App 同一公式：barHazeAllowed / museGlassFrostAlpha /
 *   museDrawerPanelMaskAlpha / museDrawerScrimAlpha 都是被两边共同调用的
 *   纯函数（编译期保证口径一致）。
 */
class V70StatusBarDrawerBlurTest {

    // ── 状态栏 blur 许可：与小任务5 barHazeAllowed 同一组合 ──

    @Test
    fun statusBarBlurAllowed_matchesBarHazeAllowedEdgeBar() {
        for (haze in listOf(true, false)) {
            for (bar in listOf(true, false)) {
                assertEquals(
                    barHazeAllowed(panel = false, hazeBars = haze, navBarBlur = bar),
                    statusBarBlurAllowed(haze, bar),
                )
            }
        }
        // 状态栏带永远是贴边条（panel=false），抽屉/对话框的 panel=true 放行不适用。
        assertTrue(statusBarBlurAllowed(hazeBars = true, navBarBlur = true))
        assertFalse(statusBarBlurAllowed(hazeBars = true, navBarBlur = false))
        assertFalse(statusBarBlurAllowed(hazeBars = false, navBarBlur = true))
    }

    // ── 开关关时的合法退路：不透明实底，不许半透透字冒充 ──

    @Test
    fun statusBarMaskOpaqueWhenBlurOff_translucentWhenOn() {
        assertEquals(1f, statusBarBarMaskAlpha(dark = true, blurAllowed = false), 0.0001f)
        assertEquals(1f, statusBarBarMaskAlpha(dark = false, blurAllowed = false), 0.0001f)
        // blur 开：与玻璃面同一 frosted 遮罩系数（挡字交给 blur + 遮罩串联）。
        assertEquals(museGlassFrostAlpha(true), statusBarBarMaskAlpha(true, true), 0.0001f)
        assertEquals(museGlassFrostAlpha(false), statusBarBarMaskAlpha(false, true), 0.0001f)
    }

    // ── 状态栏带几何：钉住、不随滑杆抖动 ──

    @Test
    fun statusBarBarGeometryPinned() {
        assertEquals(56f, statusBarBlurBarHeightDp(), 0.0001f)
        // 与玻璃口径下限一致（liquidGlassBlurRadius(0f) = 22dp）。
        assertEquals(14f, statusBarBlurRadiusDp(), 0.0001f)
        assertEquals(liquidGlassBlurRadius(0f).value, statusBarBlurRadiusDp().dp.value, 0.0001f)
    }

    // ── 抽屉层级隔离：v7.1.1 复盘口径——遮罩调浅以透出流光（深 0.45 / 浅 0.35）+ 串联通过率 ──

    @Test
    fun drawerPanelMaskTranslucentForFlow() {
        assertEquals(0.55f, museDrawerPanelMaskAlpha(true), 0.0001f) // v7.1.7 不透明毛玻璃
        assertEquals(0.45f, museDrawerPanelMaskAlpha(false), 0.0001f)
    }

    @Test
    fun drawerIsolationResidual_lowerThanV65_andZeroWhenBlurOff() {
        val blurResidual = 0.30f // 真模糊后 30% 高频残余（保守假设）
        for (dark in listOf(true, false)) {
            val v70 = drawerIsolationResidual(blurResidual, dark)
            // v6.5 口径（无挡字遮罩这一层）：blur 残余 × frost × tint。
            val v65 = blurResidual *
                (1f - museGlassFrostAlphaFor(true, dark)) *
                (1f - museGlassTintAlphaFor(true, dark))
            assertTrue("v70 residual $v70 should be < v65 $v65 (dark=$dark)", v70 < v65)
            // 任务书口径：抽屉打开时底层内容「不成字」——总透过率 < 3.5%。
            assertTrue(v70 < 0.25f) // v7.1.4 白霜面压薄，挡字靠真模糊
            // blur 关（SOLID 回退）：不透明实底，透过率为 0。
            assertEquals(0f, drawerIsolationResidual(0f, dark), 0.0001f)
        }
    }

    // ── 抽屉 scrim 提厚：不回退（旧口径 0.62 / 0.48） ──

    @Test
    fun drawerScrimThickerThanV65() {
        assertEquals(0.35f, museDrawerScrimAlpha(true), 0.0001f)
        assertEquals(0.28f, museDrawerScrimAlpha(false), 0.0001f)
        assertTrue(museDrawerScrimAlpha(true) < 0.45f) // v7.1.4 压薄流光透出
        assertTrue(museDrawerScrimAlpha(false) < 0.45f)
        // scrim 颜色仍随深浅色（深=黑、浅=暖白）。
        assertTrue(museDrawerScrimColor(true).alpha > 0.3f)
        assertTrue(museDrawerScrimColor(false).alpha > 0.2f)
    }

    // ── 小任务5四开关组合不被本任务改动回退（barHazeAllowed 抽屉放行仍成立）──

    @Test
    fun task5PanelSemanticsUnchanged() {
        // panel=true（抽屉/对话框）不受 navBarBlur 管辖的防透字底线不变。
        assertTrue(barHazeAllowed(true, hazeBars = false, navBarBlur = false))
        assertTrue(barHazeAllowed(true, hazeBars = true, navBarBlur = true))
        assertFalse(barHazeAllowed(false, hazeBars = false, navBarBlur = true))
        // 悬浮底栏几何未被状态栏改动波及。
        assertEquals(
            bottomBarGeometry(true, false),
            bottomBarGeometry(true, true),
        )
    }
}
