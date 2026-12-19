package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 抽屉会话相对时间纯函数单测（ChatDrawer.kt relativeSessionTime）：
 * 不依赖 Context/Compose，可在 JVM 单测里钉住。
 */
class ChatDrawerTest {

    private val now = 1_775_000_000_000L

    @Test
    fun relative_justNow() {
        assertEquals("刚刚", relativeSessionTime(now, now))
        assertEquals("刚刚", relativeSessionTime(now - 30_000L, now))
    }

    @Test
    fun relative_minutesAndHours() {
        assertEquals("5分钟前", relativeSessionTime(now - 5 * 60_000L, now))
        assertEquals("59分钟前", relativeSessionTime(now - 59 * 60_000L, now))
        assertEquals("1小时前", relativeSessionTime(now - 60 * 60_000L, now))
        assertEquals("23小时前", relativeSessionTime(now - 23 * 3_600_000L, now))
    }

    @Test
    fun relative_yesterdayAndDays() {
        assertEquals("昨天", relativeSessionTime(now - 25 * 3_600_000L, now))
        assertEquals("3天前", relativeSessionTime(now - 3 * 86_400_000L, now))
        assertEquals("6天前", relativeSessionTime(now - 6 * 86_400_000L, now))
    }

    @Test
    fun relative_oldFallsBackToDate() {
        // 超过 7 天显示 MM-dd（2026-04-08 前后，按 Asia/Shanghai 计不影响月日）。
        val ts = now - 30 * 86_400_000L
        val text = relativeSessionTime(ts, now)
        assertEquals(5, text.length)
        assertEquals("-", text.substring(2, 3))
    }

    @Test
    fun relative_futureClamped() {
        assertEquals("刚刚", relativeSessionTime(now + 60_000L, now))
    }
}
