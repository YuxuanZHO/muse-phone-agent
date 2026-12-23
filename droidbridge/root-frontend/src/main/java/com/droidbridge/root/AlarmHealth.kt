package com.droidbridge.root

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.PowerManager
import android.provider.Settings as SysSettings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import java.io.File

/**
 * v7.1.6 P1-3 健康自检 + missed + alarm_event + 音量恢复（V716-TASK 第 3 项）：
 *
 * · 健康自检（可测纯逻辑 + Context 汇总）：通知权限 / 全屏意图 / 精确闹钟 /
 *   勿扰绕过 / 电池白名单 / 已注册闹钟数 / 语音 manifest/索引状态 / 隔离区条数 /
 *   全屏链路完整性（注册阶段报警，权限缺失不静默）；
 * · missed：自动停（10 分钟）/ 过期未响 记入 alarm-events.jsonl（alarm_id /
 *   应响时间 / 实际时间 / 原因）+ 后续通知；alarm_event 同文件记
 *   fired/snoozed/answered/autostopped/missed/volume_restored；
 * · 音量异常恢复（A15）：响铃中进程被杀 → 原音量落 prefs，
 *   重启/下次启动判定「有残留提量记录但铃已停」→ 恢复原音量（可测纯函数）。
 *
 * 纯逻辑函数（collectHealthItems / missedAlarmVerdict / restoreAlarmVolumeDecision /
 * fullScreenChainOk / dndBypassOk）不依赖 Android 框架，可单测；
 * Context 函数只做读系统状态与落盘。
 */

// ---------------------------------------------------------------------------
// 健康自检
// ---------------------------------------------------------------------------

/** 单项自检结果（纯数据，可断言）。 */
data class HealthItem(val key: String, val ok: Boolean, val detail: String)

/** 勿扰绕过（effects 挂 alarm/media 通道）+ 全屏意图双授权 = 可绕勿扰响铃。 */
fun dndBypassOk(canChannelBypass: Boolean, fullScreenIntentGranted: Boolean): Boolean =
    canChannelBypass && fullScreenIntentGranted

/** 全屏链路完整性（注册阶段判定，不静默）：通知权限 + 全屏意图 + 精确闹钟三环。 */
fun fullScreenChainOk(notificationEnabled: Boolean, fullScreenIntentGranted: Boolean, exactAlarmGranted: Boolean): Boolean =
    notificationEnabled && fullScreenIntentGranted && exactAlarmGranted

/** 全屏链路缺哪一环（纯函数）：null=全通；否则给人话明细（注册阶段报告用）。 */
fun fullScreenChainMissing(
    notificationEnabled: Boolean,
    fullScreenIntentGranted: Boolean,
    exactAlarmGranted: Boolean,
): String? = when {
    !notificationEnabled -> "缺通知权限"
    !fullScreenIntentGranted -> "缺全屏意图"
    !exactAlarmGranted -> "缺精确闹钟"
    else -> null
}

/** 已注册闹钟数（alarms.json active 未取消，即期望注册条数）。 */
fun registeredAlarmCount(context: Context): Int =
    loadAlarms(context).count {
        it.enabled && it.status == AlarmEntry.STATUS_ACTIVE
    }

