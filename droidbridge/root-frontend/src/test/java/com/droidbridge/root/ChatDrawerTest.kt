package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 抽屉会话相对时间纯函数单测（ChatDrawer.kt relativeSessionTime）：
 * 不依赖 Context/Compose，可在 JVM 单测里钉住。
 */
class ChatDrawerTest {

    private val now = 1_775_000_000_000L

    @Test
    fun relative_justNow() {
        assertEquals("刚刚", relativeSessionTime(now, now))
        assertEquals("刚刚", relativeSessionTime(now - 30_000L, now))
    }

    @Test
    fun relative_minutesAndHours() {
        assertEquals("5分钟前", relativeSessionTime(now - 5 * 60_000L, now))
        assertEquals("59分钟前", relativeSessionTime(now - 59 * 60_000L, now))
        assertEquals("1小时前", relativeSessionTime(now - 60 * 60_000L, now))
        assertEquals("23小时前", relativeSessionTime(now - 23 * 3_600_000L, now))
    }

    @Test
    fun relative_yesterdayAndDays() {
        assertEquals("昨天", relativeSessionTime(now - 25 * 3_600_000L, now))
        assertEquals("3天前", relativeSessionTime(now - 3 * 86_400_000L, now))
        assertEquals("6天前", relativeSessionTime(now - 6 * 86_400_000L, now))
    }

    @Test
    fun relative_oldFallsBackToDate() {
        // 超过 7 天显示 MM-dd（2026-04-08 前后，按 Asia/Shanghai 计不影响月日）。
        val ts = now - 30 * 86_400_000L
        val text = relativeSessionTime(ts, now)
        assertEquals(5, text.length)
        assertEquals("-", text.substring(2, 3))
    }

    @Test
    fun relative_futureClamped() {
        assertEquals("刚刚", relativeSessionTime(now + 60_000L, now))
    }

    private fun src(name: String): String {
        val f = File("src/main/java/com/droidbridge/root/$name")
        return f.takeIf { it.exists() }?.readText()
            ?: File("../src/main/java/com/droidbridge/root/$name").readText()
    }

    @Test
    fun drawerContent_recomposedByDarkKey() {
        val s = src("ChatDrawer.kt")
        val drawerIdx = s.indexOf("fun ChatDrawer(")
        assertTrue("ChatDrawer 源码存在", drawerIdx >= 0)
        val body = s.substring(drawerIdx)
        assertTrue("ChatDrawer 已有 dark 状态", body.contains("val dark = LocalMuseAppearance.current.palette.dark"))
        assertTrue("抽屉内容必须按 dark 键重组，避免残留旧主题 frost/mask", body.contains("key(dark) {"))
        assertTrue("key(dark) 内需包裹 ChatDrawerContent", body.contains("ChatDrawerContent("))
    }

    @Test
    fun hazeStyle_rememberedByPaletteDark() {
        val s = src("LiquidGlass.kt")
        assertTrue(
            "hazeStyle remember 键需包含 palette.dark，主题切换后重建模糊样式",
            s.contains("val hazeStyle = remember(style.blurRadius, panelBlur, palette.dark) {"),
        )
    }

    @Test
    fun hazeState_rebuiltByPaletteDarkKey() {
        val s = src("OssUi.kt")
        val providerIdx = s.indexOf("fun MuseOssUiProvider(")
        assertTrue("MuseOssUiProvider 源码存在", providerIdx >= 0)
        val body = s.substring(providerIdx)
        assertTrue("OssUi 需导入 androidx.compose.runtime.remember", s.contains("import androidx.compose.runtime.remember"))
        assertTrue("OssUi 不应再导入 runtime.key", !s.contains("import androidx.compose.runtime.key"))
        assertTrue("HazeState 需按 palette.dark 键重建，避免残留旧主题捕获层", body.contains("val hazeState = remember(palette.dark) { HazeState() }"))
        val hazeIdx = body.indexOf("val hazeState = remember(palette.dark) { HazeState() }")
        val localIdx = body.indexOf("CompositionLocalProvider(LocalMuseHazeState provides hazeState)", hazeIdx)
        assertTrue("hazeState 后需紧跟 CompositionLocalProvider", localIdx > hazeIdx)
        assertTrue("不得用 key(palette.dark) 包裹 content 子树导致丢页面状态", !body.contains("key(palette.dark)"))
    }
}
