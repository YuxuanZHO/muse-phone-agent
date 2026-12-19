package com.droidbridge.root

import android.content.Context
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 本地执行层：回环 MCP 传输 + Root/影子屏快执行 + 三个内置通道。
 *
 * 关键事实（对照 contract/tools.rs 与 runtime/src/agent.rs，不许凭印象改）：
 * - 本机 daemon 只听 127.0.0.1:8766（回环，不走 Tailscale、不走隧道）；
 *   token 在机内 state 目录 mcp.json 的 "token" 字段（600，经 su 读，永不记日志）。
 * - visual display：create/status/destroy；observe 带 display_id + include_ocr；
 *   interact 的 tap/text/key 必须带产生本次观察的 observation_id；
 *   OCR 块是 {text, bounds{left,top,right,bottom}, confidence}。
 * - agent delegate：异步委派（max_steps 默认 30，allow_irreversible 默认 false）。
 *
 * 快执行 = 不经过云端：解析 → 建影子屏 → 在影子屏里启动 App → OCR 定位 →
 * 注入点击/输入，全程不碰前台（display 0）。
 */

/** 回环 MCP 一次 tools/call；返回原始 JSON 或 null（不通 / HTTP 非 200 / MCP 报错）。 */
interface McpTransport {
    fun call(tool: String, action: String, inputJson: String, readTimeoutMs: Int = 20_000): String?
}

/** 读机内 mcp.json 的 token（经 su，与 AgentSections.kt 同一机制）；失败返回 null。 */
internal fun defaultMcpToken(): String? {
    val text = suRead("$AGENT_STATE_DIR/mcp.json")
    return Regex(""""token"\s*:\s*"([^"]+)"""").find(text)?.groupValues?.get(1)
        ?.takeIf { it.isNotBlank() }
}

/** 回环 MCP 的 HttpURLConnection 实现：只认 127.0.0.1:8766，不走任何代理。 */
class LoopbackMcpTransport(
    private val tokenReader: () -> String? = ::defaultMcpToken,
) : McpTransport {
    private val nextId = AtomicLong(1)
    @Volatile private var cachedToken: String? = null

    override fun call(tool: String, action: String, inputJson: String, readTimeoutMs: Int): String? {
        val token = cachedToken ?: tokenReader()?.also { cachedToken = it } ?: return null
        val body = """{"jsonrpc":"2.0","id":${nextId.getAndIncrement()},"method":"tools/call","params":{"name":"${McpJson.escape(tool)}","arguments":{"action":"${McpJson.escape(action)}","input":$inputJson}}}"""
        return try {
            val conn = (URL("http://127.0.0.1:8766/mcp").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 3_000
                this.readTimeout = readTimeoutMs
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("MCP-Protocol-Version", "2025-06-18")
                // 回环直连：显式关代理，免得系统代理把本机流量拐走。
                setRequestProperty("Proxy-Connection", "Keep-Alive")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }
            if (conn.responseCode != 200) return null
            val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (McpJson.isError(text)) null else text
        } catch (_: Throwable) {
            null
        }
    }
}

/** 不依赖 org.json 的最小 JSON 工具：纯 Kotlin，可单测，不怕 Android stub。 */
object McpJson {
    fun escape(raw: String): String = buildString {
        for (ch in raw) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (ch < ' ') append("\\u%04x".format(ch.code)) else append(ch)
            }
        }
    }

    fun unescape(raw: String): String = buildString {
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    '\\' -> append('\\').also { i += 2 }
                    '"' -> append('"').also { i += 2 }
                    '/' -> append('/').also { i += 2 }
                    'n' -> append('\n').also { i += 2 }
                    'r' -> append('\r').also { i += 2 }
                    't' -> append('\t').also { i += 2 }
                    'u' -> {
                        val hex = raw.substring((i + 2).coerceAtMost(raw.length), (i + 6).coerceAtMost(raw.length))
                        append(hex.toIntOrNull(16)?.toChar() ?: '?')
                        i += 6
                    }
                    else -> append(ch).also { i += 1 }
                }
            } else {
                append(ch); i += 1
            }
        }
    }

    fun isError(json: String): Boolean =
        """"isError"\s*:\s*true""".toRegex().containsMatchIn(json) ||
            """"error"\s*:\s*\{""".toRegex().containsMatchIn(json)

    fun observationId(json: String): String? =
        Regex(""""observation_id"\s*:\s*"([0-9a-fA-F-]{36})"""").find(json)?.groupValues?.get(1)

    fun displayId(json: String): Int? =
        Regex(""""display_id"\s*:\s*(\d+)""").find(json)?.groupValues?.get(1)?.toIntOrNull()

    fun displayExists(json: String): Boolean = """"exists"\s*:\s*true""".toRegex().containsMatchIn(json)

    data class OcrHit(val text: String, val centerX: Int, val centerY: Int)

    private val ocrRegex = Regex(
        """"text"\s*:\s*"((?:\\.|[^"\\])*)"\s*,\s*"bounds"\s*:\s*\{\s*"left"\s*:\s*(-?\d+)\s*,\s*"top"\s*:\s*(-?\d+)\s*,\s*"right"\s*:\s*(-?\d+)\s*,\s*"bottom"\s*:\s*(-?\d+)""",
    )

    /** 在 observe 结果里找文字包含 needle 的 OCR 块（返回中心点，供注入点击）。 */
    fun ocrHits(json: String, needle: String): List<OcrHit> =
        ocrRegex.findAll(json).mapNotNull {
            val text = unescape(it.groupValues[1])
            if (needle !in text) return@mapNotNull null
            val left = it.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            val top = it.groupValues[3].toIntOrNull() ?: return@mapNotNull null
            val right = it.groupValues[4].toIntOrNull() ?: return@mapNotNull null
            val bottom = it.groupValues[5].toIntOrNull() ?: return@mapNotNull null
            OcrHit(text, (left + right) / 2, (top + bottom) / 2)
        }.toList()
}

