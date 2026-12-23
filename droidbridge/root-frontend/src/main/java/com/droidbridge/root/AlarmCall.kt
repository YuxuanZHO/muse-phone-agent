package com.droidbridge.root

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * v7.1.5 云端闹钟来电式唤醒（V715-TASK 第 2 项，App 侧）：
 *
 * 链路（只走现有私密频道 messages.jsonl，不建第二套传输）：
 * · 云端 channel_call.py set-alarm → send-json 发 type=alarm 消息，
 *   text 固定格式 `[alarm ts_ms=.. label=..]`；
 * · App 聊天刷新路径（AiChatUi 轮询 LaunchedEffect）扫描未处理过的
 *   alarm 消息 → [parseAlarmText] 解析 → [AlarmScheduler.register] 注册
 *   AlarmManager.setAlarmClock → prefs 记已处理消息 id 防重复；
 * · 到点 AlarmReceiver 发 IMPORTANCE_HIGH 渠道 muse_alarm（setBypassDnd(true)，
 *   需 ACCESS_NOTIFICATION_POLICY 已授予）全屏通知 fullScreenIntent →
 *   启动 AlarmActivity（锁屏可见 setShowWhenLocked/setTurnScreenOn）；
 * · AlarmActivity 循环铃声（USAGE_ALARM）+ 震动波形循环，接听停铃关页，
 *   贪睡停铃 +5 分钟重注册，10 分钟无操作自动停（防响一夜）；
 * · BootReceiver 开机恢复未过期闹钟（过期的直接从存储剔除）。
 *
 * 无网络、无遥测：闹钟只落本机 files/alarms.json，注册也只在本机
 * AlarmManager；解析/贪睡/音频扩展名判定都是纯函数，可单测。
 */

/** 通知渠道 id（与 muse_replies 并存，勿扰绕过只对闹钟渠道开）。 */
const val MUSE_ALARM_CHANNEL_ID = "muse_alarm"

/** 贪睡时长：5 分钟（毫秒）。纯常量，[snoozeTs] 单测钉住。 */
const val ALARM_SNOOZE_MS = 5 * 60 * 1000L

/** 无操作自动停铃时限：10 分钟（毫秒），防止响一夜。 */
const val ALARM_AUTO_STOP_MS = 10 * 60 * 1000L

/** 响铃前把 STREAM_ALARM 拉到的音量档位（最大档的 80%，整数截断）。 */
const val ALARM_VOLUME_RATIO = 0.8f

/** 闹钟存储文件（app 私有 filesDir，root 目录 chown 救不进来也不影响）。 */
fun alarmStoreFile(context: Context): File = File(context.filesDir, "alarms.json")

/** 已处理 alarm 消息 id 的 prefs（防聊天刷新路径重复注册）。 */
private const val ALARM_PROCESSED_PREFS = "alarm_processed"
private const val ALARM_PROCESSED_KEY = "ids"

/** 一条已注册的闹钟（单次触发，响过即从存储剔除）。 */
data class AlarmEntry(
    val id: String,
    val tsMs: Long,
    val label: String,
    val enabled: Boolean = true,
    // v7.1.6 协议扩展字段（旧 json 无这些键时回默认值，向后兼容）：
    val alarmId: String = "", // 逻辑闹钟 id（云端稳定生成；旧格式=消息 id 兜底）
    val revision: Long = 0L, // 旧格式 revision=0：只新建/自然过期
    val action: AlarmAction = AlarmAction.SET,
    val status: String = STATUS_ACTIVE, // active | cancelled（墓碑）
) {
    companion object {
        const val STATUS_ACTIVE = "active"
        const val STATUS_CANCELLED = "cancelled"
    }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("ts_ms", tsMs)
        .put("label", label)
        .put("enabled", enabled)
        .put("alarm_id", alarmId)
        .put("revision", revision)
        .put("action", action.name.lowercase())
        .put("status", status)
}

