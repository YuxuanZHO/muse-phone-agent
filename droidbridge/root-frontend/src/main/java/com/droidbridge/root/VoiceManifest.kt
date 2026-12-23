package com.droidbridge.root

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * v7.1.6 P0-2 语音 manifest / 哈希 / 对账（V716-TASK 第 2 项，非锁定新文件）：
 *
 * · manifest sidecar 状态机：GENERATED → STAGED → VERIFIED → IMPORTED → ACKED；
 *   RETRYABLE_FAILED（可重试失败）、QUARANTINED（哈希不符，告警，绝不导入）。
 * · 导入索引 voice-index.json：**单写者 = App（本文件）**，daemon/service.sh 只读。
 *   原子更新：同目录 tmp 文件 + rename 替换；schema_version + 自身 sha256 校验。
 *   索引损坏可由 manifest + 文件重建（rebuildVoiceIndex）。
 * · 对账：App 启动 / 守护层启动（rust daemon scan_inbox_audio，见
 *   runtime/mcp_listener.rs）/ service.sh 开机补拷（v7.1.5 已有，保留）。
 *   旧孤儿文件只读盘点：无 manifest 用内容哈希生成恢复 ID，导入一次标 recovered。
 * · voice_ack：校验 + 导入成功后才入队 outbox（kind=voice_ack），
 *   drainAlarmOutbox 统一真发；已渲染/已播放只本地记录（index 内时间戳），不进 ACK。
 *
 * 不动锁定文件 PrivateChannelStore.kt：收件→chat/files 的拷贝复用其
 * importInboundVoiceFile（internal，同包可调，只读引用）。
 */

// ---------------------------------------------------------------------------
// manifest 模型 / 状态机
// ---------------------------------------------------------------------------

/** manifest 状态机合法流转表（纯逻辑可测）。 */
val VOICE_STATE_TRANSITIONS: Map<String, Set<String>> = mapOf(
    "GENERATED" to setOf("STAGED", "RETRYABLE_FAILED", "QUARANTINED"),
    "STAGED" to setOf("VERIFIED", "RETRYABLE_FAILED", "QUARANTINED"),
    "VERIFIED" to setOf("IMPORTED", "RETRYABLE_FAILED"),
    "IMPORTED" to setOf("ACKED", "RETRYABLE_FAILED"),
    "RETRYABLE_FAILED" to setOf("STAGED", "VERIFIED", "IMPORTED", "ACKED", "QUARANTINED"),
    "QUARANTINED" to emptySet(), // 终态：哈希不符，绝不导入，告警
)

/** 状态机流转（纯函数）：非法流转返回 null（保持原状态）。终态 IMPORTED/ACKED/QUARANTINED 之外可重试。 */
fun transitionVoiceStatus(current: String, next: String): String? {
    if (current == next) return null
    return if (VOICE_STATE_TRANSITIONS[current]?.contains(next) == true) next else null
}

/** 一条语音 manifest（云端生成 / App 侧解析，schema_version=1）。 */
data class VoiceManifest(
    val schemaVersion: Int,
    val voiceId: String,
    val fileName: String,
    val createdMs: Long,
    val durationMs: Long,
    val format: String,
    val bytes: Long,
    val sha256: String,
    val sender: String,
    val sessionSeq: Long,
    val status: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("schema_version", schemaVersion)
        .put("kind", "voice_manifest")
        .put("voice_id", voiceId)
        .put("file_name", fileName)
        .put("created_ms", createdMs)
        .put("duration_ms", durationMs)
        .put("format", format)
        .put("bytes", bytes)
        .put("sha256", sha256)
        .put("sender", sender)
        .put("session_seq", sessionSeq)
        .put("status", status)

    companion object {
        fun fromJson(o: JSONObject): VoiceManifest? {
            if (o.optString("kind") != "voice_manifest") return null
            val voiceId = o.optString("voice_id")
            val fileName = o.optString("file_name")
            val sha = o.optString("sha256")
            if (voiceId.isEmpty() || fileName.isEmpty() || sha.length != 64) return null
            return VoiceManifest(
                schemaVersion = o.optInt("schema_version", 1),
                voiceId = voiceId,
                fileName = fileName,
                createdMs = o.optLong("created_ms"),
                durationMs = o.optLong("duration_ms"),
                format = o.optString("format", "ogg"),
                bytes = o.optLong("bytes"),
                sha256 = sha.lowercase(),
                sender = o.optString("sender"),
                sessionSeq = o.optLong("session_seq"),
                status = o.optString("status", "GENERATED"),
            )
        }
    }
}

