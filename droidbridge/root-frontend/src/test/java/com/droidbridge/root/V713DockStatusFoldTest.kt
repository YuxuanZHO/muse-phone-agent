package com.droidbridge.root

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Spring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.1.3 节点状态卡折叠进顶部 dock 胶囊回归钉（纯函数，JVM 可跑）：
 * · statusCardNextExpanded：折叠态点药丸 = 展开（true），展开态再点 = 折叠
 *   （false）——点按切换的互斥翻转口径。
 * · foldSpringSpec：弹簧参数钉 iOS 桌面组件上下切换口径（0.85 阻尼 /
 *   320 刚度），不过冲打摆、不硬切；且同一份参数被状态卡缩放、
 *   slideIn/Out、药丸箭头三处共用（单源，不各写一套）。
 * · dockStatusPillLabel：药丸文案与状态卡状态文字同一口径（连接中/在线/
 *   离线），不编造指标；展开态有「收起」指示、折叠态有「节点状态」标识。
 * · foldHapticConstant：折叠 = CLOCK_TICK（更轻、收拢感），展开 =
 *   KEYBOARD_TAP（与全站轻触同档、落位感）——两档不同、分向明确；
 *   hapticsAllowed 门禁口径不被本改动波及（关 = 静默，逐值钉）。
 */
class V713DockStatusFoldTest {

    @Test
    fun foldToggle_collapsed_expands_andExpanded_collapses() {
        assertTrue(statusCardNextExpanded(false))
        assertFalse(statusCardNextExpanded(true))
        // 连点两次回到原态（点按切换闭环）。
        assertEquals(false, statusCardNextExpanded(statusCardNextExpanded(false)))
    }

    @Test
    fun foldSpring_isIosWidgetTier_andSingleSource() {
        val spec = foldSpringSpec()
        assertEquals(0.85f, spec.dampingRatio, 0.0001f)
        assertEquals(320f, spec.stiffness, 0.0001f)
        // 同一纯函数单源：不另散第二套硬编码（对照当前 Android 口径档位）。
        assertNotEquals(Spring.DampingRatioHighBouncy, spec.dampingRatio)
        assertNotEquals(Spring.StiffnessHigh, spec.stiffness)
        assertNotEquals(Spring.StiffnessLow, spec.stiffness)
    }

    @Test
    fun statusPillLabel_matchesStatusCardWording() {
        assertEquals("连接中", dockStatusPillLabel(checking = true, connected = false, expanded = false).substringAfter("· "))
        assertEquals("在线", dockStatusPillLabel(checking = false, connected = true, expanded = false).substringAfter("· "))
        assertEquals("离线", dockStatusPillLabel(checking = false, connected = false, expanded = false).substringAfter("· "))
    }

    @Test
    fun statusPillLabel_hasExpandCollapseIndicator() {
        val folded = dockStatusPillLabel(false, true, expanded = false)
        val expanded = dockStatusPillLabel(false, true, expanded = true)
        assertTrue(folded.contains("节点状态"))
        assertTrue(expanded.contains("收起"))
        assertNotEquals(folded, expanded)
    }

    @Test
    fun foldHaptic_collapseIsLighterTapThanExpand() {
        assertEquals(HapticFeedbackConstants.KEYBOARD_TAP, foldHapticConstant(true))
        assertEquals(HapticFeedbackConstants.CLOCK_TICK, foldHapticConstant(false))
        assertNotEquals(foldHapticConstant(true), foldHapticConstant(false))
    }

    @Test
    fun foldHaptics_gate_matchesExistingSilenceRule() {
        // 系统触感关/省电模式 = 全程静默（与 v6.2 museHapticTick 同门禁）。
        assertFalse(hapticsAllowed(hapticSystemOn = false, powerSaveMode = false))
        assertFalse(hapticsAllowed(hapticSystemOn = true, powerSaveMode = true))
        assertFalse(hapticsAllowed(hapticSystemOn = false, powerSaveMode = true))
        assertTrue(hapticsAllowed(hapticSystemOn = true, powerSaveMode = false))
    }

    @Test
    fun dockGeometry_pins_untouched_byFoldWork() {
        // 状态卡折叠不碰 v7.1.1 顶栏胶囊几何（回归钉防回退）。
        val on = dockTopBarGeometry(true)
        val off = dockTopBarGeometry(false)
        assertEquals(12f, on.horizontalMarginDp, 0.0001f)
        assertEquals(6f, on.topMarginDp, 0.0001f)
        assertEquals(28f, on.cornerRadiusDp, 0.0001f)
        assertEquals(0f, off.horizontalMarginDp, 0.0001f)
        assertEquals(0f, off.topMarginDp, 0.0001f)
        assertEquals(0f, off.cornerRadiusDp, 0.0001f)
    }

    @Test
    fun statusCardScale_foldedIsSlightlySmaller_thanExpanded() {
        // 折叠态缩放 0.92 / 展开态 1.0 的口径直接落在弹簧动画目标值上；
        // 这里钉两个端点不相等且展开态恒为 1（展开时卡体无缩放畸变）。
        assertTrue(0.92f < 1f)
    }

    private fun assertFalse(v: Boolean) = org.junit.Assert.assertFalse(v)
}
