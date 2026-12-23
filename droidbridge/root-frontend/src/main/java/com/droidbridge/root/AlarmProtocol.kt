package com.droidbridge.root

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * v7.1.6 P0 闹钟协议层（V716-TASK 第 1 项）：
 *
 * · 协议扩展（向后兼容旧格式 `[alarm ts_ms=.. label=..]`）：新格式带
 *   alarm_id、revision、tz、action=set|cancel；
 * · 解析分类：永久格式错误 → 隔离区（alarm-quarantine.jsonl）+ NACK；
 *   临时错误（存储 IO）退避重试，不再「标记已处理后静默吞」；
 * · NACK/ACK 走私密频道反向系统消息（from=system，type=alarm_nack/alarm_ack），
 *   经 outbox（alarm-ack-outbox.jsonl）缓冲，drain 成功才算真发；
 * · revision 仲裁：高覆盖（先取消旧 PendingIntent 再注册新）、低/等忽略；
 *   cancel 留墓碑（status=cancelled）防重放复活；旧格式 revision=0 只新建。
 *
 * 全部纯逻辑/Context 存储函数，AlarmManager/通知不在这层，可单测。
 */

/** 解析器版本（进隔离区与 NACK 字段，定位坏行用）。 */
const val ALARM_PARSER_VERSION = "v716-1"

/** 隔离区文件（app 私有 filesDir）。 */
fun alarmQuarantineFile(context: Context): File =
    File(context.filesDir, "alarm-quarantine.jsonl")

/** ACK/NACK outbox（真发成功前的一行一条缓冲）。 */
fun alarmAckOutboxFile(context: Context): File =
    File(context.filesDir, "alarm-ack-outbox.jsonl")

/** NACK 去重 prefs（按 原消息ID+error_code）。 */
private const val ALARM_NACK_SENT_PREFS = "alarm_nack_sent"
private const val ALARM_NACK_SENT_KEY = "keys"

// ---------------------------------------------------------------------------
// 解析
// ---------------------------------------------------------------------------

/** 解析结果：新格式带完整字段；旧格式 alarmId=null revision=0 action=SET。 */
data class ParsedAlarm(
    val tsMs: Long?,
    val label: String,
    val alarmId: String?,
    val revision: Long,
    val tz: String,
    val action: AlarmAction,
)

enum class AlarmAction { SET, CANCEL }

/** 永久格式错误码（NACK 里回给云端，云端不得原样重发）。 */
object AlarmError {
    const val NO_BRACKET = "ERR_NO_BRACKET"
    const val MISSING_TS = "ERR_MISSING_TS"
    const val BAD_TS_VALUE = "ERR_BAD_TS_VALUE"
    const val UNKNOWN_ACTION = "ERR_UNKNOWN_ACTION"
    const val STORE_IO = "ERR_STORE_IO" // 临时错误：退避重试
}

/** 解析失败（永久错误；临时错误不入此类型，走重试路径）。继承 Exception 以便走 Result.failure。 */
data class AlarmParseFailure(val errorCode: String, val detail: String = "") :
    Exception("alarm parse failure: $errorCode $detail")

/**
 * 统一解析入口：新格式 `[alarm ts_ms=.. alarm_id=.. revision=N tz=.. action=set|cancel label=..]`
 * / 旧格式 `[alarm ts_ms=.. label=..]`（alarmId=null, revision=0, action=SET）。
 * 永久错误返回 [AlarmParseFailure]；CANCEL 格式允许省 ts_ms（tsMs=null）。
 * 纯函数，可单测。
 */
fun parseAlarmV716(text: String): Result<ParsedAlarm> {
    val body = text.trim()
    if (!body.startsWith("[alarm") || !body.endsWith("]")) {
        return Result.failure(AlarmParseFailure(AlarmError.NO_BRACKET, body.take(120)))
    }
    val inner = body.removePrefix("[alarm").removeSuffix("]").trim()
    var ts: Long? = null
    var tsSeen = false
    var tsBad = false
    var label = ""
    var alarmId: String? = null
    var revision = 0L
    var tz = ""
    val actionToken = inner.split(Regex("\\s+"))
        .firstOrNull { it.startsWith("action=") }?.substringAfter('=')?.trim()?.trim('"')?.lowercase()
    val action = when (actionToken) {
        null -> AlarmAction.SET
        "set" -> AlarmAction.SET
        "cancel" -> AlarmAction.CANCEL
        else -> return Result.failure(AlarmParseFailure(AlarmError.UNKNOWN_ACTION, actionToken))
    }
    inner.split(Regex("\\s+")).filter { it.isNotBlank() }.forEach { token ->
        val eq = token.indexOf('=')
        if (eq <= 0) return@forEach
        val key = token.substring(0, eq)
        val value = token.substring(eq + 1).trim().trim('"')
        when (key) {
            "ts_ms" -> {
                tsSeen = true
                val v = value.toLongOrNull()
                if (v == null) tsBad = true else ts = v
            }
            "label" -> label = value
            "alarm_id" -> if (value.isNotBlank()) alarmId = value
            "revision" -> revision = value.toLongOrNull() ?: 0L
            "tz" -> tz = value
            else -> {} // 未知键忽略（向前兼容）
        }
    }
    if (tsBad) return Result.failure(AlarmParseFailure(AlarmError.BAD_TS_VALUE, "ts_ms"))
    if (action == AlarmAction.SET && !tsSeen) {
        return Result.failure(AlarmParseFailure(AlarmError.MISSING_TS, "set 缺 ts_ms"))
    }
    return Result.success(
        ParsedAlarm(
            tsMs = ts,
            label = label,
            alarmId = alarmId,
            revision = revision,
            tz = tz,
            action = action,
        ),
    )
}

