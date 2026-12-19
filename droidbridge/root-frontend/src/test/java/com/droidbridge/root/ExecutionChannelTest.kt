package com.droidbridge.root

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ExecutionChannel 单测：解析 / 队列 / 路由降级 / MCP JSON 提取，全部纯函数，
 * 不依赖 Context / Compose / 真机 daemon。
 */
class ExecutionChannelTest {

    // ---- 解析 ----

    @Test
    fun parse_sendMessage_wechat() {
        val p = InstructionParser.parse("用微信给妹妹发消息：你好呀")
        assertEquals(InstructionKind.SEND_MESSAGE, p.kind)
        assertEquals("微信", p.app)
        assertEquals("com.tencent.mm", p.packageName)
        assertEquals("妹妹", p.contact)
        assertEquals("你好呀", p.text)
    }

    @Test
    fun parse_sendMessage_qq_shortForm() {
        val p = InstructionParser.parse("发QQ给羽：明天见")
        assertEquals(InstructionKind.SEND_MESSAGE, p.kind)
        assertEquals("QQ", p.app)
        assertEquals("com.tencent.mobileqq", p.packageName)
        assertEquals("羽", p.contact)
        assertEquals("明天见", p.text)
    }

    @Test
    fun parse_sendMessage_noApp() {
        val p = InstructionParser.parse("给妹妹发：早安")
        assertEquals(InstructionKind.SEND_MESSAGE, p.kind)
        assertEquals("妹妹", p.contact)
        assertEquals("早安", p.text)
        assertNull(p.packageName)
    }

    @Test
    fun parse_launchApp() {
        val p = InstructionParser.parse("打开微信")
        assertEquals(InstructionKind.LAUNCH_APP, p.kind)
        assertEquals("com.tencent.mm", p.packageName)
    }

    @Test
    fun parse_launchApp_unknownPackage_notGuessed() {
        val p = InstructionParser.parse("打开美团")
        assertEquals(InstructionKind.LAUNCH_APP, p.kind)
        assertNull(p.packageName) // 没确认过的包名不许编
    }

    @Test
    fun parse_tapAndInputAndKey() {
        assertEquals(InstructionKind.TAP_TEXT, InstructionParser.parse("点“发送”").kind)
        assertEquals("发送", InstructionParser.parse("点“发送”").text)
        assertEquals(InstructionKind.INPUT_TEXT, InstructionParser.parse("输入：你好").kind)
        assertEquals(InstructionKind.PRESS_KEY, InstructionParser.parse("返回").kind)
        assertEquals(4, InstructionParser.parse("返回").keyCode)
    }

    @Test
    fun parse_waitAndScreenshotAndCheckIn() {
        val wait = InstructionParser.parse("等5秒")
        assertEquals(InstructionKind.WAIT, wait.kind)
        assertEquals(5000L, wait.waitMs)
        assertEquals(InstructionKind.SCREENSHOT, InstructionParser.parse("看看屏幕").kind)
        val checkIn = InstructionParser.parse("每天早上9点游戏签到")
        assertEquals(InstructionKind.CHECK_IN, checkIn.kind)
        assertTrue(checkIn.confidence < 1f) // 宽松命中，置信度不高
    }

    @Test
    fun parse_unknown_keptRaw() {
        val p = InstructionParser.parse("帮我写一首关于春天的诗")
        assertEquals(InstructionKind.UNKNOWN, p.kind)
        assertEquals(0f, p.confidence)
        assertEquals("帮我写一首关于春天的诗", p.raw)
    }

    // ---- 队列 ----

    @Test
    fun queue_dedupByIdempotencyKey() {
        val q = ExecutionTaskQueue()
        val task = ExecutionTask.new("打开微信", ChannelId.LOCAL_RULES)
        assertTrue(q.enqueue(task))
        assertFalse(q.enqueue(task)) // 同一 key 重复入队被拒
        assertEquals(1, q.size())
    }

    @Test
    fun queue_priorityFirstThenFifo() {
        val q = ExecutionTaskQueue()
        val low = ExecutionTask.new("打开微信", ChannelId.LOCAL_RULES, priority = 0)
        val high = ExecutionTask.new("打开QQ", ChannelId.LOCAL_RULES, priority = 5)
        q.enqueue(low)
        q.enqueue(high)
        assertEquals(high.id, q.poll()?.id)
        assertEquals(low.id, q.poll()?.id)
        assertNull(q.poll())
    }

    @Test
    fun queue_bounded() {
        val q = ExecutionTaskQueue(maxSize = 2)
        assertTrue(q.enqueue(ExecutionTask.new("a", ChannelId.LOCAL_RULES)))
        assertTrue(q.enqueue(ExecutionTask.new("b", ChannelId.LOCAL_RULES)))
        assertFalse(q.enqueue(ExecutionTask.new("c", ChannelId.LOCAL_RULES)))
    }

