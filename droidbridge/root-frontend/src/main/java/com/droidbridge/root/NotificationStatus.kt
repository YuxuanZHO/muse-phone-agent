package com.droidbridge.root

import android.app.NotificationManager
import android.content.Context

/** N8：读本机通知权限与回复渠道状态，App 内明确提示，不假装已发出。 */
fun currentNotificationStatus(context: Context): NotificationStatus {
    val manager = context.getSystemService(NotificationManager::class.java)
        ?: return NotificationStatus.CHANNEL_OFF
    val importance = manager.getNotificationChannel(MUSE_REPLY_CHANNEL_ID)?.importance
    return notificationStatus(manager.areNotificationsEnabled(), importance)
}

enum class NotificationStatus {
    OK,
    PERMISSION_OFF,
    CHANNEL_OFF,
}

/**
 * 根据通知权限与目标渠道重要度推断通知可用状态：
 * - 权限关闭优先返回 PERMISSION_OFF；
 * - 渠道不存在（null）或重要度为 0（IMPORTANCE_NONE）返回 CHANNEL_OFF；
 * - 其余情况返回 OK。
 */
fun notificationStatus(
    notificationsEnabled: Boolean,
    channelImportance: Int?,
): NotificationStatus = when {
    !notificationsEnabled -> NotificationStatus.PERMISSION_OFF
    channelImportance == null || channelImportance == 0 -> NotificationStatus.CHANNEL_OFF
    else -> NotificationStatus.OK
}

/** 返回对应通知状态的中文提示。 */
fun notificationStatusHint(status: NotificationStatus): String = when (status) {
    NotificationStatus.OK -> "通知正常，可正常接收提醒"
    NotificationStatus.PERMISSION_OFF -> "通知权限已关闭，请到系统设置中开启"
    NotificationStatus.CHANNEL_OFF -> "通知渠道未开启，请到系统设置中开启该渠道"
}
