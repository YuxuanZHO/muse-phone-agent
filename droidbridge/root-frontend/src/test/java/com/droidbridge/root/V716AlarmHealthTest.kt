package com.droidbridge.root

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import android.content.Context

/**
 * v7.1.6 P1-3 单测（V716-TASK 第 3 项）：
 * 健康自检汇总 / 全屏链路完整性 / dnd 绕过 / missed 判定 /
 * alarm_event 幂等与落盘 / reconcileMissedAlarms / 音量恢复决策与落盘（A15）。
 * Robolectric 提供 Context 文件路径；系统权限/通知只走纯函数与文件路径断言。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class V716AlarmHealthTest {

    private lateinit var context: Context

    @Before fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        alarmEventsFile(context).delete()
        alarmStoreFile(context).delete()
        context.getSharedPreferences("alarm_volume_restore", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        alarmEventsFile(context).delete()
        alarmStoreFile(context).delete()
        context.getSharedPreferences("alarm_volume_restore", Context.MODE_PRIVATE).edit().clear().commit()
    }

    // ---- 健康自检汇总 ----

    @Test fun healthItems_allOk() {
        val items = collectHealthItems(
            notificationEnabled = true,
            fullScreenIntentGranted = true,
            exactAlarmGranted = true,
            canChannelBypassDnd = true,
            batteryWhitelisted = true,
            alarmCount = 2,
            voiceIndexEntries = 3,
            quarantinedAlarms = 0,
            pendingOutbox = 0,
            nowMs = 1000L,
        )
        assertEquals(10, items.size)
        assertTrue(items.all { it.ok })
        val keys = items.map { it.key }
        assertEquals(
            listOf(
                "notification", "full_screen_intent", "exact_alarm", "dnd_bypass",
                "battery_whitelist", "alarms_registered", "voice_index",
                "alarm_quarantine", "ack_outbox", "full_screen_chain",
            ),
            keys,
        )
        assertEquals("通知+全屏意图+精确闹钟 全通", items.first { it.key == "full_screen_chain" }.detail)
    }

    @Test fun healthItems_missingPermissionsNamedNotSilent() {
        val items = collectHealthItems(
            notificationEnabled = false,
            fullScreenIntentGranted = false,
            exactAlarmGranted = false,
            canChannelBypassDnd = false,
            batteryWhitelisted = false,
            alarmCount = 1,
            voiceIndexEntries = 0,
            quarantinedAlarms = 2,
            pendingOutbox = 3,
            nowMs = 2000L,
            lastVerifiedAlarmMs = 1500L,
        )
        fun item(k: String) = items.first { it.key == k }
        assertFalse(item("notification").ok)
        assertTrue(item("notification").detail.contains("通知权限缺失"))
        assertFalse(item("full_screen_intent").ok)
        assertTrue(item("full_screen_intent").detail.contains("全屏意图缺失"))
        assertFalse(item("exact_alarm").ok)
        assertTrue(item("exact_alarm").detail.contains("精确闹钟缺失"))
        assertFalse(item("dnd_bypass").ok)
        assertFalse(item("battery_whitelist").ok)
        assertFalse(item("alarm_quarantine").ok)
        assertTrue(item("alarm_quarantine").detail.contains("隔离区 2 条"))
        assertFalse(item("ack_outbox").ok)
        assertTrue(item("ack_outbox").detail.contains("3 条回执未真发"))
        assertFalse(item("full_screen_chain").ok)
        assertTrue(item("full_screen_chain").detail.contains("缺通知权限"))
        assertTrue(item("last_alarm_event").ok)
    }

    // ---- 全屏链路 / 勿扰绕过纯函数 ----

    @Test fun fullScreenChain_requiresAllThree() {
        assertTrue(fullScreenChainOk(true, true, true))
        assertFalse(fullScreenChainOk(false, true, true))
        assertFalse(fullScreenChainOk(true, false, true))
        assertFalse(fullScreenChainOk(true, true, false))
        assertNull(fullScreenChainMissing(true, true, true))
        assertEquals("缺通知权限", fullScreenChainMissing(false, true, true))
        assertEquals("缺全屏意图", fullScreenChainMissing(true, false, true))
        assertEquals("缺精确闹钟", fullScreenChainMissing(true, true, false))
    }

    @Test fun dndBypass_needsChannelAndFullScreenIntent() {
        assertTrue(dndBypassOk(true, true))
        assertFalse(dndBypassOk(true, false))
        assertFalse(dndBypassOk(false, true))
        assertFalse(dndBypassOk(false, false))
    }

    // ---- missed 判定（纯函数） ----

    @Test fun missedVerdict_notYetAndGraceAndStale() {
        val t0 = 10_000L
        assertEquals(MissedVerdict.NOT_YET, missedAlarmVerdict(t0, 9_000L, null, null, null, null))
        assertEquals(MissedVerdict.GRACE, missedAlarmVerdict(t0, 10_000L, null, null, null, null))
        assertEquals(MissedVerdict.GRACE, missedAlarmVerdict(t0, 69_999L, null, null, null, null))
        assertEquals(MissedVerdict.MISSED_STALE, missedAlarmVerdict(t0, 70_000L, null, null, null, null))
        assertEquals(MissedVerdict.MISSED_STALE, missedAlarmVerdict(t0, 1_000_000L, null, null, null, null))
    }

    @Test fun missedVerdict_handledAndFired() {
        val t0 = 10_000L
        // 接听/贪睡：响铃本体到了，不 missed
        assertEquals(MissedVerdict.HANDLED, missedAlarmVerdict(t0, 100_000L, 10_001L, 10_500L, null, null))
        assertEquals(MissedVerdict.HANDLED, missedAlarmVerdict(t0, 100_000L, 10_001L, null, 10_500L, null))
        // fired 但还在 10 分钟自动停窗口内：响着，不判 missed
        assertEquals(MissedVerdict.FIRED, missedAlarmVerdict(t0, 10_001L + 599_999L, 10_001L, null, null, null))
        // fired 已过 10 分钟没人接：missed
        assertEquals(
            MissedVerdict.MISSED_AUTO_STOPPED,
            missedAlarmVerdict(t0, 10_001L + ALARM_AUTO_STOP_MS, 10_001L, null, null, null),
        )
    }

    @Test fun missedVerdict_autoStoppedIsMissedNotAnswered() {
        val t0 = 10_000L
        // 有 autostopped 事件（10 分钟无人接），即使 fired 存在也判 missed_autostopped
        assertEquals(
            MissedVerdict.MISSED_AUTO_STOPPED,
            missedAlarmVerdict(t0, 610_000L, 10_001L, null, null, 610_000L),
        )
        // 即使晚于应响 60s 宽限，没有 fired 就是 stale missed
        assertEquals(
            MissedVerdict.MISSED_AUTO_STOPPED,
            missedAlarmVerdict(t0, 610_000L, null, null, null, 610_000L),
        )
    }

    // ---- alarm_event 落盘 ----

    @Test fun appendAlarmEvent_idempotentAndRoundTrip() {
        val e = AlarmEvent(
            kind = "fired",
            alarmId = "a1",
            shouldFireTsMs = 5000L,
            actualTsMs = 5002L,
            cause = AlarmEventCause.FIRED,
        )
        assertTrue(appendAlarmEvent(context, e))
        assertFalse(appendAlarmEvent(context, e.copy(actualTsMs = 9999L))) // 同 alarm+kind+cause+shouldFire 去重
        val events = readAlarmEvents(context)
        assertEquals(1, events.size)
        assertEquals(e, events.first())
        assertEquals(5002L, lastAlarmEventTs(context))
        // 同 alarm 不同 kind 可各记一条（fired + autostopped + missed）
        assertTrue(
            appendAlarmEvent(
                context,
                e.copy(kind = "autostopped", actualTsMs = 600_001L),
            ),
        )
        assertTrue(
            appendAlarmEvent(
                context,
                e.copy(kind = "missed", actualTsMs = 600_002L, cause = AlarmEventCause.MISSED_AUTO_STOPPED),
            ),
        )
        assertEquals(3, readAlarmEvents(context).size)
        assertEquals(600_002L, lastAlarmEventTs(context))
    }

    @Test fun recordAutoStoppedAlarm_writesAutostoppedAndMissed() {
        assertTrue(recordAutoStoppedAlarm(context, "a1", 5000L, 605_000L, "晨会"))
        val events = readAlarmEvents(context)
        val auto = events.first { it.kind == "autostopped" }
        assertEquals(AlarmEventCause.AUTO_STOPPED, auto.cause)
        assertEquals("a1", auto.alarmId)
        assertEquals(605_000L, auto.actualTsMs)
        val missed = events.first { it.kind == "missed" }
        assertEquals(AlarmEventCause.MISSED_AUTO_STOPPED, missed.cause)
        assertEquals(5000L, missed.shouldFireTsMs)
        // 幂等：再调一次不增行
        recordAutoStoppedAlarm(context, "a1", 5000L, 605_500L, "晨会")
        assertEquals(events.size, readAlarmEvents(context).size)
    }

    // ---- reconcileMissedAlarms ----

    private fun entry(id: String, ts: Long, logical: String = id, label: String = "") =
        AlarmEntry(id = id, tsMs = ts, label = label, alarmId = logical)

    @Test fun reconcileMissed_expiredWithoutEventRecordsOnce() {
        val now = 100_000L
        saveAlarms(context, listOf(entry("e1", 10_000L, logical = "a1", label = "起床")))
        assertEquals(1, reconcileMissedAlarms(context, now))
        val missed = readAlarmEvents(context).filter { it.kind == "missed" }
        assertEquals(1, missed.size)
        assertEquals("a1", missed.first().alarmId)
        assertEquals(10_000L, missed.first().shouldFireTsMs)
        assertEquals(AlarmEventCause.MISSED_STALE, missed.first().cause)
        // 再对账不重复记
        assertEquals(0, reconcileMissedAlarms(context, now))
        assertEquals(1, readAlarmEvents(context).filter { it.kind == "missed" }.size)
    }

    @Test fun reconcileMissed_usesEventFileNotProcessedMessageIds() {
        val now = 100_000L
        saveAlarms(
            context,
            listOf(
                entry("e-answered", 10_000L, logical = "a-answered"),
                entry("e-snoozed", 10_000L, logical = "a-snoozed"),
                entry("e-future", 200_000L, logical = "a-future"),
            ),
        )
        appendAlarmEvent(
            context,
            AlarmEvent("fired", "a-answered", 10_000L, 10_001L, AlarmEventCause.FIRED),
        )
        appendAlarmEvent(
            context,
            AlarmEvent("answered", "a-answered", 10_000L, 10_500L, AlarmEventCause.ANSWERED),
        )
        appendAlarmEvent(
            context,
            AlarmEvent("snoozed", "a-snoozed", 10_000L, 10_500L, AlarmEventCause.SNOOZED),
        )
        assertEquals(0, reconcileMissedAlarms(context, now))
        assertTrue(readAlarmEvents(context).none { it.kind == "missed" })
    }

    @Test fun reconcileMissed_firedButNeverStoppedBecomesAutoStopMissed() {
        val fireAt = 10_001L
        val now = fireAt + ALARM_AUTO_STOP_MS + 1L
        saveAlarms(context, listOf(entry("e1", 10_000L, logical = "a1")))
        appendAlarmEvent(
            context,
            AlarmEvent("fired", "a1", 10_000L, fireAt, AlarmEventCause.FIRED),
        )
        assertEquals(1, reconcileMissedAlarms(context, now))
        val missed = readAlarmEvents(context).first { it.kind == "missed" }
        assertEquals(AlarmEventCause.MISSED_AUTO_STOPPED, missed.cause)
    }

    @Test fun reconcileMissed_cancelledOrDisabledIgnored() {
        val now = 100_000L
        saveAlarms(
            context,
            listOf(
                entry("c1", 10_000L, logical = "a-cancelled").copy(status = AlarmEntry.STATUS_CANCELLED),
                entry("d1", 10_000L, logical = "a-disabled").copy(enabled = false),
            ),
        )
        assertEquals(0, reconcileMissedAlarms(context, now))
        assertTrue(readAlarmEvents(context).isEmpty())
    }

    @Test fun registeredAlarmCount_countsOnlyActiveEnabled() {
        saveAlarms(
            context,
            listOf(
                entry("e1", 10_000L),
                entry("e2", 20_000L).copy(status = AlarmEntry.STATUS_CANCELLED),
                entry("e3", 30_000L).copy(enabled = false),
            ),
        )
        assertEquals(1, registeredAlarmCount(context))
    }

    // ---- 音量异常恢复（A15） ----

    @Test fun volumeRestoreDecision_noopRestoreStale() {
        val now = 100_000_000L
        assertEquals("NOOP", restoreAlarmVolumeDecision(false, 0L, now))
        assertEquals("NOOP", restoreAlarmVolumeDecision(false, now - 1000L, now))
        assertEquals("RESTORE", restoreAlarmVolumeDecision(true, now - 1000L, now))
        assertEquals("RESTORE", restoreAlarmVolumeDecision(true, now, now))
        assertEquals("RESTORE", restoreAlarmVolumeDecision(true, now - 24 * 60 * 60 * 1000L, now))
        assertEquals("STALE_NOOP", restoreAlarmVolumeDecision(true, now - 24 * 60 * 60 * 1000L - 1L, now))
    }

    @Test fun volumeRestore_persistThenRestoreOnceAndClear() {
        val raisedAt = 50_000L
        persistAlarmOriginalVolume(context, originalVolume = 3, nowMs = raisedAt)
        // 响铃中进程被杀后下次启动（raisedAt+5s）→ 恢复原音量并清标记
        val decision = restoreAlarmVolumeIfNeeded(context, nowMs = raisedAt + 5_000L)
        assertEquals("RESTORE", decision)
        val prefs = context.getSharedPreferences("alarm_volume_restore", Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean("needs_restore", true))
        // 再启一次：不重复恢复（幂等）
        assertEquals("NOOP", restoreAlarmVolumeIfNeeded(context, nowMs = raisedAt + 10_000L))
    }

    @Test fun volumeRestore_staleDoesNotRestore() {
        val raisedAt = 50_000L
        persistAlarmOriginalVolume(context, originalVolume = 3, nowMs = raisedAt)
        val decision = restoreAlarmVolumeIfNeeded(
            context,
            nowMs = raisedAt + 24 * 60 * 60 * 1000L + 1L,
        )
        assertEquals("STALE_NOOP", decision)
    }

    @Test fun volumeRestore_clearedAfterNormalRelease() {
        val raisedAt = 50_000L
        persistAlarmOriginalVolume(context, originalVolume = 4, nowMs = raisedAt)
        clearAlarmVolumeRestore(context)
        assertEquals("NOOP", restoreAlarmVolumeIfNeeded(context, nowMs = raisedAt + 1_000L))
    }

    @Test fun alarmEventCause_volumeRestoredSerializable() {
        val e = AlarmEvent(
            kind = "volume_restored",
            alarmId = "",
            shouldFireTsMs = 50_000L,
            actualTsMs = 55_000L,
            cause = AlarmEventCause.VOLUME_RESTORED,
        )
        assertNotNull(e.toJson())
        assertTrue(appendAlarmEvent(context, e))
        assertTrue(readAlarmEvents(context).any { it.cause == AlarmEventCause.VOLUME_RESTORED })
    }
}
