package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.0 小任务8 回归钉：首页定制纯逻辑口径（JVM 纯测，FakePrefs 内存实现，
 * 不依赖 Context/Compose——PackageManager 真实切换是 Android 能力，单测钉
 * 纯函数判定与状态持久化口径）。
 * 覆盖：图标选择判定、贴纸上限与文案归一化、文本覆盖回退、完整状态/
 * 隐藏警告默认值与持久化、状态卡背景图文件名合法性、恢复默认。
 */
class V70HomeCustomizationTest {

    // ── 应用图标：组件启停判定（真实切换由 updateHomeAppIcon 调 PM，单测钉判定）──

    @Test
    fun v70_homeAppIconComponents_exactlyOneLauncherEnabled() {
        // DEFAULT = 主入口开、alias 关；ALT = 反之（桌面不会两个入口同时出现）。
        assertEquals(true to false, homeAppIconComponents(HomeAppIcon.DEFAULT))
        assertEquals(false to true, homeAppIconComponents(HomeAppIcon.ALT))
    }

    @Test
    fun v70_homeAppIcon_componentNames_areTheManifestOnes() {
        // 与 AndroidManifest 的 MainActivity 主入口 + .HomeIconAlt alias 一致。
        assertEquals("com.droidbridge.root.MainActivity", HOME_ICON_MAIN_COMPONENT)
        assertEquals("com.droidbridge.root.HomeIconAlt", HOME_ICON_ALT_COMPONENT)
    }

    @Test
    fun v70_homeAppIcon_labels_areChinese() {
        assertEquals("默认", HomeAppIcon.DEFAULT.label)
        assertEquals("星空", HomeAppIcon.ALT.label)
        assertEquals(2, HomeAppIcon.entries.size)
    }

