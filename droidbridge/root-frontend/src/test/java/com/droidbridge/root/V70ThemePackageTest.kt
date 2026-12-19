package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.0 小任务9 回归钉：主题包 JSON 协议 + 本地预设 + 恢复默认/清除外观。
 * 全部 JVM 纯测（FakePrefs 内存实现，见 V68ThemeFeaturesTest），不依赖
 * Context/Compose——文件层（ThemePackageStore 目录 IO）属真机验收项，报告标注。
 */
class V70ThemePackageTest {

    // ── 编码：字段齐全、稳定序、转义 ─────────────────────────────────

    @Test
    fun encode_containsAllFieldsAndEscapesName() {
        val pkg = MuseThemePackage(
            version = THEME_PACKAGE_VERSION, name = "名字\"引号\\反斜",
            theme = "AMOLED", themeMode = "DARK", monetMode = "ON", navBarHover = true,
            cardOpacity = 0.6f, bgBlur = 0.3f, bgScrim = -0.33f, uiScale = 1.05f,
            accentArgb = 0xFF7C66FA.toInt(), moduleDescLines = 4,
            homeStatusStickers = listOf("贴纸\"一", "贴纸二"),
            homeTextOverrides = mapOf("连接与诊断" to "网络"),
        )
        val json = encodeThemePackage(pkg)
        assertTrue(json.contains("\"version\":1"))
        assertTrue(json.contains("\"themeMode\":\"DARK\""))
        assertTrue(json.contains("\"cardOpacity\":0.6"))
        assertTrue(json.contains("\"bgScrim\":-0.33"))
        assertTrue(json.contains("\"navBarHover\":true"))
        assertTrue(json.contains("\"accentArgb\":-8624390")) // 0xFF7C66FA 的 Int 有符号表示
        // accentArgb=0（跟随主题）时不写该字段
        val pkg0 = MuseThemePackage(version = THEME_PACKAGE_VERSION, name = "t0", accentArgb = 0)
        assertFalse(encodeThemePackage(pkg0).contains("accentArgb"))
        // 引号与反斜杠被转义（McpJson.escape 口径）。
        assertFalse(json.contains("名字\"引号"))
        assertTrue(json.contains("\\\"引号"))
    }

    @Test
    fun encode_isStableAcrossCalls() {
        val pkg = localThemePresets().first()
        assertEquals(encodeThemePackage(pkg), encodeThemePackage(pkg))
    }

    // ── 解码：往返 / 忽略未知字段 / 非法输入拒绝 ─────────────────────

    @Test
    fun decode_roundTripsFullPackage() {
        val pkg = MuseThemePackage(
            version = THEME_PACKAGE_VERSION, name = "往返测试",
            theme = "LIQUID_GLASS", themeMode = "SYSTEM", uiStyle = "MIUIX",
            monetMode = "FOLLOW", navBarHover = false, hazeBars = true,
            floatBottomBar = true, liquidGlass = true, predictiveBack = true,
            horizontalBack = true, pageSwipe = true, navBarBlur = true,
            wallpaperBars = false, wallpaperColors = false,
            cardOpacity = 0.75f, bgBlur = 0.2f, bgScrim = 0.4f, uiScale = 1.1f,
            cornerRadius = 24f, blur = 0.55f, accentArgb = 3, moduleDescLines = 6,
            homeStatusCardImage = "status_card_1.jpg",
            homeStatusStickers = listOf("a", "b"),
            homeTextOverrides = mapOf("节点状态" to "机器状态"),
        )
        assertTrue(validateThemePackage(pkg))
        val back = decodeThemePackage(encodeThemePackage(pkg))
        assertEquals(pkg, back)
    }

    @Test
    fun decode_ignoresUnknownFieldsAndToleratesNulls() {
        val json = """{"version":1,"name":"前向兼容","futureField":123,
            "cardOpacity":null,"theme":null,"homeStatusStickers":["x"]}"""
        val pkg = decodeThemePackage(json)
        assertEquals(1, pkg.version)
        assertEquals("前向兼容", pkg.name)
        assertEquals(null, pkg.cardOpacity)
        assertEquals(null, pkg.theme)
        assertEquals(listOf("x"), pkg.homeStatusStickers)
    }

    @Test
    fun decode_rejectsMalformedJson() {
        listOf(
            "not json at all",
            "[1,2,3]", // 顶层不是 object
            """{"name":"缺版本"}""",
            """{"version":1}""", // 缺 name
            """{"version":1,"name":"坏数字","cardOpacity":abc}""",
        ).forEach { bad ->
            assertTrue("应拒绝：$bad", !canImportThemePackage(bad))
        }
    }

    // ── 校验：范围钉住 ───────────────────────────────────────────────

