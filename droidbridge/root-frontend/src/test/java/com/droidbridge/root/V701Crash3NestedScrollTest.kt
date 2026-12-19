package com.droidbridge.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * V701-CRASH3 回归钉：点「外观」闪退
 * `IllegalStateException: Vertically scrollable component was measured with
 * an infinity maximum height constraints`。
 *
 * 真机实锤（2026-12-17，MIX4 + Mi 10 Pro 两节点 dropbox，均为 v7.0.1）：
 * SettingDetailPage 外层 Column(Modifier.verticalScroll)（SettingsUi.kt）里，
 * V70AppearanceSection 又自带一层 Column(modifier.verticalScroll)（
 * V70ThemeSettingsUi.kt），嵌套垂直滚动在内层测量时拿到无限最大高度约束
 * → 测量期抛 IllegalStateException。修复：外观 section 不再自带滚动，
 * 滚动统一由 SettingDetailPage 外层承载。
 *
 * 该约束属 Compose 测量期行为，JVM 单测无法真跑组合；这里以源码级门禁钉住：
 * V70ThemeSettingsUi.kt 不得再出现 verticalScroll / LazyColumn 等自带滚动
 * 容器（SettingDetailPage 内的所有 section 同口径），防止回潮。
 */
class V701Crash3NestedScrollTest {

    private fun src(name: String): String {
        val f = File("src/main/java/com/droidbridge/root/$name")
        return f.takeIf { it.exists() }?.readText()
            ?: File("../src/main/java/com/droidbridge/root/$name").readText()
    }

    @Test
    fun appearanceSection_mustNotOwnAVerticalScrollContainer() {
        val s = src("V70ThemeSettingsUi.kt")
        assertFalse(
            "V70ThemeSettingsUi.kt 又引入了 verticalScroll（嵌套滚动回潮，" +
                "SettingDetailPage 外层已承载滚动，见 V701-CRASH3-REPORT.md）",
            s.contains("verticalScroll("),
        )
        assertFalse(
            "V70ThemeSettingsUi.kt 又引入了 rememberScrollState",
            s.contains("rememberScrollState"),
        )
        assertFalse(
            "V70ThemeSettingsUi.kt 又引入了 LazyColumn（同样受无限高度约束限制）",
            Regex("\\bLazyColumn\\b").containsMatchIn(s),
        )
    }

    @Test
    fun settingDetailPage_keepsItsOwnOuterScroll() {
        val s = src("SettingsUi.kt")
        assertTrue(
            "SettingDetailPage 的外层 verticalScroll 必须保留（外观页唯一滚动源）",
            s.contains(".verticalScroll(rememberScrollState())"),
        )
    }

    @Test
    fun fixComment_documentsTheRootCause() {
        val s = src("V70ThemeSettingsUi.kt")
        assertTrue(
            "修复说明注释缺失（V701-CRASH3 根因注释应留在 Column 处）",
            s.contains("V701-CRASH3"),
        )
    }
}
