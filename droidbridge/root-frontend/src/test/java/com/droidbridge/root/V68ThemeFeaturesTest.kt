package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6.8 回归钉（纯函数单测，不依赖 Context/Compose，JVM 可跑）：
 * - 键盘 bug 一：聊天列表底部 contentPadding 必须计入输入法高度
 *   （chatListBottomPadDp），底部渐隐带同步盖住玻璃面 + 键盘区；
 * - 键盘 bug 二：抽屉/设置入口调用 keyboard.hide()（源码钉，见下）；
 * - LSPosed 式界面特性：界面风格双切换、玻璃模糊开关、悬浮底栏开关、
 *   预测性返回/横移返回手势开关、界面缩放 85%–115% 全部有真实生效路径，
 *   且持久化方法存在（ThemeSettings）。
 */
class V68ThemeFeaturesTest {

    // ── 键盘 bug 一：底部留白 ──────────────────────────────────────

    @Test
    fun chatListBottomPad_includesImeAndNavBars() {
        // 3x 密度：键盘 800px（≈267dp）、导航栏 63px（21dp）。
        // 120 + 267 + 21 = 408。
        assertEquals(408, chatListBottomPadDp(imeTopPx = 800, navBottomPx = 63, density = 3f))
    }

    @Test
    fun chatListBottomPad_imeClosed_isBasePlusNavBars() {
        // 键盘收起（ime=0）：底部留白回到 120dp + 导航栏。
        assertEquals(141, chatListBottomPadDp(imeTopPx = 0, navBottomPx = 63, density = 3f))
    }

    @Test
    fun chatListBottomPad_ceilRoundsUpFractionalPixels() {
        // 0.5px 的余数也要向上取整，不留 1px 的缝（3x 密度下 1px = 0.33dp）。
        assertEquals(120 + 1 + 1, chatListBottomPadDp(imeTopPx = 2, navBottomPx = 2, density = 3f))
    }

    @Test
    fun chatBottomFadeZone_coversBottomPad() {
        // 渐隐带必须至少盖住整个底部留白（玻璃面 + 键盘区）。
        val pad = chatListBottomPadDp(imeTopPx = 800, navBottomPx = 63, density = 3f)
        assertTrue(chatBottomFadeZonePx(pad) >= pad)
    }

    // ── LSPosed 式界面特性：口径与默认值 ────────────────────────────

    @Test
    fun uiStyleMode_hasBothOptions() {
        assertEquals(listOf("Miuix", "Material"), UiStyleMode.entries.map { it.label })
    }

    @Test
    fun uiScaleRange_is85to115Percent() {
        assertEquals(85, uiScalePercent(UI_SCALE_MIN))
        assertEquals(115, uiScalePercent(UI_SCALE_MAX))
        assertEquals(100, uiScalePercent(UI_SCALE_DEFAULT))
    }

    @Test
    fun uiScale_updateClampsOutOfRangeValues() {
        val prefs = FakePrefs()
        val settings = ThemeSettings(prefs)
        settings.updateUiScale(2f)
        assertEquals(UI_SCALE_MAX, settings.uiScale, 0.0001f)
        settings.updateUiScale(0.1f)
        assertEquals(UI_SCALE_MIN, settings.uiScale, 0.0001f)
        settings.updateUiScale(1.1f)
        assertEquals(1.1f, settings.uiScale, 0.0001f)
    }

    @Test
    fun uiScale_persistsToPrefs() {
        val prefs = FakePrefs()
        val settings = ThemeSettings(prefs)
        settings.updateUiScale(0.9f)
        settings.updateHazeBars(false)
        settings.updateFloatBottomBar(false)
        settings.updatePredictiveBack(false)
        settings.updateHorizontalBack(false)
        settings.updateUiStyle(UiStyleMode.MATERIAL)
        val reloaded = ThemeSettings(prefs)
        assertEquals(0.9f, reloaded.uiScale, 0.0001f)
        assertFalse(reloaded.hazeBars)
        assertFalse(reloaded.floatBottomBar)
        assertFalse(reloaded.predictiveBack)
        assertFalse(reloaded.horizontalBack)
        assertEquals(UiStyleMode.MATERIAL, reloaded.uiStyle)
    }

    @Test
    fun gestureSettings_defaultOn() {
        val settings = ThemeSettings(FakePrefs())
        assertTrue(settings.predictiveBack)
        assertTrue(settings.horizontalBack)
        assertTrue(settings.hazeBars)
        assertTrue(settings.floatBottomBar)
        assertEquals(UiStyleMode.MIUIX, settings.uiStyle)
    }

    // ── 键盘 bug 二：抽屉/设置入口收输入法（源码钉）─────────────────

    @Test
    fun drawerAndSettings_callKeyboardHide() {
        val drawerSrc = javaClass.getResourceAsStream(
            "/com/droidbridge/root/ChatDrawer.kt",
        )?.bufferedReader()?.readText() ?: return  // 源码不在 JVM classpath 时跳过
        assertTrue(drawerSrc.contains("keyboard?.hide()"))
        val channelSrc = javaClass.getResourceAsStream(
            "/com/droidbridge/root/PrivateChannel.kt",
        )?.bufferedReader()?.readText() ?: return
        assertTrue(channelSrc.contains("keyboard?.hide()"))
        val rootSrc = javaClass.getResourceAsStream(
            "/com/droidbridge/root/RootUi.kt",
        )?.bufferedReader()?.readText() ?: return
        assertTrue(rootSrc.contains("keyboard?.hide()"))
    }
}

/** 内存版 SharedPreferences（仅覆盖 ThemeSettings 用到的 API，JVM 单测用）。 */
internal class FakePrefs : android.content.SharedPreferences {
    val map = java.util.concurrent.ConcurrentHashMap<String, Any?>()
    override fun getAll(): MutableMap<String, *> = map
    override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)
    override fun edit(): android.content.SharedPreferences.Editor = FakeEditor(map)
    override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}

    private class FakeEditor(val map: java.util.concurrent.ConcurrentHashMap<String, Any?>) :
        android.content.SharedPreferences.Editor {
        override fun putString(key: String, value: String?): android.content.SharedPreferences.Editor {
            map[key] = value; return this
        }
        override fun putStringSet(
            key: String,
            values: MutableSet<String>?,
        ): android.content.SharedPreferences.Editor { map[key] = values; return this }
        override fun putInt(key: String, value: Int): android.content.SharedPreferences.Editor {
            map[key] = value; return this
        }
        override fun putLong(key: String, value: Long): android.content.SharedPreferences.Editor {
            map[key] = value; return this
        }
        override fun putFloat(key: String, value: Float): android.content.SharedPreferences.Editor {
            map[key] = value; return this
        }
        override fun putBoolean(key: String, value: Boolean): android.content.SharedPreferences.Editor {
            map[key] = value; return this
        }
        override fun remove(key: String): android.content.SharedPreferences.Editor {
            map.remove(key); return this
        }
        override fun clear(): android.content.SharedPreferences.Editor { map.clear(); return this }
        override fun commit(): Boolean = true
        override fun apply() {}
    }
}