/**
 * 解析固定格式 `[alarm ts_ms=.. label=..]`（云端 set-alarm 子命令的 text）。
 * ts_ms 缺失/非法返回 null；label 可为空串（页面/副题回退钦定文案）。
 * 纯函数，可单测。
 */
fun parseAlarmText(text: String): Pair<Long, String>? {
    val body = text.trim()
    if (!body.startsWith("[alarm") || !body.endsWith("]")) return null
    val inner = body.removePrefix("[alarm").removeSuffix("]").trim()
    var ts: Long? = null
    var label = ""
    inner.split(Regex("\\s+")).filter { it.isNotBlank() }.forEach { token ->
        val eq = token.indexOf('=')
        if (eq <= 0) return@forEach
        val key = token.substring(0, eq)
        val value = token.substring(eq + 1).trim()
        when (key) {
            "ts_ms" -> ts = value.toLongOrNull()
            "label" -> label = value.trim('"')
        }
    }
    val t = ts ?: return null
    return t to label
}

/** 贪睡时刻：now + 5 分钟。纯函数，可单测。 */
fun snoozeTs(now: Long): Long = now + ALARM_SNOOZE_MS

/** 音频扩展名判定（纯函数，可单测；与 daemon 侧音频副本同一口径）。 */
fun isAudioName(name: String): Boolean {
    // 与 rust Path::extension 同口径：最后一个 '.' 必须在 stem 之后（隐藏文件 ".mp3" 无 stem → None）。
    val idx = name.lastIndexOf('.')
    if (idx <= 0) return false
    val ext = name.substring(idx + 1).lowercase()
    return ext in setOf("mp3", "m4a", "aac", "wav", "ogg", "amr")
}

/** 聊天里 alarm 消息的系统提示行文案（纯函数，可单测）。 */
fun alarmNoticeLine(tsMs: Long, label: String, now: Long = System.currentTimeMillis()): String {
    val base = "闹钟已设置：${android.text.format.DateFormat.format("M月d日 HH:mm", tsMs)}"
    return when {
        label.isNotBlank() -> "$base（$label）"
        tsMs > now -> base
        else -> "闹钟已触发"
    }
}

/** 闹钟存储读取（损坏/缺失返回空表，不崩）。 */
fun loadAlarms(context: Context): List<AlarmEntry> {
    val file = alarmStoreFile(context)
    if (!file.exists()) return emptyList()
    return runCatching {
        val array = JSONArray(file.readText())
        List(array.length()) { i ->
            val o = array.getJSONObject(i)
            AlarmEntry(
                id = o.optString("id"),
                tsMs = o.optLong("ts_ms"),
                label = o.optString("label"),
                enabled = o.optBoolean("enabled", true),
                alarmId = o.optString("alarm_id", o.optString("id")),
                revision = o.optLong("revision", 0L),
                action = if (o.optString("action", "set") == "cancel") AlarmAction.CANCEL else AlarmAction.SET,
                status = o.optString("status", AlarmEntry.STATUS_ACTIVE),
            )
        }.filter { it.id.isNotEmpty() && it.tsMs > 0L }
    }.getOrDefault(emptyList())
}

/** 闹钟存储写入（失败只吞掉，注册侧以内存态兜底）。 */
fun saveAlarms(context: Context, alarms: List<AlarmEntry>) {
    runCatching {
        val array = JSONArray()
        alarms.forEach { array.put(it.toJson()) }
        alarmStoreFile(context).writeText(array.toString())
    }
}

/** upsert + 落盘（同 id 覆盖）。 */
fun upsertAlarm(context: Context, entry: AlarmEntry) {
    val next = loadAlarms(context).filter { it.id != entry.id } + entry
    saveAlarms(context, next)
}

/** 剔除（响过/贪睡替换/开机过期清理共用）。 */
fun removeAlarm(context: Context, id: String) {
    saveAlarms(context, loadAlarms(context).filter { it.id != id })
}

