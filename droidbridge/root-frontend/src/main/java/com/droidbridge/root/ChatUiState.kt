package com.droidbridge.root

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 聊天页状态上提（路线 C / C1，借 Jetchat ConversationUiState 的结构）：
 * 原来散在 ChatContent 里的 remember 散件（messages / input /
 * attachPanel / pendingPreview / mode / knownIds）全部收进这个 holder，
 * Composable 只留渲染 + 事件回调。轮询循环也移入这里，Composable 内
 * 不再写业务逻辑。
 *
 * 注意：holder 用 remember 创建，与 v5.2 的 remember 散件同等生命周期
 * （旋转重建会丢输入中文字、knownIds 从磁盘重建；不走 ViewModel，
 * 私密频道页就是导航根，无跨页共享需求）。
 */
class ChatUiState(
    private val appContext: Context,
    /** 多会话：默认 "main" 即 messages.jsonl（云端隧道同文件，路径不变）；其余会话各一个 jsonl。 */
    private val sessionId: String = MAIN_SESSION_ID,
) {
    /** 本会话的消息文件；主会话恒为 messages.jsonl。 */
    private val sessionFile get() = sessionMessagesFile(appContext, sessionId)

    var messages by mutableStateOf<List<ChatMessage>>(emptyList())
        private set
    var inputState by mutableStateOf<InputState>(InputState.Text(""))
        private set
    /** 冷启动默认直通 Muse（03:50 定稿），不跟随上次模式。 */
    var mode by mutableStateOf(ChatMode.DIRECT)
        private set
    var knownIds by mutableStateOf<Set<String>>(emptySet())
        private set

    /** 当前输入框文字（三种输入态都携带 text，切换面板/预览不丢字）。 */
    val text: String
        get() = when (val s = inputState) {
            is InputState.Text -> s.value
            is InputState.Preview -> s.value
            is InputState.Panel -> s.value
        }

    val panelOpen: Boolean get() = inputState is InputState.Panel
    val previewLabel: String? get() = (inputState as? InputState.Preview)?.label

    fun setText(value: String) {
        inputState = when (val s = inputState) {
            is InputState.Text -> s.copy(value = value)
            is InputState.Preview -> s.copy(value = value)
            is InputState.Panel -> s.copy(value = value)
        }
    }

    fun togglePanel() {
        inputState = if (panelOpen) InputState.Text(text) else InputState.Panel(text)
    }

    fun closePanel() {
        if (panelOpen) inputState = InputState.Text(text)
    }

    /** 附件选择器返回后：显示「正在发送…」态，输入文字保留。 */
    fun setPreview(label: String) {
        inputState = InputState.Preview(text, label)
    }

    fun clearPreview() {
        if (inputState is InputState.Preview) inputState = InputState.Text(text)
    }

    /** 发送完成后清空输入并收起面板。 */
    fun clearInput() {
        inputState = InputState.Text("")
    }

    /** 冷启动把默认模式落盘（mode.txt 供云端轮询脚本兜底）。 */
    suspend fun persistMode() {
        withContext(Dispatchers.IO) { saveChatMode(appContext, mode) }
    }

    suspend fun setMode(entry: ChatMode) {
        mode = entry
        persistMode()
    }

    /**
     * 0.5s 轮询（2026-12-11 延迟优化）：loadMessages 自带 stamp 缓存，
     * 文件未变时只是一次 stat，不重解析。另做发送态推进：
     * 自己刚发出的 SENDING 消息，隧道通时视为已交云端可读 → SENT；
     * 隧道断时超过 [SEND_TIMEOUT_MS] 仍未交出 → FAILED，可点按重试。
     * 注意 SENT 在此只表示「已落盘且隧道可达」，不是 Muse 已读（无回执数据，不造假双勾）。
     */
    suspend fun pollOnce(isConnected: Boolean) {
        val loaded = withContext(Dispatchers.IO) { loadMessages(appContext, sessionFile) }
        val fresh = loaded.filter {
            it.from in setOf("muse", "receptionist") && it.id !in knownIds
        }
        if (knownIds.isNotEmpty() && fresh.isNotEmpty()) {
            notifyNewReply(appContext, fresh.last().text.ifEmpty { "收到文件" })
        }
        knownIds = loaded.map { it.id }.toSet()
        if (loaded != messages) messages = loaded
        // 推进自己消息的发送态（只在有 SENDING 时才写文件，避免每 0.5s 重写）。
        val now = System.currentTimeMillis()
        val stale = loaded.filter { it.from == "user" && it.status == MessageStatus.SENDING }
        if (stale.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                stale.forEach {
                    val next = if (isConnected) MessageStatus.SENT
                    else if (now - it.ts > SEND_TIMEOUT_MS) MessageStatus.FAILED
                    else return@forEach
                    updateMessageStatus(appContext, it.id, next, sessionFile)
                }
            }
            val reloaded = withContext(Dispatchers.IO) { loadMessages(appContext, sessionFile) }
            if (reloaded != messages) messages = reloaded
        }
    }

    suspend fun pollLoop(isConnected: () -> Boolean) {
        while (true) {
            pollOnce(isConnected())
            delay(500)
        }
    }

    /**
     * 发出一条用户文本。隧道断时直接落 FAILED（不假装已发出），
     * 隧道通时先记 SENDING，下一轮 poll（≤0.5s）推进为 SENT。
     */
    suspend fun sendUserText(raw: String, isConnected: Boolean) {
        val text = raw.trim()
        if (text.isEmpty()) return
        val message = ChatMessage(
            UUID.randomUUID().toString(), "user", "text", text,
            null, 0, System.currentTimeMillis(),
            mode = mode.wire,
            status = if (isConnected) MessageStatus.SENDING else MessageStatus.FAILED,
        )
        withContext(Dispatchers.IO) { appendMessage(appContext, message, sessionFile) }
        clearInput()
        messages = messages + message
        knownIds = knownIds + message.id
    }

    /** 附件落盘 + 追加消息；失败（读不到字节时由调用方决定）不留空消息。 */
    suspend fun sendAttachment(name: String, bytes: ByteArray, isConnected: Boolean) {
        val safeName = name.replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
        val isImage = safeName.lowercase().endsWith(".jpg") ||
            safeName.lowercase().endsWith(".jpeg") ||
            safeName.lowercase().endsWith(".png")
        val dest = withContext(Dispatchers.IO) {
            File(chatFilesDir(appContext), "${System.currentTimeMillis()}_$safeName")
                .also { it.writeBytes(bytes) }
        }
        val message = ChatMessage(
            UUID.randomUUID().toString(), "user",
            if (isImage) "image" else "file",
            name, dest.name, dest.length(), System.currentTimeMillis(),
            mode = mode.wire,
            status = if (isConnected) MessageStatus.SENDING else MessageStatus.FAILED,
        )
        withContext(Dispatchers.IO) { appendMessage(appContext, message, sessionFile) }
        clearPreview()
        messages = messages + message
        knownIds = knownIds + message.id
    }

    /** 失败消息点按重试：仍断网就保持 FAILED；通了就回到 SENDING 等 poll 推进。 */
    suspend fun retryMessage(id: String, isConnected: Boolean) {
        val target = messages.firstOrNull { it.id == id } ?: return
        if (target.status != MessageStatus.FAILED) return
        val next = if (isConnected) MessageStatus.SENDING else MessageStatus.FAILED
        if (next == MessageStatus.FAILED) return
        withContext(Dispatchers.IO) { updateMessageStatus(appContext, id, next, sessionFile) }
        messages = messages.map { if (it.id == id) it.copy(status = next) else it }
    }

    suspend fun deleteMessageById(id: String) {
        withContext(Dispatchers.IO) { deleteMessage(appContext, id, sessionFile) }
        messages = messages.filter { it.id != id }
        knownIds = knownIds - id
    }

    /** 清空本会话（会话页两步确认后调用）：截断文件并清空内存态。 */
    suspend fun clearSession() {
        withContext(Dispatchers.IO) { clearMessages(appContext, sessionFile) }
        messages = emptyList()
        knownIds = emptySet()
    }

    companion object {
        /** 发出后隧道一直断，超过此时限即判失败（不是已读回执，只是交出超时）。 */
        const val SEND_TIMEOUT_MS = 10_000L
    }
}

