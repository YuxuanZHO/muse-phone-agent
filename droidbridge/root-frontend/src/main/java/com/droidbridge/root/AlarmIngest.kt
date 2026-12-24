package com.droidbridge.root

import android.app.AlarmManager
import android.content.Context
import org.json.JSONObject

/**
 * v7.1.6 P0 闹钟摄入/对账（非 UI 入口）：
 *
 * 三个触发（聊天页刷新保留为额外触发，不再是唯一触发）：
 * 1. AiChatUi 聊天刷新（保留）；
 * 2. RootUi 启动 LaunchedEffect（App 启动）；
 * 3. BootReceiver 开机恢复后。
 *
 * 摄入从 messages.jsonl 扫未处理 type=alarm 行 → parseAlarmV716 →
 * revision 仲裁 → register/cancel/隔离/NACK；不再「解析失败标记已处理静默吞」。
 * 对账 = alarms.json 期望（active 未过期）vs 本进程已注册集合 → 补注册漏的。
 */
object AlarmIngest {

    /** 本进程内已注册进 AlarmManager 的闹钟条目 id（对账基线；跨进程由开机恢复兜底）。 */
    val systemRegisteredIds = mutableSetOf<String>()

    /** 记一条 alarm 消息本轮摄入失败（临时错误，待退避重试）：messageId → 下次可试时刻。 */
    val retryAtByMessageId = mutableMapOf<String, Long>()
}

/**
 * 期望状态对账动作（纯逻辑可测）：desired = alarms.json 里 active 且未过期的期望条目，
 * systemIds = 系统侧已注册（本进程记录 + 开机恢复重注册的）。返回逐条动作。
 */
fun reconcileAlarmActions(
    desired: List<AlarmEntry>,
    systemIds: Set<String>,
    nowMs: Long,
): List<Pair<String, AlarmArbitration>> =
    desired.filter { it.status == AlarmEntry.STATUS_ACTIVE && it.enabled && it.tsMs > nowMs }
        .map { entry ->
            entry.id to if (entry.id in systemIds) {
                AlarmArbitration.IGNORE_LOWER // 已注册，无需动作
            } else {
                AlarmArbitration.REGISTER_NEW // 漏注册，自愈
            }
        }

/**
 * 执行对账：漏注册的补 registerAlarmClock（自愈），过期/取消的从系统集合剔除。
 * 幂等，可重复触发。返回补注册条数。
 */
fun runAlarmReconcile(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
    val desired = loadAlarms(context)
    val toRegister = reconcileAlarmActions(desired, AlarmIngest.systemRegisteredIds, nowMs)
        .filter { it.second == AlarmArbitration.REGISTER_NEW }
    toRegister.forEach { (id, _) ->
        loadAlarms(context).firstOrNull { it.id == id }?.let { entry ->
            if (loadAlarmMode(context) == AlarmMode.SYSTEM_CLOCK) {
                addSystemClockAlarm(context, entry)
            } else {
                runCatching { registerAlarmClock(context, entry) }
            }
            AlarmIngest.systemRegisteredIds.add(entry.id)
        }
    }
    return toRegister.size
}

/**
 * 摄入主入口：扫 messages 里未处理的 type=alarm 行，走协议解析/仲裁/隔离/NACK。
 * 返回本次新注册条数。幂等（processedAlarmIds + 墓碑 + revision 仲裁防重放）。
 */
fun ingestAlarmMessages(context: Context, messages: List<ChatMessage>, nowMs: Long = System.currentTimeMillis()): Int {
    val processed = processedAlarmIds(context)
    var registered = 0
    messages.filter { it.type == "alarm" && it.id !in processed }.forEach { message ->
        // 临时错误退避重试：未到重试时刻先跳过（不标记 processed，不静默消失）。
        val retryAt = AlarmIngest.retryAtByMessageId[message.id]
        if (retryAt != null && nowMs < retryAt) return@forEach
        val parsed = parseAlarmV716(message.text)
        val failure = parsed.exceptionOrNull() as? AlarmParseFailure
        if (failure != null) {
            // 永久格式错误：隔离区 + NACK。A10：不响错、不消失、能定位。
            quarantineAlarm(context, message.id, message.text, failure.errorCode, nowMs)
            enqueueAlarmNack(
                context = context,
                messageId = message.id,
                alarmId = null,
                revision = 0L,
                errorCode = failure.errorCode,
                retryable = false,
                nowMs = nowMs,
            )
            markAlarmProcessed(context, message.id) // 隔离+NACK 落盘后才算处理完
            AlarmIngest.retryAtByMessageId.remove(message.id)
            return@forEach
        }
        val alarm = parsed.getOrNull() ?: return@forEach
        if (handleParsedAlarm(context, message, alarm, nowMs)) registered++
        markAlarmProcessed(context, message.id)
        AlarmIngest.retryAtByMessageId.remove(message.id)
    }
    if (registered > 0) drainAlarmOutbox(context)
    return registered
}