    @Test
    fun v70_homeAppIcon_defaultAndPersistence() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        assertEquals(HomeAppIcon.DEFAULT, s.homeAppIcon)
        // 纯 prefs 侧持久化口径（无 Context 时 updateHomeAppIcon 的落盘路径）：
        // 字段写入由 PM 读回核对后发生，这里钉 prefs 键值往返。
        prefs.edit().putString("home_app_icon", "ALT").commit()
        assertEquals(HomeAppIcon.ALT, ThemeSettings(prefs).homeAppIcon)
        // 非法值回退默认，不崩。
        prefs.edit().putString("home_app_icon", "bogus").commit()
        assertEquals(HomeAppIcon.DEFAULT, ThemeSettings(prefs).homeAppIcon)
    }

    // ── 状态卡贴纸：上限 5 + 文案归一化 + 持久化 ─────────────────────

    @Test
    fun v70_stickers_capAtFive_clampsExcess() {
        val s = ThemeSettings(FakePrefs())
        val input = (1..8).map { "贴纸$it" }
        s.updateHomeStatusStickers(input)
        // 超限明确丢弃尾部（上限 5，第 5 条之后不进状态）。
        assertEquals(HOME_STATUS_STICKER_MAX, s.homeStatusStickers.size)
        assertEquals((1..5).map { "贴纸$it" }, s.homeStatusStickers)
    }

    @Test
    fun v70_stickers_textNormalized_trimAndTruncateAndDropBlank() {
        assertEquals("你好", normalizeHomeSticker("  你好  "))
        assertEquals("x".repeat(HOME_STATUS_STICKER_TEXT_MAX), normalizeHomeSticker("x".repeat(100)))
        assertTrue(normalizeHomeSticker("   ").isBlank())
        val s = ThemeSettings(FakePrefs())
        s.updateHomeStatusStickers(listOf("  保留  ", "   ", "去掉空白后有效"))
        // 空白项剔除、非空白 trim 保留。
        assertEquals(listOf("保留", "去掉空白后有效"), s.homeStatusStickers)
    }

    @Test
    fun v70_stickers_persistAcrossReload_andClear() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        s.updateHomeStatusStickers(listOf("持续化", "贴纸二"))
        val r = ThemeSettings(prefs)
        assertEquals(listOf("持续化", "贴纸二"), r.homeStatusStickers)
        r.updateHomeStatusStickers(emptyList())
        assertTrue(ThemeSettings(prefs).homeStatusStickers.isEmpty())
    }

    // ── 界面文本自定义：回退/截断/命中 ─────────────────────────────

    @Test
    fun v70_customText_emptyOrSameAsDefault_fallsBack() {
        // 空/纯空白/与默认相同 = 回退默认文案（空文本不破布局）。
        assertEquals("连接与诊断", resolveCustomText("连接与诊断", null))
        assertEquals("连接与诊断", resolveCustomText("连接与诊断", ""))
        assertEquals("连接与诊断", resolveCustomText("连接与诊断", "   "))
        assertEquals("连接与诊断", resolveCustomText("连接与诊断", "连接与诊断"))
    }

    @Test
    fun v70_customText_overrideApplies_andTruncates() {
        assertEquals("链路", resolveCustomText("连接与诊断", " 链路 "))
        assertEquals("a".repeat(HOME_TEXT_OVERRIDE_MAX), resolveCustomText("默认", "a".repeat(200)))
    }

    @Test
    fun v70_customText_settingsField_persistsAndApplies() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        s.updateHomeTextOverrides(mapOf("连接与诊断" to "链路诊断", "节点状态" to "状态一览"))
        assertEquals("链路诊断", s.customText("连接与诊断"))
        assertEquals("状态一览", s.customText("节点状态"))
        assertEquals("节点与 Key 池", s.customText("节点与 Key 池")) // 未覆盖 → 默认
        assertEquals("链路诊断", ThemeSettings(prefs).customText("连接与诊断")) // 持久化
        s.updateHomeTextOverrides(emptyMap())
        assertEquals("连接与诊断", ThemeSettings(prefs).customText("连接与诊断"))
    }

    // ── 完整状态 / 隐藏警告：默认值 + 持久化 ─────────────────────────

    @Test
    fun v70_fullStatusAndHideWarnings_defaultsAndPersist() {
        val prefs = FakePrefs()
        val s = ThemeSettings(prefs)
        assertTrue(s.showFullStatus) // 开=显示完整状态明细（默认）
        assertFalse(s.hideHomeWarnings) // 关=正常显示警告（默认）
        s.updateShowFullStatus(false)
        s.updateHideHomeWarnings(true)
        val r = ThemeSettings(prefs)
        assertFalse(r.showFullStatus)
        assertTrue(r.hideHomeWarnings)
    }

    // ── 状态卡背景图：文件名合法性 ─────────────────────────────────

    @Test
    fun v70_statusCardImageName_rejectsUnsafe() {
        assertTrue(isSafeStatusCardImageName("status_card_123.jpg"))
        assertTrue(isSafeStatusCardImageName("a.png"))
        assertFalse(isSafeStatusCardImageName(""))
        assertFalse(isSafeStatusCardImageName("  "))
        assertFalse(isSafeStatusCardImageName("../escape.jpg"))
        assertFalse(isSafeStatusCardImageName("a/b.jpg"))
        assertFalse(isSafeStatusCardImageName("a\\b.jpg"))
        assertFalse(isSafeStatusCardImageName("x".repeat(65)))
    }

    // ── 恢复默认：首页定制各项回默认 ────────────────────────────────

    @Test
    fun v70_resetAppearance_restoresHomeCustomizationDefaults() {
        val s = ThemeSettings(FakePrefs())
        s.updateHomeStatusStickers(listOf("贴纸一", "贴纸二"))
        s.updateHomeTextOverrides(mapOf("连接与诊断" to "链路"))
        s.updateShowFullStatus(false)
        s.updateHideHomeWarnings(true)
        s.updateHomeStatusCardImage("card.jpg")
        s.resetAppearance()
        assertTrue(s.homeStatusStickers.isEmpty())
        assertTrue(s.homeTextOverrides.isEmpty())
        assertTrue(s.showFullStatus)
        assertFalse(s.hideHomeWarnings)
        assertEquals("", s.homeStatusCardImage)
    }
}
