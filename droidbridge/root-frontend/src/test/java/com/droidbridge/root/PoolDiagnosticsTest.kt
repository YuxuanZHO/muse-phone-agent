package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 模型池诊断纯函数单测：maskApiKey、summarizeFailover。
 * 不覆盖 parsePoolSnapshot（它用 org.json.JSONObject，本地单测只有 Android
 * stub；解析逻辑随真机/代理联调验证）。
 */
class PoolDiagnosticsTest {

    @Test
    fun maskApiKey_longKey_keepsOnlyHeadAndTail() {
        val masked = maskApiKey("sk-abcdefgh12345678")
        assertTrue(masked.startsWith("sk-a"))
        assertTrue(masked.endsWith("5678"))
        assertFalse(masked.contains("cdefgh1234"))
        assertNotEquals("sk-abcdefgh12345678", masked)
    }

    @Test
    fun maskApiKey_shortKey_keepsTwoChars() {
        assertEquals("ab••••", maskApiKey("abcdef"))
    }

    @Test
    fun maskApiKey_empty_isUnset() {
        assertEquals("未设置", maskApiKey(""))
        assertEquals("未设置", maskApiKey("   "))
    }

    @Test
    fun summarizeFailover_badThenGood_isVerified() {
        val result = summarizeFailover(
            failedKeyIds = listOf("kesally-1"),
            onlineKeyIds = listOf("kesally-2"),
            servedKeyId = "kesally-2",
            servedHitsDelta = 1,
            checkOk = true,
        )
        assertEquals(FailoverVerdict.VERIFIED, result.verdict)
        assertEquals("kesally-2", result.servedKeyId)
        assertEquals(listOf("kesally-1"), result.failedKeyIds)
        assertTrue(result.summaryText.contains("kesally-1"))
    }

    @Test
    fun summarizeFailover_allGood_needsNoFailover() {
        val result = summarizeFailover(
            failedKeyIds = emptyList(),
            onlineKeyIds = listOf("kesally-1", "kesally-2"),
            servedKeyId = "kesally-1",
            servedHitsDelta = 1,
            checkOk = true,
        )
        assertEquals(FailoverVerdict.ALL_OK, result.verdict)
    }

    @Test
    fun summarizeFailover_allFailed_isFailedAll() {
        val result = summarizeFailover(
            failedKeyIds = listOf("kesally-1", "kesally-2"),
            onlineKeyIds = emptyList(),
            servedKeyId = null,
            servedHitsDelta = 0,
            checkOk = true,
        )
        assertEquals(FailoverVerdict.FAILED_ALL, result.verdict)
    }

    @Test
    fun summarizeFailover_proxyDown_isInconclusive() {
        val result = summarizeFailover(
            failedKeyIds = emptyList(),
            onlineKeyIds = emptyList(),
            servedKeyId = null,
            servedHitsDelta = 0,
            checkOk = false,
        )
        assertEquals(FailoverVerdict.INCONCLUSIVE, result.verdict)
    }
}
