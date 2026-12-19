package com.droidbridge.root

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 聊天 Controller（纯前端升级第一步：骨架）：
 * UI 只订阅这里的 state、只调这里的方法。发送 / 轮询 / 指纹门仍由
 * [ChatUiState]（transport）执行，本类只负责：
 * - 会话切换/新建/删除/清空（经 [ChatSessionRepository] / [ChatMessageRepository]）；
 * - 流式逐字呈现（本地渲染效果：收到整条回复后逐字展开，隧道本身
 *   是文件追加、没有 token 流；停止键立刻出全文）；
 * - root 回显探针（经 [RootShell]，固定命令）；
 * - 友好错误（不断言原始异常，只给人话 + 重试入口）。
 *
 * 注意：ChatUiState 换会话时要重建（它绑定一个会话文件），UI 侧用
 * LaunchedEffect(chat) 重启轮询循环；旧实例的循环随组合离开而取消。
 */
class ChatController(
    private val appContext: Context,
    private val messageRepo: ChatMessageRepository = FileChatMessageRepository(appContext),
    private val sessionRepo: ChatSessionRepository = FileChatSessionRepository(appContext),
    private val rootShell: RootShell = SuRootShell(),
) {
    /** 当前会话的 transport；换会话时整个实例换掉（UI 侧 LaunchedEffect(chat) 重启轮询）。 */
    var chat by mutableStateOf(ChatUiState(appContext, MAIN_SESSION_ID))
        private set

    var sessions by mutableStateOf<List<ChatSession>>(listOf(mainSession()))
        private set

    /** 各会话的消息条数（会话页用；由 refreshSessionsAndCounts 在 IO 线程算好，不在组合里读盘）。 */
    var sessionCounts by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    var activeSessionId by mutableStateOf(MAIN_SESSION_ID)
        private set

    /** 当前会话的标题（主会话固定名；其余按首条用户消息现取）。 */
    val activeSessionTitle: String
        get() = sessions.firstOrNull { it.id == activeSessionId }?.title
            ?.takeIf { it.isNotBlank() }
            ?: if (activeSessionId == MAIN_SESSION_ID) MAIN_SESSION_TITLE
            else deriveSessionTitle(chat.messages)

    // ---- 流式呈现（本地逐字展开） ----

    /** 正在逐字展开的消息 id；null = 不在流式。 */
    var streamingMessageId by mutableStateOf<String?>(null)
        private set

    /** 已展开的字符数；UI 只渲染 text.take(revealedChars)。 */
    var revealedChars by mutableIntStateOf(0)
        private set

    /** 正在展开的消息全文长度（UI 不直接读消息正文长度，避免中途追加被截断）。 */
    var streamingTotalChars by mutableIntStateOf(0)
        private set

    val isStreaming: Boolean get() = streamingMessageId != null

    // ---- root 探针 / 错误 ----

    var rootProbe by mutableStateOf<RootProbeResult?>(null)
        private set
    var rootProbing by mutableStateOf(false)
        private set

    /** 给人看的错误（友好文案，不含原始异常/路径/密钥）。 */
    var lastError by mutableStateOf<String?>(null)
        private set

    fun clearError() {
        lastError = null
    }

    // ---- 会话 ----

    /** 冷启动：读清单（主会话恒在首位）+ 补各会话的现取标题。 */
    fun refreshSessions() {
        val stored = sessionRepo.loadSessions()
        sessions = listOf(mainSession()) + stored
    }

    /**
     * 会话页用：在 IO 线程读清单、补标题（首条用户消息现取后写回）、
     * 数各会话消息条数；标题与条数都进 state，组合里不再读盘。
     */
    suspend fun refreshSessionsAndCounts() {
        val (withTitles, counts) = withContext(Dispatchers.IO) {
            val stored = sessionRepo.loadSessions()
            val titled = stored.map { s ->
                if (s.title.isNotBlank()) s
                else s.copy(title = deriveSessionTitle(messageRepo.load(s.id)))
            }
            if (titled != stored) sessionRepo.saveSessions(titled)
            val all = listOf(mainSession()) + titled
            titled to all.associate { it.id to runCatching { messageRepo.count(it.id) }.getOrDefault(0) }
        }
        sessions = listOf(mainSession()) + withTitles
        sessionCounts = counts
    }

    /** 会话展示标题：主会话固定名；其余用清单标题，空则按首条用户消息现取。 */
    fun sessionTitle(session: ChatSession): String =
        if (session.id == MAIN_SESSION_ID) MAIN_SESSION_TITLE
        else session.title.takeIf { it.isNotBlank() }
            ?: deriveSessionTitle(runCatching { messageRepo.load(session.id) }.getOrDefault(emptyList()))

    fun messageCount(sessionId: String): Int = sessionCounts[sessionId] ?: 0

    /** 选中会话：换 transport 实例、清流式态；不存在的 id 回主会话。 */
    fun selectSession(id: String) {
        val target = if (sessions.any { it.id == id }) id else MAIN_SESSION_ID
        if (target == activeSessionId) {
            // 同一会话重复点选不重建，避免轮询循环无故重启。
            return
        }
        stopStreaming()
        activeSessionId = target
        // 切会话后重建基线：新会话的历史回复不逐字重播。
        baselineDone = false
        seenInboundIds.clear()
        chat = ChatUiState(appContext, target)
    }

    /** 新建空会话并切过去；返回新 id。 */
    fun newSession(): String {
        val now = System.currentTimeMillis()
        val session = ChatSession(newSessionId(now), "", now, now)
        sessionRepo.saveSessions(sessions.filter { it.id != MAIN_SESSION_ID } + session)
        refreshSessions()
        selectSession(session.id)
        return session.id
    }

    /** 删除会话（主会话不可删）：删文件 + 删清单；删的是当前会话则回主会话。 */
    suspend fun deleteSession(id: String) {
        if (id == MAIN_SESSION_ID) return
        withContext(Dispatchers.IO) { messageRepo.deleteFile(id) }
        sessionRepo.saveSessions(sessions.filter { it.id != MAIN_SESSION_ID && it.id != id })
        refreshSessions()
        if (activeSessionId == id) selectSession(MAIN_SESSION_ID)
    }

    /** 清空当前会话全部消息（调用方需先两步确认）；主会话清空后云端看到的也是空文件。 */
    suspend fun clearActiveSession() {
        stopStreaming()
        chat.clearSession()
        touchSession(activeSessionId)
        refreshSessions()
    }

    /** 会话有新消息时刷新 updatedAt + 现取标题（标题存在清单里才更新）。 */
    fun touchSession(id: String) {
        if (id == MAIN_SESSION_ID) return
        val updated = sessions.map {
            if (it.id != id) it else it.copy(
                title = deriveSessionTitle(messageRepo.load(id), it.title),
                updatedAt = System.currentTimeMillis(),
            )
        }
        sessionRepo.saveSessions(updated.filter { it.id != MAIN_SESSION_ID })
        sessions = listOf(mainSession()) + updated.filter { it.id != MAIN_SESSION_ID }
    }

    // ---- 流式呈现 ----

    /**
     * 每轮 poll 后由 UI 调用：第一次调用只建基线（历史消息不逐字重播），
     * 之后出现的新 inbound 回复才逐字展开。只展开最新一条。
     */
    fun noteMessages(messages: List<ChatMessage>) {
        if (!baselineDone) {
            baselineDone = true
            seenInboundIds.addAll(messages.filter { it.from != "user" }.map { it.id })
            return
        }
        val fresh = messages.filter { it.from != "user" && it.id !in seenInboundIds }
        if (fresh.isEmpty()) return
        val latest = fresh.maxByOrNull { it.ts } ?: return
        seenInboundIds.addAll(fresh.map { it.id })
        if (latest.text.isEmpty()) return
        streamingMessageId = latest.id
        streamingTotalChars = latest.text.length
        revealedChars = 0
    }

    /** 展开一步：每步固定字符数；到头自动停。纯函数 [revealStep] 可单测。 */
    fun advanceReveal() {
        val id = streamingMessageId ?: return
        revealedChars = revealStep(revealedChars, streamingTotalChars)
        if (revealedChars >= streamingTotalChars) {
            streamingMessageId = null
            revealedChars = 0
            streamingTotalChars = 0
        }
    }

    /** 停止键：立刻出全文，不丢消息。 */
    fun stopStreaming() {
        streamingMessageId = null
        revealedChars = 0
        streamingTotalChars = 0
    }

    // ---- root 探针 ----

    suspend fun probeRoot(force: Boolean = false) {
        if (rootProbing) return
        // 聊天页每次回到前台都调一次：已有结果就不重复跑 su；诊断页用 force=true 强制重测。
        if (!force && rootProbe != null) return
        rootProbing = true
        rootProbe = withContext(Dispatchers.IO) {
            runCatching { rootShell.probeEcho() }
                .getOrElse { RootProbeResult(false, null, 0, "root 命令执行失败（可能未授权 root）") }
        }
        rootProbing = false
    }

    fun setError(friendly: String) {
        lastError = friendly
    }

    private var baselineDone = false
    private val seenInboundIds = mutableSetOf<String>()
}

/** 流式展开步进：每次多显示 [step] 字，到全文长度即停。纯函数，可单测。 */
fun revealStep(current: Int, total: Int, step: Int = 28): Int =
    (current + step).coerceAtMost(total.coerceAtLeast(0))