    // ---- 路由 ----

    private class FakeChannel(
        override val id: ChannelId,
        override val displayName: String,
        private val result: ExecutionResult?,
        private val supported: Boolean = true,
    ) : ExecutionChannel {
        var submitted = 0
        override suspend fun health() = ChannelHealth(ChannelState.UP, "fake")
        override fun supports(task: ExecutionTask) = supported
        override suspend fun submit(task: ExecutionTask): ExecutionResult {
            submitted++
            return result ?: ExecutionResult.failed(id, task, "fake 失败")
        }
    }

    @Test
    fun router_fallsBackWhenFirstChannelFails() = runBlocking {
        val task = ExecutionTask.new("打开微信", ChannelId.CLOUD_MUSE)
        val cloud = FakeChannel(ChannelId.CLOUD_MUSE, "云端 Muse", null)
        val rules = FakeChannel(
            ChannelId.LOCAL_RULES, "本地规则（离线）",
            ExecutionResult.ok(ChannelId.LOCAL_RULES, task, "本地已执行"),
        )
        val router = ExecutionRouter(listOf(cloud, rules), fallback = rules)
        val result = router.submit(task)
        assertTrue(result.ok)
        assertEquals(ChannelId.LOCAL_RULES, result.channel)
        assertEquals(1, cloud.submitted)
        assertEquals(1, rules.submitted)
    }

    @Test
    fun router_allDown_reportsEveryAttempt() = runBlocking {
        val task = ExecutionTask.new("打开微信", ChannelId.CLOUD_MUSE)
        val cloud = FakeChannel(ChannelId.CLOUD_MUSE, "云端 Muse", null)
        val rules = FakeChannel(ChannelId.LOCAL_RULES, "本地规则（离线）", null)
        val result = ExecutionRouter(listOf(cloud, rules), fallback = rules).submit(task)
        assertFalse(result.ok)
        assertTrue(result.detail.contains("云端 Muse"))
        assertTrue(result.detail.contains("本地规则"))
    }

    @Test
    fun router_skipsUnsupportedChannel() = runBlocking {
        val task = ExecutionTask.new("每天早上9点游戏签到", ChannelId.CLOUD_MUSE)
        val rules = FakeChannel(
            ChannelId.LOCAL_RULES, "本地规则（离线）",
            ExecutionResult.ok(ChannelId.LOCAL_RULES, task, "ok"), supported = false,
        )
        val model = FakeChannel(
            ChannelId.LOCAL_MODEL, "本地智能体",
            ExecutionResult.async(ChannelId.LOCAL_MODEL, task, "已委派"),
        )
        val result = ExecutionRouter(listOf(rules, model)).submit(task)
        assertTrue(result.ok)
        assertTrue(result.async)
        assertEquals(0, rules.submitted)
    }

    @Test
    fun router_drain_keepsFailedTasksPending() = runBlocking {
        val q = ExecutionTaskQueue()
        q.enqueue(ExecutionTask.new("打开微信", ChannelId.CLOUD_MUSE))
        val down = FakeChannel(ChannelId.CLOUD_MUSE, "云端 Muse", null)
        val router = ExecutionRouter(listOf(down))
        val pending = router.drain(q)
        assertEquals(1, pending.size)
        assertTrue(q.isEmpty()) // 已出队，失败任务在 pending 里，不丢
    }

    // ---- MCP JSON 提取 ----

    @Test
    fun mcpJson_extractors() {
        val observe = """{"observation_id":"123e4567-e89b-12d3-a456-426614174000","display_id":7,"ocr_blocks":[{"text":"妹妹","bounds":{"left":100,"top":200,"right":300,"bottom":260},"confidence":0.99},{"text":"发送","bounds":{"left":900,"top":2200,"right":1000,"bottom":2280},"confidence":0.95}]}"""
        assertEquals("123e4567-e89b-12d3-a456-426614174000", McpJson.observationId(observe))
        assertEquals(7, McpJson.displayId(observe))
        val hits = McpJson.ocrHits(observe, "发送")
        assertEquals(1, hits.size)
        assertEquals(950, hits[0].centerX)
        assertEquals(2240, hits[0].centerY)
        assertTrue(McpJson.ocrHits(observe, "不存在").isEmpty())
        assertFalse(McpJson.isError(observe))
        assertTrue(McpJson.isError("""{"isError":true}"""))
    }

    @Test
    fun mcpJson_escapeRoundTrip() {
        val raw = "你好\"妹妹\"\n明天见\\"
        assertEquals(raw, McpJson.unescape(McpJson.escape(raw)))
    }
}
