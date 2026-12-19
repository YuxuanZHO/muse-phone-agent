package com.droidbridge.root

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 聊天前端解耦口子（纯前端升级第一步：骨架）：
 * UI 只订阅 [ChatController] 的 state、只调它的方法；Controller 只依赖
 * 下面这三个接口，不直接碰文件、su 或网络。隧道 / root 执行 / 会话
 * 发送的既有逻辑原封不动——实现类只是把既有函数包一层。
 *
 * - [ChatMessageRepository]：某会话的消息文件读写（主会话恒为
 *   messages.jsonl，云端隧道同文件）。
 * - [ChatSessionRepository]：会话清单持久化（sessions.json）。
 * - [RootShell]：root 回显探针，固定命令、不带任何用户数据、不输出
 *   凭据；只回答「root 通不通、uid 是不是 0」。
 */
interface ChatMessageRepository {
    fun load(sessionId: String): List<ChatMessage>
    fun count(sessionId: String): Int
    fun append(sessionId: String, message: ChatMessage)
    fun deleteFile(sessionId: String)
}

interface ChatSessionRepository {
    fun loadSessions(): List<ChatSession>
    fun saveSessions(sessions: List<ChatSession>)
}

data class RootProbeResult(
    val ok: Boolean,
    val uid: String?,
    val latencyMs: Long,
    /** 给人看的一句话，不含任何命令原文以外的敏感内容（命令本身是固定 echo/id）。 */
    val detail: String,
)

interface RootShell {
    fun probeEcho(): RootProbeResult
}

/** [ChatMessageRepository] 的文件实现：直接复用 PrivateChannelStore 的既有函数。 */
class FileChatMessageRepository(private val context: Context) : ChatMessageRepository {
    override fun load(sessionId: String): List<ChatMessage> =
        loadMessages(context, sessionMessagesFile(context, sessionId))

    override fun count(sessionId: String): Int = load(sessionId).size

    override fun append(sessionId: String, message: ChatMessage) {
        appendMessage(context, message, sessionMessagesFile(context, sessionId))
    }

    override fun deleteFile(sessionId: String) {
        runCatching { sessionMessagesFile(context, sessionId).delete() }
        clearMessages(context, sessionMessagesFile(context, sessionId))
    }
}

/** [ChatSessionRepository] 的文件实现：sessions.json 只存 id/标题/时间戳，不存消息。 */
class FileChatSessionRepository(private val context: Context) : ChatSessionRepository {
    override fun loadSessions(): List<ChatSession> = readSessions(context)
    override fun saveSessions(sessions: List<ChatSession>) = writeSessions(context, sessions)
}

/**
 * [RootShell] 的 su 实现：与 TunnelStatus.kt 的 runSuRead 同一机制
 * （ProcessBuilder("su", "-c", 固定命令)），只换了一条更短的固定命令；
 * 隧道与 root 执行逻辑本身一字未动。
 * 固定命令 `echo muse-root-ok; id -u`：输出只有回显词 + uid，不含路径、
 * 不含 key、不含 token；结果只取「回显对不对、uid 是不是 0」。
 */
class SuRootShell : RootShell {
    override fun probeEcho(): RootProbeResult {
        val start = SystemClock.elapsedRealtime()
        val latency = { SystemClock.elapsedRealtime() - start }
        return try {
            val process = ProcessBuilder("su", "-c", "echo muse-root-ok; id -u")
                .redirectErrorStream(true).start()
            try {
                process.outputStream.close()
                val output = process.inputStream.bufferedReader().use { it.readText() }
                if (!process.waitFor(10, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    return RootProbeResult(false, null, latency(), "root 命令 10 秒无响应")
                }
                val lines = output.lines().map { it.trim() }.filter { it.isNotEmpty() }
                val uid = lines.lastOrNull { it.all(Char::isDigit) }
                val ok = process.exitValue() == 0 &&
                    "muse-root-ok" in lines && uid == "0"
                RootProbeResult(
                    ok = ok,
                    uid = uid,
                    latencyMs = latency(),
                    detail = if (ok) "root 可用，uid=0" else "未返回预期回显（exit=${process.exitValue()}）",
                )
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } catch (_: Throwable) {
            RootProbeResult(false, null, latency(), "root 命令执行失败（可能未授权 root）")
        }
    }
}
