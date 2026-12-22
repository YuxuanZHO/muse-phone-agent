package com.droidbridge.root

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONObject
import java.io.File

/**
 * 私密频道最小版：聊天 + 文件 + 指纹锁。
 *
 * 存储：App 私有目录 files/chat/messages.jsonl（每行一条 JSON）+ files/chat/files/。
 * Muse 经现有隧道 MCP 的 root command/filesystem 通道读写同一文件
 * （/data/data/com.droidbridge.root/files/chat/messages.jsonl），
 * 回复时追加 from="muse" 的行；文件回复把文件放进 files/ 并追加 file 消息。
 * 无第三方服务器、无遥测；传输走 tsnet WireGuard 隧道。
 *
 * 指纹锁会话模型：解锁后只要屏幕未熄灭就不重复验证；熄屏（SCREEN_OFF）即重新锁定。
 */
object PrivateChannelSession {
    @Volatile var unlocked: Boolean = true
    /** 通知点击待跳转私密频道（MainActivity 写入，导航层消费一次）。 */
    var openPrivateChannelRequested: Boolean by mutableStateOf(false)
}

const val EXTRA_OPEN_PRIVATE_CHANNEL = "open_private_channel"

/**
 * 双模式（2026-12-10 用户确认）：接待员 = 免费池模型独立执行简单任务，
 * 复杂/干活自动 [转Muse]；直通 Muse = 跳过接待员，消息直接唤醒 Muse。
 * 模式随每条用户消息落盘（mode 字段），同时写 files/chat/mode.txt 作为
 * 当前状态，云端轮询脚本以消息 mode 为准、mode.txt 兜底（旧消息无字段）。
 */
enum class ChatMode(val wire: String, val label: String, val hint: String) {
    RECEPTIONIST("receptionist", "接待员", "简单问题接待员直接办，复杂/干活自动转 Muse"),
    DIRECT("direct", "直通 Muse", "跳过接待员，消息直接交给 Muse 处理");

    companion object {
        fun fromWire(wire: String?): ChatMode =
            entries.firstOrNull { it.wire == wire } ?: RECEPTIONIST
    }
}

/**
 * 发送态（路线 C / C3，断隧道刚需）：SENDING = 已落盘、等隧道交出；
 * SENT = 已交隧道可读（云端轮询能读到 messages.jsonl），不是已读回执；
 * FAILED = 发出时隧道断，或发出后 10s 内隧道一直断，可点按重试。
 * 旧行无 status 字段时默认 SENT（历史消息不因升级变失败态）。
 */
enum class MessageStatus(val wire: String) {
    SENDING("sending"),
    SENT("sent"),
    FAILED("failed");

    companion object {
        fun fromWire(wire: String?): MessageStatus =
            entries.firstOrNull { it.wire == wire } ?: SENT
    }
}

data class ChatMessage(
    val id: String,
    val from: String, // user | muse | receptionist | system
    val type: String, // text | file | image
    val text: String,
    val file: String?,
    val size: Long,
    val ts: Long,
    val mode: String = ChatMode.RECEPTIONIST.wire, // user 消息发出时的模式
    val via: String = "", // 回复来源：receptionist | direct | escalated | muse
    val status: MessageStatus = MessageStatus.SENT,
) {
    /** 气泡上方发送者标签，让用户一眼分清谁在回。 */
    val senderLabel: String
        get() = when (from) {
            "user" -> if (mode == ChatMode.DIRECT.wire) "你 · 直通 Muse" else "你 · 接待员"
            "receptionist" -> "接待员"
            "system" -> "系统"
            else -> "Muse"
        }
}

internal fun chatDir(context: Context): File = File(context.filesDir, "chat").apply { mkdirs() }
internal fun messagesFile(context: Context): File = File(chatDir(context), "messages.jsonl")
internal fun chatFilesDir(context: Context): File = File(chatDir(context), "files").apply { mkdirs() }
internal fun chatModeFile(context: Context): File = File(chatDir(context), "mode.txt")

/**
 * v7.1.2 step4：语音入站桥（幂等）。云端经 daemon 既有 POST /files/upload
 * 分块机制把音频送到 /sdcard/Muse工作区/收件/<name> 后，聊天侧只有
 * type="voice"、file=<name> 的消息行——语音条播放前必须把收件文件搬进
 * chat/files/。拷贝目标 = chat/files/<name>（同名同大小视为已搬运，跳过；
 * 不同大小覆盖重拷，保证断传重发后拿到完整文件）。收件目录不可读
 * （无存储/桌面 JVM）时静默返回 false，语音条走文字回退，不崩。
 */
internal fun importInboundVoiceFile(context: Context, fileName: String): Boolean {
    if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') ||
        fileName.contains("..")
    ) {
        return false
    }
    val dest = File(chatFilesDir(context), fileName)
    // 与 HomeUi/SearchUi 的文件传输通道同一口径：/sdcard/Muse工作区 直路径。
    val source = File("/sdcard/Muse工作区/收件", fileName)
    if (!source.isFile || source.length() <= 0L) return false
    if (dest.isFile && dest.length() == source.length()) return true
    return runCatching {
        source.copyTo(dest, overwrite = true)
        true
    }.getOrDefault(false)
}

/**
 * 多会话（纯前端升级）：主会话 id "main" 永远是 messages.jsonl ——
 * 云端轮询脚本读写同一文件，路径一字不改；其余会话各用一个
 * messages-<id>.jsonl，只保存在本机、不参与云端同步。
 */