/** 自检汇总（可测核心：输入系统状态布尔与文件计数，输出逐项结论）。 */
fun collectHealthItems(
    notificationEnabled: Boolean,
    fullScreenIntentGranted: Boolean,
    exactAlarmGranted: Boolean,
    canChannelBypassDnd: Boolean,
    batteryWhitelisted: Boolean,
    alarmCount: Int,
    voiceIndexEntries: Int,
    quarantinedAlarms: Int,
    pendingOutbox: Int,
    nowMs: Long,
    lastVerifiedAlarmMs: Long = 0L,
): List<HealthItem> = buildList {
    add(HealthItem("notification", notificationEnabled, if (notificationEnabled) "已授权" else "通知权限缺失——闹钟通知不会出现"))
    add(HealthItem("full_screen_intent", fullScreenIntentGranted, if (fullScreenIntentGranted) "已授权" else "全屏意图缺失——锁屏不会翻屏，只走通知"))
    add(HealthItem("exact_alarm", exactAlarmGranted, if (exactAlarmGranted) "已授权" else "精确闹钟缺失——闹钟可能延迟响"))
    add(HealthItem("dnd_bypass", dndBypassOk(canChannelBypassDnd, fullScreenIntentGranted), if (dndBypassOk(canChannelBypassDnd, fullScreenIntentGranted)) "通道可绕勿扰" else "勿扰时段会被压掉——需允许勿扰 + 全屏意图双授权"))
    add(HealthItem("battery_whitelist", batteryWhitelisted, if (batteryWhitelisted) "已在白名单" else "未加白名单——后台可能被杀（响铃中断）"))
    add(HealthItem("alarms_registered", alarmCount >= 0, "当前期望注册 $alarmCount 条"))
    add(HealthItem("voice_index", voiceIndexEntries >= 0, "语音索引 $voiceIndexEntries 条"))
    add(HealthItem("alarm_quarantine", quarantinedAlarms == 0, if (quarantinedAlarms == 0) "隔离区空" else "隔离区 $quarantinedAlarms 条坏格式闹钟——去 alarm-quarantine.jsonl 定位"))
    add(HealthItem("ack_outbox", pendingOutbox == 0, if (pendingOutbox == 0) "回执已真发" else " $pendingOutbox 条回执未真发——等下次 drain"))
    // 全屏链路完整性（注册阶段报告）：三环缺一即失败，明确写缺哪环。
    val chainMissing = fullScreenChainMissing(notificationEnabled, fullScreenIntentGranted, exactAlarmGranted)
    add(
        HealthItem(
            "full_screen_chain",
            chainMissing == null,
            chainMissing ?: "通知+全屏意图+精确闹钟 全通",
        ),
    )
    // 最近一次闹钟事件（missed 的可见化）：有事件时间就显示，供定位。
    if (lastVerifiedAlarmMs in 1 until nowMs) {
        add(HealthItem("last_alarm_event", true, "最近闹钟事件时间 $lastVerifiedAlarmMs"))
    }
}

/** Context 汇总：读真实系统权限/文件状态，输出自检行（UI 展示 + 报告用）。 */
fun collectAlarmHealth(context: Context, nowMs: Long = System.currentTimeMillis()): List<HealthItem> {
    val notificationManager = context.getSystemService(NotificationManager::class.java)
    val alarmManager = context.getSystemService(AlarmManager::class.java)
    val power = context.getSystemService(PowerManager::class.java)
    val notificationEnabled = notificationManager?.areNotificationsEnabled() ?: false
    val fullScreenIntentGranted = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            notificationManager?.canUseFullScreenIntent() ?: false
        } else {
            // Android 13 及以下：全屏意图无单独开关，按系统设置兜底读取（部分 ROM 写入 Secure）。
            SysSettings.Secure.getInt(context.contentResolver, "alarm_full_screen_intent_allowed", 1) == 1
        }
    }.getOrDefault(false)
    val exactAlarmGranted = runCatching { alarmManager?.canScheduleExactAlarms() == true }
        .getOrDefault(false)
    val canChannelBypassDnd = runCatching {
        notificationManager?.getNotificationChannel(MUSE_ALARM_CHANNEL_ID)
            ?.canBypassDnd() ?: false
    }.getOrDefault(false)
    val batteryWhitelisted = runCatching {
        power?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }.getOrDefault(false)
    val voiceIndex = loadVoiceIndex(context)
    return collectHealthItems(
        notificationEnabled = notificationEnabled,
        fullScreenIntentGranted = fullScreenIntentGranted,
        exactAlarmGranted = exactAlarmGranted,
        canChannelBypassDnd = canChannelBypassDnd,
        batteryWhitelisted = batteryWhitelisted,
        alarmCount = registeredAlarmCount(context),
        voiceIndexEntries = voiceIndex?.size ?: 0,
        quarantinedAlarms = quarantinedAlarmCount(context),
        pendingOutbox = pendingAlarmOutboxCount(context),
        nowMs = nowMs,
        lastVerifiedAlarmMs = lastAlarmEventTs(context),
    )
}

