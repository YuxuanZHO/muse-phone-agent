package com.droidbridge.root

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * 多会话（纯前端升级）：主会话 "main" 是云端同步的私密频道
 * （messages.jsonl）；其余会话只保存在本机文件里，不会同步到云端，
 * 云端轮询脚本也读不到它们——会话页会把这点写明。
 *
 * 清单只存元数据（sessions.json），消息仍在各会话自己的 jsonl 里。
 */
data class ChatSession(
    val id: String,
    /** 空标题 = 还没发过消息，显示时按首条用户消息现取，仍没有则叫「新会话」。 */
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/** 主会话的展示名（固定，不进 sessions.json）。 */
const val MAIN_SESSION_TITLE = "Muse"

fun mainSession(): ChatSession =
    ChatSession(MAIN_SESSION_ID, MAIN_SESSION_TITLE, 0L, 0L)

/** 会话标题：首条用户消息前 18 字；没有用户消息则「新会话」。纯函数，可单测。 */
fun deriveSessionTitle(messages: List<ChatMessage>, fallback: String = "新会话"): String {
    val first = messages.firstOrNull { it.from == "user" }?.text
        ?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
    if (first.isEmpty()) return fallback
    return if (first.length > 18) first.take(18) + "…" else first
}

/** 会话 id 是否合法（只允许字母数字与 -，防路径穿越进文件名）。纯函数，可单测。 */
fun isValidSessionId(id: String): Boolean =
    id.isNotEmpty() && id.length <= 40 && id.all { it.isLetterOrDigit() || it == '-' }

/** 新会话 id：时间戳 + 短随机串，文件名安全。 */
fun newSessionId(now: Long = System.currentTimeMillis()): String =
    "s$now-" + UUID.randomUUID().toString().take(8)

internal fun readSessions(context: Context): List<ChatSession> {
    val file = sessionsFile(context)
    if (!file.exists()) return emptyList()
    return runCatching {
        val array = JSONArray(file.readText())
        List(array.length()) { i ->
            val o = array.getJSONObject(i)
            ChatSession(
                id = o.optString("id"),
                title = o.optString("title"),
                createdAt = o.optLong("createdAt"),
                updatedAt = o.optLong("updatedAt"),
            )
        }.filter { it.id.isNotEmpty() && it.id != MAIN_SESSION_ID && isValidSessionId(it.id) }
    }.getOrDefault(emptyList())
}

internal fun writeSessions(context: Context, sessions: List<ChatSession>) {
    val array = JSONArray()
    sessions.filter { it.id != MAIN_SESSION_ID }.forEach { s ->
        array.put(
            JSONObject()
                .put("id", s.id)
                .put("title", s.title)
                .put("createdAt", s.createdAt)
                .put("updatedAt", s.updatedAt),
        )
    }
    runCatching { sessionsFile(context).writeText(array.toString()) }
}
