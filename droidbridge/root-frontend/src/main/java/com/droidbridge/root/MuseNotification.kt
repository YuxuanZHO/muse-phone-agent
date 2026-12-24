package com.droidbridge.root

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.net.Uri
import androidx.core.graphics.drawable.IconCompat
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput

/**
 * v7.1 通知快捷回复 + Muse 气泡（微信同款：Muse 回消息弹通知，用户可点
 * 通知栏快捷回复，或把会话升级为悬浮气泡继续聊）。
 *
 * 链路（只走现有私密频道发送链路，不建第二套）：
 * · ChatUiState.pollOnce 轮询到 Muse 新消息 → MuseNotifier.notifyReply()；
 * · 通知动作 RemoteInput → MuseReplyReceiver → PrivateChannelStore.appendMessage
 *   （mode 沿用当前模式落盘，云端轮询脚本读同一 messages.jsonl）→ 更新通知。
 *
 * 实现思路参考 GitHub Mezoinnit/Android-Bubbles 的 Bubbles + Direct Reply
 * 组合（NotificationCompat.MessagingStyle + RemoteInput + BubbleMetadata），
 * 只学逻辑，未复制仓库代码。
 *
 * 无网络、无遥测：通知只在弹窗/气泡里展示消息预览，回复内容落本机
 * chat/messages*.jsonl，交给既有隧道链路。
 */

/** 通知渠道（v7.1 起，旧 "private_channel" 渠道保留不删，避免升级后旧通知失效）。 */
const val MUSE_REPLY_CHANNEL_ID = "muse_replies"

/** 通知与气泡 contentIntent 的跳转标记（复用既有 MainActivity 消费逻辑）。 */
const val MUSE_REPLY_OPEN_EXTRA = EXTRA_OPEN_PRIVATE_CHANNEL

/** RemoteInput 结果 key：MuseReplyReceiver 从 intent extras 里取用户输入。 */
const val KEY_QUICK_REPLY_TEXT = "muse_quick_reply_text"

/** 快捷回复通知的文案上限（通知/气泡里的消息预览截断，可单测）。 */
const val MUSE_REPLY_PREVIEW_MAX = 80

/** v7.1 开关组合判定（纯函数，可单测）：应用开关关 = 一律不弹带回复动作的通知；
 *  开 = 弹（系统侧 POST_NOTIFICATIONS 与「气泡」权限由系统另行裁决）。 */
fun notifyShortReplyAllowed(notifyShortReplies: Boolean): Boolean = notifyShortReplies

/** 通知是否挂气泡（纯函数，可单测）：气泡动作建立在快捷回复通知之上——
 *  快捷回复关了，气泡也没有可回话的面，两者一起关。 */
fun museBubbleEnabled(notifyShortReplies: Boolean, museBubbles: Boolean): Boolean =
    notifyShortReplies && museBubbles

/** 消息预览截断（纯函数，可单测）：通知/气泡不展示长文，超出截断加省略号。 */
fun replyPreview(text: String, max: Int = MUSE_REPLY_PREVIEW_MAX): String {
    val t = text.replace("\n", " ").trim()
    if (t.length <= max) return t
    return t.take(max) + "…"
}

/** PendingIntent requestCode（纯函数，可单测）：跨会话不互相顶掉
 *  （FLAG_UPDATE_CURRENT 按 requestCode 区分），主会话与每个子会话各一枚。 */
fun pendingIntentRequestCode(sessionId: String): Int {
    var h = 0x7f000000
    sessionId.forEach { h = h * 31 + it.code }
    return h and 0x0FFFFFFF
}

/** 22:9 气泡图标比例（Android 文档要求，纯函数，可单测）：气泡图必须比接近
 *  方形，否则系统会自动 letterbox。 */
const val MUSE_BUBBLE_ASPECT_WIDTH = 88
const val MUSE_BUBBLE_ASPECT_HEIGHT = 36