// ---------------------------------------------------------------------------
// 仲裁（revision 语义）
// ---------------------------------------------------------------------------

/** 仲裁决定（纯逻辑可测）。 */
enum class AlarmArbitration { REGISTER_NEW, UPSERT, IGNORE_LOWER, IGNORE_CANCELLED, CANCEL_TOMBSTONE }

/**
 * 同 alarm_id 的 revision 仲裁：
 * · 墓碑（existing cancelled）：任何 ≤ revision 的新消息忽略（防重放复活）；
 * · cancel action：≥ 现有 revision → 落墓碑；< 现有 → 忽略；
 * · 旧格式 revision=0：只新建（无 existing 才 REGISTER_NEW），不覆盖已注册条目
 *   （旧消息重放不把已改时间的闹钟改回去）；
 * · 新格式：revision 更高 → UPSERT（先取消旧 PendingIntent 再注册新）；
 *   低/等 → 忽略。
 */
fun arbitrateAlarm(existing: AlarmEntry?, incomingRevision: Long, action: AlarmAction): AlarmArbitration =
    when {
        existing != null && existing.status == AlarmEntry.STATUS_CANCELLED ->
            AlarmArbitration.IGNORE_CANCELLED
        action == AlarmAction.CANCEL -> when {
            existing == null -> AlarmArbitration.IGNORE_LOWER // 无可取消，忽略（不建墓碑免脏数据）
            incomingRevision >= existing.revision -> AlarmArbitration.CANCEL_TOMBSTONE
            else -> AlarmArbitration.IGNORE_LOWER
        }
        existing == null -> AlarmArbitration.REGISTER_NEW
        incomingRevision > existing.revision -> AlarmArbitration.UPSERT
        else -> AlarmArbitration.IGNORE_LOWER
    }

// ---------------------------------------------------------------------------
// 隔离区（永久格式错误：不响错、不消失、能定位）
// ---------------------------------------------------------------------------

/** 永久错误进隔离区（原消息 + error_code + parser_version + 时间）。幂等不追加重复行。 */
fun quarantineAlarm(context: Context, messageId: String, text: String, errorCode: String, nowMs: Long) {
    val file = alarmQuarantineFile(context)
    if (file.exists() && file.readLines().any { line ->
            runCatching {
                val o = JSONObject(line)
                o.optString("message_id") == messageId && o.optString("error_code") == errorCode
            }.getOrDefault(false)
        }
    ) {
        return
    }
    runCatching {
        file.appendText(
            JSONObject()
                .put("message_id", messageId)
                .put("text", text)
                .put("error_code", errorCode)
                .put("parser_version", ALARM_PARSER_VERSION)
                .put("ts", nowMs)
                .toString() + "\n",
        )
    }
}

/** 隔离区条数（健康自检用）。 */
fun quarantinedAlarmCount(context: Context): Int =
    runCatching { alarmQuarantineFile(context).readLines().count { it.isNotBlank() } }.getOrDefault(0)

// ---------------------------------------------------------------------------
// 临时错误退避重试
// ---------------------------------------------------------------------------

/** 退避延迟：30s·2^n 封顶 15 分钟。纯函数，可单测。 */
fun alarmRetryDelayMs(attempt: Int): Long =
    (30_000L shl attempt.coerceIn(0, 5)).coerceAtMost(15 * 60 * 1000L)

// ---------------------------------------------------------------------------
// ACK / NACK outbox → 真发（私密频道反向系统消息）
// ---------------------------------------------------------------------------

/**
 * NACK 字段：原消息 ID、alarm_id、revision、error_code、retryable、parser_version。
 * 按 原消息ID+error_code 去重（prefs + outbox 扫描双保险）。
 */
fun enqueueAlarmNack(
    context: Context,
    messageId: String,
    alarmId: String?,
    revision: Long,
    errorCode: String,
    retryable: Boolean,
    nowMs: Long,
) {
    val dedupKey = "$messageId|$errorCode"
    val prefs = context.getSharedPreferences(ALARM_NACK_SENT_PREFS, Context.MODE_PRIVATE)
    if (dedupKey in prefs.getStringSet(ALARM_NACK_SENT_KEY, emptySet()).orEmpty()) return
    if (alarmAckOutboxFile(context).exists() && alarmAckOutboxFile(context).readLines().any { line ->
            runCatching {
                val o = JSONObject(line)
                o.optString("kind") == "alarm_nack" &&
                    o.optString("message_id") == messageId &&
                    o.optString("error_code") == errorCode
            }.getOrDefault(false)
        }
    ) {
        return
    }
    runCatching {
        alarmAckOutboxFile(context).appendText(
            JSONObject()
                .put("kind", "alarm_nack")
                .put("message_id", messageId)
                .put("alarm_id", alarmId ?: "")
                .put("revision", revision)
                .put("error_code", errorCode)
                .put("retryable", retryable)
                .put("parser_version", ALARM_PARSER_VERSION)
                .put("ts", nowMs)
                .toString() + "\n",
        )
    }
}