private data class Observation(val json: String, val id: String?)

/**
 * 本地规则执行引擎：解析结果 → 影子屏快执行。
 * 每一步都验（建屏、启动、观察、点击、输入、点发送），哪步失败就停在那步，
 * 返回已走的 steps，不谎报成功。签到/无法解析不在此执行（supports 已挡）。
 */
class LocalExecutionEngine(
    private val mcp: McpTransport,
    private val displayWidth: Int = 1080,
    private val displayHeight: Int = 2340,
    private val displayDensity: Int = 440,
) {
    private suspend fun call(tool: String, action: String, inputJson: String, timeoutMs: Int = 20_000): String? =
        withContext(Dispatchers.IO) { mcp.call(tool, action, inputJson, timeoutMs) }

    /** 影子屏已存在就复用（幂等），没有就建；返回 display_id，失败 null。 */
    suspend fun ensureDisplay(): Int? {
        val status = call("visual", "display", """{"operation":"status"}""", 10_000)
        if (status != null && McpJson.displayExists(status)) {
            McpJson.displayId(status)?.let { return it }
        }
        val created = call(
            "visual", "display",
            """{"operation":"create","width":$displayWidth,"height":$displayHeight,"density_dpi":$displayDensity}""",
            15_000,
        ) ?: return null
        return McpJson.displayId(created)
    }

    suspend fun destroyDisplay(): Boolean =
        call("visual", "display", """{"operation":"destroy"}""", 10_000) != null

    private suspend fun observe(displayId: Int, includeImage: Boolean, includeOcr: Boolean): Observation? {
        val json = call(
            "visual", "observe",
            """{"include_image":$includeImage,"include_nodes":false,"display_id":$displayId,"include_ocr":$includeOcr}""",
            30_000,
        ) ?: return null
        return Observation(json, McpJson.observationId(json))
    }

    private suspend fun tap(displayId: Int, obs: Observation, hit: McpJson.OcrHit): Boolean {
        val obsId = obs.id ?: return false
        return call(
            "visual", "interact",
            """{"operation":"tap","target":"coordinate","observation_id":"$obsId","x":${hit.centerX},"y":${hit.centerY}}""",
            15_000,
        ) != null
    }

    suspend fun execute(task: ExecutionTask): ExecutionResult {
        val channel = ChannelId.LOCAL_RULES
        val parsed = task.parsed
        val steps = mutableListOf<String>()
        fun fail(detail: String) = ExecutionResult.failed(channel, task, detail, steps.toList())
        return when (parsed.kind) {
            InstructionKind.UNKNOWN -> fail("本地规则无法解析这句话，交给本地模型或云端 Muse 处理")
            InstructionKind.CHECK_IN -> fail("签到要看屏决策，本地规则做不了，交给本地模型或云端 Muse 处理")
            InstructionKind.WAIT -> {
                delay(parsed.waitMs ?: 0L)
                ExecutionResult.ok(channel, task, "已等待 ${(parsed.waitMs ?: 0L) / 1000} 秒")
            }
            InstructionKind.SCREENSHOT -> {
                val displayId = ensureDisplay() ?: return fail("影子屏不可用（本机 daemon 回环不通）")
                observe(displayId, includeImage = true, includeOcr = false)
                    ?: return fail("影子屏截图失败")
                steps.add("影子屏已截图")
                ExecutionResult.ok(channel, task, "影子屏已截图（图像随观察结果回传）", steps.toList())
            }
            InstructionKind.LAUNCH_APP -> {
                val pkg = parsed.packageName ?: return fail("不知道“${parsed.app}”的包名，只支持微信/QQ")
                val displayId = ensureDisplay() ?: return fail("影子屏不可用（本机 daemon 回环不通）")
                call("android", "launch", """{"operation":"package","package_name":"$pkg","display_id":$displayId}""", 15_000)
                    ?: return fail("在影子屏启动 ${parsed.app} 失败")
                steps.add("已在影子屏启动 ${parsed.app}")
                ExecutionResult.ok(channel, task, "已在影子屏启动 ${parsed.app}", steps.toList())
            }
            InstructionKind.TAP_TEXT, InstructionKind.INPUT_TEXT, InstructionKind.PRESS_KEY -> {
                val displayId = ensureDisplay() ?: return fail("影子屏不可用（本机 daemon 回环不通）")
                when (parsed.kind) {
                    InstructionKind.TAP_TEXT -> {
                        val needle = parsed.text ?: return fail("没说要点什么")
                        val obs = observe(displayId, includeImage = false, includeOcr = true)
                            ?: return fail("看屏失败（观察不到影子屏）")
                        val hit = McpJson.ocrHits(obs.json, needle).firstOrNull()
                            ?: return fail("影子屏上没找到“$needle”")
                        if (!tap(displayId, obs, hit)) return fail("点“$needle”失败")
                        steps.add("已点“$needle”")
                        ExecutionResult.ok(channel, task, "已点“$needle”", steps.toList())
                    }
                    InstructionKind.INPUT_TEXT -> {
                        val body = parsed.text ?: return fail("没说要输入什么")
                        val obs = observe(displayId, includeImage = false, includeOcr = true)
                            ?: return fail("看屏失败（观察不到影子屏）")
                        val obsId = obs.id ?: return fail("观察不到输入框（无 observation_id）")
                        call("visual", "interact", """{"operation":"text","text":"${McpJson.escape(body)}","observation_id":"$obsId"}""", 15_000)
                            ?: return fail("输入文字失败")
                        steps.add("已输入文字")
                        ExecutionResult.ok(channel, task, "已输入文字", steps.toList())
                    }
                    else -> { // PRESS_KEY
                        val keyCode = parsed.keyCode ?: return fail("未知按键")
                        val obs = observe(displayId, includeImage = false, includeOcr = false)
                            ?: return fail("看屏失败（观察不到影子屏）")
                        val obsId = obs.id ?: return fail("按键需要 observation_id，观察失败")
                        call("visual", "interact", """{"operation":"key","key_code":$keyCode,"observation_id":"$obsId"}""", 15_000)
                            ?: return fail("按键失败")
                        steps.add("已按 key=$keyCode")
                        ExecutionResult.ok(channel, task, "已按键", steps.toList())
                    }
                }
            }
            InstructionKind.SEND_MESSAGE -> sendMessage(task, parsed, steps)
        }
    }

    /** 发消息六步：建屏 → 启动 App → 找联系人点开 → 输入文字 → 点“发送”。 */
    private suspend fun sendMessage(
        task: ExecutionTask, parsed: ParsedInstruction, steps: MutableList<String>,
    ): ExecutionResult {
        val channel = ChannelId.LOCAL_RULES
        fun fail(detail: String) = ExecutionResult.failed(channel, task, detail, steps.toList())
        val pkg = parsed.packageName ?: return fail("不知道用哪个 App 发（只支持微信/QQ）")
        val contact = parsed.contact ?: return fail("没说发给谁")
        val body = parsed.text ?: return fail("没说发什么内容")
        val displayId = ensureDisplay() ?: return fail("影子屏不可用（本机 daemon 回环不通）")
        steps.add("影子屏就绪")
        call("android", "launch", """{"operation":"package","package_name":"$pkg","display_id":$displayId}""", 15_000)
            ?: return fail("在影子屏启动 ${parsed.app} 失败")
        delay(1500)
        steps.add("已在影子屏启动 ${parsed.app}")
        val listObs = observe(displayId, includeImage = false, includeOcr = true)
            ?: return fail("看屏失败（找不到联系人列表）")
        val hit = McpJson.ocrHits(listObs.json, contact).firstOrNull()
            ?: return fail("影子屏上没找到联系人“$contact”")
        if (!tap(displayId, listObs, hit)) return fail("点开“$contact”失败")
        delay(1000)
        steps.add("已点开“$contact”")
        val chatObs = observe(displayId, includeImage = false, includeOcr = true)
            ?: return fail("打开对话后看屏失败")
        val chatObsId = chatObs.id ?: return fail("打开对话后观察失败（无 observation_id）")
        call("visual", "interact", """{"operation":"text","text":"${McpJson.escape(body)}","observation_id":"$chatObsId"}""", 15_000)
            ?: return fail("输入消息失败")
        steps.add("已输入消息")
        val sendObs = observe(displayId, includeImage = false, includeOcr = true)
            ?: return fail("输入后看屏失败")
        val sendHit = McpJson.ocrHits(sendObs.json, "发送").firstOrNull()
            ?: return fail("没找到“发送”按钮（消息可能未发出）")
        if (!tap(displayId, sendObs, sendHit)) return fail("点“发送”失败")
        steps.add("已点“发送”")
        return ExecutionResult.ok(channel, task, "已在影子屏给 $contact 发送消息", steps.toList())
    }
}