/** 已处理 alarm 消息 id 集合（prefs 字符串集，缺失返回空）。 */
fun processedAlarmIds(context: Context): Set<String> =
    context.getSharedPreferences(ALARM_PROCESSED_PREFS, Context.MODE_PRIVATE)
        .getStringSet(ALARM_PROCESSED_KEY, emptySet())
        .orEmpty()

/** 记一条 alarm 消息已处理（防重复注册，幂等）。 */
fun markAlarmProcessed(context: Context, messageId: String) {
    if (messageId.isEmpty()) return
    val prefs = context.getSharedPreferences(ALARM_PROCESSED_PREFS, Context.MODE_PRIVATE)
    prefs.edit().putStringSet(ALARM_PROCESSED_KEY, processedAlarmIds(context) + messageId).apply()
}

/** muse_alarm 渠道幂等创建：IMPORTANCE_HIGH + setBypassDnd(true)。 */
fun ensureAlarmChannel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    manager.createNotificationChannel(
        NotificationChannel(
            MUSE_ALARM_CHANNEL_ID,
            "Muse 闹钟",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "云端闹钟来电式唤醒（全屏 + 铃声 + 震动）"
            setBypassDnd(true)
        },
    )
}

/**
 * AlarmManager.setAlarmClock 注册（单次）：setAlarmClock 比 setExactAndAllowWhileIdle
 * 更"来电级"（系统栏出闹钟图标，勿扰下也保响铃路径），且 DOZE 模式同样触发。
 * v7.1.6：注册前先按同 requestCode 取消旧 PendingIntent（upsert 路径防新旧并存）。
 */
fun registerAlarmClock(context: Context, entry: AlarmEntry) {
    val manager = context.getSystemService(AlarmManager::class.java) ?: return
    val fire = PendingIntent.getBroadcast(
        context,
        entry.id.hashCode(),
        Intent(context, AlarmReceiver::class.java)
            .setAction(AlarmReceiver.ACTION_FIRE)
            .putExtra(AlarmReceiver.EXTRA_ALARM_ID, entry.id)
            .putExtra(AlarmReceiver.EXTRA_ALARM_LOGICAL_ID, entry.alarmId.ifBlank { entry.id })
            .putExtra(AlarmReceiver.EXTRA_ALARM_TS, entry.tsMs)
            .putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, entry.label),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    // upsert：先取消旧 PendingIntent 再注册新（同 id 高 revision 覆盖时防新旧并存）。
    runCatching { manager.cancel(fire) }
    val show = PendingIntent.getActivity(
        context,
        entry.id.hashCode(),
        Intent(context, AlarmActivity::class.java)
            .putExtra(AlarmReceiver.EXTRA_ALARM_ID, entry.id)
            .putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, entry.label),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val info = AlarmManager.AlarmClockInfo(entry.tsMs, show)
    manager.setAlarmClock(info, fire)
    upsertAlarm(context, entry)
    // v7.1.6 P1-3：注册阶段报告全屏链路完整性（权限缺失不静默，只落事件+低打扰通知）。
    runCatching { reportFullScreenChainAtRegistration(context) }
}

/**
 * 到点发全屏通知（fullScreenIntent → AlarmActivity）。IMPORTANCE_HIGH 渠道
 * + USE_FULL_SCREEN_INTENT（3a 已自授 appops）→ 锁屏上直接翻页。
 * 同时移除存储条目（单次触发，贪睡走重注册）。
 */
