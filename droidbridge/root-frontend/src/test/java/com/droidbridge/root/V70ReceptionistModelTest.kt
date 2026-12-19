package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.0 小任务10 单测：接待员模型选择器纯函数。
 * 只钉不依赖 Android/网络的纯逻辑（列表解析、模型名校验、写穿合并）；
 * HTTP 拉取与 su 写盘走真机验收（与本仓库既有 PoolDiagnosticsTest 同口径）。
 */
class V70ReceptionistModelTest {

    // ---- extractJsonArrayObjects / parsePoolModels --------------------------

    @Test
    fun parsePoolModels_openAiShape_parsesIds() {
        val json = """
            {"object":"list","data":[
              {"id":"glm-5.3-flash","object":"model","created":1700000000,"owned_by":"kesally"},
              {"id":"deepseek-v3","object":"model","created":1700000001,"owned_by":"kesally"}
            ]}
        """.trimIndent()
        val models = parsePoolModels(json)
        assertEquals(listOf("glm-5.3-flash", "deepseek-v3"), models.map { it.id })
        assertEquals("kesally", models[0].ownedBy)
        assertEquals(1700000000L, models[0].created)
    }

    @Test
    fun parsePoolModels_escapesAndBracesInsideStrings_doNotBreakParsing() {
        val json = """{"data":[{"id":"weird\"{]}model","owned_by":"a\"b"},{"id":"plain"}]}"""
        val models = parsePoolModels(json)
        assertEquals(listOf("weird\"{]}model", "plain"), models.map { it.id })
        assertEquals("a\"b", models[0].ownedBy)
    }

    @Test
    fun parsePoolModels_missingIdEntriesAreSkipped_andDuplicatesRemoved() {
        val json = """{"data":[{"owned_by":"x"},{"id":"a"},{"id":"a"},{"id":""},{"id":"  b  "}]}"""
        val models = parsePoolModels(json)
        assertEquals(listOf("a", "b"), models.map { it.id })
    }

    @Test
    fun parsePoolModels_badShapes_returnEmpty() {
        assertEquals(emptyList<PoolModel>(), parsePoolModels("""{"error":{"code":401}}"""))
        assertEquals(emptyList<PoolModel>(), parsePoolModels("not json at all"))
        assertEquals(emptyList<PoolModel>(), parsePoolModels("""{"data":[]}"""))
        assertEquals(emptyList<PoolModel>(), parsePoolModels("""{"data":{"id":"not-an-array"}}"""))
    }

    // ---- validatePoolModelName ----------------------------------------------

    @Test
    fun validatePoolModelName_rejectsEmptyBlankWhitespaceQuotes() {
        assertFalse(validatePoolModelName(""))
        assertFalse(validatePoolModelName("   "))
        assertFalse(validatePoolModelName("glm 5.3"))
        assertFalse(validatePoolModelName("glm\t5.3"))
        assertFalse(validatePoolModelName("""glm"5.3"""))
    }

    @Test
    fun validatePoolModelName_acceptsNormalNames() {
        assertTrue(validatePoolModelName("glm-5.3-flash"))
        assertTrue(validatePoolModelName("deepseek-v3.1"))
    }

    // ---- mergeAgentConfigModel（写穿持久化的核心） ----------------------------

    @Test
    fun mergeAgentConfigModel_swapsModel_keepsEnabledAndBaseUrl() {
        val existing = """{"enabled":true,"base_url":"https://work.h.kesally.ren","model":"glm-5.3-flash"}"""
        val merged = mergeAgentConfigModel(existing, "deepseek-v3")
        assertTrue(merged.contains("\"model\":\"deepseek-v3\""))
        assertTrue(merged.contains("\"enabled\":true"))
        assertTrue(merged.contains("\"base_url\":\"https://work.h.kesally.ren\""))
        assertFalse(merged.contains("glm-5.3-flash"))
    }

    @Test
    fun mergeAgentConfigModel_missingFile_fallsBackToDaemonDefaults() {
        // agent.rs load_config 的默认：base_url=DEFAULT_POOL_BASE_URL、enabled=false。
        val merged = mergeAgentConfigModel("", "glm-5.3-flash")
        assertEquals(
            """{"enabled":false,"base_url":"$DEFAULT_POOL_BASE_URL","model":"glm-5.3-flash"}""",
            merged,
        )
    }

    @Test
    fun mergeAgentConfigModel_disabledConfig_staysDisabled() {
        val existing = """{"enabled":false,"base_url":"https://other.example.com","model":"a"}"""
        val merged = mergeAgentConfigModel(existing, "b")
        assertTrue(merged.contains("\"enabled\":false"))
        assertTrue(merged.contains("\"base_url\":\"https://other.example.com\""))
        assertTrue(merged.contains("\"model\":\"b\""))
    }

    @Test
    fun mergeAgentConfigModel_nonHttpsBaseUrl_fallsBackToPoolDefault() {
        // agent.rs 只接受 https:// 的 base_url；http 旁路不被继承。
        val existing = """{"enabled":true,"base_url":"http://127.0.0.1:18765","model":"a"}"""
        val merged = mergeAgentConfigModel(existing, "b")
        assertTrue(merged.contains("\"base_url\":\"$DEFAULT_POOL_BASE_URL\""))
        assertTrue(merged.contains("\"enabled\":true"))
    }

    @Test
    fun mergeAgentConfigModel_outputIsRoundTripStable() {
        val existing = """{"enabled":true,"base_url":"https://work.h.kesally.ren","model":"a"}"""
        val once = mergeAgentConfigModel(existing, "b")
        val twice = mergeAgentConfigModel(once, "c")
        assertTrue(twice.contains("\"model\":\"c\""))
        assertTrue(twice.contains("\"enabled\":true"))
        assertTrue(twice.contains("\"base_url\":\"https://work.h.kesally.ren\""))
        // 再切回 a 也走同一函数（任意切换，不限方向）。
        val back = mergeAgentConfigModel(twice, "a")
        assertTrue(back.contains("\"model\":\"a\""))
    }

    // ---- PoolModel 数据形状 --------------------------------------------------

    @Test
    fun poolModel_optionalFieldsMayBeNull() {
        val model = PoolModel(id = "only-id")
        assertEquals("only-id", model.id)
        assertNull(model.ownedBy)
        assertNull(model.created)
    }
}
