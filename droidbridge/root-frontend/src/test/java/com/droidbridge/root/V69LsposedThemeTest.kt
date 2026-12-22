package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v6.9 真 LSPosed 主题特性回归钉（纯函数，JVM 可跑）：
 * 预测性返回跟手口径与开关分流、玻璃分层、悬浮底栏几何、
 * 双风格质感、液态玻璃开关持久化、模糊半径映射。
 */
class V69LsposedThemeTest {

    @Test
    fun predictiveTransform_endpointsAndClamp() {
        val start = predictiveBackTransform(0f)
        assertEquals(1f, start.currentScale, 0.0001f)
        assertEquals(0.96f, start.previousScale, 0.0001f)
        assertEquals(-0.125f, start.previousTranslationFraction, 0.0001f)
        val end = predictiveBackTransform(1f)
        assertEquals(0.92f, end.currentScale, 0.0001f)
        assertEquals(1f, end.previousScale, 0.0001f)
        assertEquals(0f, end.previousTranslationFraction, 0.0001f)
        // 越界钳制：取消回弹/过拖不越界。
        assertEquals(start, predictiveBackTransform(-0.5f))
        assertEquals(end, predictiveBackTransform(1.5f))
    }

    @Test
    fun predictiveTransform_monotonicMidpoint() {
        val mid = predictiveBackTransform(0.5f)
        assertEquals(0.96f, mid.currentScale, 0.0001f)
        assertEquals(0.98f, mid.previousScale, 0.0001f)
        assertTrue(mid.previousAlpha > predictiveBackTransform(0f).previousAlpha)
        assertTrue(mid.currentAlpha < predictiveBackTransform(0f).currentAlpha)
    }

    @Test
    fun backTransitionKinds_switchesIndependent() {
        assertEquals(BackTransitionKind.PREDICTIVE_PREVIEW, predictiveTransitionKind(true))
        assertEquals(BackTransitionKind.NO_PREVIEW, predictiveTransitionKind(false))
        assertEquals(BackTransitionKind.HORIZONTAL_POP, popTransitionKind(true))
        assertEquals(BackTransitionKind.FADE_POP, popTransitionKind(false))
    }

    @Test
    fun glassLayerMode_fourCombinations() {
        assertEquals(GlassLayerMode.LIQUID_BLUR, glassLayerMode(true, true))
        assertEquals(GlassLayerMode.FROSTED_BLUR, glassLayerMode(true, false))
        assertEquals(GlassLayerMode.LIQUID_ONLY, glassLayerMode(false, true))
        assertEquals(GlassLayerMode.SOLID, glassLayerMode(false, false))
    }

    @Test
    fun bottomBarGeometry_floatVsDocked() {
        val floating = bottomBarGeometry(true)
        assertTrue(floating.horizontalMarginDp > 0f)
        assertTrue(floating.bottomMarginDp > 0f)
        assertTrue(floating.cornerRadiusDp >= 24f)
        // v7.0 小任务5：悬浮态的列表垫高走 bottomMarginDp（bottomBarGeometry
        // 悬浮分支 listExtraPadDp=0，不与 bottomMarginDp 双扣）。
        assertTrue(floating.listExtraPadDp >= 0f)
        val docked = bottomBarGeometry(false)
        assertEquals(0f, docked.horizontalMarginDp, 0.0001f)
        assertEquals(0f, docked.cornerRadiusDp, 0.0001f)
        assertTrue(docked.listExtraPadDp <= 0f)
    }

    @Test
    fun uiStyleTokens_miuixVsMaterialDiffer() {
        val miuix = uiStyleTokens(UiStyleMode.MIUIX)
        val material = uiStyleTokens(UiStyleMode.MATERIAL)
        assertTrue(miuix.cardRadiusDp > material.cardRadiusDp)
        assertTrue(miuix.rowVerticalPadDp > material.rowVerticalPadDp)
        assertTrue(miuix.switchAccent)
        assertFalse(material.switchAccent)
    }

    @Test
    fun liquidGlass_defaultOnAndPersists() {
        val prefs = FakePrefsV69()
        val settings = ThemeSettings(prefs)
        assertTrue(settings.liquidGlass)
        settings.updateLiquidGlass(false)
        assertFalse(ThemeSettings(prefs).liquidGlass)
    }

    @Test
    fun blurRadius_mapsStrengthAndClamps() {
        assertEquals(14f, liquidGlassBlurRadius(0f).value, 0.0001f)
        assertEquals(24f, liquidGlassBlurRadius(1f).value, 0.0001f)
        assertEquals(24f, liquidGlassBlurRadius(2f).value, 0.0001f)
        assertEquals(14f, liquidGlassBlurRadius(-1f).value, 0.0001f)
    }

    @Test
    fun themeMode_systemIsDefaultForFollowSystem() {
        assertEquals(ThemeMode.SYSTEM, ThemeSettings(FakePrefsV69()).themeMode)
        assertEquals(
            MuseThemeId.LIQUID_GLASS,
            effectiveThemeId(MuseThemeId.MIUIX_MONET, ThemeMode.SYSTEM, systemDark = true),
        )
        assertEquals(
            MuseThemeId.MIUIX_MONET,
            effectiveThemeId(MuseThemeId.LIQUID_GLASS, ThemeMode.SYSTEM, systemDark = false),
        )
    }
}

/** 内存版 SharedPreferences（JVM 单测用，仅覆盖 ThemeSettings 用到的 API）。 */
private class FakePrefsV69 : android.content.SharedPreferences {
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