fun sha256File(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buf = ByteArray(1 shl 20)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            digest.update(buf, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

/** 哈希校验（纯函数）：字节先对 manifest.bytes，再对 sha256。 */
fun verifyVoiceFile(file: File, manifest: VoiceManifest): Boolean =
    file.isFile && file.length() == manifest.bytes && runCatching {
        sha256File(file) == manifest.sha256
    }.getOrDefault(false)

// ---------------------------------------------------------------------------
// 索引 sidecar（单写者 = App；原子更新 + 自身校验 + 可重建）
// ---------------------------------------------------------------------------

fun voiceIndexFile(context: Context): File = File(context.filesDir, "voice-index.json")

/** 索引里的一条语音导入记录。 */
data class VoiceIndexEntry(
    val voiceId: String,
    val fileName: String,
    val sha256: String,
    val bytes: Long,
    val status: String, // IMPORTED | RECOVERED | QUARANTINED | RETRYABLE_FAILED
    val importedMs: Long,
    val sessionSeq: Long = 0,
    // 本地播放/渲染记录（只本地记录，不进 ACK）：
    val lastRenderedMs: Long = 0,
    val lastPlayedMs: Long = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("voice_id", voiceId)
        .put("file_name", fileName)
        .put("sha256", sha256)
        .put("bytes", bytes)
        .put("status", status)
        .put("imported_ms", importedMs)
        .put("session_seq", sessionSeq)
        .put("last_rendered_ms", lastRenderedMs)
        .put("last_played_ms", lastPlayedMs)

    companion object {
        fun fromJson(o: JSONObject) = VoiceIndexEntry(
            voiceId = o.optString("voice_id"),
            fileName = o.optString("file_name"),
            sha256 = o.optString("sha256"),
            bytes = o.optLong("bytes"),
            status = o.optString("status", "IMPORTED"),
            importedMs = o.optLong("imported_ms"),
            sessionSeq = o.optLong("session_seq"),
            lastRenderedMs = o.optLong("last_rendered_ms"),
            lastPlayedMs = o.optLong("last_played_ms"),
        )
    }
}

/** 索引完整载荷（带 schema_version + 自身校验）。 */
data class VoiceIndex(
    val entries: List<VoiceIndexEntry> = emptyList(),
) {
    fun toJson(checksum: String): JSONObject = JSONObject()
        .put("schema_version", VOICE_INDEX_SCHEMA_VERSION)
        .put("checksum", checksum) // entries 序列化后的 sha256，损坏可检测
        .put("entries", org.json.JSONArray().apply { entries.forEach { put(it.toJson()) } })

    companion object {
        const val VOICE_INDEX_SCHEMA_VERSION = 1
    }
}

private fun indexChecksum(entries: List<VoiceIndexEntry>): String {
    val body = entries.joinToString("\u0001") { it.toJson().toString() }
    val d = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
    return d.joinToString("") { "%02x".format(it) }
}

/** 读索引（校验 checksum，损坏返回 null → 调用方走 rebuildVoiceIndex）。 */
fun loadVoiceIndex(context: Context): List<VoiceIndexEntry>? {
    val file = voiceIndexFile(context)
    if (!file.exists()) return null
    return runCatching {
        val o = JSONObject(file.readText())
        if (o.optInt("schema_version") != VoiceIndex.VOICE_INDEX_SCHEMA_VERSION) return null
        val entries = mutableListOf<VoiceIndexEntry>()
        val arr = o.optJSONArray("entries") ?: return null
        for (i in 0 until arr.length()) entries.add(VoiceIndexEntry.fromJson(arr.getJSONObject(i)))
        if (o.optString("checksum") != indexChecksum(entries)) return null
        entries
    }.getOrNull()
}

/**
 * 原子写索引（单写者 = App）：同目录 tmp 文件 + rename 替换。
 * rename 失败回退直接写（不假装成功）。返回是否落盘成功。
 */
fun saveVoiceIndex(context: Context, entries: List<VoiceIndexEntry>): Boolean {
    val file = voiceIndexFile(context)
    val tmp = File(context.filesDir, "voice-index.json.tmp")
    val body = VoiceIndex(entries).toJson(indexChecksum(entries)).toString()
    return runCatching {
        tmp.writeText(body)
        if (!tmp.renameTo(file)) {
            file.writeText(body)
            tmp.delete()
        }
        true
    }.getOrDefault(false)
}

fun upsertVoiceIndexEntry(context: Context, entry: VoiceIndexEntry): Boolean {
    val entries = loadVoiceIndex(context) ?: rebuildVoiceIndex(context)
    val next = entries.filter { it.voiceId != entry.voiceId } + entry
    return saveVoiceIndex(context, next)
}

/**
 * 索引重建（索引损坏时由 manifest + 文件恢复）：扫 filesDir 下 *.manifest.json
 * + chat/files 里实际存在的音频，能对上哈希的回 IMPORTED（语音在则可用），
 * 哈希不符回 QUARANTINED。返回重建后的条目（不自动落盘，调用方决定）。
 */
fun rebuildVoiceIndex(context: Context): List<VoiceIndexEntry> {
    val chatFiles = chatFilesDir(context)
    val entries = mutableListOf<VoiceIndexEntry>()
    context.filesDir.listFiles()?.filter {
        it.isFile && it.name.endsWith(".manifest.json")
    }?.forEach { mf ->
        val manifest = runCatching { VoiceManifest.fromJson(JSONObject(mf.readText())) }.getOrNull()
            ?: return@forEach
        val audio = File(chatFiles, manifest.fileName)
        val status = when {
            !audio.isFile -> VoiceManifestStatus.RETRYABLE_FAILED
            verifyVoiceFile(audio, manifest) -> VoiceManifestStatus.IMPORTED
            else -> VoiceManifestStatus.QUARANTINED
        }
        entries.add(
            VoiceIndexEntry(
                voiceId = manifest.voiceId,
                fileName = manifest.fileName,
                sha256 = manifest.sha256,
                bytes = manifest.bytes,
                status = status,
                importedMs = System.currentTimeMillis(),
                sessionSeq = manifest.sessionSeq,
            ),
        )
    }
    return entries
}

// ---------------------------------------------------------------------------
// 状态字符串（与 daemon 侧同一口径）
// ---------------------------------------------------------------------------

object VoiceManifestStatus {
    const val GENERATED = "GENERATED"
    const val STAGED = "STAGED"
    const val VERIFIED = "VERIFIED"
    const val IMPORTED = "IMPORTED"
    const val ACKED = "ACKED"
    const val RETRYABLE_FAILED = "RETRYABLE_FAILED"
    const val QUARANTINED = "QUARANTINED"
    /** 旧孤儿音频（无 manifest，按内容哈希恢复 ID 导入一次）的本地状态。 */
    const val RECOVERED = "RECOVERED"
}

// ---------------------------------------------------------------------------
// 收件目录对账 / 孤儿恢复（App 侧；daemon 侧对应 scan_inbox_audio）
// ---------------------------------------------------------------------------

fun inboxVoiceDir(): File = VoiceManifestTestHook.testInboxDir ?: File("/sdcard/Muse工作区/收件")

/** 测试注入点（生产恒为 null；desktop JVM 单测把收件目录指到临时目录）。 */
object VoiceManifestTestHook {
    @Volatile var testInboxDir: File? = null
}

/** 收件目录里某个音频的 manifest sidecar（可能不存在 → 孤儿路径）。 */
fun inboxManifestFile(fileName: String): File =
    File(inboxVoiceDir(), "$fileName.manifest.json")

/**
 * 查找某音频的 manifest：优先收件目录随音频投递的 sidecar；若 App 本地
 * （filesDir）留有同一 manifest 副本（daemon 校验后只读交接/测试注入），
 * 也接受，二者同 schema。
 */
fun findVoiceManifestFile(context: Context, fileName: String): File? {
    val inboxSidecar = inboxManifestFile(fileName)
    if (inboxSidecar.isFile) return inboxSidecar
    val local = File(context.filesDir, "$fileName.manifest.json")
    if (local.isFile) return local
    return null
}

/**
 * 旧孤儿文件恢复 ID（无 manifest 时用内容哈希生成，稳定可重算）：
 * recovered-<sha256 前 16 hex>。
 */
fun orphanRecoveryId(file: File): String {
    val sha = runCatching { sha256File(file) }.getOrDefault("unknown")
    return "recovered-${sha.take(16)}"
}

/** 是否音频扩展名（与 daemon is_audio_name / importInboundVoiceFile 同口径）。 */
fun isVoiceFileName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase() in
        setOf("mp3", "m4a", "aac", "wav", "ogg", "amr")

/** 毒文件名防路径逃逸（同 importInboundVoiceFile 口径）。 */
private fun safeVoiceName(name: String): Boolean =
    name.isNotBlank() && !name.contains('/') && !name.contains('\\') && !name.contains("..")

/**
 * 把收件目录里已定位的音频拷进 chat/files（幂等：同名同大小视为已搬运）。
 * 与锁定文件 PrivateChannelStore.importInboundVoiceFile 同口径（文件名防逃逸、
 * 目标 chat/files/<name>、不同大小覆盖、失败返回 false），但源文件取
 * reconcile 当前扫描到的收件文件（生产即 /sdcard/Muse工作区/收件/<name>，
 * 测试注入时是临时收件目录），因此不修改锁定文件也能被单测覆盖。
 */
private fun copyVoiceToChatFiles(context: Context, source: File, fileName: String): Boolean {
    if (!safeVoiceName(fileName)) return false
    if (!source.isFile || source.length() <= 0L) return false
    val dest = File(chatFilesDir(context), fileName)
    if (dest.isFile && dest.length() == source.length()) return true
    return runCatching {
        source.copyTo(dest, overwrite = true)
        true
    }.getOrDefault(false)
}

/**
 * 对账主入口（幂等）：收件目录逐个音频文件 ——
 * · 有 manifest：哈希校验 → 过 → 复用 importInboundVoiceFile 拷进 chat/files →
 *   index IMPORTED → voice_ack 入队；不过 → index QUARANTINED（告警，不导入）。
 * · 无 manifest（旧孤儿）：只读盘点，用内容哈希生成恢复 ID，导入一次标
 *   recovered（索引里已有同哈希就跳过，防重复导入）。
 * 返回新导入（含 recovered）条数。desktop/JVM 无 /sdcard 时返回 0 不崩。
 */
fun reconcileVoiceInbox(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
    val dir = inboxVoiceDir()
    if (!dir.isDirectory) return 0
    var imported = 0
    var index = loadVoiceIndex(context) ?: rebuildVoiceIndex(context)
    val audioFiles = dir.listFiles()?.filter { it.isFile && isVoiceFileName(it.name) } ?: return 0
    audioFiles.forEach { audio ->
        if (!safeVoiceName(audio.name)) return@forEach
        val manifestFile = findVoiceManifestFile(context, audio.name)
        val manifest = if (manifestFile != null) {
            runCatching { VoiceManifest.fromJson(JSONObject(manifestFile.readText())) }.getOrNull()
        } else null
        if (manifest != null) {
            if (index.any { it.voiceId == manifest.voiceId && it.status in setOf(VoiceManifestStatus.IMPORTED, VoiceManifestStatus.ACKED) }) {
                return@forEach // 同 voice_id 已导入，去重
            }
            val verified = verifyVoiceFile(audio, manifest)
            if (!verified) {
                // 哈希不符：QUARANTINED，绝不导入（语音不可信）。告警走 index + 日志。
                index = index.filter { it.voiceId != manifest.voiceId } + VoiceIndexEntry(
                    voiceId = manifest.voiceId,
                    fileName = manifest.fileName,
                    sha256 = manifest.sha256,
                    bytes = manifest.bytes,
                    status = VoiceManifestStatus.QUARANTINED,
                    importedMs = nowMs,
                    sessionSeq = manifest.sessionSeq,
                )
                saveVoiceIndex(context, index)
                android.util.Log.w("VoiceManifest", "QUARANTINED ${manifest.fileName}: sha mismatch")
                return@forEach
            }
            val ok = copyVoiceToChatFiles(context, audio, manifest.fileName)
            if (!ok) return@forEach // 拷贝失败（临时），下次对账重试，不假装成功
            index = index.filter { it.voiceId != manifest.voiceId } + VoiceIndexEntry(
                voiceId = manifest.voiceId,
                fileName = manifest.fileName,
                sha256 = manifest.sha256,
                bytes = manifest.bytes,
                status = VoiceManifestStatus.IMPORTED,
                importedMs = nowMs,
                sessionSeq = manifest.sessionSeq,
            )
            saveVoiceIndex(context, index)
            enqueueVoiceAck(context, manifest.voiceId, manifest.sha256, "verified", nowMs)
            imported++
        } else {
            // 旧孤儿文件：无 manifest，内容哈希生成恢复 ID，导入一次标 recovered。
            val sha = runCatching { sha256File(audio) }.getOrNull() ?: return@forEach
            if (index.any { it.sha256 == sha && it.status == VoiceManifestStatus.RECOVERED }) {
                return@forEach // 同哈希已恢复，去重（救存量只一次）
            }
            val ok = copyVoiceToChatFiles(context, audio, audio.name)
            if (!ok) return@forEach
            index = index + VoiceIndexEntry(
                voiceId = orphanRecoveryId(audio),
                fileName = audio.name,
                sha256 = sha,
                bytes = audio.length(),
                status = VoiceManifestStatus.RECOVERED,
                importedMs = nowMs,
            )
            saveVoiceIndex(context, index)
            imported++
        }
    }
    if (imported > 0) drainAlarmOutbox(context) // voice_ack 统一经 outbox 真发
    return imported
}

/**
 * voice_ack 入队（校验+导入成功后才调）：kind=voice_ack，与 alarm_ack 同 outbox，
 * drainAlarmOutbox 已支持透传 kind。已渲染/已播放不进 ACK（只 index 本地记录）。
 */
fun enqueueVoiceAck(context: Context, voiceId: String, sha256: String, result: String, nowMs: Long) {
    runCatching {
        alarmAckOutboxFile(context).appendText(
            JSONObject()
                .put("kind", "voice_ack")
                .put("voice_id", voiceId)
                .put("sha256", sha256)
                .put("result", result)
                .put("ts", nowMs)
                .toString() + "\n",
        )
    }
}

/** 本地渲染/播放记录（不进 ACK）。 */
fun markVoiceRendered(context: Context, voiceId: String, nowMs: Long = System.currentTimeMillis()) {
    val index = loadVoiceIndex(context) ?: return
    index.firstOrNull { it.voiceId == voiceId }?.let {
        upsertVoiceIndexEntry(context, it.copy(lastRenderedMs = nowMs))
    }
}

fun markVoicePlayed(context: Context, voiceId: String, nowMs: Long = System.currentTimeMillis()) {
    val index = loadVoiceIndex(context) ?: return
    index.firstOrNull { it.voiceId == voiceId }?.let {
        upsertVoiceIndexEntry(context, it.copy(lastPlayedMs = nowMs))
    }
}