    @Test
    fun validate_rejectsOutOfRangeValues() {
        fun base(op: (MuseThemePackage) -> MuseThemePackage) =
            op(MuseThemePackage(version = THEME_PACKAGE_VERSION, name = "t"))
        assertFalse(validateThemePackage(base { it.copy(version = 2) }))
        assertFalse(validateThemePackage(base { it.copy(name = " ") }))
        assertFalse(validateThemePackage(base { it.copy(cardOpacity = 0.05f) }))
        assertFalse(validateThemePackage(base { it.copy(bgScrim = 1.5f) }))
        assertFalse(validateThemePackage(base { it.copy(uiScale = 1.2f) }))
        assertFalse(validateThemePackage(base { it.copy(blur = -0.1f) }))
        assertFalse(validateThemePackage(base { it.copy(moduleDescLines = 11) }))
        assertFalse(validateThemePackage(base { it.copy(homeStatusStickers = List(6) { "x" }) }))
        assertTrue(validateThemePackage(base { it.copy(uiScale = 1.15f, bgScrim = -1f) }))
    }

    // ── 应用：ThemeSettings 真实生效 + 持久化（FakePrefs）────────────

    @Test
    fun applyThemePackage_updatesStateAndPersists() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        s.applyThemePackage(
            MuseThemePackage(
                version = THEME_PACKAGE_VERSION, name = "应用",
                theme = "AMOLED", themeMode = "DARK", monetMode = "OFF",
                navBarHover = true, liquidGlass = false, cardOpacity = 0.9f,
                bgBlur = 0.1f, bgScrim = 0.5f, uiScale = 1.15f,
                moduleDescLines = 7, homeTextOverrides = mapOf("连接与诊断" to "链路"),
            ),
        )
        assertEquals(MuseThemeId.AMOLED, s.themeId)
        assertEquals(ThemeMode.DARK, s.themeMode)
        assertEquals(MonetMode.OFF, s.monetMode)
        assertTrue(s.navBarHover)
        assertFalse(s.liquidGlass)
        assertEquals(0.9f, s.cardOpacity, 0.0001f)
        assertEquals(0.1f, s.bgBlur, 0.0001f)
        assertEquals(0.5f, s.bgScrim, 0.0001f)
        assertEquals(1.15f, s.uiScale, 0.0001f)
        assertEquals(7, s.moduleDescLines)
        assertEquals("链路", s.customText("连接与诊断"))
        // 持久化：重载后保持（真实 prefs 往返）。
        val reloaded = ThemeSettings(prefs)
        assertEquals(MuseThemeId.AMOLED, reloaded.themeId)
        assertEquals("链路", reloaded.customText("连接与诊断"))
    }

    @Test
    fun applyThemePackage_nullFieldsLeaveStateUntouched() {
        val s = ThemeSettings(FakePrefs())
        s.updateCardOpacity(0.8f)
        s.applyThemePackage(MuseThemePackage(version = THEME_PACKAGE_VERSION, name = "空包"))
        assertEquals(0.8f, s.cardOpacity, 0.0001f) // null 字段跳过
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
    }

    @Test
    fun applyThemePackage_illegalEnumValueIsSkippedNotCrash() {
        val s = ThemeSettings(FakePrefs())
        s.applyThemePackage(
            MuseThemePackage(version = THEME_PACKAGE_VERSION, name = "坏枚举", theme = "NOT_A_THEME"),
        )
        assertEquals(MuseThemeId.LIQUID_GLASS, s.themeId) // 原主题保持
    }

    // ── 快照：当前外观 → 包 → 应用 = 完整还原（导出/制作口径）────────

    @Test
    fun currentThemePackage_snapshotRestoresAllFields() {
        val s = ThemeSettings(FakePrefs())
        s.updateTheme(MuseThemeId.WALLPAPER)
        s.updateThemeMode(ThemeMode.LIGHT)
        s.updateMonetMode(MonetMode.ON)
        s.updateUiStyle(UiStyleMode.MATERIAL)
        s.updateNavBarHover(true)
        s.updateHazeBars(false)
        s.updateFloatBottomBar(false)
        s.updateLiquidGlass(false)
        s.updatePredictiveBack(false)
        s.updateHorizontalBack(false)
        s.updatePageSwipe(false)
        s.updateNavBarBlur(false)
        s.updateWallpaperBars(true)
        s.updateWallpaperColors(true)
        s.updateCardOpacity(0.7f)
        s.updateBgBlur(0.4f)
        s.updateBgScrim(0.25f)
        s.updateUiScale(0.9f)
        s.updateCornerRadius(30f)
        s.updateBlur(0.8f)
        s.updateAccent(androidx.compose.ui.graphics.Color(0xFF0096C7))
        s.updateModuleDescLines(5)
        s.updateHomeStatusStickers(listOf("贴纸"))
        s.updateHomeTextOverrides(mapOf("节点状态" to "机器状态"))
        val pkg = currentThemePackage(s, "完整快照")
        assertTrue(validateThemePackage(pkg))
        // JSON 往返再应用回一个新实例，全部字段一致。
        val restored = ThemeSettings(FakePrefs())
        restored.applyThemePackage(decodeThemePackage(encodeThemePackage(pkg)))
        assertEquals(s.themeId, restored.themeId)
        assertEquals(s.themeMode, restored.themeMode)
        assertEquals(s.monetMode, restored.monetMode)
        assertEquals(s.uiStyle, restored.uiStyle)
        assertEquals(s.navBarHover, restored.navBarHover)
        assertEquals(s.hazeBars, restored.hazeBars)
        assertEquals(s.floatBottomBar, restored.floatBottomBar)
        assertEquals(s.liquidGlass, restored.liquidGlass)
        assertEquals(s.predictiveBack, restored.predictiveBack)
        assertEquals(s.horizontalBack, restored.horizontalBack)
        assertEquals(s.pageSwipe, restored.pageSwipe)
        assertEquals(s.navBarBlur, restored.navBarBlur)
        assertEquals(s.wallpaperBars, restored.wallpaperBars)
        assertEquals(s.wallpaperColors, restored.wallpaperColors)
        assertEquals(s.cardOpacity, restored.cardOpacity, 0.0001f)
        assertEquals(s.bgBlur, restored.bgBlur, 0.0001f)
        assertEquals(s.bgScrim, restored.bgScrim, 0.0001f)
        assertEquals(s.uiScale, restored.uiScale, 0.0001f)
        assertEquals(s.cornerRadius, restored.cornerRadius, 0.0001f)
        assertEquals(s.blur, restored.blur, 0.0001f)
        assertEquals(s.accentArgb, restored.accentArgb)
        assertEquals(s.moduleDescLines, restored.moduleDescLines)
        assertEquals(s.homeStatusStickers, restored.homeStatusStickers)
        assertEquals(s.homeTextOverrides, restored.homeTextOverrides)
    }

    @Test
    fun currentThemePackage_normalizesName() {
        val s = ThemeSettings(FakePrefs())
        assertEquals("长名字被截断到40字", 40, currentThemePackage(s, "长".repeat(50)).name.length)
        assertEquals("我的主题", currentThemePackage(s, "   ").name)
        assertEquals("斜杠 被替换", currentThemePackage(s, "斜杠/被替换").name, "斜杠 被替换")
    }

    // ── 内置预设：可导入、可应用 ─────────────────────────────────────

    @Test
    fun localPresets_areValidAndApplicable() {
        val presets = localThemePresets()
        assertTrue(presets.size >= 3)
        presets.forEach { pkg ->
            assertTrue("${pkg.name} 校验应过", validateThemePackage(pkg))
            assertTrue(canImportThemePackage(encodeThemePackage(pkg)))
        }
        val s = ThemeSettings(FakePrefs())
        presets.forEach { s.applyThemePackage(it) }
        assertEquals(MuseThemeId.AMOLED, s.themeId) // 最后一个预设生效
    }

    // ── 文件名/名字合法性（纯函数，防路径越界）──────────────────────

    @Test
    fun isSafeThemePackageName_rejectsTraversalAndUnsafeChars() {
        assertTrue(isSafeThemePackageName("我的主题"))
        assertTrue(isSafeThemePackageName("Liquid Glass 2.0"))
        assertFalse(isSafeThemePackageName(""))
        assertFalse(isSafeThemePackageName(" "))
        assertFalse(isSafeThemePackageName("../etc/passwd"))
        assertFalse(isSafeThemePackageName("a/b"))
        assertFalse(isSafeThemePackageName("a\\b"))
        assertTrue("间隔号「·」是预设名实际使用的合法字符", isSafeThemePackageName("液态玻璃 · 深色"))
        assertFalse(isSafeThemePackageName("<script>"))
        assertFalse(isSafeThemePackageName("长".repeat(41)))
    }

    @Test
    fun normalizeThemePackageName_stripsAndTruncates() {
        assertEquals("我的主题", normalizeThemePackageName("  我的主题  "))
        assertEquals("a b b", normalizeThemePackageName("a/b\\b")) // 每个路径分隔符各换一个空格
        assertEquals("我的主题", normalizeThemePackageName("", "我的主题"))
        assertEquals(40, normalizeThemePackageName("长".repeat(50)).length)
    }

    // ── 恢复默认 / 清除全部外观（真实回位 + 持久化）─────────────────

    @Test
    fun resetAppearance_restoresValuesButKeepsThemeChoice() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        s.updateTheme(MuseThemeId.MIUIX_MONET)
        s.updateCardOpacity(0.2f)
        s.updateBgBlur(0.9f)
        s.updateBgScrim(0.8f)
        s.updateUiScale(1.15f)
        s.updateHomeStatusStickers(listOf("a", "b"))
        s.updateHomeTextOverrides(mapOf("连接与诊断" to "链路"))
        s.updateShowFullStatus(false)
        s.updateHideHomeWarnings(true)
        s.resetAppearance()
        assertEquals(MuseThemeId.MIUIX_MONET, s.themeId) // 主题选择保留
        assertEquals(CARD_OPACITY_DEFAULT, s.cardOpacity, 0.0001f)
        assertEquals(BG_BLUR_DEFAULT, s.bgBlur, 0.0001f)
        assertEquals(BG_SCRIM_DEFAULT, s.bgScrim, 0.0001f)
        assertEquals(UI_SCALE_DEFAULT, s.uiScale, 0.0001f)
        assertTrue(s.homeStatusStickers.isEmpty())
        assertTrue(s.homeTextOverrides.isEmpty())
        assertTrue(s.showFullStatus)
        assertFalse(s.hideHomeWarnings)
        val reloaded = ThemeSettings(prefs)
        assertEquals(UI_SCALE_DEFAULT, reloaded.uiScale, 0.0001f)
        assertTrue(reloaded.homeTextOverrides.isEmpty())
    }

    @Test
    fun clearAllAppearance_restoresEverythingIncludingTheme() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        s.updateTheme(MuseThemeId.AMOLED)
        s.updateThemeMode(ThemeMode.DARK)
        s.updateMonetMode(MonetMode.OFF)
        s.updateUiStyle(UiStyleMode.MATERIAL)
        s.updateNavBarHover(true)
        s.updateHazeBars(false)
        s.updateFloatBottomBar(false)
        s.updateLiquidGlass(false)
        s.updateCardOpacity(0.3f)
        s.clearAllAppearance()
        assertEquals(MuseThemeId.LIQUID_GLASS, s.themeId)
        assertEquals(ThemeMode.SYSTEM, s.themeMode)
        assertEquals(MonetMode.FOLLOW, s.monetMode)
        assertEquals(UiStyleMode.MIUIX, s.uiStyle)
        assertFalse(s.navBarHover)
        assertTrue(s.hazeBars)
        assertTrue(s.floatBottomBar)
        assertTrue(s.liquidGlass)
        assertEquals(CARD_OPACITY_DEFAULT, s.cardOpacity, 0.0001f)
        val reloaded = ThemeSettings(prefs)
        assertEquals(MonetMode.FOLLOW, reloaded.monetMode)
        assertTrue(reloaded.liquidGlass)
    }

    // ── Float 稳定编码 ───────────────────────────────────────────────

    /** v7.0 小任务9 修复钉：parseJsonString 逐转义消费（此前整段 substring
     *  丢 unescape 会吞后续字符，含引号/反斜杠的名字解码即 missing name）。 */
    @Test
    fun decode_roundTripsEscapedNameAndOverrides() {
        val pkg = MuseThemePackage(
            version = THEME_PACKAGE_VERSION, name = "名字\"引号\\反斜",
            homeTextOverrides = mapOf("键\"引号" to "值\\反斜杠"),
            homeStatusStickers = listOf("贴\\纸", "贴\"纸"),
        )
        val back = decodeThemePackage(encodeThemePackage(pkg))
        assertEquals(pkg, back)
    }

    /** -1 = 跟随主题默认（UI 重置与内置预设真实取值），校验须放行。 */
    @Test
    fun validate_allowsCornerRadiusNegativeOne() {
        assertTrue(validateThemePackage(MuseThemePackage(version = THEME_PACKAGE_VERSION, name = "t", cornerRadius = -1f)))
        assertFalse(validateThemePackage(MuseThemePackage(version = THEME_PACKAGE_VERSION, name = "t", cornerRadius = 0f)))
        assertFalse(validateThemePackage(MuseThemePackage(version = THEME_PACKAGE_VERSION, name = "t", cornerRadius = 5f)))
    }


    @Test
    fun fmtFloat_producesStableNumbers() {
        assertEquals("1", fmtFloat(1.0f))
        assertEquals("0.6", fmtFloat(0.6f))
        assertEquals("-0.33", fmtFloat(-0.33f))
        assertNotNull(runCatching { fmtFloat(Float.NaN) }.exceptionOrNull())
        assertNotNull(runCatching { fmtFloat(Float.POSITIVE_INFINITY) }.exceptionOrNull())
    }
}