/**
 * 单条解析结果落地（仲裁 + 注册/取消 + ACK）：返回 true=新注册/更新。
 * 存储路径失败（临时错误）时入重试表、返回 false，不标记 processed。
 */
fun handleParsedAlarm(context: Context, message: ChatMessage, alarm: ParsedAlarm, nowMs: Long): Boolean {
    val alarmId = alarm.alarmId ?: message.id // 旧格式无 alarm_id：消息 id 兜底
    val revision = alarm.revision // 旧格式 = 0
    val existing = loadAlarms(context).filter { it.alarmId == alarmId }
        .maxByOrNull { it.revision }
    val decision = arbitrateAlarm(existing, revision, alarm.action)
    return when (decision) {
        AlarmArbitration.REGISTER_NEW, AlarmArbitration.UPSERT -> {
            val entry = AlarmEntry(
                id = message.id,
                tsMs = alarm.tsMs ?: 0L,
                label = alarm.label,
                alarmId = alarmId,
                revision = revision,
                action = AlarmAction.SET,
                status = AlarmEntry.STATUS_ACTIVE,
            )
            val ok = runCatching {
                // upsert：同 alarm_id 高 revision 覆盖——先清掉旧条目（cancel 由
                // registerAlarmClock 内部对同 requestCode 的 PendingIntent 兜底），
                // 再注册新，防新旧并存。cancelled 墓碑不会走到这（仲裁已拦截）。
                saveAlarms(
                    context,
                    loadAlarms(context).filter { it.alarmId != alarmId } + entry,
                )
                if (loadAlarmMode(context) == AlarmMode.SYSTEM_CLOCK) {
                    // 系统时钟模式：添加失败抛错走下方重试/NACK，不假装（S6）
                    addSystemClockAlarm(context, entry).getOrThrow()
                } else {
                    registerAlarmClock(context, entry)
                }
                AlarmIngest.systemRegisteredIds.add(entry.id)
                AlarmIngest.systemRegisteredIds.removeAll(
                    loadAlarms(context).filter { it.alarmId == alarmId && it.id != entry.id }.map { it.id },
                )
            }.isSuccess
            if (!ok) {
                // 临时错误（存储 IO）：退避重试，不标记 processed。
                val attempt = AlarmIngest.retryAtByMessageId[message.id]?.let { 1 } ?: 0
                AlarmIngest.retryAtByMessageId[message.id] = nowMs + alarmRetryDelayMs(attempt)
                return false
            }
            enqueueAlarmAck(context, alarmId, revision, entry.tsMs, nowMs)
            true
        }
        AlarmArbitration.CANCEL_TOMBSTONE -> {
            // cancel：先取消旧 PendingIntent，再落墓碑（防重放复活）。
            val ok = runCatching {
                val manager = context.getSystemService(AlarmManager::class.java)
                existing?.let { old ->
                    val fire = android.app.PendingIntent.getBroadcast(
                        context,
                        old.id.hashCode(),
                        android.content.Intent(context, AlarmReceiver::class.java)
                            .setAction(AlarmReceiver.ACTION_FIRE),
                        android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
                    )
                    manager?.cancel(fire)
                    if (loadAlarmMode(context) == AlarmMode.SYSTEM_CLOCK) {
                        cancelSystemClockAlarm(context, old)
                    }
                    cancelAlarmNotification(context, old.id)
                    AlarmIngest.systemRegisteredIds.remove(old.id)
                }
                if (existing != null) {
                    saveAlarms(
                        context,
                        loadAlarms(context).filter { it.alarmId != alarmId } + existing.copy(
                            status = AlarmEntry.STATUS_CANCELLED,
                            revision = revision,
                        ),
                    )
                }
            }.isSuccess
            if (ok) drainAlarmOutbox(context)
            false
        }
        AlarmArbitration.IGNORE_LOWER, AlarmArbitration.IGNORE_CANCELLED -> false
    }
}