fun fireAlarmNotification(context: Context, id: String, tsMs: Long, label: String) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
    ) {
        return
    }
    ensureAlarmChannel(context)
    removeAlarm(context, id)
    val launch = PendingIntent.getActivity(
        context,
        id.hashCode(),
        Intent(context, AlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(AlarmReceiver.EXTRA_ALARM_ID, id)
            .putExtra(AlarmReceiver.EXTRA_ALARM_TS, tsMs)
            .putExtra(AlarmReceiver.EXTRA_ALARM_LABEL, label),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val subtitle = label.ifBlank { "哥哥~，到点了，我陪你起来" }
    val notification = NotificationCompat.Builder(context, MUSE_ALARM_CHANNEL_ID)
        .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
        .setContentTitle("晚晴来电")
        .setContentText(subtitle)
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setFullScreenIntent(launch, true)
        .setAutoCancel(true)
        .setOngoing(true)
        .build()
    context.getSystemService(NotificationManager::class.java)?.notify(id.hashCode(), notification)
}

/** 停铃后取消通知（接听/贪睡/自动停共用）。 */
fun cancelAlarmNotification(context: Context, id: String) {
    context.getSystemService(NotificationManager::class.java)?.cancel(id.hashCode())
}

/** 到点条目从存储取（receiver 只有 id 时用）。 */
fun findAlarm(context: Context, id: String): AlarmEntry? =
    loadAlarms(context).firstOrNull { it.id == id }

/**
 * 到点接收器：发全屏通知 + 直接拉起来电页（fullScreenIntent 在部分 ROM
 * 上不翻屏，双保险）。条目带在 extras 里就不再查存储。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_FIRE) return
        val id = intent.getStringExtra(EXTRA_ALARM_ID) ?: return
        val entry = findAlarm(context, id)
        val logicalId = intent.getStringExtra(EXTRA_ALARM_LOGICAL_ID)
            ?: entry?.alarmId?.ifBlank { id } ?: id
        val tsMs = intent.getLongExtra(EXTRA_ALARM_TS, entry?.tsMs ?: 0L)
        val label = intent.getStringExtra(EXTRA_ALARM_LABEL) ?: entry?.label.orEmpty()
        // v7.1.6 P1-3：响铃事件落盘（alarm-events.jsonl，health/missed 判定依据）。
        appendAlarmEvent(
            context,
            AlarmEvent(
                kind = "fired",
                alarmId = logicalId,
                shouldFireTsMs = tsMs,
                actualTsMs = System.currentTimeMillis(),
                cause = AlarmEventCause.FIRED,
            ),
        )
        fireAlarmNotification(context, id, tsMs, label)
        runCatching {
            context.startActivity(
                Intent(context, AlarmActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(EXTRA_ALARM_ID, id)
                    .putExtra(EXTRA_ALARM_LOGICAL_ID, logicalId)
                    .putExtra(EXTRA_ALARM_TS, tsMs)
                    .putExtra(EXTRA_ALARM_LABEL, label),
            )
        }
    }

    companion object {
        const val ACTION_FIRE = "com.droidbridge.root.ALARM_FIRE"
        const val EXTRA_ALARM_ID = "alarm_id"
        const val EXTRA_ALARM_LOGICAL_ID = "alarm_logical_id"
        const val EXTRA_ALARM_TS = "alarm_ts_ms"
        const val EXTRA_ALARM_LABEL = "alarm_label"
    }
}

/** 开机恢复：BOOT_COMPLETED 后把未过期闹钟重注册（过期的直接剔除）。
 * v7.1.6：恢复后跑期望状态对账（摄入点 3：开机恢复触发，自愈漏注册）。 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val now = System.currentTimeMillis()
        val alarms = loadAlarms(context)
        saveAlarms(context, alarms.filter { it.enabled && it.tsMs > now })
        alarms.filter { it.enabled && it.tsMs > now }.forEach { registerAlarmClock(context, it) }
        runAlarmReconcile(context, now)
        // v7.1.6 P1-3：开机恢复 missed 对账 + A15 音量异常恢复（响铃中被杀后重启）。
        runCatching { reconcileMissedAlarms(context, now) }
        runCatching { restoreAlarmVolumeIfNeeded(context, now) }
    }
}

/** 铃声 + 震动播放器（AlarmActivity 专用，接听/贪睡/超时统一 [release]。） */
class AlarmRinger(private val context: Context) {

    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var alarmStreamVolume = -1

    /** 响铃前把 STREAM_ALARM 拉到 max 的 80%（原值记下，停后恢复）。 */
    fun start() {
        val audio = context.getSystemService(AudioManager::class.java)
        if (audio != null) {
            runCatching {
                alarmStreamVolume = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                // v7.1.6 P1-3 (A15)：原音量持久落盘——响铃中进程被杀也能在下次启动恢复。
                persistAlarmOriginalVolume(context, alarmStreamVolume)
                val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
                audio.setStreamVolume(
                    AudioManager.STREAM_ALARM,
                    (max * ALARM_VOLUME_RATIO).toInt().coerceIn(1, max),
                    0,
                )
            }
        }
        runCatching {
            val uri: Uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            player = MediaPlayer().apply {
                setDataSource(context, uri)
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                isLooping = true
                prepare()
                start()
            }
        }
        runCatching {
            vibrator = context.getSystemService(Vibrator::class.java)
            vibrator?.vibrate(
                VibrationEffect.createWaveform(longArrayOf(0, 600, 900), 0),
            )
        }
    }

    /** 停铃 + 震动取消 + STREAM_ALARM 恢复原值。 */
    fun release() {
        runCatching { player?.stop() }
        player?.release()
        player = null
        vibrator?.cancel()
        vibrator = null
        if (alarmStreamVolume >= 0) {
            context.getSystemService(AudioManager::class.java)?.let { audio ->
                runCatching {
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, alarmStreamVolume, 0)
                }
            }
            // v7.1.6 P1-3 (A15)：正常路径已恢复原音量，清掉持久恢复标记（防启动重复恢复）。
            clearAlarmVolumeRestore(context)
            alarmStreamVolume = -1
        }
    }
}

