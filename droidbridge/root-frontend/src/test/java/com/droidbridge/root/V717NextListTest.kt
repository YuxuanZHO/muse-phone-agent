package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** v7.1.7 四条纯函数钉：系统时钟标签/时分、抽屉毛玻璃不透字、通知 requestCode 唯一。 */
class V717NextListTest {

    @Test
    fun systemClockLabel_embedsShortId() {
        assertEquals("起床 [muse:abc123]", systemClockLabel("alarm-abc123", "起床"))
        assertTrue(systemClockLabel("", "").contains("[muse:muse]"))
    }

    @Test
    fun alarmHourMinute_timezone() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Shanghai")).apply {
            set(2026, 11, 24, 7, 30, 0); set(Calendar.MILLISECOND, 0)
        }
        assertEquals(7 to 30, alarmHourMinute(cal.timeInMillis, "Asia/Shanghai"))
    }

    @Test
    fun drawerMask_opaqueFrosted() {
        assertEquals(0.55f, museDrawerPanelMaskAlpha(true), 0.001f)
        assertEquals(0.45f, museDrawerPanelMaskAlpha(false), 0.001f)
        assertTrue(drawerIsolationResidual(0.2f, true) < 0.10f)
        assertTrue(drawerIsolationResidual(0.2f, false) < 0.10f)
    }

    @Test
    fun notificationRequestCode_uniquePerSession() {
        assertTrue(pendingIntentRequestCode("main") != pendingIntentRequestCode("sub1"))
        assertEquals(pendingIntentRequestCode("main"), pendingIntentRequestCode("main"))
    }
}