/** 气泡位图（程序化绘制，无资源依赖）：圆角底 + 「M」字标，22:9 比例。
 *  折衷：不用 adaptive-icon XML（依赖 res 文件管理），Canvas 位图一样满足
 *  BubbleMetadata 的图标要求（经 IconCompat），且尺寸可控（单测钉住比例）。 */
internal fun museBubbleBitmap(): android.graphics.Bitmap {
    val w = MUSE_BUBBLE_ASPECT_WIDTH
    val h = MUSE_BUBBLE_ASPECT_HEIGHT
    val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(0x5B, 0x8D, 0xF5) }
    canvas.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), h / 2f, h / 2f, paint)
    paint.color = Color.WHITE
    paint.textSize = h * 0.62f
    paint.textAlign = Paint.Align.CENTER
    val fm = paint.fontMetrics
    val baseline = h / 2f - (fm.ascent + fm.descent) / 2f
    canvas.drawText("M", w / 2f, baseline, paint)
    return bitmap
}

/**
 * Muse 通知门面：建渠道、发带快捷回复/气泡的通知、更新、取消。
 * 开关读 ThemeSettings（调用方传入，避免在这里挂全局单例）。
 */
object MuseNotifier {

    /** 渠道幂等创建（每次发通知前调，系统对已存在渠道按 id 复用）。 */
    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        manager.createNotificationChannel(
            NotificationChannel(
                MUSE_REPLY_CHANNEL_ID,
                "Muse 回复",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = "Muse 新消息通知（可直接回复或以气泡打开）" },
        )
    }

    /** POST_NOTIFICATIONS 是否已授予（T+ 运行时权限；未授予时发通知是空操作）。 */
    fun notificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else true

    /**
     * Muse 回消息 → 弹通知（MessagingStyle + 快捷回复 + 可选气泡）。
     * @param sessionId 消息所属会话（通知要能回到该会话的文件与 UI）
     * @param senderLabel 气泡/通知里的发送者名（"Muse" / "接待员"）
     * @param preview 消息预览（已由调用方 [replyPreview] 截断）
     * @param allowActions 快捷回复开关（[notifyShortReplyAllowed]）
     * @param bubble 气泡开关（[museBubbleEnabled]）
     */
    fun notifyReply(
        context: Context,
        sessionId: String,
        senderLabel: String,
        preview: String,
        allowActions: Boolean,
        bubble: Boolean,
    ) {
        if (!notificationsGranted(context)) return
        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return

        // 点击直达 Muse 会话（复用 MainActivity 的 openPrivateChannelRequested 消费逻辑）。
        val openIntent = Intent(context, MainActivity::class.java)
            .putExtra(MUSE_REPLY_OPEN_EXTRA, true)
            .setData(Uri.parse("muse://session/$sessionId"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val contentIntent = PendingIntent.getActivity(
            context, pendingIntentRequestCode(sessionId), openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val style = NotificationCompat.MessagingStyle("你").addMessage(
            NotificationCompat.MessagingStyle.Message(preview, System.currentTimeMillis(), senderLabel),
        )

        val builder = NotificationCompat.Builder(context, MUSE_REPLY_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle(senderLabel)
            .setContentText(preview)
            .setStyle(style)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setShowWhen(true)

        if (allowActions) {
            // 通知栏快捷回复：RemoteInput 把用户输入交给 MuseReplyReceiver。
            val remoteInput = RemoteInput.Builder(KEY_QUICK_REPLY_TEXT)
                .setLabel("回复 Muse")
                .build()
            val replyIntent = Intent(context, MuseReplyReceiver::class.java)
                .setAction(MuseReplyReceiver.ACTION_REPLY)
                .putExtra(MuseReplyReceiver.EXTRA_SESSION_ID, sessionId)
            val replyPending = PendingIntent.getBroadcast(
                context,
                pendingIntentRequestCode("reply:$sessionId"),
                replyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, // RemoteInput 需要 mutable
            )
            builder.addAction(
                NotificationCompat.Action.Builder(0, "快捷回复", replyPending)
                    .addRemoteInput(remoteInput)
                    .setAllowGeneratedReplies(false)
                    .build(),
            )
        }

        if (bubble && allowActions && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // 气泡：点通知的气泡入口展开为小窗（内嵌同一会话目标），可继续聊。
            val bubbleIntent = PendingIntent.getActivity(
                context,
                pendingIntentRequestCode("bubble:$sessionId"),
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.setBubbleMetadata(
                NotificationCompat.BubbleMetadata.Builder(bubbleIntent, IconCompat.createWithBitmap(museBubbleBitmap()))
                    .setDesiredHeight(480)
                    .build(),
            )
        }

        runCatching { manager.notify(pendingIntentRequestCode(sessionId), builder.build()) }
    }

    /** MuseReplyReceiver 处理完回复后调：把「已发送」态写回通知
     *  （MessagingStyle 增加一条自己的消息，用户在通知上看到刚发的内容）。 */
    fun updateAfterReply(context: Context, sessionId: String, sent: String, allowActions: Boolean, bubble: Boolean) {
        if (!notificationsGranted(context)) return
        ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val style = NotificationCompat.MessagingStyle("你")
            .addMessage(NotificationCompat.MessagingStyle.Message(sent, System.currentTimeMillis(), "你"))
        val builder = NotificationCompat.Builder(context, MUSE_REPLY_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("你")
            .setContentText(sent)
            .setStyle(style)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    pendingIntentRequestCode(sessionId),
                    Intent(context, MainActivity::class.java)
                        .putExtra(MUSE_REPLY_OPEN_EXTRA, true)
                        .setData(Uri.parse("muse://session/$sessionId"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        // 回复后的通知不再重复给一个输入框（用户点开 App 继续聊，或等下一条 Muse 消息）。
        runCatching { manager.notify(pendingIntentRequestCode(sessionId), builder.build()) }
    }

    /** 全部 Muse 会话通知取消（清空会话 / 用户手动关闭）。 */
    fun cancel(context: Context, sessionId: String) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(pendingIntentRequestCode(sessionId)) }
    }
}

/**
 * 快捷回复接收器：RemoteInput 文本 → 落盘 user 消息（现有私密频道发送链路，
 * PrivateChannelStore.appendMessage，mode=当前模式写进消息行）→ 更新通知。
 * manifest 里静态注册（exported=false，只接受本 App 的 PendingIntent）。
 */
@SuppressLint("RestrictedApi")
class MuseReplyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REPLY) return
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID) ?: MAIN_SESSION_ID
        val text = RemoteInput.getResultsFromIntent(intent)
            ?.getCharSequence(KEY_QUICK_REPLY_TEXT)?.toString()?.trim()
            ?: return
        if (text.isEmpty()) return

        // 落盘（现有链路）：mode 取当前模式（与 ChatUiState.sendUserText 同语义）。
        val message = ChatMessage(
            id = java.util.UUID.randomUUID().toString(),
            from = "user",
            type = "text",
            text = text,
            file = null,
            size = 0,
            ts = System.currentTimeMillis(),
            mode = loadChatMode(context).wire,
            status = MessageStatus.SENDING,
        )
        runCatching {
            appendMessage(context, message, sessionMessagesFile(context, sessionId))
        }
        // 通知更新（同一 requestCode，MessagingStyle 加一条"你"刚发的内容）；
        // 不在 BroadcastReceiver 里启 coroutine，走同步写盘（jsonl 追加是毫秒级）。
        val sent = message
        MuseNotifier.updateAfterReply(
            context, sessionId, sent.text,
            allowActions = false, bubble = false,
        )
        // 聊天页落盘轮询（0.5s）会拾取这条新消息并渲染；轮询循环在
        // LaunchedEffect(uiState.messages) 里挂了 notifyReply 判定门，
        // 不会因这条 user 消息重复弹通知（filter 只看 muse/receptionist）。
    }

    companion object {
        const val ACTION_REPLY = "com.droidbridge.root.ACTION_MUSE_QUICK_REPLY"
        const val EXTRA_SESSION_ID = "muse_quick_reply_session"
    }
}