/**
 * 注册阶段报告全屏链路完整性（权限缺失不静默）：
 * 注册成功后调用；链路缺环 → 落一条 alarm_event（kind=health_chain_missing）
 * + 发一条主通道低打扰通知说明缺哪环 + Log.w。返回 full_screen_chain 自检项。
 */
fun reportFullScreenChainAtRegistration(
    context: Context,
    nowMs: Long = System.currentTimeMillis(),
): HealthItem? {
    val item = collectAlarmHealth(context, nowMs).firstOrNull { it.key == "full_screen_chain" }
        ?: return null
    if (item.ok) return item
    Log.w("AlarmHealth", "full screen chain incomplete at registration: ${item.detail}")
    appendAlarmEvent(
        context,
        AlarmEvent(
            kind = "health_chain_missing",
            alarmId = "",
            shouldFireTsMs = 0L,
            actualTsMs = nowMs,
            cause = item.detail,
        ),
    )
    notifyLowPriority(
        context,
        tag = TAG_CHAIN_NOTIFY,
        notifyId = TAG_CHAIN_NOTIFY.hashCode(),
        title = "闹钟权限不完整",
        text = "${item.detail}——到点可能不翻屏/不响，去「设置 → 导出诊断」查看健康自检",
    )
    return item
}

private const val TAG_CHAIN_NOTIFY = "alarm_chain_missing"

// ---------------------------------------------------------------------------
// missed / alarm_event
// ---------------------------------------------------------------------------

/** 闹钟事件文件（一行一条 JSON）。 */
fun alarmEventsFile(context: Context): File =
    File(context.filesDir, "alarm-events.jsonl")

/** 事件原因。 */
object AlarmEventCause {
    const val FIRED = "fired"
    const val ANSWERED = "answered"
    const val SNOOZED = "snoozed"
    const val AUTO_STOPPED = "autostopped" // 10 分钟自动停（响铃本体到了但没人接）
    const val MISSED_STALE = "missed_stale" // 过期未响（进程被杀/系统未触发）
    const val MISSED_AUTO_STOPPED = "missed_autostopped" // 10 分钟自动停未接 = missed
    const val VOLUME_RESTORED = "volume_restored"
    const val HEALTH_CHAIN_MISSING = "health_chain_missing"
}

/** 事件记录（纯数据，JSON 落盘）。 */
data class AlarmEvent(
    val kind: String, // fired / answered / snoozed / autostopped / missed / volume_restored / health_chain_missing
    val alarmId: String,
    val shouldFireTsMs: Long,
    val actualTsMs: Long,
    val cause: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("kind", kind)
        .put("alarm_id", alarmId)
        .put("should_fire_ts_ms", shouldFireTsMs)
        .put("actual_ts_ms", actualTsMs)
        .put("cause", cause)
        .put("parser_version", ALARM_PARSER_VERSION)

    companion object {
        fun fromJson(o: JSONObject) = AlarmEvent(
            kind = o.optString("kind"),
            alarmId = o.optString("alarm_id"),
            shouldFireTsMs = o.optLong("should_fire_ts_ms", 0L),
            actualTsMs = o.optLong("actual_ts_ms", 0L),
            cause = o.optString("cause"),
        )
    }
}

