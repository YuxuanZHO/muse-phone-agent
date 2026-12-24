package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ModelChannels 纯函数单测：baseUrl 规范化、URL 拼接、host 提取、
 * /models JSON 解析、HTTP 错误分类、API Key 脱敏、默认模型失效回退。
 * parseModelsJson 依赖 org.json，故用 Robolectric 提供真实实现。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ModelChannelsTest {

    // ---- normalizeBaseUrl ----

    @Test
    fun normalizeBaseUrl_httpsTrimsAndDropsTrailingSlashes() {
        assertEquals(
            "https://api.example.com/v1",
            normalizeBaseUrl("  https://api.example.com/v1///  ").getOrNull(),
        )
        assertEquals(
            "https://api.example.com",
            normalizeBaseUrl("HTTPS://api.example.com/").getOrNull(),
        )
    }

    @Test
    fun normalizeBaseUrl_rejectsHttp() {
        val r = normalizeBaseUrl("http://api.example.com/v1")
        assertTrue(r.isFailure)
        assertTrue(r.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun normalizeBaseUrl_rejectsBlankAndMalformed() {
        assertTrue(normalizeBaseUrl("").isFailure)
        assertTrue(normalizeBaseUrl("   ").isFailure)
        assertTrue(normalizeBaseUrl("not a url").isFailure)
        assertTrue(normalizeBaseUrl("https:///v1").isFailure)
    }

    // ---- joinUrl ----

    @Test
    fun joinUrl_neverProducesDoubleSlash() {
        assertEquals(
            "https://api.example.com/v1/models",
            joinUrl("https://api.example.com/v1/", "/models"),
        )
        assertEquals(
            "https://api.example.com/v1/models",
            joinUrl("https://api.example.com/v1", "models"),
        )
        assertEquals(
            "https://api.example.com/v1/models",
            joinUrl(" https://api.example.com/v1// ", " ///models "),
        )
    }

    @Test
    fun joinUrl_handlesEmptySides() {
        assertEquals("https://api.example.com", joinUrl("https://api.example.com/", ""))
        assertEquals("models", joinUrl("", "/models"))
        assertEquals("", joinUrl("", ""))
    }

    // ---- channelHost ----

    @Test
    fun channelHost_extractsHostFromHttps() {
        assertEquals("api.example.com", channelHost("https://api.example.com/v1"))
        assertEquals("api.example.com", channelHost("  HTTPS://api.example.com:8443/v1 "))
        assertNull(channelHost("http://api.example.com/v1"))
        assertNull(channelHost("https:///v1"))
        assertNull(channelHost("not a url"))
        assertNull(channelHost(""))
    }

    // ---- parseModelsJson ----

    @Test
    fun parseModelsJson_dedupesByIdKeepingFirst() {
        val list = parseModelsJson(
            """
            {"data":[
              {"id":"m1","display_name":"First"},
              {"id":" m1 ","display_name":"Duplicate"},
              {"id":"m2"}
            ]}
            """.trimIndent(),
        )
        assertEquals(listOf("m1", "m2"), list.map { it.id })
        assertEquals("First", list[0].displayName)
    }

    @Test
    fun parseModelsJson_missingFieldsStayNull() {
        val list = parseModelsJson("""{"data":[{"id":"bare"}]}""")
        assertEquals(1, list.size)
        val m = list[0]
        assertEquals("bare", m.id)
        assertNull(m.displayName)
        assertNull(m.contextLength)
        assertNull(m.vision)
        assertNull(m.reasoning)
    }

    @Test
    fun parseModelsJson_readsOptionalFieldsAndAliases() {
        val list = parseModelsJson(
            """
            {"data":[
              {"id":"a","display_name":" A ","context_length":128000,
               "vision":true,"reasoning":"false"},
              {"id":"b","contextWindow":64000,
               "supports_vision":false,"supports_reasoning":true},
              {"id":"c","context_length":0,"vision":"yes"}
            ]}
            """.trimIndent(),
        )
        assertEquals(3, list.size)
        assertEquals("A", list[0].displayName)
        assertEquals(128000, list[0].contextLength)
        assertEquals(true, list[0].vision)
        assertEquals(false, list[0].reasoning)
        assertEquals(64000, list[1].contextLength)
        assertEquals(false, list[1].vision)
        assertEquals(true, list[1].reasoning)
        assertNull(list[2].contextLength)
        assertNull(list[2].vision)
    }

    @Test
    fun parseModelsJson_badJsonOrMissingDataReturnsEmpty() {
        assertTrue(parseModelsJson("not json").isEmpty())
        assertTrue(parseModelsJson("{}").isEmpty())
        assertTrue(parseModelsJson("""{"data":{"id":"x"}}""").isEmpty())
        assertNull(parseModelsJsonOrNull("not json"))
        assertNull(parseModelsJsonOrNull("<html>login</html>"))
        assertNull(parseModelsJsonOrNull("{}"))
        assertNull(parseModelsJsonOrNull("""{"error":{"message":"unauthorized"}}"""))
        assertNull(parseModelsJsonOrNull("""{"data":{"id":"x"}}"""))
        // data 数组本身合法但无有效 id：属于合法 0 模型，而非格式失败
        assertEquals(emptyList<ChannelModel>(), parseModelsJsonOrNull("""{"data":[{"id":""},{"display_name":"no id"}]}"""))
        assertEquals(emptyList<ChannelModel>(), parseModelsJsonOrNull("""{"data":[]}"""))
    }

    // ---- 第 4 项：测试连接快照校验（防旧请求结果污染新 URL / 新 Key） ----

    @Test
    fun channelTestSnapshot_requiresSameChannelBaseUrlAndKey() {
        val channel = ModelChannel(
            id = "custom-1",
            name = "C1",
            group = ChannelGroup.CUSTOM,
            baseUrl = "https://a.example.com/v1",
            status = ChannelStatus.UNTESTED,
        )
        val list = listOf(channel)

        assertTrue(
            isChannelTestSnapshotCurrent(list, "custom-1", "https://a.example.com/v1", "sk-1", "sk-1"),
        )
        // 测试期间修改并保存了 Base URL
        val afterUrlEdit = listOf(channel.copy(baseUrl = "https://b.example.com/v1"))
        assertFalse(
            isChannelTestSnapshotCurrent(
                afterUrlEdit, "custom-1", "https://a.example.com/v1", "sk-1", "sk-1",
            ),
        )
        // 测试期间替换或清除了 Key
        assertFalse(
            isChannelTestSnapshotCurrent(list, "custom-1", "https://a.example.com/v1", "sk-1", "sk-2"),
        )
        assertFalse(
            isChannelTestSnapshotCurrent(list, "custom-1", "https://a.example.com/v1", "sk-1", null),
        )
        assertTrue(
            isChannelTestSnapshotCurrent(list, "custom-1", "https://a.example.com/v1", null, null),
        )
        // 渠道已被删除
        assertFalse(
            isChannelTestSnapshotCurrent(
                emptyList(), "custom-1", "https://a.example.com/v1", "sk-1", "sk-1",
            ),
        )
    }

    @Test
    fun testChannelConnection_invalidBodyFailsAndValidDataSucceeds() {
        val html = channelTestResultFromBody("<html><body>SSO login</body></html>")
        assertFalse(html.ok)
        assertTrue(html.models.isEmpty())
        assertTrue(html.errorText!!.contains("响应格式非预期"))

        val missingData = channelTestResultFromBody("""{"object":"list"}""")
        assertFalse(missingData.ok)
        assertTrue(missingData.errorText!!.contains("响应格式非预期"))

        val emptyOk = channelTestResultFromBody("""{"data":[]}""")
        assertTrue(emptyOk.ok)
        assertNull(emptyOk.errorText)

        val nonEmptyOk = channelTestResultFromBody("""{"data":[{"id":"m1"}]}""")
        assertTrue(nonEmptyOk.ok)
        assertEquals(listOf("m1"), nonEmptyOk.models.map { it.id })
    }

    // ---- classifyHttpError ----

    @Test
    fun classifyHttpError_authCodes() {
        assertTrue(classifyHttpError(401).contains("鉴权失败"))
        assertTrue(classifyHttpError(401).contains("HTTP 401"))
        assertTrue(classifyHttpError(403).contains("鉴权失败"))
    }

    @Test
    fun classifyHttpError_notFound() {
        assertTrue(classifyHttpError(404).contains("接口路径不存在"))
        assertTrue(classifyHttpError(404).contains("HTTP 404"))
    }

    @Test
    fun classifyHttpError_rateLimited() {
        assertTrue(classifyHttpError(429).contains("限流"))
        assertTrue(classifyHttpError(429).contains("HTTP 429"))
    }

    @Test
    fun classifyHttpError_serverErrors() {
        assertTrue(classifyHttpError(500).contains("服务端异常"))
        assertTrue(classifyHttpError(503).contains("服务端异常"))
        assertTrue(classifyHttpError(599).contains("HTTP 599"))
    }

    @Test
    fun classifyHttpError_otherFallsBackToGeneric() {
        assertEquals("请求失败（HTTP 400）", classifyHttpError(400))
        assertEquals("请求失败（HTTP 200）", classifyHttpError(200))
    }

    // ---- maskChannelKey ----

    @Test
    fun maskChannelKey_neverLeaksPlaintext() {
        val key = "sk-super-secret-123456"
        val masked = maskChannelKey(key)
        assertEquals("已保存", masked)
        assertFalse(masked.contains("secret"))
        assertFalse(masked.contains(key))
    }

    @Test
    fun maskChannelKey_blankIsUnconfigured() {
        assertEquals("未配置", maskChannelKey(null))
        assertEquals("未配置", maskChannelKey(""))
        assertEquals("未配置", maskChannelKey("   "))
    }

    // ---- resolveDefault ----

    private val channels = listOf(
        ModelChannel("c1", "C1", ChannelGroup.CUSTOM, "https://api.example.com", ChannelStatus.OK),
    )
    private val models = mapOf(
        "c1" to listOf(ChannelModel("m1"), ChannelModel("m2")),
    )

    @Test
    fun resolveDefault_validSelectionIsKept() {
        val sel = DefaultModelSelection(DefaultModelMode.FIXED, "c1", "m1")
        assertEquals(sel, resolveDefault(sel, channels, models))
    }

    @Test
    fun resolveDefault_nullOrBlankIdsFallBackToNull() {
        assertNull(resolveDefault(null, channels, models))
        assertNull(
            resolveDefault(DefaultModelSelection(DefaultModelMode.LAST_USED, " ", "m1"), channels, models),
        )
        assertNull(
            resolveDefault(DefaultModelSelection(DefaultModelMode.LAST_USED, "c1", ""), channels, models),
        )
    }

    @Test
    fun resolveDefault_unknownChannelFallsBackToNull() {
        val sel = DefaultModelSelection(DefaultModelMode.FIXED, "gone", "m1")
        assertNull(resolveDefault(sel, channels, models))
        assertNull(resolveDefault(sel, emptyList(), models))
    }

    @Test
    fun resolveDefault_unknownModelOrMissingModelListFallsBackToNull() {
        assertNull(
            resolveDefault(
                DefaultModelSelection(DefaultModelMode.FIXED, "c1", "removed"),
                channels,
                models,
            ),
        )
        assertNull(
            resolveDefault(
                DefaultModelSelection(DefaultModelMode.FIXED, "c1", "m1"),
                channels,
                emptyMap(),
            ),
        )
    }

    // ---- 防回归：SettingDetailPage 父 Column 已 verticalScroll，根 Column 不可再嵌套滚动 ----

    @Test
    fun modelChannelsPage_rootColumnDoesNotNestVerticalScroll() {
        val rel = "src/main/java/com/droidbridge/root/ModelChannelsPage.kt"
        val candidates = sequenceOf(
            java.io.File(rel),
            java.io.File("root-frontend", rel),
            java.io.File("droidbridge/root-frontend", rel),
        )
        val sourceFile = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("ModelChannelsPage.kt not found from ${System.getProperty("user.dir")}")
        val code = sourceFile.readText()
            .replace(Regex("""/\*[\s\S]*?\*/"""), "")
            .lines()
            .filterNot { it.trimStart().startsWith("//") }
            .joinToString("\n")
        assertFalse("根 Column 不允许再使用 verticalScroll，避免 infinity maximum height 闪退",
            code.contains("verticalScroll"))
        val rootColumnBlock = code.substringAfter("internal fun ModelChannelsPage(")
            .substringAfter("Column(")
            .substringBefore("verticalArrangement = Arrangement.spacedBy(18.dp)")
        assertTrue("根 Column 应使用 fillMaxWidth", rootColumnBlock.contains(".fillMaxWidth()"))
        assertFalse("根 Column 不应使用 fillMaxSize", rootColumnBlock.contains(".fillMaxSize()"))
    }
}
