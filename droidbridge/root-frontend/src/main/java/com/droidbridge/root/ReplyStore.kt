package com.droidbridge.root

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * v6.2 回复挂接（sidecar，不动消息落盘格式）：
 * ChatMessage / messages.jsonl 在锁文件里，没有 reply 字段、格式
 * 不许动——回复关系另存一份 `replies.json`（多会话各一份
 * `replies-<id>.json`），只记“哪条消息回复了哪条 + 当时摘的摘要”，
 * 云端隧道与 jsonl 一字不改。摘要快照进 sidecar：原消息被删后，
 * 已发消息上的引用卡仍能显示，不依赖原消息还在列表里。
 */

/** 输入栏上方引用预览条的状态：只挂 replyToId + 摘要，不往输入框塞 `>` 原文。 */
data class PendingReply(
    val replyToId: String,
    val senderLabel: String,
    val summary: String,
)

/** 已发消息的引用挂接：发出的消息 id → 被回复的消息 id + 摘要快照。 */
data class ReplyLink(
    val messageId: String,
    val replyToId: String,
    val senderLabel: String,
    val summary: String,
)

/** 引用摘要（纯函数，可单测）：首行非空行、至多 60 字；图片/文件给固定文案。 */
fun replySummary(message: ChatMessage): String {
    when (message.type) {
        "image" -> return "图片"
        "file" -> return "文件：${message.text}"
    }
    val first = message.text.lineSequence()
        .firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    if (first.isEmpty()) return "(空消息)"
    return if (first.length > 60) first.take(60) + "…" else first
}

/** 清理挂接（纯函数，可单测）：消息或被回复目标不在当前列表里即丢弃。 */
fun pruneReplyLinks(
    links: Map<String, ReplyLink>,
    existingIds: Set<String>,
): Map<String, ReplyLink> =
    links.filter { (id, link) -> id in existingIds && link.replyToId in existingIds }

/** sidecar 文件：主会话 replies.json，其余会话 replies-<id>.json。 */
internal fun replyLinksFile(context: Context, sessionId: String): File =
    if (sessionId == MAIN_SESSION_ID) File(chatDir(context), "replies.json")
    else File(chatDir(context), "replies-$sessionId.json")

/** 读 sidecar（IO 线程调）：坏行跳过，不抛。 */
internal fun loadReplyLinks(context: Context, sessionId: String): Map<String, ReplyLink> {
    val file = replyLinksFile(context, sessionId)
    if (!file.exists()) return emptyMap()
    return runCatching {
        val root = JSONObject(file.readText())
        val out = mutableMapOf<String, ReplyLink>()
        root.keys().forEach { key ->
            val o = root.optJSONObject(key) ?: return@forEach
            val link = ReplyLink(
                messageId = key,
                replyToId = o.optString("replyTo"),
                senderLabel = o.optString("sender"),
                summary = o.optString("summary"),
            )
            if (link.replyToId.isNotEmpty()) out[key] = link
        }
        out.toMap()
    }.getOrDefault(emptyMap())
}

/** 写一条挂接（IO 线程调）：整文件重写，量小（只含带引用的消息）。 */
internal fun saveReplyLink(context: Context, sessionId: String, link: ReplyLink) {
    val file = replyLinksFile(context, sessionId)
    val merged = loadReplyLinks(context, sessionId).toMutableMap()
    merged[link.messageId] = link
    val root = JSONObject()
    merged.forEach { (id, l) ->
        root.put(
            id,
            JSONObject()
                .put("replyTo", l.replyToId)
                .put("sender", l.senderLabel)
                .put("summary", l.summary),
        )
    }
    runCatching { file.writeText(root.toString()) }
}