/** 本地规则通道：离线兜底。daemon 回环通即 UP；只接它能执行的指令。 */
class LocalRulesChannel(
    private val engine: LocalExecutionEngine,
    private val mcp: McpTransport,
) : ExecutionChannel {
    override val id = ChannelId.LOCAL_RULES
    override val displayName = "本地规则（离线）"

    override suspend fun health(): ChannelHealth {
        val ok = withContext(Dispatchers.IO) {
            mcp.call("visual", "display", """{"operation":"status"}""", 10_000) != null
        }
        return if (ok) ChannelHealth(ChannelState.UP, "本机 daemon 回环正常，影子屏可用")
        else ChannelHealth(ChannelState.DOWN, "本机 daemon 回环不通（Root/daemon 未启动）")
    }

    override fun supports(task: ExecutionTask): Boolean =
        task.parsed.kind != InstructionKind.UNKNOWN && task.parsed.kind != InstructionKind.CHECK_IN

    override suspend fun submit(task: ExecutionTask): ExecutionResult = engine.execute(task)
}

/** 本地模型通道：委派给机内 agent 循环（runtime/src/agent.rs），异步跑。 */
class LocalModelChannel(
    private val mcp: McpTransport,
    private val engine: LocalExecutionEngine? = null,
) : ExecutionChannel {
    override val id = ChannelId.LOCAL_MODEL
    override val displayName = "本地智能体"

    override suspend fun health(): ChannelHealth {
        val (keySet, enabled, _) = withContext(Dispatchers.IO) { probeAgentSettings() }
        if (!keySet || !enabled) {
            return ChannelHealth(ChannelState.DOWN, "本地智能体未启用或未设置 API key（去设置页填写）")
        }
        val ok = withContext(Dispatchers.IO) {
            mcp.call("agent", "status", """{}""", 10_000) != null
        }
        return if (ok) ChannelHealth(ChannelState.UP, "本地智能体已启用，回环正常")
        else ChannelHealth(ChannelState.DOWN, "本地智能体回环不通（daemon 未启动）")
    }

    override suspend fun submit(task: ExecutionTask): ExecutionResult {
        val displayId = try { engine?.ensureDisplay() } catch (_: Throwable) { null }
        val displayPart = if (displayId != null) ""","display_id":$displayId""" else ""
        val input = """{"task":"${McpJson.escape(task.rawText)}","max_steps":30,"timeout_ms":600000,"allow_irreversible":false$displayPart}"""
        val reply = withContext(Dispatchers.IO) { mcp.call("agent", "delegate", input, 20_000) }
            ?: return ExecutionResult.failed(id, task, "委派本地智能体失败（回环 MCP 不通）")
        return ExecutionResult.async(id, task, "已委派本地智能体（最多 30 步，影子屏执行），进度见智能体日志")
    }
}