/** 追加一条事件（幂等：同 alarm_id+kind+cause+should_fire 已存在不重复记）。 */
fun appendAlarmEvent(context: Context, event: AlarmEvent): Boolean {
    val file = alarmEventsFile(context)
    if (file.exists() && file.readLines().any { line ->
            runCatching {
                val o = JSONObject(line)
                o.optString("alarm_id") == event.alarmId &&
                    o.optString("kind") == event.kind &&
                    o.optString("cause") == event.cause &&
                    o.optLong("should_fire_ts_ms", -1L) == event.shouldFireTsMs
            }.getOrDefault(false)
        }
    ) {
        return false
    }
    return runCatching {
        file.appendText(event.toJson().toString() + "\n")
        true
    }.getOrDefault(false)
}

/** 读全部事件（坏行跳过，不崩）。 */
fun readAlarmEvents(context: Context): List<AlarmEvent> =
    runCatching {
        val file = alarmEventsFile(context)
        if (!file.exists()) emptyList()
        else file.readLines().mapNotNull { line ->
            runCatching { AlarmEvent.fromJson(JSONObject(line)) }.getOrNull()
        }
    }.getOrDefault(emptyList())

/** 最近一条闹钟事件时间（健康自检可见化用）。 */
fun lastAlarmEventTs(context: Context): Long =
    readAlarmEvents(context).maxOfOrNull { it.actualTsMs } ?: 0L

/** missed 判定结论常量。 */
object MissedVerdict {
    const val NOT_YET = "not_yet"
    const val GRACE = "grace_window"
    const val HANDLED = "handled" // 接听/贪睡：响铃本体到了，不 missed
    const val FIRED = "fired" // 已响且未超 10 分钟自动停窗口
    const val MISSED_STALE = "missed_stale" // 过期未响
    const val MISSED_AUTO_STOPPED = "missed_autostopped" // 10 分钟自动停没人接
}

/**
 * missed 判定（纯函数，可测）：
 * · 接听/贪睡 → handled（响铃本体到了，不记 missed）；
 * · 10 分钟自动停（有 autostopped 事件，或 fired 后已过 10 分钟）→ missed_autostopped；
 * · fired 且还在 10 分钟内 → fired（响着，不判 missed）；
 * · 还没到应响时间 → not_yet；到点 60s 宽限内 → grace_window；
 * · 现在 ≥ 应响 + 过期宽限且无任何响铃/处理记录 → missed_stale（进程被杀/系统未触发）。
 */
fun missedAlarmVerdict(
    shouldFireTsMs: Long,
    nowMs: Long,
    firedTsMs: Long?,
    answeredTsMs: Long?,
    snoozedTsMs: Long?,
    autoStoppedTsMs: Long?,
    staleGraceMs: Long = 60_000L,
    autoStopMs: Long = ALARM_AUTO_STOP_MS,
): String = when {
    answeredTsMs != null || snoozedTsMs != null -> MissedVerdict.HANDLED
    autoStoppedTsMs != null -> MissedVerdict.MISSED_AUTO_STOPPED
    firedTsMs != null && nowMs >= firedTsMs + autoStopMs -> MissedVerdict.MISSED_AUTO_STOPPED
    firedTsMs != null -> MissedVerdict.FIRED
    nowMs < shouldFireTsMs -> MissedVerdict.NOT_YET
    nowMs >= shouldFireTsMs + staleGraceMs -> MissedVerdict.MISSED_STALE
    else -> MissedVerdict.GRACE
}

/** 低打扰后续通知（主通道，不响铃不翻屏，权限缺失是空操作）。 */
private fun notifyLowPriority(context: Context, tag: String, notifyId: Int, title: String, text: String) {
    runCatching {
        MuseNotifier.ensureChannel(context)
        val notification = NotificationCompat.Builder(context, MUSE_REPLY_CHANNEL_ID)
            .setSmallIcon(com.droidbridge.ui.R.drawable.ic_alarm_health)
            .setContentTitle(title)
            .setContentText(text)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(tag, notifyId, notification)
    }
}

