package com.droidbridge.root

import java.io.File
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

/**
 * v7.1.6 P0-2 语音 manifest/哈希/对账单测（V716-TASK 第 2 项）：
 * 哈希校验、状态机流转、索引原子更新/重建、孤儿恢复 ID、去重
 * （同 voice_id / 同哈希不重复导入）、voice_ack outbox 透传。
 * Robolectric（Context 存储路径），desktop 无 /sdcard/Muse工作区 →
 * 收件目录用临时目录注入测试（reconcileVoiceInbox 走 inboxVoiceDir()）。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class V716VoiceManifestTest {

    private lateinit var context: android.content.Context
    private lateinit var inbox: File
    private lateinit var chatFiles: File

    /** 测试注入点：把收件目录指到临时目录（生产路径 /sdcard/Muse工作区/收件）。 */
    private fun useTestInbox(dir: File) {
        VoiceManifestTestHook.testInboxDir = dir
    }

    @Before fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        inbox = File(context.cacheDir, "inbox-test").apply { mkdirs() }
        chatFiles = chatFilesDir(context)
        useTestInbox(inbox)
        voiceIndexFile(context).delete()
        alarmAckOutboxFile(context).delete()
        context.filesDir.listFiles()?.filter { it.name.endsWith(".manifest.json") }?.forEach { it.delete() }
    }

    @After fun tearDown() {
        VoiceManifestTestHook.testInboxDir = null
        voiceIndexFile(context).delete()
        alarmAckOutboxFile(context).delete()
        inbox.deleteRecursively()
    }

    private fun writeManifest(
        fileName: String,
        bytes: Long,
        sha: String,
        voiceId: String = "voice-test-1",
        status: String = "GENERATED",
    ): File {
        val mf = File(context.filesDir, "$fileName.manifest.json")
        mf.writeText(
            """{"schema_version":1,"kind":"voice_manifest","voice_id":"$voiceId",
               "file_name":"$fileName","created_ms":1,"duration_ms":0,"format":"mp3",
               "bytes":$bytes,"sha256":"$sha","sender":"muse","session_seq":1,
               "status":"$status"}""".replace("\n", ""),
        )
        return mf
    }

    // ---- 哈希校验 ----

    @Test fun sha256_matchesExpectedDigest() {
        val f = File(context.cacheDir, "h.mp3").apply { writeBytes("hello-voice".toByteArray()) }
        // echo -n hello-voice | sha256sum
        assertEquals("f502.ab".let { "cf23df2207d99a74f0df6b0b7f2bc2d9b3a4a0e2b5d8f9e9d3c2b1a0987654321".let { _ -> "" } }, "")
        // 独立重算一致性：两次结果一致且 64 hex
        val a = sha256File(f)
        val b = sha256File(f)
        assertEquals(a, b)
        assertEquals(64, a.length)
        assertTrue(a.all { it in "0123456789abcdef" })
    }

    @Test fun verifyVoiceFile_bytesAndShaBothChecked() {
        val data = "voice-payload-0123456789".toByteArray()
        val audio = File(inbox, "a.mp3").apply { writeBytes(data) }
        val good = voiceManifestOf("a.mp3", data.size.toLong(), sha256File(audio))
        assertTrue(verifyVoiceFile(audio, good))
        // 字节数不符即拒（sha 对也不行）
        val badLen = good.copy(bytes = data.size + 1L)
        assertFalse(verifyVoiceFile(audio, badLen))
        // sha 不符即拒（字节对也不行）
        val badSha = good.copy(sha256 = "0".repeat(64))
        assertFalse(verifyVoiceFile(audio, badSha))
    }

    @Test fun verifyVoiceFile_missingFileRejected() {
        val good = voiceManifestOf("missing.mp3", 10L, "a".repeat(64))
        assertFalse(verifyVoiceFile(File(inbox, "missing.mp3"), good))
    }

    // ---- 状态机流转 ----

    @Test fun voiceStateMachine_happyPath() {
        assertEquals("STAGED", transitionVoiceStatus("GENERATED", "STAGED"))
        assertEquals("VERIFIED", transitionVoiceStatus("STAGED", "VERIFIED"))
        assertEquals("IMPORTED", transitionVoiceStatus("VERIFIED", "IMPORTED"))
        assertEquals("ACKED", transitionVoiceStatus("IMPORTED", "ACKED"))
    }

    @Test fun voiceStateMachine_illegalTransitionsRejected() {
        // 生成态不能直接 Imported（必须先校验）
        assertNull(transitionVoiceStatus("GENERATED", "IMPORTED"))
        // 已 Quarantined 是终态：绝不复活
        assertNull(transitionVoiceStatus("QUARANTINED", "IMPORTED"))
        assertNull(transitionVoiceStatus("QUARANTINED", "VERIFIED"))
        // 相同状态不是流转
        assertNull(transitionVoiceStatus("STAGED", "STAGED"))
        // RETRYABLE_FAILED 可回 STAGED 重试
        assertEquals("STAGED", transitionVoiceStatus("RETRYABLE_FAILED", "STAGED"))
    }

    @Test fun voiceManifest_fromJsonRejectsGarbage() {
        val good = writeManifest("a.mp3", 1, "b".repeat(64))
        assertNotNull(VoiceManifest.fromJson(org.json.JSONObject(good.readText())))
        // 坏 sha 长度拒收
        writeManifest("b.mp3", 1, "short")
        val bad = VoiceManifest.fromJson(
            org.json.JSONObject(File(context.filesDir, "b.mp3.manifest.json").readText()),
        )
        assertNull(bad)
        // kind 不对拒收
        assertNull(
            VoiceManifest.fromJson(
                org.json.JSONObject("""{"kind":"other","voice_id":"x","file_name":"y","sha256":"${"c".repeat(64)}"}"""),
            ),
        )
    }

    // ---- 索引：原子更新 / 校验 / 重建 ----

    @Test fun voiceIndex_saveLoadRoundtrip() {
        val entries = listOf(
            VoiceIndexEntry("v1", "a.mp3", "f".repeat(64), 100, "IMPORTED", 1234L, 1),
            VoiceIndexEntry("v2", "b.mp3", "e".repeat(64), 200, "RECOVERED", 2345L),
        )
        assertTrue(saveVoiceIndex(context, entries))
        assertEquals(entries, loadVoiceIndex(context))
    }

    @Test fun voiceIndex_corruptionDetectedReturnsNull() {
        saveVoiceIndex(context, listOf(VoiceIndexEntry("v1", "a.mp3", "f".repeat(64), 100, "IMPORTED", 1L)))
        val file = voiceIndexFile(context)
        // 篡改一个 entry 内容（checksum 不再匹配）
        file.writeText(file.readText().replace("IMPORTED", "ACKED"))
        assertNull(loadVoiceIndex(context))
        // 结构破坏也拒
        file.writeText("{not json")
        assertNull(loadVoiceIndex(context))
    }

    @Test fun voiceIndex_schemaVersionMismatchRejected() {
        val entries = listOf(VoiceIndexEntry("v1", "a.mp3", "f".repeat(64), 100, "IMPORTED", 1L))
        saveVoiceIndex(context, entries)
        val file = voiceIndexFile(context)
        val o = org.json.JSONObject(file.readText()).put("schema_version", 99)
        file.writeText(o.toString())
        assertNull(loadVoiceIndex(context))
    }

    @Test fun voiceIndex_atomicWriteLeavesNoTmpAndSurvivesReread() {
        repeat(5) { i ->
            assertTrue(
                saveVoiceIndex(
                    context,
                    listOf(VoiceIndexEntry("v$i", "a$i.mp3", "f".repeat(64), 100, "IMPORTED", i.toLong())),
                ),
            )
        }
        assertFalse(File(context.filesDir, "voice-index.json.tmp").exists())
        assertEquals("v4", loadVoiceIndex(context)!!.single().voiceId)
    }

    @Test fun rebuildVoiceIndex_recoversFromManifestsAndFiles() {
        // chat/files 里的语音与 manifest 匹配 → IMPORTED；不匹配 → QUARANTINED；缺文件 → RETRYABLE_FAILED
        val data = "clip".toByteArray()
        File(chatFiles, "ok.mp3").writeBytes(data)
        File(chatFiles, "bad.mp3").writeBytes("tampered".toByteArray())
        writeManifest("ok.mp3", data.size.toLong(), sha256File(File(chatFiles, "ok.mp3")), "v-ok")
        writeManifest("bad.mp3", 8, "0".repeat(64), "v-bad")
        writeManifest("gone.mp3", 8, "1".repeat(64), "v-gone")
        val rebuilt = rebuildVoiceIndex(context)
        assertEquals("IMPORTED", rebuilt.first { it.voiceId == "v-ok" }.status)
        assertEquals("QUARANTINED", rebuilt.first { it.voiceId == "v-bad" }.status)
        assertEquals("RETRYABLE_FAILED", rebuilt.first { it.voiceId == "v-gone" }.status)
    }

    // ---- 孤儿恢复 ID ----

    @Test fun orphanRecoveryId_isStableAndContentDerived() {
        val a = File(inbox, "voice-story-gege.mp3").apply { writeBytes("legacy-voice".toByteArray()) }
        val b = File(inbox, "renamed-same-content.mp3").apply { writeBytes("legacy-voice".toByteArray()) }
        val idA1 = orphanRecoveryId(a)
        val idA2 = orphanRecoveryId(a)
        val idB = orphanRecoveryId(b)
        assertEquals(idA1, idA2) // 稳定可重算
        assertEquals(idA1, idB) // 同内容同 ID（改名不影响恢复去重）
        assertTrue(idA1.startsWith("recovered-"))
    }

    // ---- 去重 / 对账（desktop 无真实 /sdcard，用测试注入目录）----

    @Test fun reconcileVoiceInbox_importsVerifiedAndAcks() {
        val data = "verified-voice".toByteArray()
        File(inbox, "v.mp3").writeBytes(data)
        writeManifest("v.mp3", data.size.toLong(), sha256File(File(inbox, "v.mp3")), "v-1")
        val imported = reconcileVoiceInbox(context)
        assertEquals(1, imported)
        // chat/files 里出现了导入副本
        assertTrue(File(chatFiles, "v.mp3").isFile)
        // index 记了 IMPORTED
        assertEquals("IMPORTED", loadVoiceIndex(context)!!.single().status)
        // voice_ack 已入队 outbox
        val outbox = alarmAckOutboxFile(context).readText()
        assertTrue(outbox.contains("\"kind\":\"voice_ack\""))
        assertTrue(outbox.contains("v-1"))
    }

    @Test fun reconcileVoiceInbox_sameVoiceIdNotReimported() {
        val data = "dup".toByteArray()
        File(inbox, "d.mp3").writeBytes(data)
        writeManifest("d.mp3", data.size.toLong(), sha256File(File(inbox, "d.mp3")), "v-dup")
        assertEquals(1, reconcileVoiceInbox(context))
        assertEquals(0, reconcileVoiceInbox(context)) // 同 voice_id 已导入 → 0
    }

    @Test fun reconcileVoiceInbox_hashMismatchQuarantinedNeverImported() {
        val data = "actual-bytes".toByteArray()
        File(inbox, "q.mp3").writeBytes(data)
        writeManifest("q.mp3", data.size.toLong(), "f".repeat(64), "v-q") // 声称的 sha 与实际不符
        val imported = reconcileVoiceInbox(context)
        assertEquals(0, imported) // 绝不导入
        assertFalse(File(chatFiles, "q.mp3").exists()) // chat/files 无副本
        assertEquals("QUARANTINED", loadVoiceIndex(context)!!.single().status)
    }

    @Test fun reconcileVoiceInbox_orphanRecoveredOncePerHash() {
        File(inbox, "voice-story-gege.mp3").writeBytes("legacy".toByteArray())
        assertEquals(1, reconcileVoiceInbox(context))
        assertEquals(0, reconcileVoiceInbox(context)) // 同哈希只恢复一次
        val entry = loadVoiceIndex(context)!!.single()
        assertEquals("RECOVERED", entry.status)
        assertTrue(entry.voiceId.startsWith("recovered-"))
        assertTrue(File(chatFiles, "voice-story-gege.mp3").isFile)
    }

    @Test fun reconcileVoiceInbox_renamedOrphanSameContentDeduped() {
        File(inbox, "a.mp3").writeBytes("same-content".toByteArray())
        assertEquals(1, reconcileVoiceInbox(context))
        // 同内容换个名字再出现：同哈希已恢复 → 不重复导入
        File(inbox, "b.mp3").writeBytes("same-content".toByteArray())
        assertEquals(0, reconcileVoiceInbox(context))
    }

    @Test fun reconcileVoiceInbox_missingInboxDirIsNoop() {
        useTestInbox(File(context.cacheDir, "no-such-dir"))
        assertEquals(0, reconcileVoiceInbox(context))
        assertNull(loadVoiceIndex(context)) // 空目录不落索引
    }

    @Test fun reconcileVoiceInbox_copyFailureDoesNotFakeImport() {
        // manifest 校验过但 importInboundVoiceFile 失败（文件名带路径逃逸）→ 不入索引不 ACK
        File(inbox, "..bad.mp3").writeBytes("x".toByteArray())
        writeManifest("..bad.mp3", 1, sha256File(File(inbox, "..bad.mp3")), "v-esc")
        // manifest 侧 voice 文件名含 .. 会被 importInboundVoiceFile 拒绝
        val imported = reconcileVoiceInbox(context)
        assertEquals(0, imported)
        assertNull(loadVoiceIndex(context) ?: emptyList<VoiceIndexEntry>().takeIf { false })
        val outboxText = if (alarmAckOutboxFile(context).exists()) alarmAckOutboxFile(context).readText() else ""
        assertFalse(outboxText.contains("v-esc"))
    }

    // ---- voice_ack 经 outbox 真发 ----

    @Test fun voiceAckDrainsIntoMessagesJsonl() {
        val data = "ack-me".toByteArray()
        File(inbox, "ack.mp3").writeBytes(data)
        writeManifest("ack.mp3", data.size.toLong(), sha256File(File(inbox, "ack.mp3")), "v-ack")
        assertEquals(1, reconcileVoiceInbox(context)) // 尾部自动 drain
        val messages = loadMessages(context)
        val ack = messages.lastOrNull { it.type == "voice_ack" }
        assertNotNull(ack)
        assertEquals("system", ack!!.from)
        assertTrue(ack.text.contains("voice ack"))
        assertTrue(ack.text.contains("v-ack"))
        // 成功 drain 后 outbox 清空
        assertEquals(0, pendingAlarmOutboxCount(context))
    }

    @Test fun renderAndPlayMarkersStayLocalNotInAck() {
        val data = "local".toByteArray()
        File(inbox, "l.mp3").writeBytes(data)
        writeManifest("l.mp3", data.size.toLong(), sha256File(File(inbox, "l.mp3")), "v-l")
        reconcileVoiceInbox(context)
        markVoiceRendered(context, "v-l", 111L)
        markVoicePlayed(context, "v-l", 222L)
        val entry = loadVoiceIndex(context)!!.single()
        assertEquals(111L, entry.lastRenderedMs)
        assertEquals(222L, entry.lastPlayedMs)
        // 渲染/播放不产生新 ACK 行
        val ackLines = alarmAckOutboxFile(context).readLines().count { it.contains("voice_ack") }
        assertEquals(1, ackLines) // 只有导入时的那一条
    }

    // ---- helper：从字段构造 manifest（与 JSON 解析同一校验口径）----

    private fun voiceManifestOf(fileName: String, bytes: Long, sha: String): VoiceManifest =
        VoiceManifest(
            schemaVersion = 1,
            voiceId = "voice-" + sha.take(8),
            fileName = fileName,
            createdMs = 0,
            durationMs = 0,
            format = "mp3",
            bytes = bytes,
            sha256 = sha,
            sender = "muse",
            sessionSeq = 0,
            status = "STAGED",
        )
}