/**
 * 输入状态机（路线 C / C2，借 Jetchat UserInput 的 sealed class 结构，
 * 不搬其 44KB 文件）：原来三个散 var（input / pendingPreview /
 * attachPanel）合并为一处，三种态互斥且都携带输入文字。
 */
sealed interface InputState {
    data class Text(val value: String) : InputState
    /** 附件已选、正在读字节/落盘：label 如「图片」「文件」「照片」。 */
    data class Preview(val value: String, val label: String) : InputState
    /** ＋ 面板展开中。 */
    data class Panel(val value: String) : InputState
}

/**
 * 一条消息在反向列表里的布局判定（纯函数，可单测；分组方向是 C1
 * 最高风险点，见 ChatItemLayoutTest）。
 *
 * 方向约定（reverseLayout 下 index 0 = 最新消息，贴输入栏）：
 * - 视觉上从上到下是时间从旧到新；一条消息的「上方邻居」是时间上
 *   更旧的那条（older），「下方邻居」是更新的那条（newer）。
 * - 组内间距（2dp）是消息与其上方邻居之间的缝：上方邻居同组才收窄，
 *   所以 top 间距看 groupedOlder，不是 groupedNewer。
 * - 尾巴在组内最新一条（视觉最下方）→ !groupedNewer。
 * - 接待员名牌在组内最旧一条（视觉最上方）→ !groupedOlder。
 * - 日期胶囊在跨天后第一条消息上方 → chrono==0 或与 older 不同天。
 */