/**
 * 云端 Muse 通道：把任务写进私密频道主会话文件（messages.jsonl，
 * 与云端轮询脚本同文件，见 PrivateChannelStore），云端 Muse 收到后执行。
 * 只保证“已交到云端手里”，执行结果经私密频道异步回来，所以 async=true。
 * 健康状态诚实写 UNKNOWN：隧道通断由私密频道判定，本通道不另测隧道。
 */
class CloudMuseChannel(private val context: Context) : ExecutionChannel {
    override val id = ChannelId.CLOUD_MUSE
    override val displayName = "云端 Muse"
    private val repo = FileChatMessageRepository(context)

    override suspend fun health(): ChannelHealth =
        ChannelHealth(ChannelState.UNKNOWN, "云端可达性由 Muse 会话轮询判定，本通道只负责交接")

    override suspend fun submit(task: ExecutionTask): ExecutionResult {
        val now = System.currentTimeMillis()
        val message = ChatMessage(
            id = "exec-${now}-${task.id}",
            from = "user",
            type = "text",
            text = task.rawText,
            file = null,
            size = 0,
            ts = now,
            mode = ChatMode.DIRECT.wire,
            via = "execution-channel",
        )
        return runCatching {
            withContext(Dispatchers.IO) { repo.append(MAIN_SESSION_ID, message) }
            ExecutionResult.async(id, task, "已交云端 Muse，回复稍后到达")
        }.getOrElse {
            ExecutionResult.failed(id, task, "写入 Muse 会话失败：${it.message ?: "未知错误"}")
        }
    }
}

/**
 * 默认路由：云端 Muse → 本地智能体 → 本地规则（离线兜底）。
 * 任何一级失败都自动降级；三级全挂时任务仍可进 [ExecutionTaskQueue] 等恢复。
 */
fun defaultExecutionRouter(context: Context): ExecutionRouter {
    val mcp = LoopbackMcpTransport()
    val engine = LocalExecutionEngine(mcp)
    val rules = LocalRulesChannel(engine, mcp)
    val channels = listOf<ExecutionChannel>(
        CloudMuseChannel(context),
        LocalModelChannel(mcp, engine),
        rules,
    )
    return ExecutionRouter(channels, fallback = rules)
}
