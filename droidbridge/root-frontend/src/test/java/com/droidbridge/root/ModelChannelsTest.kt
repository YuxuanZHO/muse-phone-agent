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

    // ---- 官方 / 订阅真实入口 ----

    @Test
    fun officialAndSubscriptionChannels_allCanOpenIncludingUnconfigured() {
        val builtIns = initialModelChannels()
        assertEquals(listOf("deepseek", "openai", "chatgpt", "claude"), builtIns.map { it.id })
        builtIns.forEach { ch ->
            assertTrue("内置渠道应可点进详情: ${ch.id}", canOpenChannel(ch))
            assertTrue("待配置状态也应可打开: ${ch.id}", canOpenChannel(ch.copy(status = ChannelStatus.UNCONFIGURED)))
        }
        val customUnconfigured = ModelChannel(
            id = "custom-1", name = "自填", group = ChannelGroup.CUSTOM,
            baseUrl = "https://api.example.com/v1", status = ChannelStatus.UNCONFIGURED,
        )
        assertTrue(canOpenChannel(customUnconfigured))
    }

    @Test
    fun officialPresetBaseUrlsAndConsoleUrls_areHttpsOfficialDomains() {
        val builtIns = initialModelChannels().associateBy { it.id }
        assertEquals("https://api.deepseek.com/v1", builtIns.getValue("deepseek").baseUrl)
        assertEquals("https://api.openai.com/v1", builtIns.getValue("openai").baseUrl)
        assertEquals(ChannelGroup.OFFICIAL, builtIns.getValue("deepseek").group)
        assertEquals(ChannelGroup.OFFICIAL, builtIns.getValue("openai").group)
        assertEquals(ChannelGroup.SUBSCRIPTION, builtIns.getValue("chatgpt").group)
        assertEquals(ChannelGroup.SUBSCRIPTION, builtIns.getValue("claude").group)

        assertEquals("https://platform.deepseek.com/api_keys", officialConsoleUrl("deepseek"))
        assertEquals("https://platform.openai.com/api-keys", officialConsoleUrl("openai"))
        assertNull(officialConsoleUrl("chatgpt"))
        assertNull(officialConsoleUrl("claude"))
        assertNull(officialConsoleUrl("custom-1"))

        assertEquals("https://chatgpt.com/", subscriptionLoginUrl("chatgpt"))
        assertEquals("https://claude.ai/login", subscriptionLoginUrl("claude"))
        assertNull(subscriptionLoginUrl("deepseek"))
        assertNull(subscriptionLoginUrl("openai"))
        assertNull(subscriptionLoginUrl("custom-1"))

        val allUrls = listOfNotNull(
            officialConsoleUrl("deepseek"), officialConsoleUrl("openai"),
            subscriptionLoginUrl("chatgpt"), subscriptionLoginUrl("claude"),
        )
        val allowedHosts = setOf("platform.deepseek.com", "platform.openai.com", "chatgpt.com", "claude.ai")
        allUrls.forEach { url ->
            val u = java.net.URI(url)
            assertEquals("https", u.scheme)
            assertTrue("仅允许 https 官网域名: $url", u.host in allowedHosts)
        }
    }

    @Test
    fun subscriptionLoginUrl_doesNotImplyOkOrConnectedStatus() {
        val subs = initialModelChannels().filter { it.group == ChannelGroup.SUBSCRIPTION }
        subs.forEach { ch ->
            assertTrue(subscriptionLoginUrl(ch.id) != null)
            assertTrue(ch.status != ChannelStatus.OK)
            assertFalse(channelRowSubtitle(ch, null).contains("可用"))
            assertEquals("官网登录 ›", channelActionLabel(ch))
        }
    }

    @Test
    fun channelLabelsAndSaveTransition_matchOfficialAndSubscriptionRules() {
        val deepseek = initialModelChannels().first { it.id == "deepseek" }
        assertEquals("官方 API · 预置地址 · 待填 Key", channelRowSubtitle(deepseek, null))
        assertEquals("填 Key ›", channelActionLabel(deepseek))
        assertEquals("官方订阅 · 浏览器登录", channelRowSubtitle(initialModelChannels().first { it.id == "chatgpt" }, null))
        assertEquals("待配置", channelStatusLabel(ChannelStatus.UNCONFIGURED))

        // 填 key 保存后不再停留 UNCONFIGURED；仅改 key 不把已 OK 的渠道打回 UNTESTED
        assertEquals(ChannelStatus.UNTESTED, nextStatusAfterChannelSave(ChannelStatus.UNCONFIGURED, false, true))
        assertEquals(ChannelStatus.UNTESTED, nextStatusAfterChannelSave(ChannelStatus.UNCONFIGURED, true, false))
        assertEquals(ChannelStatus.OK, nextStatusAfterChannelSave(ChannelStatus.OK, false, true))
        assertEquals(ChannelStatus.UNCONFIGURED, nextStatusAfterChannelSave(ChannelStatus.UNCONFIGURED, false, false))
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

    // ---- V720：充值/用量 URL 白名单 https ----

    @Test
    fun officialRechargeAndUsageUrls_matchExpectedAndPassHttpsWhitelist() {
        assertEquals("https://platform.deepseek.com/top_up", officialRechargeUrl("deepseek"))
        assertEquals("https://platform.deepseek.com/usage", officialUsageUrl("deepseek"))
        assertEquals(
            "https://platform.openai.com/settings/organization/billing/overview",
            officialRechargeUrl("openai"),
        )
        assertEquals("https://platform.openai.com/usage", officialUsageUrl("openai"))
        assertNull(officialRechargeUrl("chatgpt"))
        assertNull(officialUsageUrl("claude"))
        assertNull(officialRechargeUrl("custom-1"))
        assertNull(officialUsageUrl("unknown"))

        listOfNotNull(
            officialRechargeUrl("deepseek"), officialUsageUrl("deepseek"),
            officialRechargeUrl("openai"), officialUsageUrl("openai"),
            subscriptionLoginUrl("chatgpt"), subscriptionLoginUrl("claude"),
        ).forEach { url ->
            assertTrue("应在 https 官网白名单内: $url", isAllowedOfficialHttpsUrl(url))
        }

        assertFalse(isAllowedOfficialHttpsUrl("http://platform.deepseek.com/top_up"))
        assertFalse(isAllowedOfficialHttpsUrl("https://platform.deepseek.com.evil.example/top_up"))
        assertFalse(isAllowedOfficialHttpsUrl("https://user:pass@platform.deepseek.com/top_up"))
        assertFalse(isAllowedOfficialHttpsUrl("javascript:alert(1)"))
        assertFalse(isAllowedOfficialHttpsUrl("not a url"))
        assertFalse(isAllowedOfficialHttpsUrl(""))
    }

    // ---- V720：DeepSeek 余额 JSON 解析（正常 / 非法不假成功） ----

    @Test
    fun parseDeepSeekBalanceJson_validResponsesReturnBalances() {
        val r = parseDeepSeekBalanceJson(
            """{"is_available":true,"balance_infos":[{"currency":"CNY","total_balance":"12.50","granted_balance":"2.00","topped_up_balance":"10.50"}]}""",
        )
        assertTrue(r.isSuccess)
        assertEquals(
            ChannelBalance("12.50", "2.00", "10.50", "CNY"),
            r.getOrNull(),
        )

        // 多币种优先 CNY
        val multi = parseDeepSeekBalanceJson(
            """{"balance_infos":[{"currency":"USD","total_balance":"1.00","granted_balance":"0.00","topped_up_balance":"1.00"},{"currency":"CNY","total_balance":"20.0","granted_balance":"5.0","topped_up_balance":"15.0"}]}""",
        )
        assertEquals("20.0", multi.getOrNull()?.totalBalance)
        assertEquals("15.0", multi.getOrNull()?.toppedUpBalance)
    }

    @Test
    fun parseDeepSeekBalanceJson_invalidOrMissingFieldsFailHonestly() {
        assertTrue(parseDeepSeekBalanceJson("not json").isFailure)
        assertTrue(parseDeepSeekBalanceJson("<html>login</html>").isFailure)
        assertTrue(parseDeepSeekBalanceJson("{}").isFailure)
        assertTrue(parseDeepSeekBalanceJson("""{"balance_infos":[]}""").isFailure)
        assertTrue(parseDeepSeekBalanceJson("""{"balance_infos":[{}]}""").isFailure)
        assertTrue(
            parseDeepSeekBalanceJson(
                """{"balance_infos":[{"currency":"CNY","total_balance":"abc","granted_balance":"0","topped_up_balance":"0"}]}""",
            ).isFailure,
        )
        // 不假造成 ¥0.00
        val missingGranted = parseDeepSeekBalanceJson(
            """{"balance_infos":[{"currency":"CNY","total_balance":"10.00","topped_up_balance":"10.00"}]}""",
        )
        assertTrue(missingGranted.isFailure)
    }

    @Test
    fun balanceCardModel_noKeyShowsDashAndOpenAiShowsWebOnly() {
        val noKey = balanceCardModel("deepseek", hasSavedKey = false, balance = null)
        assertEquals("--", noKey.topUpText)
        assertEquals("--", noKey.grantedText)
        assertEquals("设置 API Key 后可查询", noKey.hint)
        assertFalse(noKey.canQueryApi)
        assertTrue(noKey.showDeductionNote)

        val openai = balanceCardModel("openai", hasSavedKey = true, balance = null)
        assertEquals("官网查看", openai.topUpText)
        assertEquals("官网查看", openai.grantedText)
        assertFalse(openai.canQueryApi)
        assertTrue(openai.showWebOnly)
        assertFalse(openai.showDeductionNote)
    }

    // ---- V720：订阅弹层 URL 与状态不变 ----

    @Test
    fun subscriptionLoginSheetInfo_validUrlsHonestStatusAndDoesNotChangeChannelStatus() {
        val subs = initialModelChannels().filter { it.group == ChannelGroup.SUBSCRIPTION }
        val expectedTitles = mapOf("chatgpt" to "登录 ChatGPT", "claude" to "登录 Claude")
        subs.forEach { ch ->
            val info = subscriptionLoginSheetInfo(ch)
            assertTrue(info != null)
            assertEquals(expectedTitles[ch.id], info!!.title)
            assertEquals(subscriptionLoginUrl(ch.id), info.loginUrl)
            assertTrue(isAllowedOfficialHttpsUrl(info.loginUrl))
            assertEquals("等待你在浏览器完成登录，完成后返回本页", info.statusText)
            assertTrue(info.notice.contains("订阅登录不等于 API Key"))
            assertFalse(info.statusText.contains("已连接") || info.statusText.contains("登录成功"))

            ChannelStatus.entries.forEach { status ->
                assertEquals(status, channelStatusAfterSubscriptionSheet(status))
                assertEquals(status, channelStatusAfterSubscriptionSheet(ch.copy(status = status).status))
            }
        }
        val deepseek = initialModelChannels().first { it.id == "deepseek" }
        assertNull(subscriptionLoginSheetInfo(deepseek))
    }

    // ---- V720：API Key 行文案未设置/已保存 & 清除动作 ----

    @Test
    fun apiKeyRowLabels_savedAndUnset() {
        assertEquals("DeepSeek API Key", apiKeyRowLabel("DeepSeek"))
        assertEquals("OpenAI API Key", apiKeyRowLabel(" OpenAI "))
        assertEquals("未设置 ›", apiKeyRowValue(savedKeyPresent = false))
        assertEquals("已保存 ›", apiKeyRowValue(savedKeyPresent = true))
        assertFalse(shouldShowClearApiKeyAction(false))
        assertTrue(shouldShowClearApiKeyAction(true))
        assertEquals("清除 API Key（退出）", clearApiKeyButtonLabel())
        assertEquals("未绑定官网账号 · 用 API Key 接入", officialAccountSubtitle(false))
    }
}
