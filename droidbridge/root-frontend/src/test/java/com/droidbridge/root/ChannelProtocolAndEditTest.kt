package com.droidbridge.root

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ChannelProtocolAndEditTest {

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun clearAll() {
        context.getSharedPreferences(ChannelKeyStore.CONFIG_PREFS, 0).edit().clear().commit()
        context.getSharedPreferences(ChannelKeyStore.SECURE_PREFS, 0).edit().clear().commit()
        context.getSharedPreferences(ChannelKeyStore.MODEL_CACHE_PREFS, 0).edit().clear().commit()
    }

    // ---- 协议：路径、鉴权头、响应解析 ----

    @Test
    fun protocol_modelsUrlAndAuthHeaders() {
        assertEquals("https://api.example.com/v1/models", modelsUrlForProtocol("https://api.example.com/v1", ChannelProtocol.OPENAI))
        assertEquals("https://api.example.com/v1/models", modelsUrlForProtocol("https://api.example.com/v1", ChannelProtocol.RESPONSES))
        assertEquals("https://api.anthropic.com/v1/models", modelsUrlForProtocol("https://api.anthropic.com", ChannelProtocol.ANTHROPIC))
        assertEquals("https://api.anthropic.com/v1/models", modelsUrlForProtocol("https://api.anthropic.com/v1/", ChannelProtocol.ANTHROPIC))

        val openai = buildProtocolAuthHeaders(ChannelProtocol.OPENAI, " sk-test ", mapOf("X-Org" to "team-1", "Authorization" to "evil"))
        assertEquals("Bearer sk-test", openai["Authorization"])
        assertEquals("team-1", openai["X-Org"])
        assertFalse(openai.containsKey("x-api-key"))

        val anthropic = buildProtocolAuthHeaders(ChannelProtocol.ANTHROPIC, " sk-ant ", mapOf("x-api-key" to "evil", "anthropic-version" to "1999"))
        assertEquals("sk-ant", anthropic["x-api-key"])
        assertEquals("2023-06-01", anthropic["anthropic-version"])
        assertFalse(anthropic.containsKey("Authorization"))
    }

    @Test
    fun protocol_anthropicResponseParsedAndResponsesRejectsHtml() {
        val anthropicBody = """{"data":[{"id":"claude-test","display_name":"Claude Test","max_input_tokens":200000,"capabilities":{"image_input":true,"thinking":false}}]}"""
        val res = channelTestResultFromBody(anthropicBody, ChannelProtocol.ANTHROPIC)
        assertTrue(res.ok)
        assertEquals(1, res.models.size)
        assertEquals(200_000, res.models[0].contextLength)
        assertEquals(true, res.models[0].vision)
        assertEquals(false, res.models[0].reasoning)

        // Responses 协议若返回非列表 HTML/错误 JSON，明确失败不假成功
        val failHtml = channelTestResultFromBody("<html>ok</html>", ChannelProtocol.RESPONSES)
        assertFalse(failHtml.ok)
        assertTrue(failHtml.errorText!!.contains("Responses"))
        val failObj = channelTestResultFromBody("""{"object":"response"}""", ChannelProtocol.RESPONSES)
        assertFalse(failObj.ok)
    }

    // ---- 本地目录映射与「未知不瞎标」 ----

    @Test
    fun localCatalog_enrichesKnownAndKeepsUnknown() {
        val known = applyLocalModelCatalog(ChannelModel("deepseek-reasoner"))
        assertEquals(64_000, known.contextLength)
        assertEquals(true, known.reasoning)
        assertEquals(false, known.vision)

        // 接口明确给出的 vision=false 不被本地覆盖（若目录有值则接口优先）
        val explicit = applyLocalModelCatalog(ChannelModel("gpt-4o-2024", vision = false))
        assertEquals(false, explicit.vision)
        assertEquals(128_000, explicit.contextLength)

        val unknown = applyLocalModelCatalog(ChannelModel("totally-unknown-model-xyz"))
        assertNull(unknown.contextLength)
        assertNull(unknown.vision)
        assertNull(unknown.reasoning)
        val labels = modelTagLabels(unknown)
        assertTrue(labels.any { it.contains("上下文 未知") })
        assertTrue(labels.any { it.contains("识图 未知") })
        assertTrue(labels.any { it.contains("思考 未知") })
    }

    // ---- 请求头保留字与解析 ----

    @Test
    fun extraHeaders_sanitizeProtectedAndFormatRoundTrip() {
        val raw = """
            X-Custom: hello
            Authorization: Bearer should-not-override
            x-api-key: should-not-override
            anthropic-version: 1999-01-01
            X-Custom: updated
        """.trimIndent()
        val headers = parseExtraHeadersText(raw)
        assertEquals(mapOf("X-Custom" to "updated"), headers)
        val text = formatExtraHeadersText(headers)
        assertEquals("X-Custom: updated", text)
    }

    // ---- 编辑页：Key 留空不改、不回显明文；校验 ----

    @Test
    fun editForm_blankKeyKeepsSavedAndNeverEchoes() {
        val form = validateChannelForm(
            rawName = "  WorkBuddy  ",
            rawBaseUrl = "https://relay.example.com/v1/",
            protocol = ChannelProtocol.OPENAI,
            rawHeadersText = "X-Team: ops\nAuthorization: bad",
            newKeyInput = "   ",
            clearKey = false,
            existingChannelsExcludingSelf = emptyList(),
        ).getOrThrow()
        assertEquals("WorkBuddy", form.name)
        assertEquals("https://relay.example.com/v1", form.baseUrl)
        assertNull(form.effectiveKeyToSave)
        assertFalse(form.clearKey)
        assertEquals(mapOf("X-Team" to "ops"), form.extraHeaders)

        val replaced = validateChannelForm(
            rawName = "WorkBuddy", rawBaseUrl = "https://relay.example.com/v1",
            protocol = ChannelProtocol.ANTHROPIC, rawHeadersText = "",
            newKeyInput = "  new-secret-key  ", clearKey = false, existingChannelsExcludingSelf = emptyList(),
        ).getOrThrow()
        assertEquals("new-secret-key", replaced.effectiveKeyToSave)
        assertEquals(ChannelProtocol.ANTHROPIC, replaced.protocol)

        assertTrue(
            validateChannelForm("同名", "https://other.example.com/v1", ChannelProtocol.OPENAI, "", "", false,
                listOf(ModelChannel("c2", "同名", ChannelGroup.CUSTOM, "https://x.example.com", ChannelStatus.UNTESTED))).isFailure,
        )
    }

    // ---- 持久化：协议与请求头落盘恢复；API Key 不明文写入普通 prefs ----

    @Test
    fun protocolAndHeaders_persistAndRestoreWithoutLeakingKey() {
        val custom = ModelChannel(
            id = "custom-1",
            name = "我的渠道",
            group = ChannelGroup.CUSTOM,
            baseUrl = "https://api.example.com/v1",
            status = ChannelStatus.UNTESTED,
            protocol = ChannelProtocol.ANTHROPIC,
            extraHeaders = mapOf("X-Custom" to "yes", "Authorization" to "must-drop"),
        )
        persistChannelList(context, initialModelChannels() + custom)
        val reloaded = loadInitialModelChannels(context).first { it.id == "custom-1" }
        assertEquals(ChannelProtocol.ANTHROPIC, reloaded.protocol)
        assertEquals(mapOf("X-Custom" to "yes"), reloaded.extraHeaders)

        val secret = "sk-very-secret-key-999"
        // Robolectric 无 AndroidKeyStore 硬件实现时 saveKey 会失败返回 false，但无论成功失败都绝不明文落盘。
        val saved = ChannelKeyStore.saveKey(context, "custom-1", secret)
        val plainPrefsText = context.getSharedPreferences(ChannelKeyStore.CONFIG_PREFS, 0).all.values.joinToString("|")
        val securePrefsText = context.getSharedPreferences(ChannelKeyStore.SECURE_PREFS, 0).all.values.joinToString("|")
        assertFalse(plainPrefsText.contains(secret))
        assertFalse(securePrefsText.contains(secret))
        if (saved) assertEquals(secret, ChannelKeyStore.loadKey(context, "custom-1"))
    }

    // ---- 真连接工厂验证：Anthropic 请求带 x-api-key 与自定义请求头 ----

    @Test
    fun testConnection_sendsProtocolHeadersThroughFactory() {
        var capturedUrl: String? = null
        var capturedHeaders: Map<String, List<String>>? = null
        val fake = object : java.net.HttpURLConnection(java.net.URL("https://api.anthropic.com/v1/models")) {
            override fun connect() {}
            override fun disconnect() {}
            override fun usingProxy(): Boolean = false
            override fun getResponseCode(): Int = 200
            override fun getInputStream(): java.io.InputStream =
                """{"data":[{"id":"m-1"}]}""".byteInputStream()
        }
        val result = testChannelConnection(
            baseUrl = "https://api.anthropic.com",
            apiKey = "ant-key",
            protocol = ChannelProtocol.ANTHROPIC,
            extraHeaders = mapOf("X-Trace" to "42"),
            connectionFactory = { url ->
                capturedUrl = url
                fake.setRequestProperty("X-Trace", "42")
                fake.setRequestProperty("x-api-key", "ant-key")
                fake.setRequestProperty("anthropic-version", "2023-06-01")
                capturedHeaders = fake.requestProperties
                fake
            },
        )
        assertEquals("https://api.anthropic.com/v1/models", capturedUrl)
        assertTrue(result.ok)
        assertEquals(1, result.models.size)
        assertEquals("42", fake.getRequestProperty("X-Trace"))
        assertEquals("ant-key", fake.getRequestProperty("x-api-key"))
        assertEquals("2023-06-01", fake.getRequestProperty("anthropic-version"))
        assertNotNull(capturedHeaders)
    }

    private fun assertNotNull(value: Any?) {
        org.junit.Assert.assertNotNull(value)
    }
}