data class ChatItemLayout(
    val groupedOlder: Boolean,
    val groupedNewer: Boolean,
    val showDatePill: Boolean,
    val showTail: Boolean,
    val showNameplate: Boolean,
    /** 组内 2dp / 组首 10dp（TG 参数，见 borrow-tasks/C-chat.md §2）。 */
    val topGapDp: Int,
)

fun chatItemLayout(messages: List<ChatMessage>, chrono: Int): ChatItemLayout {
    val message = messages[chrono]
    val newer = messages.getOrNull(chrono + 1)
    val older = messages.getOrNull(chrono - 1)
    fun groupedWith(other: ChatMessage?) = other != null &&
        other.from == message.from && message.from != "system" &&
        kotlin.math.abs(other.ts - message.ts) < 5 * 60_000L
    val groupedOlder = groupedWith(older)
    val groupedNewer = groupedWith(newer)
    val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.CHINA)
    val sameDayAsOlder = older != null && dayFmt.format(Date(older.ts)) == dayFmt.format(Date(message.ts))
    return ChatItemLayout(
        groupedOlder = groupedOlder,
        groupedNewer = groupedNewer,
        showDatePill = chrono == 0 || !sameDayAsOlder,
        showTail = !groupedNewer,
        showNameplate = message.from == "receptionist" && !groupedOlder,
        topGapDp = if (groupedOlder) 2 else 10,
    )
}

/**
 * 指纹门敏感词（路线 C 第二批 B3，纯函数，可单测）：
 * 日常聊天免指纹；只有可能威胁本机 / 涉钱 / 账号安全的指令才在发送时
 * 弹一次指纹验证（PrivateChannel.sendText）。词表宁可漏判不可滥判的
 * 反面是安全：漏掉的词只是少一次验证，滥判只是多一次验证。
 * - 「删」单字：覆盖 删除 / 删掉 / 删减（「删除」是其子集）。
 * - 钱：支付 / 付款 / 转账 / 冻结 / 充值 / 提现 / 购买 / 扣费。
 * - 账号安全：密码 / 验证码（用户 2026-12-11 确认的升级类）。
 * - 本机破坏：格式化 / 刷机 / 卸载 / 清空。
 */
val SENSITIVE_WORDS = listOf(
    "删", "支付", "付款", "冻结", "格式化", "刷机", "卸载", "清空",
    "转账", "密码", "验证码", "充值", "提现", "购买", "扣费",
)

fun isSensitiveInstruction(text: String): Boolean =
    text.isNotBlank() && SENSITIVE_WORDS.any { text.contains(it) }

/**
 * 长按菜单「引用」（路线 C 第二批 B2，纯函数，可单测）：
 * 原文逐行加 "> " 前缀，末尾留一空行给用户接话；与 PrivateChannel 里
 * 原来内联在 Composable 中的写法同值，抽出来只为能单测钉住格式。
 */
fun quoteMessageText(text: String): String = "> " + text.replace("\n", "\n> ") + "\n"
