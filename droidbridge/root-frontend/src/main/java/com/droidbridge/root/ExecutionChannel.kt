package com.droidbridge.root

import kotlinx.coroutines.delay

/**
 * 执行通道统一接口（ExecutionChannel）：
 * Muse 云端、私密频道、本地模型智能体、本地规则引擎、未来新通道，
 * 全部藏在同一个 [ExecutionChannel] 背后。调用方只管提交 [ExecutionTask]，
 * 不用关心指令最终走隧道、走本机模型还是走本机规则。
 *
 * 分层（与 ChatPorts.kt 同一思路：接口归接口，实现可换）：
 * - 本文件：类型 + 接口 + 任务队列 + 路由器（纯 Kotlin，不碰 Android）。
 * - InstructionParser.kt：离线中文指令解析（无网络、无模型也能解析）。
 * - LocalExecution.kt：回环 MCP 传输 + Root/影子屏快执行 + 三个内置通道。
 *
 * 离线底线：云端（隧道）断、本地模型断，只要本机 daemon + root 还在，
 * [LocalRulesChannel] 就能靠解析 + 影子屏把队列里的任务执行掉。
 * 路由器保证：任何通道失败都自动向下一级降级，任务不丢（见 drain）。
 */

/** 通道种类：CUSTOM 给未来通道留口子（注册任意 [ExecutionChannel] 即可）。 */
enum class ChannelKind { CLOUD_MUSE, LOCAL_MODEL, LOCAL_RULES, CUSTOM }

data class ChannelId(val kind: ChannelKind, val name: String) {
    companion object {
        val CLOUD_MUSE = ChannelId(ChannelKind.CLOUD_MUSE, "cloud-muse")
        val LOCAL_MODEL = ChannelId(ChannelKind.LOCAL_MODEL, "local-model")
        val LOCAL_RULES = ChannelId(ChannelKind.LOCAL_RULES, "local-rules")
        fun custom(name: String) = ChannelId(ChannelKind.CUSTOM, name)
    }
}

enum class ChannelState { UP, DOWN, UNKNOWN }

data class ChannelHealth(
    val state: ChannelState,
    /** 给人看的一句话，不含任何凭据/密钥/token。 */
    val detail: String,
    val checkedAtMs: Long = System.currentTimeMillis(),
)

/** 解析出的指令种类：本地规则引擎只执行它认识的几种，认识不了的交给模型/云端。 */
enum class InstructionKind {
    SEND_MESSAGE, LAUNCH_APP, TAP_TEXT, INPUT_TEXT, PRESS_KEY,
    CHECK_IN, SCREENSHOT, WAIT, UNKNOWN,
}

/**
 * 解析结果。confidence：1.0 = 模式精确命中；0.5 = 宽松命中（如签到）；
 * 0.0 = 无法解析（raw 原样保留，等模型/云端处理）。
 */
data class ParsedInstruction(
    val kind: InstructionKind,
    val app: String? = null,
    val packageName: String? = null,
    val contact: String? = null,
    val text: String? = null,
    val keyCode: Int? = null,
    val waitMs: Long? = null,
    val raw: String,
    val confidence: Float = 1f,
)

/**
 * 一次执行任务。idempotencyKey 默认等于 id；重发同一任务（同一 key）
 * 进队列时会被去重（NODE-PROTOCOL-DESIGN.md 2.4 的幂等要求）。
 */
data class ExecutionTask(
    val id: String,
    val rawText: String,
    val origin: ChannelId,
    val priority: Int = 0,
    val idempotencyKey: String = id,
    val createdAtMs: Long = System.currentTimeMillis(),
    val parsed: ParsedInstruction = InstructionParser.parse(rawText),
) {
    companion object {
        fun new(rawText: String, origin: ChannelId, priority: Int = 0): ExecutionTask {
            val id = "task-${System.currentTimeMillis()}-" +
                (0..0xffff).random().toString(16).padStart(4, '0')
            return ExecutionTask(id = id, rawText = rawText, origin = origin, priority = priority)
        }
    }
}

data class ExecutionResult(
    val ok: Boolean,
    val channel: ChannelId,
    val taskId: String,
    /** 给人看的一句话，不含凭据；失败时写清哪一步、为什么。 */
    val detail: String,
    /** true = 已接手、结果稍后才到（如云端回复、本地智能体异步跑）。 */
    val async: Boolean = false,
    /** 已完成的步骤（失败时是做到哪一步的记录，不是成功保证）。 */
    val steps: List<String> = emptyList(),
) {
    companion object {
        fun ok(channel: ChannelId, task: ExecutionTask, detail: String, steps: List<String> = emptyList()) =
            ExecutionResult(true, channel, task.id, detail, steps = steps)

        fun async(channel: ChannelId, task: ExecutionTask, detail: String) =
            ExecutionResult(true, channel, task.id, detail, async = true)

        fun failed(channel: ChannelId, task: ExecutionTask, detail: String, steps: List<String> = emptyList()) =
            ExecutionResult(false, channel, task.id, detail, steps = steps)
    }
}