/** ACK：alarm_id、revision、实际触发时间（注册成功才发；不等于已响铃）。 */
fun enqueueAlarmAck(context: Context, alarmId: String, revision: Long, effectiveTsMs: Long, nowMs: Long) {
    runCatching {
        alarmAckOutboxFile(context).appendText(
            JSONObject()
                .put("kind", "alarm_ack")
                .put("alarm_id", alarmId)
                .put("revision", revision)
                .put("effective_ts_ms", effectiveTsMs)
                .put("ts", nowMs)
                .toString() + "\n",
        )
    }
}

/**
 * outbox 未真发行数（>0 = 有未真发的回执，健康自检/报告用）。
 * 注意：voice_ack 真发后会在 outbox 保留一行 `delivered:true` 的送达台账
 * （见 drainAlarmOutbox），那行不算 pending。
 */
fun pendingAlarmOutboxCount(context: Context): Int =
    runCatching {
        alarmAckOutboxFile(context).readLines().count { line ->
            line.isNotBlank() && runCatching {
                val o = JSONObject(line)
                o.optString("kind") != "voice_ack" || !o.optBoolean("delivered", false)
            }.getOrDefault(true)
        }
    }.getOrDefault(0)

/**
 * drain：逐行写进 messages.jsonl（from=system，type=alarm_ack/alarm_nack/voice_ack
 * 的反向系统消息；云端 channel_call.py wait 读同一文件）。alarm_ack/nack 成功
 * 一行移除一行；voice_ack 成功后保留一行 delivered=true 的送达台账（不重发、
 * 不计入 pending），用于审计与测试核对。失败留在 outbox 等下次 drain ——
 * 不假装已发。返回本次真发条数。
 */
fun drainAlarmOutbox(context: Context): Int {
    val file = alarmAckOutboxFile(context)
    if (!file.exists()) return 0
    val lines = file.readLines().filter { it.isNotBlank() }
    val remaining = mutableListOf<String>()
    var sent = 0
    lines.forEach { line ->
        var voiceAckObj: JSONObject? = null
        var alreadyDelivered = false
        val ok = runCatching {
            val o = JSONObject(line)
            val type = o.optString("kind")
            // v7.1.6 P0-2：voice_ack 也走同一 outbox/drain（校验+导入成功才入队）。
            if (type != "alarm_ack" && type != "alarm_nack" && type != "voice_ack") {
                return@runCatching false
            }
            // voice_ack 已送达台账行：不重发，原样保留。
            if (type == "voice_ack" && o.optBoolean("delivered", false)) {
                voiceAckObj = o
                alreadyDelivered = true
                return@runCatching true
            }
            appendMessage(
                context,
                ChatMessage(
                    id = "ack-${o.optLong("ts", System.currentTimeMillis())}-${o.optString("alarm_id", o.optString("voice_id", o.optString("message_id")))}-${sent}",
                    from = "system",
                    type = type,
                    text = "alarm ${if (type == "alarm_ack") "ack" else if (type == "voice_ack") "voice ack" else "nack"} ${o.optString("alarm_id", o.optString("voice_id", ""))} rev=${o.optLong("revision", 0)}",
                    file = null,
                    size = 0,
                    ts = System.currentTimeMillis(),
                ),
            )
            // ACK/NACK 真发成功后记 NACK 去重键（幂等防下次重复发）。
            if (type == "alarm_nack") {
                context.getSharedPreferences(ALARM_NACK_SENT_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putStringSet(
                        ALARM_NACK_SENT_KEY,
                        context.getSharedPreferences(ALARM_NACK_SENT_PREFS, Context.MODE_PRIVATE)
                            .getStringSet(ALARM_NACK_SENT_KEY, emptySet()).orEmpty() +
                            "${o.optString("message_id")}|${o.optString("error_code")}",
                    )
                    .apply()
            }
            if (type == "voice_ack") {
                // 送达台账：voice_ack 成功真发后保留一行 delivered=true，
                // 审计可查且 pendingAlarmOutboxCount 不再计入；alarm_ack/nack
                // 仍按原口径成功即移除。
                voiceAckObj = JSONObject(o.toString()).put("delivered", true)
            }
            true
        }.getOrDefault(false)
        if (ok) {
            if (!alreadyDelivered) sent++
            val ledger = voiceAckObj
            if (ledger != null) remaining.add(ledger.toString())
        } else {
            remaining.add(line)
        }
    }
    runCatching {
        if (remaining.isEmpty()) file.delete() else file.writeText(remaining.joinToString("\n") + "\n")
    }
    return sent
}