/** 记一条 missed 事件 + 发后续通知（自检/设置页可见；通知走主通道，不响铃）。 */
fun recordMissedEvent(
    context: Context,
    alarmId: String,
    shouldFireTsMs: Long,
    nowMs: Long,
    cause: String,
    label: String = "",
    notifyIdSeed: String = alarmId,
): Boolean {
    val ok = appendAlarmEvent(
        context,
        AlarmEvent(
            kind = "missed",
            alarmId = alarmId,
            shouldFireTsMs = shouldFireTsMs,
            actualTsMs = nowMs,
            cause = cause,
        ),
    )
    if (ok) {
        // missed 后续通知：走 MuseNotifier 主通道（IMPORTANCE_HIGH，不响铃不翻屏）；
        // 通知权限缺失时通知是空操作，但事件文件已落盘（不静默消失）。
        val text = when (cause) {
            AlarmEventCause.MISSED_AUTO_STOPPED ->
                "闹钟响铃 10 分钟无人接听，已自动停（漏接已记录）"
            else ->
                "应响 " + android.text.format.DateFormat.format("M月d日 HH:mm", shouldFireTsMs) +
                    "（漏触发已记录，可重新设置）"
        }
        notifyLowPriority(
            context,
            tag = TAG_MISSED_NOTIFY,
            notifyId = notifyIdSeed.hashCode(),
            title = "闹钟未接 / 未响",
            text = if (label.isBlank()) text else "$label：$text",
        )
    }
    return ok
}

/** 记 missed（过期未响）+ 后续通知。 */
fun recordMissedAlarm(context: Context, entry: AlarmEntry, nowMs: Long): Boolean =
    recordMissedEvent(
        context = context,
        alarmId = entry.alarmId.ifBlank { entry.id },
        shouldFireTsMs = entry.tsMs,
        nowMs = nowMs,
        cause = AlarmEventCause.MISSED_STALE,
        label = entry.label,
        notifyIdSeed = entry.id,
    )

/** 10 分钟自动停时记 autostopped + missed（Activity 调；幂等）。 */
fun recordAutoStoppedAlarm(
    context: Context,
    alarmId: String,
    shouldFireTsMs: Long,
    nowMs: Long,
    label: String = "",
): Boolean {
    appendAlarmEvent(
        context,
        AlarmEvent(
            kind = "autostopped",
            alarmId = alarmId,
            shouldFireTsMs = shouldFireTsMs,
            actualTsMs = nowMs,
            cause = AlarmEventCause.AUTO_STOPPED,
        ),
    )
    return recordMissedEvent(
        context = context,
        alarmId = alarmId,
        shouldFireTsMs = shouldFireTsMs,
        nowMs = nowMs,
        cause = AlarmEventCause.MISSED_AUTO_STOPPED,
        label = label,
        notifyIdSeed = alarmId,
    )
}

private const val TAG_MISSED_NOTIFY = "alarm_missed"

/**
 * 对 alarms.json 里已过期且没有任何响铃/处理事件的闹钟补记 missed（启动/摄入后对账）。
 * 依据 alarm-events.jsonl 的事件判，不再误用 processedAlarmIds（消息 id ≠ 闹钟事件）。
 */
fun reconcileMissedAlarms(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
    val events = readAlarmEvents(context)
    var recorded = 0
    loadAlarms(context)
        .filter { it.enabled && it.status == AlarmEntry.STATUS_ACTIVE }
        .forEach { entry ->
            val logicalId = entry.alarmId.ifBlank { entry.id }
            val mine = events.filter {
                it.alarmId == logicalId && it.shouldFireTsMs == entry.tsMs
            }
            val verdict = missedAlarmVerdict(
                shouldFireTsMs = entry.tsMs,
                nowMs = nowMs,
                firedTsMs = mine.firstOrNull { it.kind == "fired" }?.actualTsMs,
                answeredTsMs = mine.firstOrNull { it.kind == "answered" }?.actualTsMs,
                snoozedTsMs = mine.firstOrNull { it.kind == "snoozed" }?.actualTsMs,
                autoStoppedTsMs = mine.firstOrNull { it.kind == "autostopped" }?.actualTsMs,
            )
            val cause = when (verdict) {
                MissedVerdict.MISSED_STALE -> AlarmEventCause.MISSED_STALE
                MissedVerdict.MISSED_AUTO_STOPPED -> AlarmEventCause.MISSED_AUTO_STOPPED
                else -> null
            } ?: return@forEach
            // 已有同 alarm+同一应响时间的 missed 事件则不重复记。
            val already = mine.any { it.kind == "missed" && it.cause == cause }
            if (!already && recordMissedEvent(
                    context = context,
                    alarmId = logicalId,
                    shouldFireTsMs = entry.tsMs,
                    nowMs = nowMs,
                    cause = cause,
                    label = entry.label,
                    notifyIdSeed = entry.id,
                )
            ) {
                recorded++
            }
        }
    return recorded
}

