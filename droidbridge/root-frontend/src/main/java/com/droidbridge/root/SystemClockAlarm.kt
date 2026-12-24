package com.droidbridge.root

import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import java.util.Calendar
import java.util.TimeZone

/**
 * v7.1.7 系统时钟闹钟模式（用户决定：咱 App 只负责添加，系统时钟负责响）。
 *
 * 红灯（清月验收 S1–S12，偏差单独标注，不许藏）：标准 AlarmClock 接口
 * 没有稳定 ID、没有可靠创建回执；取消/改时只能按标签查找（本文件用
 * 标签内嵌短 id 降低误删），同时间多闹钟、用户手动改过、厂商时钟行为
 * 不一致时仍可能失败。来电闹钟因此先降为可选模式不删除，系统时钟
 * 路线真机逐项证明能替代（S1–S12）后再谈删除。双保险不做：防双响
 * 说不清，只保留二选一，同一 alarm_id 只有一个权威执行者（S10）。
 */
enum class AlarmMode { SYSTEM_CLOCK, CALL }

private const val ALARM_MODE_PREFS = "alarm_mode_prefs"
private const val KEY_ALARM_MODE = "alarm_mode"

fun loadAlarmMode(context: Context): AlarmMode {
    val raw = context.getSharedPreferences(ALARM_MODE_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_ALARM_MODE, null)
    return runCatching { AlarmMode.valueOf(raw ?: "") }.getOrDefault(AlarmMode.SYSTEM_CLOCK)
}

fun saveAlarmMode(context: Context, mode: AlarmMode) {
    context.getSharedPreferences(ALARM_MODE_PREFS, Context.MODE_PRIVATE)
        .edit().putString(KEY_ALARM_MODE, mode.name).apply()
}

/** 标签内嵌短 id（纯函数可测）：取消时按标签查找，降低误删用户手动闹钟（S3/S4）。 */
fun systemClockLabel(alarmId: String, label: String): String {
    val short = alarmId.filter { it.isLetterOrDigit() }.takeLast(6).ifEmpty { "muse" }
    val base = label.ifBlank { "Muse 闹钟" }
    return "$base [muse:$short]"
}

/** 目标时刻的时/分（纯函数可测），按指定时区换算。 */
fun alarmHourMinute(tsMs: Long, tzId: String = TimeZone.getDefault().id): Pair<Int, Int> {
    val cal = Calendar.getInstance(TimeZone.getTimeZone(tzId)).apply { timeInMillis = tsMs }
    return cal.get(Calendar.HOUR_OF_DAY) to cal.get(Calendar.MINUTE)
}

/** 已知厂商时钟包名（小米/一加/ColorOS），探测到才 setPackage，否则走标准 intent。 */
val KNOWN_CLOCK_PACKAGES = listOf(
    "com.android.deskclock",
    "com.oneplus.deskclock",
    "com.coloros.alarmclock",
)

fun detectClockPackage(context: Context): String? =
    KNOWN_CLOCK_PACKAGES.firstOrNull { pkg ->
        runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
    }

/**
 * 添加系统时钟闹钟。成功仅代表 intent 已发出（无回执，S1 偏差），
 * 失败（无时钟 App/被禁用/异常）返回 failure，调用方必须 NACK 不假装（S6）。
 */
fun addSystemClockAlarm(context: Context, entry: AlarmEntry): Result<Unit> = runCatching {
    val (hour, minute) = alarmHourMinute(entry.tsMs)
    val intent = Intent(AlarmClock.ACTION_SET_ALARM)
        .putExtra(AlarmClock.EXTRA_HOUR, hour)
        .putExtra(AlarmClock.EXTRA_MINUTES, minute)
        .putExtra(AlarmClock.EXTRA_MESSAGE, systemClockLabel(entry.alarmId, entry.label))
        .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        .putExtra(AlarmClock.EXTRA_VIBRATE, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    detectClockPackage(context)?.let { intent.setPackage(it) }
    context.startActivity(intent)
}

/** 取消系统时钟闹钟：按标签查找 dismiss，幂等（不存在不报错，S4）。 */
fun cancelSystemClockAlarm(context: Context, entry: AlarmEntry): Result<Unit> = runCatching {
    val intent = Intent(AlarmClock.ACTION_DISMISS_ALARM)
        .putExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE, AlarmClock.ALARM_SEARCH_MODE_LABEL)
        .putExtra(AlarmClock.EXTRA_MESSAGE, systemClockLabel(entry.alarmId, entry.label))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    detectClockPackage(context)?.let { intent.setPackage(it) }
    context.startActivity(intent)
}