/**
 * v7.1.5 来电全屏页（V715-DESIGN-PLAN.md 令牌逐字落地）：
 *
 * · 令牌：night-veil #0B1420 底 / flow-blue #1C3A5E 流光层 / frost-mist
 *   #A9C1D9 副题 / moonlight #E8EEF4 标题 / halo-glow #7FA8C9 光晕 /
 *   snooze-ink #6E8499 贪睡文字——6 色命名 hex，全冷调，无暖色；
 * · 一处大胆：头像光晕呼吸（4s 循环，与响铃同相），全页唯一非用户触发
 *   动效；veil 流光极慢（≥20s），不与光晕争注意力；
 * · 无卡片容器、无 eyebrow 标签、无单词变色：标题整行 moonlight，靠
 *   44sp 轻字重立住；圆角只在接听钮一处（白霜玻璃圆钮 72dp）；
 * · 副题 = 闹钟 label，无 label 落钦定文案「哥哥~，到点了，我陪你起来」；
 * · reduced motion：系统动画时长缩放为 0 时光晕静止为恒定晕环；
 * · 锁屏可见 setShowWhenLocked/setTurnScreenOn；10 分钟无操作自动停。
 */
class AlarmActivity : ComponentActivity() {

    private var ringer: AlarmRinger? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        val alarmId = intent.getStringExtra(AlarmReceiver.EXTRA_ALARM_ID) ?: "alarm"
        val logicalId = intent.getStringExtra(AlarmReceiver.EXTRA_ALARM_LOGICAL_ID)
            ?: alarmId
        val label = intent.getStringExtra(AlarmReceiver.EXTRA_ALARM_LABEL).orEmpty()
        val ringer = AlarmRinger(this).also { this.ringer = it }
        ringer.start()
        // v7.1.6 P1-3：接听/贪睡/自动停事件统一落盘（missed 判定依据）。
        // 事件用逻辑 alarm_id（与 fired/missed 对账一致）；通知取消用 entry id。
        fun logEvent(kind: String, cause: String) {
            appendAlarmEvent(
                applicationContext,
                AlarmEvent(
                    kind = kind,
                    alarmId = logicalId,
                    shouldFireTsMs = intent.getLongExtra(AlarmReceiver.EXTRA_ALARM_TS, 0L),
                    actualTsMs = System.currentTimeMillis(),
                    cause = cause,
                ),
            )
        }
        setContent {
            AlarmCallScreen(
                label = label,
                onAnswer = {
                    logEvent("answered", AlarmEventCause.ANSWERED)
                    ringer.release()
                    cancelAlarmNotification(applicationContext, alarmId)
                    finish()
                },
                onSnooze = {
                    logEvent("snoozed", AlarmEventCause.SNOOZED)
                    ringer.release()
                    cancelAlarmNotification(applicationContext, alarmId)
                    registerAlarmClock(
                        applicationContext,
                        AlarmEntry(
                            id = "${alarmId}-snooze-${System.currentTimeMillis()}",
                            tsMs = snoozeTs(System.currentTimeMillis()),
                            label = label,
                        ),
                    )
                    finish()
                },
                onAutoStop = {
                    // 10 分钟无人接听：记 autostopped + missed（后续通知），停铃关页。
                    val shouldFire = intent.getLongExtra(AlarmReceiver.EXTRA_ALARM_TS, 0L)
                    val now = System.currentTimeMillis()
                    logEvent("autostopped", AlarmEventCause.AUTO_STOPPED)
                    recordAutoStoppedAlarm(applicationContext, logicalId, shouldFire, now, label)
                    ringer.release()
                    cancelAlarmNotification(applicationContext, alarmId)
                    finish()
                },
            )
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // 兜底：任何路径退出（含 10 分钟自动停 finish）都停铃。
        ringer?.release()
        ringer = null
    }
}

