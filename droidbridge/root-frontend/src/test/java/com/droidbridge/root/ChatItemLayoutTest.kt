package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * chatItemLayout() 的方向单测（路线 C / C1 最高风险点）：
 * reverseLayout 下 index 0 = 最新消息；视觉从上到下是时间从旧到新。
 * 组内间距（2dp）是消息与其上方邻居（更旧那条）之间的缝，所以 top 间距
 * 看 groupedOlder；尾巴在组内最新一条（视觉最下方），看 !groupedNewer。
 * v5.2 曾用 groupedNewer 决定 top 间距，导致组首缝 2dp、组末缝 10dp
 * （整组错位一格），本单测把它钉住。
 */
class ChatItemLayoutTest {

    private fun msg(id: String, from: String, ts: Long, type: String = "text") =
        ChatMessage(id, from, type, "x", null, 0, ts)

    @Test
    fun singleMessage_isGroupHeadAndTail() {
        val list = listOf(msg("a", "user", 1_000L))
        val l = chatItemLayout(list, 0)
        assertFalse(l.groupedOlder)
        assertFalse(l.groupedNewer)
        assertTrue(l.showDatePill) // chrono == 0，总有一条日期胶囊
        assertTrue(l.showTail)
        assertEquals(10, l.topGapDp)
        assertFalse(l.showNameplate)
    }

    @Test
    fun threeSameSideWithinFiveMinutes_groupGaps() {
        // 时间顺序 A(0) B(60s) C(120s)，视觉从上到下 A B C。
        val list = listOf(
            msg("a", "user", 0L),
            msg("b", "user", 60_000L),
            msg("c", "user", 120_000L),
        )
        val a = chatItemLayout(list, 0)
        assertFalse(a.groupedOlder)
        assertTrue(a.groupedNewer)
        assertFalse(a.showTail) // 尾巴不在组首
        assertEquals(10, a.topGapDp) // 组首上方缝 10dp

        val b = chatItemLayout(list, 1)
        assertTrue(b.groupedOlder)
        assertTrue(b.groupedNewer)
        assertFalse(b.showTail)
        assertEquals(2, b.topGapDp) // 组内缝 2dp

        val c = chatItemLayout(list, 2)
        assertTrue(c.groupedOlder)
        assertFalse(c.groupedNewer)
        assertTrue(c.showTail) // 尾巴在组内最新一条（视觉最下方）
        assertEquals(2, c.topGapDp)
    }

    @Test
    fun groupGapSequence_fourMessages() {
        // A B C 同侧组内 + D 另一侧 1 小时后：上方缝应为 10, 2, 2, 10。
        val list = listOf(
            msg("a", "user", 0L),
            msg("b", "user", 60_000L),
            msg("c", "user", 120_000L),
            msg("d", "muse", 3_600_000L),
        )
        assertEquals(
            listOf(10, 2, 2, 10),
            list.indices.map { chatItemLayout(list, it).topGapDp },
        )
        assertEquals(listOf(false, false, true, true), list.indices.map { chatItemLayout(list, it).showTail })
    }

    @Test
    fun sixMinutesApart_sameSide_notGrouped() {
        val list = listOf(msg("a", "user", 0L), msg("b", "user", 6 * 60_000L))
        val a = chatItemLayout(list, 0)
        val b = chatItemLayout(list, 1)
        assertFalse(a.groupedNewer)
        assertFalse(b.groupedOlder)
        assertEquals(10, a.topGapDp)
        assertEquals(10, b.topGapDp)
        assertTrue(a.showTail)
        assertTrue(b.showTail)
    }

    @Test
    fun differentSidesWithinFiveMinutes_notGrouped() {
        val list = listOf(msg("a", "user", 0L), msg("b", "muse", 60_000L))
        assertFalse(chatItemLayout(list, 0).groupedNewer)
        assertFalse(chatItemLayout(list, 1).groupedOlder)
    }

    @Test
    fun crossDay_showsDatePillOnlyOnFirstOfDay() {
        // 用本地时区正午做锚点：+26h 必跨一次本地午夜，+1min 必同天，
        // 与构建机时区无关（固定 UTC 毫秒在 +8 时区会算错天）。
        val noon = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 12)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val list = listOf(msg("a", "user", noon), msg("b", "user", noon + 26 * 60 * 60_000L))
        assertTrue(chatItemLayout(list, 0).showDatePill)
        assertTrue(chatItemLayout(list, 1).showDatePill)
        val sameDay = listOf(msg("a", "user", noon), msg("b", "user", noon + 60_000L))
        assertFalse(chatItemLayout(sameDay, 1).showDatePill)
    }

    @Test
    fun receptionistNameplate_onlyOnOldestOfGroup() {
        val list = listOf(
            msg("a", "receptionist", 0L),
            msg("b", "receptionist", 60_000L),
            msg("c", "user", 120_000L),
        )
        assertTrue(chatItemLayout(list, 0).showNameplate)
        assertFalse(chatItemLayout(list, 1).showNameplate)
        assertFalse(chatItemLayout(list, 2).showNameplate)
    }

    @Test
    fun systemMessage_neverGrouped() {
        val list = listOf(msg("a", "user", 0L), msg("s", "system", 30_000L), msg("b", "user", 60_000L))
        val s = chatItemLayout(list, 1)
        assertFalse(s.groupedOlder)
        assertFalse(s.groupedNewer)
        assertFalse(s.showNameplate)
    }
}
