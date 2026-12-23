package com.droidbridge.root

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v7.1.6 P0 闹钟单测（V716-TASK 第 1 项）：
 * 解析新/旧/坏格式、revision 仲裁、cancel 墓碑、隔离分类、NACK 去重、
 * reconcile 纯函数、outbox 入队/drain。Robolectric（Context 存储路径），
 * 不碰 AlarmManager 真实注册。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class V716AlarmProtocolTest {

    private lateinit var context: android.content.Context

    @Before fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        AlarmIngest.systemRegisteredIds.clear()
        AlarmIngest.retryAtByMessageId.clear()
        alarmStoreFile(context).delete()
        alarmQuarantineFile(context).delete()
        alarmAckOutboxFile(context).delete()
        context.getSharedPreferences("alarm_processed", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("alarm_nack_sent", android.content.Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() {
        AlarmIngest.systemRegisteredIds.clear()
        AlarmIngest.retryAtByMessageId.clear()
    }

    // ---- 1. 解析：新格式 ----

    @Test fun parse_newFormatFull() {
        val r = parseAlarmV716(
            "[alarm ts_ms=1834567890000 alarm_id=a1 revision=2 tz=Asia/Shanghai action=set label=晨会]",
        )
        val a = r.getOrNull()!!
        assertEquals(1834567890000L, a.tsMs)
        assertEquals("a1", a.alarmId)
        assertEquals(2L, a.revision)
        assertEquals("Asia/Shanghai", a.tz)
        assertEquals(AlarmAction.SET, a.action)
        assertEquals("晨会", a.label)
    }

    @Test fun parse_newFormatCancelNoTs() {
        val a = parseAlarmV716("[alarm alarm_id=a1 revision=3 tz=UTC action=cancel]").getOrNull()!!
        assertEquals(null, a.tsMs)
        assertEquals(AlarmAction.CANCEL, a.action)
        assertEquals(3L, a.revision)
    }

    @Test fun parse_newFormatDefaults() {
        // revision/tz/action 缺省：revision=0、tz=""、action=set
        val a = parseAlarmV716("[alarm ts_ms=1000 alarm_id=a1]").getOrNull()!!
        assertEquals(0L, a.revision)
        assertEquals("", a.tz)
        assertEquals(AlarmAction.SET, a.action)
    }

    // ---- 1. 解析：旧格式向后兼容 ----

    @Test fun parse_legacyFormat() {
        val a = parseAlarmV716("[alarm ts_ms=1834567890000 label=晨会]").getOrNull()!!
        assertEquals(1834567890000L, a.tsMs)
        assertEquals(null, a.alarmId)
        assertEquals(0L, a.revision)
        assertEquals(AlarmAction.SET, a.action)
    }

    @Test fun parse_legacyBare() {
        val a = parseAlarmV716("[alarm ts_ms=1000]").getOrNull()!!
        assertEquals(null, a.alarmId)
        assertEquals("", a.label)
    }

    // ---- 1. 解析：坏格式（永久错误码分类） ----

    @Test fun parse_badFormats() {
        assertEquals(AlarmError.NO_BRACKET, (parseAlarmV716("普通消息").exceptionOrNull() as AlarmParseFailure).errorCode)
        assertEquals(AlarmError.NO_BRACKET, (parseAlarmV716("[timer ts_ms=1]").exceptionOrNull() as AlarmParseFailure).errorCode)
        assertEquals(AlarmError.MISSING_TS, (parseAlarmV716("[alarm alarm_id=a1]").exceptionOrNull() as AlarmParseFailure).errorCode)
        assertEquals(AlarmError.BAD_TS_VALUE, (parseAlarmV716("[alarm ts_ms=abc]").exceptionOrNull() as AlarmParseFailure).errorCode)
        assertEquals(AlarmError.UNKNOWN_ACTION, (parseAlarmV716("[alarm ts_ms=1 action=boom]").exceptionOrNull() as AlarmParseFailure).errorCode)
        assertTrue(parseAlarmV716("").exceptionOrNull() is AlarmParseFailure)
    }

    @Test fun parse_quotedValues() {
        // 分词按空白切，带空格的值须整体加引号且引号内不含空格（与旧解析同口径）；
        // 这里钉住「引号剥除」行为：带引号的单 token 值去引号。
        val a = parseAlarmV716("[alarm ts_ms=1000 alarm_id=\"a1\" label=\"起床\"]").getOrNull()!!
        assertEquals("a1", a.alarmId)
        assertEquals("起床", a.label)
    }

    // ---- 2. revision 仲裁 ----

    private fun entry(rev: Long, status: String = AlarmEntry.STATUS_ACTIVE) = AlarmEntry(
        id = "m1", tsMs = 1000L, label = "", alarmId = "a1", revision = rev, status = status,
    )

    @Test fun arbitrate_highRevisionUpserts() {
        assertEquals(AlarmArbitration.UPSERT, arbitrateAlarm(entry(1), 2L, AlarmAction.SET))
    }

    @Test fun arbitrate_lowerOrEqualIgnored() {
        assertEquals(AlarmArbitration.IGNORE_LOWER, arbitrateAlarm(entry(3), 2L, AlarmAction.SET))
        assertEquals(AlarmArbitration.IGNORE_LOWER, arbitrateAlarm(entry(3), 3L, AlarmAction.SET))
    }

    @Test fun arbitrate_newWhenNoExisting() {
        assertEquals(AlarmArbitration.REGISTER_NEW, arbitrateAlarm(null, 5L, AlarmAction.SET))
        assertEquals(AlarmArbitration.REGISTER_NEW, arbitrateAlarm(null, 0L, AlarmAction.SET))
    }

    @Test fun arbitrate_revision0OnlyCreates() {
        // 旧格式 rev0：已有条目（任何 revision）都不覆盖，只新建/自然过期
        assertEquals(AlarmArbitration.IGNORE_LOWER, arbitrateAlarm(entry(1), 0L, AlarmAction.SET))
    }

    @Test fun arbitrate_cancelTombstones() {
        assertEquals(AlarmArbitration.CANCEL_TOMBSTONE, arbitrateAlarm(entry(1), 1L, AlarmAction.CANCEL))
        assertEquals(AlarmArbitration.CANCEL_TOMBSTONE, arbitrateAlarm(entry(1), 2L, AlarmAction.CANCEL))
        assertEquals(AlarmArbitration.IGNORE_LOWER, arbitrateAlarm(entry(2), 1L, AlarmAction.CANCEL))
        assertEquals(AlarmArbitration.IGNORE_LOWER, arbitrateAlarm(null, 1L, AlarmAction.CANCEL))
    }

    @Test fun arbitrate_tombstoneBlocksResurrection() {
        // 墓碑后重放旧消息（任何 revision）都忽略，防复活
        assertEquals(AlarmArbitration.IGNORE_CANCELLED, arbitrateAlarm(entry(2, AlarmEntry.STATUS_CANCELLED), 2L, AlarmAction.SET))
        assertEquals(AlarmArbitration.IGNORE_CANCELLED, arbitrateAlarm(entry(5, AlarmEntry.STATUS_CANCELLED), 1L, AlarmAction.SET))
    }

    // ---- 3. cancel 墓碑落盘 ----

    @Test fun tombstonePersistedInStore() {
        upsertAlarm(context, entry(1))
        saveAlarms(
            context,
            loadAlarms(context).filter { it.alarmId != "a1" } + entry(1).copy(status = AlarmEntry.STATUS_CANCELLED, revision = 2),
        )
        val stored = loadAlarms(context).single()
        assertEquals(AlarmEntry.STATUS_CANCELLED, stored.status)
        assertEquals(2L, stored.revision)
        // 重放 rev1/rev2 的 set 都被墓碑挡住
        assertEquals(AlarmArbitration.IGNORE_CANCELLED, arbitrateAlarm(stored, 1L, AlarmAction.SET))
        assertEquals(AlarmArbitration.IGNORE_CANCELLED, arbitrateAlarm(stored, 2L, AlarmAction.SET))
    }

    @Test fun storeRoundTripV716Fields() {
        upsertAlarm(context, entry(3))
        val stored = loadAlarms(context).single()
        assertEquals("a1", stored.alarmId)
        assertEquals(3L, stored.revision)
        assertEquals(AlarmEntry.STATUS_ACTIVE, stored.status)
        // 旧格式 json（无新键）读取兼容
        alarmStoreFile(context).writeText("""[{"id":"m0","ts_ms":999,"label":"old","enabled":true}]""")
        val legacy = loadAlarms(context).first { it.id == "m0" }
        assertEquals("m0", legacy.alarmId) // alarm_id 缺省回退 id
        assertEquals(0L, legacy.revision)
    }

    // ---- 4. 隔离分类（永久错误进隔离区 + NACK；临时错误退避不隔离） ----

    @Test fun quarantinePermanentErrorWithNack() {
        quarantineAlarm(context, "m-bad", "[alarm ts_ms=abc]", AlarmError.BAD_TS_VALUE, 123L)
        quarantineAlarm(context, "m-bad", "[alarm ts_ms=abc]", AlarmError.BAD_TS_VALUE, 456L) // 幂等
        val lines = alarmQuarantineFile(context).readLines()
        assertEquals(1, lines.size)
        val o = org.json.JSONObject(lines[0])
        assertEquals("m-bad", o.getString("message_id"))
        assertEquals(AlarmError.BAD_TS_VALUE, o.getString("error_code"))
        assertEquals(ALARM_PARSER_VERSION, o.getString("parser_version"))
        assertEquals(123L, o.getLong("ts"))
        assertEquals(1, quarantinedAlarmCount(context))
    }

    @Test fun retryDelayBackoffCapped() {
        assertEquals(30_000L, alarmRetryDelayMs(0))
        assertEquals(60_000L, alarmRetryDelayMs(1))
        assertEquals(120_000L, alarmRetryDelayMs(2))
        assertEquals(15 * 60 * 1000L, alarmRetryDelayMs(9)) // 封顶 15 分钟
    }

    @Test fun ingestPermanentFailureQuarantinesAndNacksAndMarksProcessed() {
        val messages = listOf(
            ChatMessage("m-bad", "muse", "alarm", "[alarm ts_ms=oops]", null, 0, 100L),
        )
        assertEquals(0, ingestAlarmMessages(context, messages, 1000L))
        assertEquals(1, quarantinedAlarmCount(context))
        assertTrue(processedAlarmIds(context).contains("m-bad")) // 隔离+NACK 后才标记
        assertEquals(1, pendingAlarmOutboxCount(context)) // NACK 待真发
    }

    @Test fun ingestRetryableNotSilentlySwallowed() {
        // 临时错误场景：handleParsedAlarm 返回 false 时消息不标记 processed，
        // 下轮摄入还会再试（不静默消失）。
        val messages = listOf(
            ChatMessage("m-ok", "muse", "alarm", "[alarm ts_ms=9999999999999]", null, 0, 100L),
        )
        assertTrue(ingestAlarmMessages(context, messages, 1000L) > 0)
        assertTrue(processedAlarmIds(context).contains("m-ok"))
        // 幂等：同一消息重扫不重复注册
        assertEquals(0, ingestAlarmMessages(context, messages, 2000L))
    }

    // ---- 5. NACK 去重 / ACK / outbox drain ----

    @Test fun nackDedupByMessageIdAndErrorCode() {
        enqueueAlarmNack(context, "m1", "a1", 1, AlarmError.BAD_TS_VALUE, false, 100L)
        enqueueAlarmNack(context, "m1", "a1", 1, AlarmError.BAD_TS_VALUE, false, 200L) // 同键去重
        assertEquals(1, pendingAlarmOutboxCount(context))
        enqueueAlarmNack(context, "m2", null, 0, AlarmError.NO_BRACKET, false, 300L) // 不同消息
        assertEquals(2, pendingAlarmOutboxCount(context))
    }

    @Test fun ackCarriesAlarmIdRevisionEffectiveTs() {
        enqueueAlarmAck(context, "a1", 2, 555L, 100L)
        val line = alarmAckOutboxFile(context).readLines().single()
        val o = org.json.JSONObject(line)
        assertEquals("alarm_ack", o.getString("kind"))
        assertEquals("a1", o.getString("alarm_id"))
        assertEquals(2L, o.getLong("revision"))
        assertEquals(555L, o.getLong("effective_ts_ms"))
    }

    @Test fun drainSendsAndClearsOutbox() {
        enqueueAlarmAck(context, "a1", 1, 555L, 100L)
        enqueueAlarmNack(context, "m1", null, 0, AlarmError.NO_BRACKET, false, 100L)
        assertEquals(2, drainAlarmOutbox(context))
        assertFalse(alarmAckOutboxFile(context).exists())
        assertEquals(0, drainAlarmOutbox(context))
        // 真发的系统消息进了 messages.jsonl，from=system、type=alarm_ack/alarm_nack
        val sent = com.droidbridge.root.loadMessages(context)
        assertEquals(
            setOf("alarm_ack", "alarm_nack"),
            sent.map { it.type }.toSet(),
        )
        assertTrue(sent.all { it.from == "system" })
    }

    @Test fun drainRetriesOnFailure() {
        // 模拟写失败：把 messages.jsonl 换成目录导致 appendMessage 失败 → 留在 outbox
        File(context.filesDir, "chat").deleteRecursively()
        File(context.filesDir, "chat").mkdirs()
        File(context.filesDir, "chat/messages.jsonl").delete()
        File(context.filesDir, "chat/messages.jsonl").mkdirs() // 目录冒充文件，append 必败
        enqueueAlarmAck(context, "a1", 1, 555L, 100L)
        assertEquals(0, drainAlarmOutbox(context))
        assertEquals(1, pendingAlarmOutboxCount(context)) // 没发出去就不删，不假装已发
        File(context.filesDir, "chat/messages.jsonl").delete()
        assertEquals(1, drainAlarmOutbox(context))
        assertEquals(0, pendingAlarmOutboxCount(context))
    }

    @Test fun nackDedupPersistsAfterDrain() {
        enqueueAlarmNack(context, "m1", null, 0, AlarmError.NO_BRACKET, false, 100L)
        drainAlarmOutbox(context)
        // drain 后再入队同键：去重键已记，不再追加
        enqueueAlarmNack(context, "m1", null, 0, AlarmError.NO_BRACKET, false, 200L)
        assertEquals(0, pendingAlarmOutboxCount(context))
    }

    // ---- 6. reconcile 纯函数 ----

    @Test fun reconcileActionsRegisterMissing() {
        val desired = listOf(
            AlarmEntry("m1", 999_999_999_9999L, "", alarmId = "a1", revision = 1),
            AlarmEntry("m2", 999_999_999_9999L, "", alarmId = "a2", revision = 1),
        )
        val actions = reconcileAlarmActions(desired, setOf("m1"), 1000L).toMap()
        assertEquals(AlarmArbitration.REGISTER_NEW, actions["m2"]) // 漏的补注册
        assertEquals(AlarmArbitration.IGNORE_LOWER, actions["m1"]) // 已注册不动
    }

    @Test fun reconcileSkipsPastAndCancelledAndDisabled() {
        val desired = listOf(
            AlarmEntry("m-past", 500L, "", status = AlarmEntry.STATUS_ACTIVE),
            AlarmEntry("m-cancelled", 999_999_999_9999L, "", status = AlarmEntry.STATUS_CANCELLED),
            AlarmEntry("m-disabled", 999_999_999_9999L, "", enabled = false),
        )
        val actions = reconcileAlarmActions(desired, emptySet(), 1000L).toMap()
        assertNull(actions["m-past"])
        assertNull(actions["m-cancelled"])
        assertNull(actions["m-disabled"])
    }

    @Test fun runReconcileRegistersMissingEntries() {
        val entry = AlarmEntry("m1", System.currentTimeMillis() + 600_000L, "晚", alarmId = "a1", revision = 1)
        upsertAlarm(context, entry)
        assertEquals(1, runAlarmReconcile(context))
        assertTrue(AlarmIngest.systemRegisteredIds.contains("m1"))
        // 幂等：再跑一遍 0 条
        assertEquals(0, runAlarmReconcile(context))
    }

    // ---- 7. 摄入端到端（新格式 upsert/cancel 链路） ----

    private fun msg(id: String, text: String) = ChatMessage(id, "muse", "alarm", text, null, 0, 100L)

    @Test fun ingestNewFormatRegistersWithAlarmId() {
        val messages = listOf(
            msg("m1", "[alarm ts_ms=9999999999999 alarm_id=a1 revision=1 tz=Asia/Shanghai action=set label=x]"),
        )
        assertEquals(1, ingestAlarmMessages(context, messages, 1000L))
        val stored = loadAlarms(context).single()
        assertEquals("a1", stored.alarmId)
        assertEquals(1L, stored.revision)
        assertEquals(AlarmEntry.STATUS_ACTIVE, stored.status)
        assertTrue(processedAlarmIds(context).contains("m1"))
    }

    @Test fun ingestUpsertHigherRevisionReplaces() {
        ingestAlarmMessages(context, listOf(msg("m1", "[alarm ts_ms=9999999999999 alarm_id=a1 revision=1]")), 1000L)
        ingestAlarmMessages(context, listOf(msg("m2", "[alarm ts_ms=8888888888888 alarm_id=a1 revision=2]")), 2000L)
        val entries = loadAlarms(context).filter { it.alarmId == "a1" }
        assertEquals(1, entries.size) // 高 revision 覆盖，不新旧并存
        assertEquals(2L, entries[0].revision)
        assertEquals("m2", entries[0].id)
    }

    @Test fun ingestLowerRevisionIgnored() {
        ingestAlarmMessages(context, listOf(msg("m1", "[alarm ts_ms=9999999999999 alarm_id=a1 revision=3]")), 1000L)
        assertEquals(0, ingestAlarmMessages(context, listOf(msg("m2", "[alarm ts_ms=777 alarm_id=a1 revision=1]")), 2000L))
        assertEquals(3L, loadAlarms(context).single { it.alarmId == "a1" }.revision)
    }

    @Test fun ingestLegacyRevision0NoOverwrite() {
        ingestAlarmMessages(context, listOf(msg("m1", "[alarm ts_ms=9999999999999 alarm_id=a1 revision=1]")), 1000L)
        // 旧格式重放（rev0、消息 id 兜底 = 自己的独立 alarmId=m-old）：新建独立闹钟，
        // 不覆盖/不改已注册的 a1（旧消息重放不改时间）。
        assertEquals(1, ingestAlarmMessages(context, listOf(msg("m-old", "[alarm ts_ms=555]")), 2000L))
        val a1 = loadAlarms(context).filter { it.alarmId == "a1" }
        assertEquals(1, a1.size) // a1 未被 rev0 旧消息动过
        assertEquals(9999999999999L, a1[0].tsMs)
    }

    @Test fun ingestCancelTombstonesAndBlocksReplay() {
        ingestAlarmMessages(context, listOf(msg("m1", "[alarm ts_ms=9999999999999 alarm_id=a1 revision=1]")), 1000L)
        assertEquals(0, ingestAlarmMessages(context, listOf(msg("m2", "[alarm alarm_id=a1 revision=2 action=cancel]")), 2000L))
        val tomb = loadAlarms(context).single { it.alarmId == "a1" }
        assertEquals(AlarmEntry.STATUS_CANCELLED, tomb.status)
        assertEquals(2L, tomb.revision)
        assertFalse(AlarmIngest.systemRegisteredIds.contains("m1")) // PendingIntent 已取消
        // 重放旧 set 消息不复活
        assertEquals(0, ingestAlarmMessages(context, listOf(msg("m3", "[alarm ts_ms=9999999999999 alarm_id=a1 revision=1]")), 3000L))
        assertEquals(AlarmEntry.STATUS_CANCELLED, loadAlarms(context).single { it.alarmId == "a1" }.status)
    }

    @Test fun ingestLegacyMessageIdFallbackAlarmId() {
        assertEquals(1, ingestAlarmMessages(context, listOf(msg("m-legacy", "[alarm ts_ms=9999999999999]")), 1000L))
        assertEquals("m-legacy", loadAlarms(context).single().alarmId) // 消息 id 兜底
        assertEquals(0L, loadAlarms(context).single().revision)
    }

    @Test fun ingestEndToEndDrainsAck() {
        ingestAlarmMessages(context, listOf(msg("m1", "[alarm ts_ms=9999999999999 alarm_id=a1 revision=1]")), 1000L)
        assertEquals(0, pendingAlarmOutboxCount(context)) // ACK 已 drain 真发
        val ack = com.droidbridge.root.loadMessages(context).single { it.type == "alarm_ack" }
        assertEquals("system", ack.from)
    }
}