const val MAIN_SESSION_ID = "main"

internal fun sessionMessagesFile(context: Context, sessionId: String): File =
    if (sessionId == MAIN_SESSION_ID) messagesFile(context)
    else File(chatDir(context), "messages-$sessionId.jsonl")

internal fun sessionsFile(context: Context): File = File(chatDir(context), "sessions.json")

private const val CHAT_PREFS = "private_channel"
private const val KEY_CHAT_MODE = "chat_mode"

/** 当前模式：SharedPreferences 为 UI 真源，mode.txt 同步给云端轮询脚本。 */
internal fun loadChatMode(context: Context): ChatMode {
    val wire = context.getSharedPreferences(CHAT_PREFS, Context.MODE_PRIVATE)
        .getString(KEY_CHAT_MODE, null)
        ?: runCatching { chatModeFile(context).readText().trim() }.getOrNull()
    return ChatMode.fromWire(wire)
}

internal fun saveChatMode(context: Context, mode: ChatMode) {
    context.getSharedPreferences(CHAT_PREFS, Context.MODE_PRIVATE)
        .edit().putString(KEY_CHAT_MODE, mode.wire).apply()
    runCatching { chatModeFile(context).writeText(mode.wire + "\n") }
}

// Stamp cache for the 0.5s chat refresh: unchanged file (same length +
// mtime) returns the parsed list instead of re-reading/re-parsing the
// whole jsonl twice a second. Any append grows the length, so a stale
// hit cannot hide a new message.
private var cachedStamp: Pair<Long, Long>? = null
private var cachedMessages: List<ChatMessage> = emptyList()

@Synchronized
internal fun loadMessages(context: Context, file: File? = null): List<ChatMessage> {
    val f = file ?: messagesFile(context)
    if (!f.exists()) return emptyList()
    val stamp = f.length() to f.lastModified()
    if (stamp == cachedStamp) return cachedMessages
    val loaded = f.readLines().mapNotNull { line ->
        runCatching {
            val o = JSONObject(line)
            ChatMessage(
                id = o.optString("id"),
                from = o.optString("from"),
                type = o.optString("type", "text"),
                text = o.optString("text"),
                file = o.optString("file").ifEmpty { null },
                size = o.optLong("size"),
                ts = o.optLong("ts"),
                mode = o.optString("mode", ChatMode.RECEPTIONIST.wire),
                via = o.optString("via"),
                status = MessageStatus.fromWire(o.optString("status")),
            )
        }.getOrNull()
    }
    cachedStamp = stamp
    cachedMessages = loaded
    return loaded
}

internal fun appendMessage(context: Context, message: ChatMessage, file: File? = null) {
    val o = JSONObject()
        .put("id", message.id)
        .put("from", message.from)
        .put("type", message.type)
        .put("text", message.text)
        .put("file", message.file ?: "")
        .put("size", message.size)
        .put("ts", message.ts)
        .put("mode", message.mode)
        .put("via", message.via)
        .put("status", message.status.wire)
    (file ?: messagesFile(context)).appendText(o.toString() + "\n")
}

/** 发送态推进/重试：只改指定行的 status，其余原样写回，丢 stamp 缓存。 */
@Synchronized
internal fun updateMessageStatus(context: Context, id: String, status: MessageStatus, file: File? = null) {
    val target = file ?: messagesFile(context)
    if (!target.exists()) return
    val kept = target.readLines().map { line ->
        runCatching {
            val o = JSONObject(line)
            if (o.optString("id") == id) o.put("status", status.wire).toString() else line
        }.getOrDefault(line)
    }
    val tmp = File(target.parentFile, "messages.jsonl.tmp")
    tmp.writeText(if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n")
    if (!tmp.renameTo(target)) { target.writeText(tmp.readText()); tmp.delete() }
    cachedStamp = null
    cachedMessages = emptyList()
}

internal fun notifyNewReply(context: Context, preview: String) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        manager.createNotificationChannel(
            NotificationChannel("private_channel", "私密频道", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }
    val openIntent = Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_OPEN_PRIVATE_CHANNEL, true)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    val contentIntent = PendingIntent.getActivity(
        context, 1001, openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
    val notification = android.app.Notification.Builder(context, "private_channel")
        .setSmallIcon(android.R.drawable.ic_dialog_email)
        .setContentTitle("Muse 回复了")
        .setContentText(preview.take(80))
        .setContentIntent(contentIntent)
        .setAutoCancel(true)
        .build()
    runCatching { manager.notify(1001, notification) }
}


/** Long-press menu delete: rewrite jsonl without the message, drop stamp cache. */
@Synchronized
internal fun deleteMessage(context: Context, id: String, file: File? = null) {
    val target = file ?: messagesFile(context)
    if (!target.exists()) return
    val kept = target.readLines().filter { line ->
        runCatching { JSONObject(line).optString("id") != id }.getOrDefault(true)
    }
    val tmp = File(target.parentFile, "messages.jsonl.tmp")
    tmp.writeText(if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n")
    if (!tmp.renameTo(target)) { target.writeText(tmp.readText()); tmp.delete() }
    cachedStamp = null
    cachedMessages = emptyList()
}

/** 清空一个会话的全部消息（用户在会话页主动确认后调用），丢 stamp 缓存。 */
@Synchronized
internal fun clearMessages(context: Context, file: File? = null) {
    val target = file ?: messagesFile(context)
    runCatching { target.writeText("") }
    cachedStamp = null
    cachedMessages = emptyList()
}
