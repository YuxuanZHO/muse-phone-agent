package com.droidbridge.root

import android.content.Context
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * v7.1.6 第 6 项 GitHub 更新检查单测（全部纯逻辑+本机文件/prefs+假传输，不联网）：
 * 版本比较、Release 解析、成对包与 checksum 解析（checksums 文本/digest/冲突/缺失）、
 * 24h 节流与关闭自动检查、跳过版本（自动/手动都不再提示）、稍后提醒、
 * 失败/404 静默、下载进度/失败重试/已校验复用、旧包保留、同签名/包名/版本校验。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class V716UpdateCheckTest {

    private lateinit var context: Context

    /** 假传输：按 URL 返回预设文本/字节；记录调用次数用于断言节流/复用/重试。 */
    private class FakeTransport : UpdateTransport {
        val texts = mutableMapOf<String, String>()
        val payloads = mutableMapOf<String, ByteArray>()
        var textFails = mutableSetOf<String>()
        var downloadFails = mutableSetOf<String>()
        var textCalls = 0
        var downloadCalls = 0
        var downloadCallsByUrl = mutableMapOf<String, Int>()
        var partialWriteOnFailure = true

        override fun getText(url: String, maxBytes: Long): String {
            textCalls++
            if (url in textFails) throw UpdateHttpException(404, "HTTP 404")
            return texts[url] ?: throw UpdateHttpException(404, "HTTP 404")
        }

        override fun download(url: String, target: File, maxBytes: Long, onProgress: (Long, Long) -> Unit) {
            downloadCalls++
            downloadCallsByUrl[url] = (downloadCallsByUrl[url] ?: 0) + 1
            if (url in downloadFails) {
                if (partialWriteOnFailure) target.writeBytes(ByteArray(16))
                throw java.io.IOException("network reset")
            }
            val bytes = payloads[url] ?: throw UpdateHttpException(404, "HTTP 404")
            target.writeBytes(bytes)
            onProgress(bytes.size.toLong(), bytes.size.toLong())
        }
    }

    private fun releaseJson(
        tag: String = "v7.2.0",
        assets: String,
        body: String = "修复若干问题，新增更新检查",
    ): String = """
        {"tag_name":"$tag","name":"MusePhoneAgent $tag","body":"$body",
         "html_url":"https://github.com/YuxuanZHO/muse-phone-agent/releases/tag/$tag",
         "published_at":"2026-12-23T00:00:00Z","prerelease":false,"assets":[$assets]}
    """.trimIndent()

    private fun assetJson(name: String, url: String, size: Long, digest: String? = null): String =
        """{"name":"$name","size":$size,"browser_download_url":"$url"""" +
            (if (digest != null) ""","digest":"$digest"""" else "") + "}"

    private fun sha(text: String): String = updateSha256Hex(text.toByteArray())

    @Before fun setUp() {
        context = androidx.test.core.app.ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("update_check", Context.MODE_PRIVATE).edit().clear().commit()
        updateCacheDir(context).deleteRecursively()
    }

    @After fun tearDown() {
        context.getSharedPreferences("update_check", Context.MODE_PRIVATE).edit().clear().commit()
        updateCacheDir(context).deleteRecursively()
    }

    // ---- 版本比较 ----

    @Test fun versionCompare_newerSameOlderAndInvalid() {
        assertEquals(UpdateComparison.NEWER, compareUpdateVersions("7.1.5", 7105000L, "7.1.6", 7106000L))
        assertEquals(UpdateComparison.UP_TO_DATE, compareUpdateVersions("7.1.5", 7105000L, "v7.1.5", 7105000L))
        assertEquals(UpdateComparison.OLDER, compareUpdateVersions("7.2.0", 7200000L, "7.1.9", 7109000L))
        assertEquals(UpdateComparison.INVALID, compareUpdateVersions("", null, "7.2.0", 7200000L))
        assertEquals(UpdateComparison.INVALID, compareUpdateVersions("7.1.5", 7105000L, "nightly", null))
        // tag 带前缀/名字里带版本都能解析
        assertEquals("7.1.6", parseUpdateVersion("MusePhoneAgent-v7.1.6")?.normalized)
        assertEquals("7.2.0", parseUpdateVersion("v7.2.0")?.normalized)
        assertEquals(7106000L, updateVersionCodeForName("7.1.6"))
        // versionCode 优先于名字：名字一样但 code 更高 → NEWER；code 更低 → OLDER
        assertEquals(UpdateComparison.NEWER, compareUpdateVersions("7.1.5", 7105000L, "7.1.5", 7106000L))
        assertEquals(UpdateComparison.OLDER, compareUpdateVersions("7.1.5", 7105000L, "7.1.5", 7104000L))
        // 名字兜底：远端没有 code 时按名字语义比较
        assertEquals(UpdateComparison.NEWER, compareUpdateVersions("7.1.5", 7105000L, "7.2.0", null))
    }

    // ---- Release JSON 解析 ----

    @Test fun parseReleaseJson_successAnd404SilentShape() {
        val json = releaseJson(
            assets = listOf(
                assetJson("MusePhoneAgent-v7.2.0.apk", "https://github.com/dl/a.apk", 100L, "sha256:" + sha("apk")),
                assetJson("MusePhoneAgent-v7.2.0-module.zip", "https://github.com/dl/m.zip", 200L, "sha256:" + sha("zip")),
            ).joinToString(","),
        )
        val release = parseLatestReleaseJson(json).getOrThrow()
        assertEquals("v7.2.0", release.tagName)
        assertEquals("7.2.0", releaseVersionName(release))
        assertEquals(7200000L, releaseVersionCode(release))
        assertEquals(2, release.assets.size)
        assertEquals("修复若干问题，新增更新检查", release.body)
        // GitHub 404 JSON（仓库未公开）解析失败而非抛给调用方崩溃
        val failed = parseLatestReleaseJson("""{"message":"Not Found","status":"404"}""")
        assertTrue(failed.isFailure)
        // 非 JSON 垃圾也失败
        assertTrue(parseLatestReleaseJson("<html>404</html>").isFailure)
        // 缺 tag_name 失败
        assertTrue(parseLatestReleaseJson("""{"name":"x"}""").isFailure)
    }

    // ---- 成对包选择 ----

    @Test fun selectPairAssets_singleModuleZipFirstAndLegacyPairCompat() {
        val apk = ReleaseAsset("MusePhoneAgent-v7.2.0.apk", 10L, "https://github.com/dl/a.apk", null)
        val zip = ReleaseAsset("MusePhoneAgent-v7.2.0-module.zip", 20L, "https://github.com/dl/m.zip", null)
        val checks = ReleaseAsset("checksums.txt", 3L, "https://github.com/dl/checksums.txt", null)

        // 单包：只有模块 zip（内置 frontend.apk + manifest.json）即判完整，不因缺独立 APK 判不完整
        val single = selectPairAssets(listOf(zip, checks))
        assertNotNull(single)
        assertEquals(zip.name, single!!.moduleZip.name)
        assertNull(single.apk)
        assertFalse(single.legacyPair)
        assertTrue(selectUpdateAssets(listOf(zip, checks)) is UpdateAssetSelection.Complete)

        // 旧成对包：模块 zip + 独立 APK → 兼容路径并明确标注 legacyPair
        val pair = selectPairAssets(listOf(apk, zip, checks))
        assertNotNull(pair)
        assertEquals(apk.name, pair!!.apk?.name)
        assertEquals(zip.name, pair.moduleZip.name)
        assertTrue(pair.legacyPair)

        // 缺模块 zip（只有独立 APK）→ 不完整，明确提示不强行刷
        assertNull(selectPairAssets(listOf(apk, checks)))
        val apkOnly = selectUpdateAssets(listOf(apk, checks))
        assertTrue(apkOnly is UpdateAssetSelection.Incomplete)
        assertTrue(apkOnly.missingReason!!.contains("模块 zip"))
        // 什么都没有 → 不完整
        assertTrue(selectUpdateAssets(listOf(checks)) is UpdateAssetSelection.Incomplete)
        // 两个模块 zip 无法消歧 → 拒绝
        val zip2 = ReleaseAsset("MusePhoneAgent-v7.3.0-module.zip", 20L, "https://github.com/dl/m2.zip", null)
        assertNull(selectPairAssets(listOf(zip, zip2)))
        assertTrue(selectUpdateAssets(listOf(zip, zip2)) is UpdateAssetSelection.Ambiguous)
        // 两个不同版本 APK（无共同消歧）+ 单模块 zip → 拒绝（不猜）
        val apk2 = ReleaseAsset("MusePhoneAgent-v7.3.0.apk", 10L, "https://github.com/dl/b.apk", null)
        assertNull(selectPairAssets(listOf(apk, apk2, zip)))
        // 普通非模块 zip 不算模块包
        val randomZip = ReleaseAsset("sources.zip", 20L, "https://github.com/dl/s.zip", null)
        assertNull(selectPairAssets(listOf(apk, randomZip)))
    }

    // ---- checksum 解析 ----

    @Test fun parseChecksums_supportsSumBsdAndJsonFormats() {
        val h1 = "a".repeat(64)
        val h2 = "B".repeat(64)
        val sumText = """
            # comment
            $h1  MusePhoneAgent-v7.2.0.apk
            $h2 *MusePhoneAgent-v7.2.0-module.zip
            garbage line
        """.trimIndent()
        val map = parseChecksums(sumText)
        assertEquals(h1, map["MusePhoneAgent-v7.2.0.apk"])
        assertEquals(h2.lowercase(), map["MusePhoneAgent-v7.2.0-module.zip"])
        assertEquals(2, map.size)

        val bsd = parseChecksums("SHA256 (foo.apk) = $h1")
        assertEquals(h1, bsd["foo.apk"])

        val json = parseChecksums("""{"foo.apk":"$h1","bad":"xyz"}""")
        assertEquals(h1, json["foo.apk"])
        assertEquals(1, json.size)

        assertTrue(parseChecksums(null).isEmpty())
        assertTrue(parseChecksums("").isEmpty())
    }

    @Test fun resolveAssetSha256_digestAndChecksumsMustAgreeAndMissingRejected() {
        val apkText = "apk-payload"
        val good = sha(apkText)
        val wrong = "f".repeat(64)
        val withDigest = ReleaseAsset("a.apk", apkText.length.toLong(), "https://github.com/dl/a.apk", "sha256:$good")
        // 只有 digest
        assertEquals(good, resolveAssetSha256(withDigest, null))
        assertEquals(good, resolveAssetSha256(withDigest, ""))
        // 只有 checksums 文本
        val noDigest = withDigest.copy(digest = null)
        assertEquals(good, resolveAssetSha256(noDigest, "$good  a.apk"))
        // 两者一致
        assertEquals(good, resolveAssetSha256(withDigest, "$good *a.apk"))
        // 两者冲突 → null（拒绝）
        assertNull(resolveAssetSha256(withDigest, "$wrong  a.apk"))
        // digest 格式非法 → null
        assertNull(resolveAssetSha256(withDigest.copy(digest = "sha256:not-a-sha"), null))
        // 两者都没有 → null
        assertNull(resolveAssetSha256(noDigest, null))
        // 无 sha256: 前缀的裸 digest 也接受
        assertEquals(good, resolveAssetSha256(withDigest.copy(digest = good), null))
    }

    @Test fun prepareReleasePair_singleZipCompleteAndLegacyPairCompatAndIncompleteRejected() {
        val h1 = sha("apk")
        val h2 = sha("zip")
        val apk = ReleaseAsset("MusePhoneAgent-v7.2.0.apk", 3L, "https://github.com/dl/a.apk", "sha256:$h1")
        val zip = ReleaseAsset("MusePhoneAgent-v7.2.0-module.zip", 3L, "https://github.com/dl/m.zip", "sha256:$h2")

        // 单包：只有模块 zip 即完整，不要求独立 APK，apkSha256 为 null
        val single = ReleaseInfo("v7.2.0", "MusePhoneAgent v7.2.0", "notes", "", "", false, listOf(zip))
        val singleOk = prepareReleasePair(single, null).getOrThrow()
        assertNull(singleOk.apkSha256)
        assertEquals(h2, singleOk.moduleSha256)
        assertFalse(singleOk.pair.legacyPair)
        assertEquals(zip.name, singleOk.pair.moduleZip.name)

        // 旧成对包兼容路径
        val pairRelease = ReleaseInfo("v7.2.0", "MusePhoneAgent v7.2.0", "notes", "", "", false, listOf(apk, zip))
        val pairOk = prepareReleasePair(pairRelease, null).getOrThrow()
        assertEquals(h1, pairOk.apkSha256)
        assertEquals(h2, pairOk.moduleSha256)
        assertTrue(pairOk.pair.legacyPair)

        // 缺模块 zip（只有 APK）→ 不完整拒绝
        assertTrue(prepareReleasePair(pairRelease.copy(assets = listOf(apk)), null).isFailure)
        // 单包缺模块 zip 校验值 → 拒绝（校验失败不进刷入）
        assertTrue(prepareReleasePair(single.copy(assets = listOf(zip.copy(digest = null))), null).isFailure)
        // 旧成对包缺 APK 校验值 → 拒绝
        assertTrue(prepareReleasePair(pairRelease.copy(assets = listOf(apk.copy(digest = null), zip)), null).isFailure)
        // checksums 文本可补校验值（单包/成对包都行）
        val fromTxtSingle = prepareReleasePair(single.copy(assets = listOf(zip.copy(digest = null))), "$h2  ${zip.name}\n").getOrThrow()
        assertEquals(h2, fromTxtSingle.moduleSha256)
        val noDigest = pairRelease.copy(assets = listOf(apk.copy(digest = null), zip.copy(digest = null)))
        val fromTxt = prepareReleasePair(noDigest, "$h1  ${apk.name}\n$h2  ${zip.name}\n").getOrThrow()
        assertEquals(h1, fromTxt.apkSha256)
        assertEquals(h2, fromTxt.moduleSha256)
    }

    // ---- 节流 / 关闭自动检查 ----

    @Test fun autoCheckThrottle_24hAndDisabledAndClockRollback() {
        val t0 = 1_000_000_000L
        val fresh = UpdatePrefsState()
        assertTrue(shouldAutoCheckUpdate(fresh, t0))
        val justChecked = fresh.copy(lastAutoCheckMs = t0)
        assertFalse(shouldAutoCheckUpdate(justChecked, t0 + 60_000))
        assertFalse(shouldAutoCheckUpdate(justChecked, t0 + UPDATE_AUTO_CHECK_INTERVAL_MS - 1))
        assertTrue(shouldAutoCheckUpdate(justChecked, t0 + UPDATE_AUTO_CHECK_INTERVAL_MS))
        // 关闭自动检查后永不再自动查
        assertFalse(shouldAutoCheckUpdate(justChecked.copy(autoCheckEnabled = false), t0 + 10 * UPDATE_AUTO_CHECK_INTERVAL_MS))
        assertFalse(shouldAutoCheckUpdate(fresh.copy(autoCheckEnabled = false), t0))
        // 时钟回拨：允许一次重新对齐
        assertTrue(shouldAutoCheckUpdate(justChecked, t0 - 5_000))
    }

    @Test fun autoCheckPrefsPersistAndFailureIsSilent() {
        val transport = FakeTransport()
        // 仓库未公开：404 → 静默，不抛异常
        transport.textFails += updateLatestReleaseUrl()
        val first = maybeAutoCheckUpdate(context, transport, nowMs = 1_000_000L)
        assertTrue(first.ran)
        assertNull(first.release)
        assertNull(first.prompt)
        assertEquals(1, transport.textCalls)
        assertTrue(loadUpdatePrefs(context).lastAutoCheckMs == 1_000_000L)
        // 24h 内再启动：不请求
        val second = maybeAutoCheckUpdate(context, transport, nowMs = 1_000_000L + 60_000L)
        assertFalse(second.ran)
        assertEquals(1, transport.textCalls)
        // 关闭自动检查：即使过了 24h 也不请求
        setUpdateAutoCheckEnabled(context, false)
        val third = maybeAutoCheckUpdate(context, transport, nowMs = 1_000_000L + 30 * UPDATE_AUTO_CHECK_INTERVAL_MS)
        assertFalse(third.ran)
        assertEquals(1, transport.textCalls)
        assertFalse(loadUpdatePrefs(context).autoCheckEnabled)
    }

    @Test fun autoCheckFindsNewerCachesPendingButDoesNotPopupOrRepeat() {
        val transport = FakeTransport()
        val apkSha = sha("apk-bytes")
        val zipSha = sha("zip-bytes")
        transport.texts[updateLatestReleaseUrl()] = releaseJson(
            assets = listOf(
                assetJson("MusePhoneAgent-v7.2.0.apk", "https://github.com/dl/a.apk", 9L, "sha256:$apkSha"),
                assetJson("MusePhoneAgent-v7.2.0-module.zip", "https://github.com/dl/m.zip", 9L, "sha256:$zipSha"),
            ).joinToString(","),
        )
        val now = 5_000_000L
        val result = maybeAutoCheckUpdate(context, transport, nowMs = now, currentName = "7.1.5", currentCode = 7105000L)
        assertTrue(result.ran)
        assertEquals(UpdatePrompt.SHOW, result.prompt)
        assertNotNull(pendingRelease(context))
        // 同一版本只提示一次（调用方 markUpdatePrompted 后自动不再提示）
        markUpdatePrompted(context, "7.2.0", 7200000L)
        val state = loadUpdatePrefs(context)
        val release = pendingRelease(context)!!
        assertFalse(shouldAutoPopupUpdate(state, release, "7.1.5", 7105000L, now + 1))
        // 新版本无变化/旧版本：不提示
        assertFalse(shouldAutoPopupUpdate(loadUpdatePrefs(context), release.copy(tagName = "v7.1.5", assets = emptyList()), "7.2.0", 7200000L, now + 1))
        assertEquals(ReleaseInfo::class.java, release::class.java)
    }

    // ---- 跳过 / 稍后提醒 / 自动关闭的提示决策 ----

    @Test fun skipVersion_neverPromptedAgainAutoOrManual() {
        val t0 = 10_000L
        val release = ReleaseInfo("v7.2.0", "MusePhoneAgent v7.2.0", "notes", "", "", false, emptyList())
        markUpdateSkipped(context, "7.2.0", 7200000L)
        val state = loadUpdatePrefs(context)
        assertEquals("7.2.0", state.skippedVersion)
        assertEquals(7200000L, state.skippedVersionCode)
        // 自动：跳过 → 不提示
        assertEquals(
            UpdatePrompt.SKIPPED,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.2.0", 7200000L, t0, automatic = true),
        )
        // 手动：跳过 → 也不再提示该版本
        assertEquals(
            UpdatePrompt.SKIPPED,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.2.0", 7200000L, t0, automatic = false),
        )
        assertFalse(shouldShowUpdateNotice(state, release, "7.1.5", 7105000L, t0, manual = true))
        assertFalse(shouldAutoPopupUpdate(state, release, "7.1.5", 7105000L, t0))
        // 跳过只针对该版本：更高的新版本仍会提示
        assertEquals(
            UpdatePrompt.SHOW,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.3.0", 7300000L, t0, automatic = true),
        )
        // 跳过时清掉该版本 pending
        storePendingRelease(context, release)
        markUpdateSkipped(context, "7.2.0", 7200000L)
        assertNull(pendingRelease(context))
        // 关闭自动检查后手动检查仍可用（不强制、不拦手动）
        val disabled = loadUpdatePrefs(context).copy(autoCheckEnabled = false, skippedVersion = null, skippedVersionCode = 0L)
        assertEquals(
            UpdatePrompt.SHOW,
            updatePromptDecision(disabled, "7.1.5", 7105000L, "7.2.0", 7200000L, t0, automatic = false),
        )
        assertEquals(
            UpdatePrompt.AUTO_DISABLED,
            updatePromptDecision(disabled, "7.1.5", 7105000L, "7.2.0", 7200000L, t0, automatic = true),
        )
    }

    @Test fun remindLater_snoozesUntilDeadlineThenShows() {
        val t0 = 50_000_000L
        markUpdateRemindLater(context, t0)
        val state = loadUpdatePrefs(context)
        assertEquals(t0 + UPDATE_REMIND_LATER_MS, state.remindAfterMs)
        // 24h 内：自动不提示
        assertEquals(
            UpdatePrompt.SNOOZED,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.2.0", 7200000L, t0 + 1, automatic = true),
        )
        assertEquals(
            UpdatePrompt.SNOOZED,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.2.0", 7200000L, t0 + UPDATE_REMIND_LATER_MS - 1, automatic = true),
        )
        // 到点后：自动可再次提示（同一版本此前未 markPrompted）
        assertEquals(
            UpdatePrompt.SHOW,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.2.0", 7200000L, t0 + UPDATE_REMIND_LATER_MS, automatic = true),
        )
        // 手动检查不受稍后提醒限制
        assertEquals(
            UpdatePrompt.SHOW,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.2.0", 7200000L, t0 + 1, automatic = false),
        )
    }

    // ---- 手动检查 ----

    @Test fun manualCheckStoresPendingAndUpToDateClearsIt() {
        val transport = FakeTransport()
        transport.texts[updateLatestReleaseUrl()] = releaseJson(
            assetTag("v7.2.0"),
            assets = "",
        )
        val now = 123_456L
        val found = checkForUpdateNow(context, transport, now)
        assertTrue(found.isSuccess)
        assertNotNull(pendingRelease(context))
        // 已是最新：fetch 返回 7.1.5，决策 UP_TO_DATE（不提示）
        val state = loadUpdatePrefs(context)
        assertEquals(
            UpdatePrompt.UP_TO_DATE,
            updatePromptDecision(state, "7.1.5", 7105000L, "7.1.5", 7105000L, now, automatic = false),
        )
        assertEquals(
            UpdatePrompt.OLDER,
            updatePromptDecision(state, "7.2.0", 7200000L, "7.1.5", 7105000L, now, automatic = false),
        )
        clearPendingRelease(context)
        assertNull(pendingRelease(context))
        // 手动检查失败（404）返回 failure，不崩
        val failing = FakeTransport().also { it.textFails += updateLatestReleaseUrl() }
        assertTrue(checkForUpdateNow(context, failing, now).isFailure)
    }

    private fun assetTag(tag: String) = tag

    // ---- 下载 / 校验 / 重试 / 旧包保留 ----

    @Test fun downloadPair_verifiesShaProgressRetryAndKeepsOldVersion() {
        val apkBytes = "apk-content-v720".toByteArray()
        val zipBytes = "zip-content-v720".toByteArray()
        val apkSha = updateSha256Hex(apkBytes)
        val zipSha = updateSha256Hex(zipBytes)
        val apkUrl = "https://github.com/dl/v720.apk"
        val zipUrl = "https://github.com/dl/v720-module.zip"
        val release = ReleaseInfo(
            "v7.2.0", "v7.2.0", "notes v720", "", "", false,
            listOf(
                ReleaseAsset("MusePhoneAgent-v7.2.0.apk", apkBytes.size.toLong(), apkUrl, "sha256:$apkSha"),
                ReleaseAsset("MusePhoneAgent-v7.2.0-module.zip", zipBytes.size.toLong(), zipUrl, "sha256:$zipSha"),
            ),
        )
        val prepared = prepareReleasePair(release, null).getOrThrow()
        val transport = FakeTransport()
        transport.payloads[apkUrl] = apkBytes
        transport.payloads[zipUrl] = zipBytes

        // 先放一个更早版本的包：下载新包不得删除旧包
        val oldDir = updateVersionDir(context, "7.1.0").also { it.mkdirs() }
        val oldApk = File(oldDir, "MusePhoneAgent-v7.1.0.apk").apply { writeBytes("old-apk".toByteArray()) }
        val oldZip = File(oldDir, "MusePhoneAgent-v7.1.0-module.zip").apply { writeBytes("old-zip".toByteArray()) }
        File(oldDir, "meta.json").writeText(
            """{"schema_version":1,"version":"7.1.0","version_code":7100000,"apk_name":"${oldApk.name}","apk_sha256":"${sha("old-apk")}","module_name":"${oldZip.name}","module_sha256":"${sha("old-zip")}","notes":"old","downloaded_at_ms":1}""",
        )

        val progress = mutableListOf<Pair<Long, Long>>()
        val downloaded = downloadReleasePair(context, release, prepared, transport, nowMs = 999L) { done, total ->
            progress += done to total
        }.getOrThrow()
        assertEquals("7.2.0", downloaded.version)
        val downloadedApk = downloaded.apkFile!!
        assertEquals(apkSha, sha256File(downloadedApk))
        assertEquals(zipSha, sha256File(downloaded.moduleZipFile))
        assertEquals(2, transport.downloadCalls)
        assertTrue(progress.isNotEmpty())
        assertTrue(progress.last().first == progress.last().second)
        assertFalse(File(downloadedApk.parentFile, ".${downloadedApk.name}.part").exists())

        // 旧包原样保留，历史列表同时列出新旧
        assertTrue(oldApk.isFile)
        assertTrue(oldZip.isFile)
        val history = listDownloadedVersions(context)
        assertEquals(listOf("7.2.0", "7.1.0"), history.map { it.version })
        assertEquals("notes v720", history.first().notes)

        // 再次下载（重试/重复点击）：已校验文件复用，不再发网络
        val callsBefore = transport.downloadCalls
        val reused = downloadReleasePair(context, release, prepared, transport, nowMs = 1000L).getOrThrow()
        assertEquals(callsBefore, transport.downloadCalls)
        assertEquals(apkSha, reused.apkSha256)
        // 校验函数：对的文件 true，错的文件 false
        assertTrue(verifyDownloadedSha(reused.apkFile, apkSha))
        assertFalse(verifyDownloadedSha(reused.apkFile, "0".repeat(64)))
        assertFalse(verifyDownloadedSha(null, apkSha))
    }

    @Test fun downloadPair_failureCleansPartAndRetrySucceeds() {
        val apkBytes = "apk-retry".toByteArray()
        val zipBytes = "zip-retry".toByteArray()
        val apkSha = updateSha256Hex(apkBytes)
        val zipSha = updateSha256Hex(zipBytes)
        val apkUrl = "https://github.com/dl/retry.apk"
        val zipUrl = "https://github.com/dl/retry-module.zip"
        val release = ReleaseInfo(
            "v7.2.1", "v7.2.1", "notes v721", "", "", false,
            listOf(
                ReleaseAsset("MusePhoneAgent-v7.2.1.apk", apkBytes.size.toLong(), apkUrl, "sha256:$apkSha"),
                ReleaseAsset("MusePhoneAgent-v7.2.1-module.zip", zipBytes.size.toLong(), zipUrl, "sha256:$zipSha"),
            ),
        )
        val prepared = prepareReleasePair(release, null).getOrThrow()
        val transport = FakeTransport()
        transport.payloads[apkUrl] = apkBytes
        // 模块 zip 第一次失败（下载一半断网）
        transport.payloads[zipUrl] = zipBytes
        transport.downloadFails += zipUrl

        val first = downloadReleasePair(context, release, prepared, transport)
        assertTrue(first.isFailure)
        val dir = updateVersionDir(context, "7.2.1")
        // 失败后不留 .part；模块 zip 先下且失败，未写 meta、不进入刷入
        dir.listFiles()?.forEach { f ->
            assertFalse("part file leaked: ${f.name}", f.name.endsWith(".part"))
        }
        assertFalse(File(dir, "MusePhoneAgent-v7.2.1-module.zip").isFile)
        assertFalse(File(dir, "meta.json").isFile)

        // 重试：模块 zip 成功（校验通过后才下载旧成对包的独立 APK）
        transport.downloadFails.clear()
        val retried = downloadReleasePair(context, release, prepared, transport).getOrThrow()
        assertEquals(zipSha, sha256File(retried.moduleZipFile))
        assertEquals(apkSha, sha256File(retried.apkFile!!))
        assertTrue(File(dir, "meta.json").isFile)
        // 内容被篡改（模拟中间人）：下载校验必须失败并清理，不写 meta
        val bad = FakeTransport()
        bad.payloads[apkUrl] = "tampered".toByteArray()
        bad.payloads[zipUrl] = zipBytes
        updateVersionDir(context, "7.2.1").deleteRecursively()
        assertTrue(downloadReleasePair(context, release, prepared, bad).isFailure)
        assertFalse(File(updateVersionDir(context, "7.2.1"), "meta.json").isFile)
        assertFalse(File(updateVersionDir(context, "7.2.1"), "MusePhoneAgent-v7.2.1.apk").isFile)
    }

    @Test fun downloadPair_rejectsSizeMismatchAndMissingPayload() {
        val apk = "abc".toByteArray()
        val zip = "def".toByteArray()
        val apkUrl = "https://github.com/dl/s.apk"
        val zipUrl = "https://github.com/dl/s-module.zip"
        val release = ReleaseInfo(
            "v7.2.2", "v7.2.2", "", "", "", false,
            listOf(
                ReleaseAsset("MusePhoneAgent-v7.2.2.apk", apk.size.toLong(), apkUrl, "sha256:${updateSha256Hex(apk)}"),
                ReleaseAsset("MusePhoneAgent-v7.2.2-module.zip", zip.size.toLong(), zipUrl, "sha256:${updateSha256Hex(zip)}"),
            ),
        )
        val prepared = prepareReleasePair(release, null).getOrThrow()
        // 声明大小与实际不符 → 失败
        val transport = FakeTransport()
        transport.payloads[apkUrl] = "abc-extra".toByteArray()
        transport.payloads[zipUrl] = zip
        assertTrue(downloadReleasePair(context, release, prepared, transport).isFailure)
        // 缺资产（404）→ 失败
        updateVersionDir(context, "7.2.2").deleteRecursively()
        val missing = FakeTransport().also { it.payloads[zipUrl] = zip }
        assertTrue(downloadReleasePair(context, release, prepared, missing).isFailure)
    }

    @Test fun fetchChecksumsIfAnyAndTransportUrlPolicy() {
        assertTrue(HttpsUpdateTransport.allowedUrl("https://api.github.com/repos/YuxuanZHO/muse-phone-agent/releases/latest"))
        assertTrue(HttpsUpdateTransport.allowedUrl("https://github.com/YuxuanZHO/muse-phone-agent/releases/download/v7.2.0/a.apk"))
        assertTrue(HttpsUpdateTransport.allowedUrl("https://objects.githubusercontent.com/x"))
        assertFalse(HttpsUpdateTransport.allowedUrl("http://api.github.com/x"))
        assertFalse(HttpsUpdateTransport.allowedUrl("https://evil.example.com/x"))
        assertFalse(HttpsUpdateTransport.allowedUrl("https://api.github.com@evil.example.com/x"))
        assertEquals(
            "https://api.github.com/repos/YuxuanZHO/muse-phone-agent/releases/latest",
            updateLatestReleaseUrl(),
        )
        val transport = FakeTransport()
        val checks = ReleaseAsset("checksums.txt", 10L, "https://github.com/dl/checksums.txt", null)
        val apk = ReleaseAsset("MusePhoneAgent-v7.2.0.apk", 1L, "https://github.com/dl/a.apk", null)
        val release = ReleaseInfo("v7.2.0", "n", "", "", "", false, listOf(apk, checks))
        assertEquals(checks, findChecksumAsset(release.assets))
        transport.texts[checks.downloadUrl] = "${"b".repeat(64)}  ${apk.name}\n"
        val text = fetchChecksumsIfAny(transport, release)
        assertTrue(text!!.contains("b".repeat(64)))
        // checksums 下载失败时返回 null（由 digest 兜底/否则拒绝），不崩
        transport.textFails += checks.downloadUrl
        assertNull(fetchChecksumsIfAny(transport, release))
        // 无 checksums 资产 → null
        assertNull(fetchChecksumsIfAny(transport, release.copy(assets = listOf(apk))))
    }

    // ---- 同签名 / 包名 / 版本校验 ----

    @Test fun apkIdentityVerdict_samePackageVersionAndSignerRequired() {
        val signer = "a".repeat(64)
        assertTrue(
            apkIdentityVerdict("com.droidbridge.root", 7200000L, signer, "com.droidbridge.root", 7200000L, signer).ok,
        )
        // 大小写不敏感
        assertTrue(
            apkIdentityVerdict("com.droidbridge.root", 7200000L, signer.uppercase(), "com.droidbridge.root", 7200000L, signer).ok,
        )
        // 包名不符
        assertEquals(
            "package_mismatch",
            apkIdentityVerdict("com.evil.app", 7200000L, signer, "com.droidbridge.root", 7200000L, signer).reason,
        )
        // 版本号不符
        assertEquals(
            "version_mismatch",
            apkIdentityVerdict("com.droidbridge.root", 7105000L, signer, "com.droidbridge.root", 7200000L, signer).reason,
        )
        // 不同签名（重新签名/篡改）
        val other = "b".repeat(64)
        assertEquals(
            "signer_mismatch",
            apkIdentityVerdict("com.droidbridge.root", 7200000L, other, "com.droidbridge.root", 7200000L, signer).reason,
        )
        // 当前签名取不到（debug/异常）→ 也拒绝，绝不跳过校验
        assertEquals(
            "signer_unavailable",
            apkIdentityVerdict("com.droidbridge.root", 7200000L, signer, "com.droidbridge.root", 7200000L, null).reason,
        )
        assertEquals(
            "signer_unavailable",
            apkIdentityVerdict("com.droidbridge.root", 7200000L, null, "com.droidbridge.root", 7200000L, signer).reason,
        )
    }

    @Test fun moduleGuideIsGuidanceOnlyAndListsZipPath() {
        val guide = moduleInstallGuide("/data/user/0/com.droidbridge.root/files/updates/7.2.0/MusePhoneAgent-v7.2.0-module.zip")
        assertTrue(guide.any { it.contains("MusePhoneAgent-v7.2.0-module.zip") })
        assertTrue(guide.any { it.contains("手动重启") })
        assertTrue(guide.any { it.contains("不会自动刷入") })
        assertTrue(guide.any { it.contains("SukiSU") || it.contains("Magisk") })
        // 附件不齐/缺校验值时没有下载入口：准备直接失败
        val apk = ReleaseAsset("MusePhoneAgent-v7.2.0.apk", 1L, "https://github.com/dl/a.apk", null)
        val zip = ReleaseAsset("MusePhoneAgent-v7.2.0-module.zip", 1L, "https://github.com/dl/m.zip", null)
        assertTrue(prepareReleasePair(ReleaseInfo("v7.2.0", "n", "", "", "", false, listOf(apk, zip)), null).isFailure)
        assertTrue(prepareReleasePair(ReleaseInfo("v7.2.0", "n", "", "", "", false, listOf(apk)), null).isFailure)
    }

    // ---- 单包（模块 zip 内置 frontend.apk + manifest.json） ----

    @Test fun singleModulePackage_downloadsOnlyOneZipAndListsHistory() {
        val zipBytes = "single-module-zip-v720".toByteArray()
        val zipSha = updateSha256Hex(zipBytes)
        val zipUrl = "https://github.com/dl/v720-module.zip"
        val release = ReleaseInfo(
            "v7.2.0", "v7.2.0", "notes single", "", "", false,
            listOf(
                ReleaseAsset("MusePhoneAgent-v7.2.0-module.zip", zipBytes.size.toLong(), zipUrl, "sha256:$zipSha"),
                ReleaseAsset("checksums.txt", 10L, "https://github.com/dl/checksums.txt", null),
            ),
        )
        val prepared = prepareReleasePair(release, null).getOrThrow()
        assertNull(prepared.apkSha256)
        assertFalse(prepared.pair.legacyPair)
        val transport = FakeTransport()
        transport.payloads[zipUrl] = zipBytes
        val progress = mutableListOf<Pair<Long, Long>>()
        val downloaded = downloadReleasePair(context, release, prepared, transport, nowMs = 42L) { done, total ->
            progress += done to total
        }.getOrThrow()
        // 只下单包 zip 一个附件，不下载独立 APK
        assertEquals(1, transport.downloadCalls)
        assertEquals(1, transport.downloadCallsByUrl[zipUrl])
        assertTrue(downloaded.apkFile == null)
        assertFalse(downloaded.legacyPair)
        assertEquals(zipSha, sha256File(downloaded.moduleZipFile))
        assertTrue(progress.isNotEmpty())
        assertTrue(progress.last().first == progress.last().second)
        assertFalse(File(downloaded.moduleZipFile.parentFile, ".${downloaded.moduleZipFile.name}.part").exists())
        // meta 标注单包，历史列表能列出（不因缺独立 APK 丢弃）
        val meta = org.json.JSONObject(File(updateVersionDir(context, "7.2.0"), "meta.json").readText())
        assertEquals("single_module", meta.optString("package_mode"))
        assertEquals("", meta.optString("apk_name"))
        val history = listDownloadedVersions(context)
        assertEquals(1, history.size)
        assertEquals("7.2.0", history.first().version)
        assertTrue(history.first().singleModule)
        assertNull(history.first().apkFile)
        assertTrue(history.first().moduleZipFile!!.isFile)
        // 重复下载复用已校验 zip，不再发网络
        val callsBefore = transport.downloadCalls
        val reused = downloadReleasePair(context, release, prepared, transport, nowMs = 43L).getOrThrow()
        assertEquals(callsBefore, transport.downloadCalls)
        assertEquals(zipSha, reused.moduleSha256)
    }

    @Test fun singleModulePackage_shaMismatchFailsAndDoesNotEnterFlash() {
        val zipBytes = "single-module-zip-v721".toByteArray()
        val zipSha = updateSha256Hex(zipBytes)
        val zipUrl = "https://github.com/dl/v721-module.zip"
        val release = ReleaseInfo(
            "v7.2.1", "v7.2.1", "notes", "", "", false,
            listOf(ReleaseAsset("MusePhoneAgent-v7.2.1-module.zip", zipBytes.size.toLong(), zipUrl, "sha256:$zipSha")),
        )
        val prepared = prepareReleasePair(release, null).getOrThrow()
        val bad = FakeTransport()
        bad.payloads[zipUrl] = "tampered".toByteArray()
        val failed = downloadReleasePair(context, release, prepared, bad)
        assertTrue(failed.isFailure)
        val dir = updateVersionDir(context, "7.2.1")
        // 校验失败：清理 .part、不留目标 zip、不写 meta（不进刷入）
        assertFalse(File(dir, "MusePhoneAgent-v7.2.1-module.zip").isFile)
        assertFalse(File(dir, "meta.json").isFile)
        dir.listFiles()?.forEach { f -> assertFalse(f.name.endsWith(".part")) }
        assertTrue(listDownloadedVersions(context).isEmpty())
    }

    @Test fun incompleteAttachments_areRejectedWithExplicitReason() {
        val apk = ReleaseAsset("MusePhoneAgent-v7.2.0.apk", 1L, "https://github.com/dl/a.apk", "sha256:" + sha("a"))
        val zipNoSha = ReleaseAsset("MusePhoneAgent-v7.2.0-module.zip", 1L, "https://github.com/dl/m.zip", null)
        // 只有 APK：提示不完整，不强行刷
        val apkOnly = prepareReleasePair(ReleaseInfo("v7.2.0", "n", "", "", "", false, listOf(apk)), null)
        assertTrue(apkOnly.isFailure)
        assertTrue(apkOnly.exceptionOrNull()!!.message!!.contains("模块 zip"))
        // 单包缺 SHA256：拒绝
        val singleNoSha = prepareReleasePair(ReleaseInfo("v7.2.0", "n", "", "", "", false, listOf(zipNoSha)), null)
        assertTrue(singleNoSha.isFailure)
        assertTrue(singleNoSha.exceptionOrNull()!!.message!!.contains("SHA256"))
        // 单包 + 冲突 checksums：拒绝
        val zipSha = sha("m")
        val zip = zipNoSha.copy(digest = "sha256:$zipSha")
        val conflict = prepareReleasePair(
            ReleaseInfo("v7.2.0", "n", "", "", "", false, listOf(zip)),
            "${"f".repeat(64)}  ${zip.name}\n",
        )
        assertTrue(conflict.isFailure)
    }

    @Test fun legacyPair_downloadPathStillWorksAndIsMarked() {
        val apkBytes = "legacy-apk".toByteArray()
        val zipBytes = "legacy-zip".toByteArray()
        val apkSha = updateSha256Hex(apkBytes)
        val zipSha = updateSha256Hex(zipBytes)
        val apkUrl = "https://github.com/dl/legacy.apk"
        val zipUrl = "https://github.com/dl/legacy-module.zip"
        val release = ReleaseInfo(
            "v7.2.3", "v7.2.3", "legacy", "", "", false,
            listOf(
                ReleaseAsset("MusePhoneAgent-v7.2.3.apk", apkBytes.size.toLong(), apkUrl, "sha256:$apkSha"),
                ReleaseAsset("MusePhoneAgent-v7.2.3-module.zip", zipBytes.size.toLong(), zipUrl, "sha256:$zipSha"),
            ),
        )
        val prepared = prepareReleasePair(release, null).getOrThrow()
        assertTrue(prepared.pair.legacyPair)
        assertEquals(apkSha, prepared.apkSha256)
        val transport = FakeTransport()
        transport.payloads[apkUrl] = apkBytes
        transport.payloads[zipUrl] = zipBytes
        val downloaded = downloadReleasePair(context, release, prepared, transport).getOrThrow()
        assertTrue(downloaded.legacyPair)
        assertEquals(2, transport.downloadCalls)
        assertEquals(apkSha, sha256File(downloaded.apkFile!!))
        assertEquals(zipSha, sha256File(downloaded.moduleZipFile))
        val history = listDownloadedVersions(context)
        assertEquals(1, history.size)
        assertFalse(history.first().singleModule)
        assertEquals(apkSha, history.first().apkSha256)
        // 旧成对包缺 APK 校验值 → 拒绝（兼容路径仍要求两个都校验）
        assertTrue(
            prepareReleasePair(
                release.copy(assets = listOf(release.assets[0].copy(digest = null), release.assets[1])),
                null,
            ).isFailure,
        )
    }
}
