package com.droidbridge.root

import androidx.test.core.app.ApplicationProvider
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
 * 审查第 1、2 项回归测试：
 * 1. 默认模型选择存到 __default__ 伪渠道后，重启读取仍携带真实 channelId，resolveDefault 有效；
 * 2. 自定义渠道新增/改名/改 Base URL/删除、模式切换（沿用上次/固定默认）均落盘并在重启后恢复，
 *    删除渠道清理 CONFIG_PREFS 残留键与自定义索引。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ModelChannelsPersistenceTest {

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Before
    fun clearPrefs() {
        context.getSharedPreferences(ChannelKeyStore.CONFIG_PREFS, 0).edit().clear().commit()
    }

    private fun reloadSelection() =
        ChannelKeyStore.loadChannelConfig(context, ChannelKeyStore.DEFAULT_SELECTION_ID)

    // ---- 第 1 项：默认模型重启后不失效 ----

    @Test
    fun defaultSelection_underPseudoKeyRestoresRealChannelId() {
        val sel = DefaultModelSelection(DefaultModelMode.FIXED, "custom-1", "glm-4.7")
        saveDefaultSelection(context, sel)

        val loaded = reloadSelection()
        assertNotNull(loaded)
        assertEquals(sel, loaded!!.defaultModel)
        assertEquals("custom-1", loaded.defaultModel!!.channelId)
        assertEquals(DefaultModelMode.FIXED, loaded.defaultMode)
    }

    @Test
    fun defaultSelection_resolvesAgainstRealChannelsAfterReload() {
        val channels = listOf(
            ModelChannel("custom-1", "C1", ChannelGroup.CUSTOM, "https://a.example.com/v1", ChannelStatus.OK),
        )
        val models = mapOf("custom-1" to listOf(ChannelModel("m1"), ChannelModel("m2")))
        val sel = DefaultModelSelection(DefaultModelMode.FIXED, "custom-1", "m2")
        ChannelKeyStore.saveChannelConfig(
            context,
            ChannelKeyStore.DEFAULT_SELECTION_ID,
            ChannelKeyStore.ChannelConfig(defaultModel = sel),
        )

        val reloaded = reloadSelection()?.defaultModel
        assertEquals(sel, resolveDefault(reloaded, channels, models))
    }

    @Test
    fun defaultMode_persistsEvenWhenNoModelSelectedOrModeChanged() {
        saveDefaultSelection(context, null, DefaultModelMode.FIXED)
        assertNull(reloadSelection()?.defaultModel)
        assertEquals(DefaultModelMode.FIXED, reloadSelection()?.defaultMode)

        val sel = DefaultModelSelection(DefaultModelMode.FIXED, "workbuddy", "m1")
        saveDefaultSelection(context, sel)
        val changed = sel.copy(mode = DefaultModelMode.LAST_USED)
        saveDefaultSelection(context, changed, DefaultModelMode.LAST_USED)
        assertEquals(DefaultModelMode.LAST_USED, reloadSelection()?.defaultMode)
        assertEquals(changed, reloadSelection()?.defaultModel)
    }

    @Test
    fun clearingDefaultSelection_removesModelAndChannelKeys() {
        saveDefaultSelection(
            context,
            DefaultModelSelection(DefaultModelMode.FIXED, "custom-1", "m1"),
        )
        saveDefaultSelection(context, null, DefaultModelMode.LAST_USED)

        val loaded = reloadSelection()
        assertNotNull(loaded)
        assertNull(loaded!!.defaultModel)
        assertEquals(DefaultModelMode.LAST_USED, loaded.defaultMode)
        assertFalse(
            context.getSharedPreferences(ChannelKeyStore.CONFIG_PREFS, 0)
                .contains("__default__.defaultChannelId"),
        )
    }

    // ---- 第 2 项：自定义渠道列表、Base URL、模式落盘与恢复 ----

    @Test
    fun customChannels_addEditAndReload_restoresPersistedList() {
        val initial = loadInitialModelChannels(context)
        // WorkBuddy 不是预置渠道：初始自定义列表为空，名称由用户自填
        assertFalse(initial.any { it.group == ChannelGroup.CUSTOM })
        assertFalse(initialModelChannels().any { it.name.equals("WorkBuddy", ignoreCase = true) })

        val added = buildCustomChannel(
            rawName = "我的中转",
            rawBaseUrl = "https://relay.example.com/v1/",
            channels = initial,
            newId = nextCustomChannelId(initial),
        ).getOrThrow()
        val withNew = initial + added
        persistChannelList(context, withNew)

        val edited = withNew.map {
            if (it.id == added.id) it.copy(name = "改名渠道", baseUrl = "https://relay2.example.com/v1") else it
        }
        persistChannelList(context, edited)

        val reloaded = loadInitialModelChannels(context)
        assertEquals(edited, reloaded)
        val restoredCustom = ChannelKeyStore.loadCustomChannels(context)!!
        assertEquals(listOf(added.id), restoredCustom.map { it.id })
        assertEquals("改名渠道", restoredCustom.last().name)
        assertEquals("https://relay2.example.com/v1", restoredCustom.last().baseUrl)
    }

    @Test
    fun officialBaseUrlEdit_persistsAndOverridesSeed() {
        val channels = initialModelChannels().map {
            if (it.id == "deepseek") it.copy(baseUrl = "https://ds-proxy.example.com/v1") else it
        }
        persistChannelList(context, channels)

        val restored = loadInitialModelChannels(context)
        assertEquals("https://ds-proxy.example.com/v1", restored.first { it.id == "deepseek" }.baseUrl)
    }

    @Test
    fun clearChannelConfig_removesAllPrefsKeysAndIndexEntry() {
        val prefs = context.getSharedPreferences(ChannelKeyStore.CONFIG_PREFS, 0)
        ChannelKeyStore.saveChannelConfig(
            context,
            "custom-9",
            ChannelKeyStore.ChannelConfig(
                name = "待删",
                baseUrl = "https://del.example.com/v1",
                defaultModel = DefaultModelSelection(DefaultModelMode.FIXED, "custom-9", "m1"),
            ),
        )
        persistChannelList(context, initialModelChannels() + ModelChannel(
            id = "custom-9",
            name = "待删",
            group = ChannelGroup.CUSTOM,
            baseUrl = "https://del.example.com/v1",
            status = ChannelStatus.UNTESTED,
        ))
        assertTrue(prefs.contains("custom-9.name"))
        assertTrue(prefs.contains("custom-9.baseUrl"))
        assertTrue(prefs.contains("custom-9.defaultMode"))
        assertTrue(prefs.contains("custom-9.defaultModelId"))
        assertTrue(prefs.contains("custom-9.defaultChannelId"))

        ChannelKeyStore.clearChannelConfig(context, "custom-9")

        assertNull(ChannelKeyStore.loadChannelConfig(context, "custom-9"))
        for (suffix in listOf(".name", ".baseUrl", ".defaultMode", ".defaultModelId", ".defaultChannelId")) {
            assertFalse("custom-9$suffix should be removed", prefs.contains("custom-9$suffix"))
        }
        val restoredCustom = ChannelKeyStore.loadCustomChannels(context)!!
        assertFalse(restoredCustom.any { it.id == "custom-9" })
    }

    @Test
    fun deleteAllCustomChannels_persistsEmptyIndexWithoutFallbackToSeed() {
        persistChannelList(context, initialModelChannels().filter { it.group != ChannelGroup.CUSTOM })
        assertEquals(emptyList<ModelChannel>(), ChannelKeyStore.loadCustomChannels(context))
        val reloaded = loadInitialModelChannels(context)
        assertFalse(reloaded.any { it.group == ChannelGroup.CUSTOM })
    }

    @Test
    fun modeSwitch_persistsThroughPageHelpers() {
        saveDefaultSelection(context, null, DefaultModelMode.LAST_USED)
        assertEquals(DefaultModelMode.LAST_USED, reloadSelection()?.defaultMode)
        saveDefaultSelection(context, null, DefaultModelMode.FIXED)
        assertEquals(DefaultModelMode.FIXED, reloadSelection()?.defaultMode)
        assertTrue(ChannelKeyStore.hasKey(context, "nonexistent") == false)
    }

    // ---- 第 5 项：clearKey 返回 Boolean，saveKey 空白分支透传结果 ----

    @Test
    fun clearKey_returnsCommitResultAndSaveKeyBlankPropagatesIt() {
        val securePrefs = context.getSharedPreferences(ChannelKeyStore.SECURE_PREFS, 0)
        securePrefs.edit()
            .putString("clear-test.iv", "iv-bytes")
            .putString("clear-test.ct", "ct-bytes")
            .commit()
        assertTrue(ChannelKeyStore.hasKey(context, "clear-test"))

        assertTrue(ChannelKeyStore.clearKey(context, "clear-test"))
        assertFalse(securePrefs.contains("clear-test.iv"))
        assertFalse(securePrefs.contains("clear-test.ct"))
        assertFalse(ChannelKeyStore.hasKey(context, "clear-test"))

        // 空白 channelId 直接失败；空白 key 走 clearKey，不再无条件 true。
        assertFalse(ChannelKeyStore.clearKey(context, "   "))
        assertFalse(ChannelKeyStore.saveKey(context, "   ", "   "))
        assertTrue(ChannelKeyStore.saveKey(context, "clear-test", "   "))

        // commit() 返回 false 时 clearKey 与 saveKey(空白) 都返回 false，不谎报成功。
        val failingContext = object : android.content.ContextWrapper(context) {
            override fun getApplicationContext(): android.content.Context = this
            override fun getSharedPreferences(
                name: String?,
                mode: Int,
            ): android.content.SharedPreferences =
                if (name == ChannelKeyStore.SECURE_PREFS) failingPrefs else super.getSharedPreferences(name, mode)
        }
        assertFalse(ChannelKeyStore.clearKey(failingContext, "clear-test"))
        assertFalse(ChannelKeyStore.saveKey(failingContext, "clear-test", "   "))
    }

    private val failingPrefs = object : android.content.SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any>()
        override fun getString(key: String?, defValue: String?): String? = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = false
        override fun edit(): android.content.SharedPreferences.Editor = failingEditor
        override fun registerOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(
            listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    private val failingEditor = object : android.content.SharedPreferences.Editor {
        override fun putString(key: String?, value: String?) = this
        override fun putStringSet(key: String?, values: MutableSet<String>?) = this
        override fun putInt(key: String?, value: Int) = this
        override fun putLong(key: String?, value: Long) = this
        override fun putFloat(key: String?, value: Float) = this
        override fun putBoolean(key: String?, value: Boolean) = this
        override fun remove(key: String?) = this
        override fun clear() = this
        override fun commit(): Boolean = false
        override fun apply() = Unit
    }
}
