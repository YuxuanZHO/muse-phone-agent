package com.droidbridge.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 触感门禁纯函数单测（Haptics.kt）：系统触感总开关与省电模式任一
 * 关闭即静默；只有两者都放行才震动。不依赖 Context/Compose。
 */
class HapticsTest {

    @Test
    fun allowed_whenSystemOn_andNotPowerSave() {
        assertTrue(hapticsAllowed(hapticSystemOn = true, powerSaveMode = false))
    }

    @Test
    fun blocked_whenSystemHapticsOff() {
        assertFalse(hapticsAllowed(hapticSystemOn = false, powerSaveMode = false))
    }

    @Test
    fun blocked_whenPowerSaveOn() {
        assertFalse(hapticsAllowed(hapticSystemOn = true, powerSaveMode = true))
    }

    @Test
    fun blocked_whenBothOff() {
        assertFalse(hapticsAllowed(hapticSystemOn = false, powerSaveMode = true))
    }
}
