package com.droidbridge.root

/**
 * v7.1.7 S10 模式切换回滚结果（纯逻辑，可单测）。
 *
 * · [success]：全部 alarm_id 都完成旧模式取消 + 新模式注册；
 * · [activeMode]：切换后的权威模式；失败时保持 oldMode；
 * · [rolledBack]：本次切换失败后是否触发了回滚（失败即 true，即使首个就失败、没有已切换项）；
 * · [failedAlarmIds]：导致失败的 alarm_id（失败即止，只含当前失败项）。
 */
data class AlarmModeSwitchResult(
    val success: Boolean,
    val activeMode: AlarmMode,
    val rolledBack: Boolean,
    val failedAlarmIds: List<String>,
)

/**
 * v7.1.7 S10：系统时钟 / 来电闹钟模式切换 + 失败回滚。
 *
 * 同一 alarm_id 只有一个权威执行者，绝不允许双保险（防双响）：
 * 同一个 alarm_id 在任意时刻只能由 oldMode 或 newMode 其中一个执行，
 * 因此必须先 cancelOld 成功、再 registerNew；cancelOld 失败时不继续
 * registerNew（否则新旧两个权威同时存在会双响），按失败回滚已切换项。
 *
 * 同模式直接 success，不调用任何回调。
 *
 * 逐个 alarm_id 处理：
 * 1. cancelOld(id)：取消旧模式下的执行者；
 * 2. registerNew(id)：注册新模式下的执行者；
 * 3. 任一步失败：对已切换成功的 id 逐个执行 rollbackOld(id)，
 *    activeMode 保持 oldMode，rolledBack=true，failedAlarmIds 含失败 id。
 *
 * [rollbackOld] 由调用方实现完整回滚语义：必须"先取消新模式注册、再恢复
 * 旧模式注册"（或保证新模式不再执行），保证回滚后该 alarm_id 仍然只有
 * 一个权威执行者、不会因回滚产生双响；返回值不参与结果汇总。
 *
 * 全部成功：activeMode=newMode，rolledBack=false，failedAlarmIds 为空。
 */
fun switchAlarmMode(
    oldMode: AlarmMode,
    newMode: AlarmMode,
    alarmIds: List<String>,
    cancelOld: (String) -> Boolean,
    registerNew: (String) -> Boolean,
    rollbackOld: (String) -> Boolean,
): AlarmModeSwitchResult {
    if (oldMode == newMode) {
        return AlarmModeSwitchResult(
            success = true,
            activeMode = oldMode,
            rolledBack = false,
            failedAlarmIds = emptyList(),
        )
    }
    val switched = mutableListOf<String>()
    for (id in alarmIds) {
        if (!cancelOld(id)) {
            switched.forEach { rollbackOld(it) }
            return AlarmModeSwitchResult(
                success = false,
                activeMode = oldMode,
                rolledBack = true,
                failedAlarmIds = listOf(id),
            )
        }
        if (!registerNew(id)) {
            // 当前 id 旧模式已取消：必须一并回滚，否则两边都没有（S10）。
            rollbackOld(id)
            switched.forEach { rollbackOld(it) }
            return AlarmModeSwitchResult(
                success = false,
                activeMode = oldMode,
                rolledBack = true,
                failedAlarmIds = listOf(id),
            )
        }
        switched.add(id)
    }
    return AlarmModeSwitchResult(
        success = true,
        activeMode = newMode,
        rolledBack = false,
        failedAlarmIds = emptyList(),
    )
}

/** S10 执行层：对存量 active 闹钟逐个切换，成功才落盘新模式，失败回滚旧模式。 */
fun performAlarmModeSwitch(
    context: android.content.Context,
    newMode: AlarmMode,
    nowMs: Long = System.currentTimeMillis(),
): AlarmModeSwitchResult {
    val oldMode = loadAlarmMode(context)
    val entries = loadAlarms(context)
        .filter { it.status == AlarmEntry.STATUS_ACTIVE && it.enabled && it.tsMs > nowMs }
        .associateBy { it.alarmId }
    fun cancel(mode: AlarmMode, entry: AlarmEntry): Boolean = when (mode) {
        AlarmMode.SYSTEM_CLOCK -> cancelSystemClockAlarm(context, entry).isSuccess
        AlarmMode.CALL -> runCatching {
            val manager = context.getSystemService(android.app.AlarmManager::class.java)
            val fire = android.app.PendingIntent.getBroadcast(
                context, entry.id.hashCode(),
                android.content.Intent(context, AlarmReceiver::class.java)
                    .setAction(AlarmReceiver.ACTION_FIRE),
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or
                    android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            manager?.cancel(fire); cancelAlarmNotification(context, entry.id)
        }.isSuccess
    }
    fun register(mode: AlarmMode, entry: AlarmEntry): Boolean = when (mode) {
        AlarmMode.SYSTEM_CLOCK -> addSystemClockAlarm(context, entry).isSuccess
        AlarmMode.CALL -> runCatching { registerAlarmClock(context, entry) }.isSuccess
    }
    val result = switchAlarmMode(
        oldMode, newMode, entries.keys.toList(),
        cancelOld = { id -> entries[id]?.let { cancel(oldMode, it) } ?: true },
        registerNew = { id -> entries[id]?.let { register(newMode, it) } ?: false },
        rollbackOld = { id ->
            entries[id]?.let { entry ->
                cancel(newMode, entry); register(oldMode, entry)
            } ?: false
        },
    )
    if (result.success) saveAlarmMode(context, newMode)
    return result
}