/** DESIGN-PLAN 第二节色板（6 色，命名 hex）。 */
object AlarmDesign {
    val nightVeil = Color(0xFF0B1420)
    val flowBlue = Color(0xFF1C3A5E)
    val frostMist = Color(0xFFA9C1D9)
    val moonlight = Color(0xFFE8EEF4)
    val haloGlow = Color(0xFF7FA8C9)
    val snoozeInk = Color(0xFF6E8499)

    /** 副题回退文案（哥哥钦定，无 label 时落这行）。 */
    const val DEFAULT_SUBTITLE = "哥哥~，到点了，我陪你起来"
}

/** 光晕呼吸振幅上限（0~1 内的 alpha 系数；reduced motion 时静止取中值）。 */
private const val HALO_BREATH_PERIOD_MS = 4000

/** 系统动画时长缩放为 0 = reduced motion（纯函数，可单测）。 */
fun haloBreathEnabled(animatorDurationScale: Float): Boolean = animatorDurationScale > 0f

@androidx.compose.runtime.Composable
private fun AlarmCallScreen(
    label: String,
    onAnswer: () -> Unit,
    onSnooze: () -> Unit,
    onAutoStop: (() -> Unit)? = null,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // reduced motion：ANIMATOR_DURATION_SCALE==0（含无障碍关动画）时光晕静止。
    val breathEnabled = remember {
        val scale = android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
        haloBreathEnabled(scale)
    }
    val breath = if (breathEnabled) {
        val transition = rememberInfiniteTransition(label = "halo")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.75f,
            animationSpec = infiniteRepeatable(
                animation = tween(HALO_BREATH_PERIOD_MS, easing = EaseInOut),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "halo-alpha",
        ).value
    } else {
        0.55f
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(AlarmDesign.nightVeil),
        contentAlignment = Alignment.Center,
    ) {
        // 极慢 veil 流光：≥20s 的低透明 flow-blue 光斑位移，近乎静止的活底。
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(
                color = AlarmDesign.flowBlue.copy(alpha = 0.10f),
                radius = w * 0.9f,
                center = androidx.compose.ui.geometry.Offset(w * 0.85f, h * 0.08f),
            )
            drawCircle(
                color = AlarmDesign.flowBlue.copy(alpha = 0.06f),
                radius = w * 0.7f,
                center = androidx.compose.ui.geometry.Offset(w * 0.1f, h * 0.85f),
            )
        }
        // 月亮意象：小、偏右上，是氛围不是 logo（光圈霜面 + 偏移切出弦月）。
        Box(Modifier.align(Alignment.TopEnd).padding(top = 64.dp, end = 48.dp)) {
            Canvas(Modifier.size(44.dp)) {
                drawCircle(color = AlarmDesign.moonlight, radius = size.minDimension / 2f)
                drawCircle(
                    color = AlarmDesign.nightVeil,
                    radius = size.minDimension / 2f,
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.34f, size.height * 0.18f),
                )
            }
        }

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Spacer(Modifier.height(48.dp))
            // 头像光晕呼吸：全页唯一大胆处（halo-glow，4s 缓入缓出）。
            Box(contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(148.dp)
                        .alpha(breath)
                        .blur(18.dp)
                        .background(AlarmDesign.haloGlow, CircleShape),
                )
                Box(
                    Modifier.size(96.dp)
                        .clip(CircleShape)
                        .background(AlarmDesign.frostMist.copy(alpha = 0.22f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("M", fontSize = 40.sp, fontWeight = FontWeight.Light, color = AlarmDesign.moonlight)
                }
            }
            Spacer(Modifier.height(40.dp))
            Text(
                "晚晴来电",
                fontSize = 44.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.8.sp,
                color = AlarmDesign.moonlight,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                label.ifBlank { AlarmDesign.DEFAULT_SUBTITLE },
                fontSize = 16.sp,
                lineHeight = 26.sp,
                color = AlarmDesign.frostMist,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            )
            Spacer(Modifier.height(96.dp))
            // 接听：白霜玻璃圆钮（全页唯一圆角元素，72dp ≥ 48dp 触达）。
            Box(
                Modifier.size(72.dp)
                    .clip(CircleShape)
                    .background(AlarmDesign.moonlight.copy(alpha = 0.92f), CircleShape)
                    .clickableNoIndication { onAnswer() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "接听",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = AlarmDesign.nightVeil,
                )
            }
            Spacer(Modifier.height(28.dp))
            // 贪睡：纯文字钮，无容器无边框（可点区扩至 48dp 高）。
            Text(
                "再睡5分钟",
                fontSize = 15.sp,
                color = AlarmDesign.snoozeInk,
                modifier = Modifier
                    .clickableNoIndication { onSnooze() }
                    .padding(horizontal = 24.dp, vertical = 14.dp),
            )
        }

        // 10 分钟无操作自动停（防响一夜）：到点直接走接听路径停铃关页。
        LaunchedEffect(Unit) {
            delay(ALARM_AUTO_STOP_MS)
            if (onAutoStop != null) onAutoStop() else onAnswer()
        }
    }
}

/** 无涟漪整面可点（不加入场序列、不加涟漪以外的点击装饰——DESIGN-PLAN 动效原则 5）。 */
private fun Modifier.clickableNoIndication(onClick: () -> Unit): Modifier = this.clickable(
    interactionSource = MutableInteractionSource(),
    indication = null,
    onClick = onClick,
)

/**
 * 来电页纯 UI 入口（截图门/预览用，不启动铃声不注册闹钟）：
 * [AlarmCallScreen] 同一套视觉（DESIGN-PLAN 令牌），只是关掉 10 分钟
 * 自动停倒计时，并允许直接传 label；浅色模式只是走主题外壳，页面本身
 * 固定 night-veil 深底（来电页设计即深底，不做浅色变体——光晕/月亮意象
 * 在深底上才成立）。
 */
@androidx.compose.runtime.Composable
fun AlarmCallScreenPreview(label: String = "") {
    MuseThemeProvider(ThemeSettings(LocalContext.current)) {
        AlarmCallScreen(label = label, onAnswer = {}, onSnooze = {})
    }
}