/**
 * 统一执行通道。实现者只保证三件事：
 * 1. [health] 诚实：通就是通，不通就写清原因，不许用绿点冒充健康；
 * 2. [submit] 失败时返回 failed 结果、不抛异常（路由器靠返回值降级）；
 * 3. 不把任何凭据写进结果、日志或异常信息。
 */
interface ExecutionChannel {
    val id: ChannelId
    val displayName: String
    suspend fun health(): ChannelHealth
    suspend fun submit(task: ExecutionTask): ExecutionResult

    /** 不支持的任务直接跳过，让路由器试下一个通道（默认全支持）。 */
    fun supports(task: ExecutionTask): Boolean = true
}

/**
 * 有界任务队列：先进先出，同优先级按入队顺序；priority 越大越先执行。
 * 幂等：同一 idempotencyKey 在队里时重复入队返回 false，不占位置。
 * 线程安全；队列只放任务本身，执行状态不进队列。
 */
class ExecutionTaskQueue(private val maxSize: Int = 100) {
    private val lock = Any()
    private val deque = ArrayDeque<ExecutionTask>()
    private val keys = HashSet<String>()

    /** 入队成功 true；满了或 key 重复返回 false（调用方决定是丢弃还是稍后重试）。 */
    fun enqueue(task: ExecutionTask): Boolean = synchronized(lock) {
        if (deque.size >= maxSize || task.idempotencyKey in keys) return false
        deque.addLast(task)
        keys.add(task.idempotencyKey)
        true
    }

    /** 取出优先级最高、入队最早的任务；空队返回 null。 */
    fun poll(): ExecutionTask? = synchronized(lock) {
        if (deque.isEmpty()) return null
        var best = 0
        for (i in 1 until deque.size) {
            val a = deque[i]
            val b = deque[best]
            if (a.priority > b.priority ||
                (a.priority == b.priority && a.createdAtMs < b.createdAtMs)
            ) best = i
        }
        val task = deque.removeAt(best)
        keys.remove(task.idempotencyKey)
        task
    }

    fun peekAll(): List<ExecutionTask> = synchronized(lock) { deque.toList() }
    fun size(): Int = synchronized(lock) { deque.size }
    fun isEmpty(): Boolean = size() == 0
    fun clear() = synchronized(lock) { deque.clear(); keys.clear() }
}

/**
 * 路由器：按 [channels] 的顺序逐个尝试，某通道不支持或提交失败就降级
 * 到下一个；[fallback] 永远排在最后（一般是本地规则通道，离线兜底）。
 * [submit] 只对单个任务负责；[drain] 把队列排空，执行不掉的任务原样
 * 留在返回的 pending 列表里（不丢、不死循环、不无限重试）。
 */
class ExecutionRouter(
    private val channels: List<ExecutionChannel>,
    private val fallback: ExecutionChannel? = null,
) {
    /** 按序尝试，返回第一个成功的结果；全部失败则汇总每一次尝试的原因。 */
    suspend fun submit(task: ExecutionTask): ExecutionResult {
        val ordered = (channels + listOfNotNull(fallback)).distinctBy { it.id }
        val attempts = mutableListOf<String>()
        var lastChannel = ordered.firstOrNull()?.id ?: ChannelId.custom("custom")
        for (channel in ordered) {
            lastChannel = channel.id
            if (!channel.supports(task)) {
                attempts.add("${channel.displayName}：不支持此任务")
                continue
            }
            val result = runCatching { channel.submit(task) }.getOrElse {
                ExecutionResult.failed(channel.id, task, "通道异常：${it.message ?: "未知错误"}")
            }
            if (result.ok) return result
            attempts.add("${channel.displayName}：${result.detail}")
        }
        return ExecutionResult.failed(
            lastChannel, task,
            "全部通道失败：${attempts.joinToString("；")}",
        )
    }

    /**
     * 排空队列：每个任务最多尝试一轮；成功的出队，失败的进 pending 返回，
     * 调用方（定时器/通道恢复回调）稍后再 drain 一次。等待中的任务不阻塞。
     */
    suspend fun drain(queue: ExecutionTaskQueue): List<ExecutionTask> {
        val pending = mutableListOf<ExecutionTask>()
        while (true) {
            val task = queue.poll() ?: break
            val result = submit(task)
            if (!result.ok) pending.add(task)
            // 失败也继续排下一个：一个任务卡住不许堵住整条队列。
            delay(0)
        }
        return pending
    }
}