// ---------------------------------------------------------------------------
// 音量异常恢复（A15）
// ---------------------------------------------------------------------------

/** 响铃原音量 prefs（进程被杀后恢复用）。 */
private const val ALARM_VOLUME_PREFS = "alarm_volume_restore"

/**
 * 响铃前落原音量（AlarmRinger.start 已提量；这里补一份持久记录，
 * 进程被杀也能在下次启动恢复）。
 */
fun persistAlarmOriginalVolume(context: Context, originalVolume: Int, nowMs: Long = System.currentTimeMillis()) {
    context.getSharedPreferences(ALARM_VOLUME_PREFS, Context.MODE_PRIVATE).edit()
        .putInt("original_volume", originalVolume)
        .putLong("raised_at_ms", nowMs)
        .putBoolean("needs_restore", true)
        .apply()
}

/** 清掉恢复记录（release 正常恢复后调用，防重复恢复）。 */
fun clearAlarmVolumeRestore(context: Context) {
    context.getSharedPreferences(ALARM_VOLUME_PREFS, Context.MODE_PRIVATE).edit()
        .putBoolean("needs_restore", false)
        .apply()
}

/**
 * 音量恢复决策（纯函数，可测 A15）：
 * · needs_restore=true（进程响铃中被杀，没走到 release）→ RESTORE（恢复原音量）；
 * · needs_restore=false 或没记录 → NOOP（正常路径已恢复/没动过音量）；
 * · 提量发生在 24h 以前 → STALE_NOOP（太旧不盲目恢复，避免覆盖用户期间手动改的音量）。
 */
fun restoreAlarmVolumeDecision(
    needsRestore: Boolean,
    raisedAtMs: Long,
    nowMs: Long,
    maxAgeMs: Long = 24 * 60 * 60 * 1000L,
): String = when {
    !needsRestore -> "NOOP"
    nowMs - raisedAtMs > maxAgeMs -> "STALE_NOOP"
    else -> "RESTORE"
}

/** 启动时执行恢复决策（App 启动 / BootReceiver 后都可调，幂等）。 */
fun restoreAlarmVolumeIfNeeded(context: Context, nowMs: Long = System.currentTimeMillis()): String {
    val prefs = context.getSharedPreferences(ALARM_VOLUME_PREFS, Context.MODE_PRIVATE)
    val decision = restoreAlarmVolumeDecision(
        needsRestore = prefs.getBoolean("needs_restore", false),
        raisedAtMs = prefs.getLong("raised_at_ms", 0L),
        nowMs = nowMs,
    )
    if (decision == "RESTORE") {
        val original = prefs.getInt("original_volume", -1)
        if (original >= 0) {
            context.getSystemService(AudioManager::class.java)?.let { audio ->
                runCatching {
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, original, 0)
                    appendAlarmEvent(
                        context,
                        AlarmEvent(
                            kind = "volume_restored",
                            alarmId = "",
                            shouldFireTsMs = prefs.getLong("raised_at_ms", 0L),
                            actualTsMs = nowMs,
                            cause = AlarmEventCause.VOLUME_RESTORED,
                        ),
                    )
                }
            }
        }
        clearAlarmVolumeRestore(context)
    }
    return decision
}
