package com.droidbridge.root

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v7.1.5 step4b 单测（V715-TASK 第 4b 项）：闹钟纯函数 + 存储往返。
 * 只测 [parseAlarmText]/[snoozeTs]/[isAudioName]/[alarmNoticeLine] 四个纯函数
 * 与 alarms.json 存储读写（Robolectric context），不碰 AlarmManager/通知真实路径。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class V715AlarmTest {

    // ---- parseAlarmText：固定格式 `[alarm ts_ms=.. label=..]` ----

    @Test fun parseAlarmText_full() {
        assertEquals(1834567890000L to "晨会",
            parseAlarmText("[alarm ts_ms=1834567890000 label=晨会]"))
    }

    @Test fun parseAlarmText_labelQuoted() {
        assertEquals(1000L to "起床", parseAlarmText("[alarm ts_ms=1000 label=\"起床\"]"))
    }

    @Test fun parseAlarmText_emptyLabel() {
        assertEquals(1000L to "", parseAlarmText("[alarm ts_ms=1000 label=]"))
        assertEquals(1000L to "", parseAlarmText("[alarm ts_ms=1000]"))
    }

    @Test fun parseAlarmText_missingOrBadTs() {
        assertNull(parseAlarmText("[alarm label=只有label]"))
        assertNull(parseAlarmText("[alarm ts_ms=abc label=x]"))
        assertNull(parseAlarmText("[alarm ts_ms= label=x]"))
    }

    @Test fun parseAlarmText_nonAlarmOrGarbage() {
        assertNull(parseAlarmText(""))
        assertNull(parseAlarmText("普通消息"))
        assertNull(parseAlarmText("alarm ts_ms=1000"))
        assertNull(parseAlarmText("[timer ts_ms=1000]"))
    }

    @Test fun parseAlarmText_whitespaceTolerant() {
        assertEquals(123L to "早读",
            parseAlarmText("  [alarm  ts_ms=123   label=早读 ]  "))
    }

    @Test fun parseAlarmText_longMax() {
        assertEquals(Long.MAX_VALUE to "l", parseAlarmText("[alarm ts_ms=${Long.MAX_VALUE} label=l]"))
    }

    // ---- snoozeTs：贪睡 = now + 5 分钟 ----

    @Test fun snoozeTs_isNowPlusFiveMinutes() {
        assertEquals(1_000_000L + ALARM_SNOOZE_MS, snoozeTs(1_000_000L))
    }

    @Test fun snoozeTs_constantIsFiveMinutes() {
        assertEquals(5 * 60 * 1000L, ALARM_SNOOZE_MS)
    }

    @Test fun snoozeTs_afterSnoozeStillFuture() {
        val now = 42L
        assertTrue(snoozeTs(now) > now)
    }

    // ---- isAudioName：与 daemon 侧音频副本同一口径 ----

    @Test fun isAudioName_supportedExtensions() {
        listOf(
            "a.mp3", "b.M4A", "c.aac", "d.wav", "e.ogg", "f.amr",
            "voice-note.2026.mp3", "no-spaces.amr",
        ).forEach { assertTrue("should be audio: $it", isAudioName(it)) }
    }

    @Test fun isAudioName_rejectsNonAudio() {
        listOf(
            "", "mp3", "a.txt", "a.mp4", "a.jpg", "a.oggx", "a.mp3x",
            "a.webm", "a.docx", "a.", "a.MP3.m3u",
            // 口径钉住：substringAfterLast('.') 语义（与 rust Path::extension 同）：
            // 隐藏文件 ".mp3"（无 stem）不算音频；带空格/路径不 trim 也按原名判定。
            ".mp3", " songs/xx .OGG ",
        ).forEach { assertFalse("should not be audio: $it", isAudioName(it)) }
    }

    // ---- alarmNoticeLine：聊天系统提示行文案 ----

    @Test fun alarmNoticeLine_withLabel() {
        val ts = 1_766_342_400_000L // 固定时刻，文案确定性
        assertTrue(alarmNoticeLine(ts, "晨会", now = ts - 1).contains("晨会"))
        assertTrue(alarmNoticeLine(ts, "晨会", now = ts - 1).startsWith("闹钟已设置"))
    }

    @Test fun alarmNoticeLine_futureNoLabel() {
        val ts = 1_766_342_400_000L
        val line = alarmNoticeLine(ts, "", now = ts - 1)
        assertTrue(line.startsWith("闹钟已设置"))
        assertFalse(line.endsWith("（）"))
    }

    @Test fun alarmNoticeLine_pastNoLabelSaysTriggered() {
        val ts = 1_000L
        assertEquals("闹钟已触发", alarmNoticeLine(ts, "", now = ts + 1000))
    }

    @Test fun alarmNoticeLine_dateIsFormatted() {
        // 2026-12-22 08:00 local（Asia/Shanghai 测试环境）= 固定文案锚点
        val cal = java.util.Calendar.getInstance()
        cal.set(2026, 11, 22, 8, 0, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        val line = alarmNoticeLine(cal.timeInMillis, "", now = cal.timeInMillis - 1)
        assertTrue(line.contains("12月22日 08:00"))
    }

    // ---- 闹钟存储：alarms.json 往返 / upsert / 剔除 / 损坏容错 ----

    private fun ctx() = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun alarmStore_roundTrip() {
        val c = ctx()
        saveAlarms(c, listOf(
            AlarmEntry(id = "m1", tsMs = 1000L, label = "晨会"),
            AlarmEntry(id = "m2", tsMs = 2000L, label = "", enabled = false),
        ))
        val loaded = loadAlarms(c)
        assertEquals(2, loaded.size)
        assertEquals(AlarmEntry(id = "m1", tsMs = 1000L, label = "晨会"), loaded[0])
        assertFalse(loaded[1].enabled)
    }

    @Test fun alarmStore_upsertReplacesSameId() {
        val c = ctx()
        upsertAlarm(c, AlarmEntry(id = "m1", tsMs = 1000L, label = "旧"))
        upsertAlarm(c, AlarmEntry(id = "m1", tsMs = 9999L, label = "新"))
        val loaded = loadAlarms(c)
        assertEquals(1, loaded.size)
        assertEquals(9999L, loaded[0].tsMs)
        assertEquals("新", loaded[0].label)
    }

    @Test fun alarmStore_remove() {
        val c = ctx()
        upsertAlarm(c, AlarmEntry(id = "m1", tsMs = 1000L, label = ""))
        upsertAlarm(c, AlarmEntry(id = "m2", tsMs = 2000L, label = ""))
        removeAlarm(c, "m1")
        assertEquals(listOf("m2"), loadAlarms(c).map { it.id })
    }

    @Test fun alarmStore_missingAndCorruptFileYieldEmpty() {
        val c = ctx()
        assertTrue(loadAlarms(c).isEmpty())
        alarmStoreFile(c).writeText("{not json")
        assertTrue(loadAlarms(c).isEmpty())
        alarmStoreFile(c).writeText("""[{"id":"","ts_ms":1},{"id":"ok","ts_ms":5}]""")
        assertEquals(1, loadAlarms(c).size)
    }

    @Test fun alarmEntry_jsonFields() {
        val json = AlarmEntry(id = "a", tsMs = 7L, label = "l", enabled = false).toJson()
        assertEquals("a", json.getString("id"))
        assertEquals(7L, json.getLong("ts_ms"))
        assertEquals("l", json.getString("label"))
        assertFalse(json.getBoolean("enabled"))
    }

    // ---- 已处理消息 id prefs（防重复注册） ----

    @Test fun processedAlarmIds_markAndRead() {
        val c = ctx()
        assertTrue(processedAlarmIds(c).isEmpty())
        markAlarmProcessed(c, "msg-1")
        markAlarmProcessed(c, "msg-2")
        markAlarmProcessed(c, "msg-1") // 幂等
        assertEquals(setOf("msg-1", "msg-2"), processedAlarmIds(c))
    }

    // ---- reduced motion 纯函数（顺带钉住口径） ----

    @Test fun haloBreath_reducedMotionWhenScaleZero() {
        assertFalse(haloBreathEnabled(0f))
        assertTrue(haloBreathEnabled(0.5f))
        assertTrue(haloBreathEnabled(1f))
    }

    @Test fun autoStopConstantIsTenMinutes() {
        assertEquals(10 * 60 * 1000L, ALARM_AUTO_STOP_MS)
    }
}
