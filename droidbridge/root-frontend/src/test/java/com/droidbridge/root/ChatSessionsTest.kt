package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 会话 / 流式 / 主题纯函数单测：deriveSessionTitle、isValidSessionId、
 * newSessionId、revealStep、effectiveThemeId，均不依赖 Context/Compose。
 */
class ChatSessionsTest {

    private fun msg(from: String, text: String, ts: Long = 1L) =
        ChatMessage("id-$ts-$from", from, "text", text, null, 0, ts)

    @Test
    fun deriveTitle_firstUserMessage_truncated() {
        val messages = listOf(
            msg("muse", "你好"),
            msg("user", "帮我查一下今天北京的天气怎么样再告诉我"),
            msg("user", "第二条"),
        )
        assertEquals("帮我查一下今天北京的天气怎么样再告诉我".take(18) + "…", deriveSessionTitle(messages))
    }

    @Test
    fun deriveTitle_shortMessage_keptWhole() {
        assertEquals("查看手机状态", deriveSessionTitle(listOf(msg("user", "查看手机状态"))))
    }

    @Test
    fun deriveTitle_noUserMessage_fallback() {
        assertEquals("新会话", deriveSessionTitle(listOf(msg("muse", "你好"))))
        assertEquals("新会话", deriveSessionTitle(emptyList()))
        assertEquals("自定义", deriveSessionTitle(emptyList(), "自定义"))
    }

    @Test
    fun deriveTitle_whitespaceNormalized() {
        assertEquals("你好 世界", deriveSessionTitle(listOf(msg("user", "  你好\n  世界  "))))
    }

    @Test
    fun sessionId_validAndInvalid() {
        assertTrue(isValidSessionId("s1234567890-abcdef12"))
        assertTrue(isValidSessionId(MAIN_SESSION_ID))
        assertFalse(isValidSessionId(""))
        assertFalse(isValidSessionId("../etc"))
        assertFalse(isValidSessionId("a/b"))
        assertFalse(isValidSessionId("a b"))
        assertFalse(isValidSessionId("x".repeat(41)))
    }

    @Test
    fun newSessionId_isFileSafeAndUnique() {
        val a = newSessionId(1_700_000_000_000L)
        val b = newSessionId(1_700_000_000_000L)
        assertTrue(isValidSessionId(a))
        assertTrue(a.startsWith("s1700000000000-"))
        assertFalse(a == b)
    }

    @Test
    fun mainSession_isFixed() {
        val main = mainSession()
        assertEquals(MAIN_SESSION_ID, main.id)
        assertEquals(MAIN_SESSION_TITLE, main.title)
    }
}

class ChatStreamingTest {

    @Test
    fun revealStep_advancesByStep() {
        assertEquals(28, revealStep(0, 100))
        assertEquals(56, revealStep(28, 100))
    }

    @Test
    fun revealStep_clampsAtTotal() {
        assertEquals(100, revealStep(90, 100))
        assertEquals(100, revealStep(100, 100))
        assertEquals(0, revealStep(0, 0))
    }

    @Test
    fun revealStep_negativeTotal_guarded() {
        assertEquals(0, revealStep(0, -5))
    }
}

class ChatThemeTest {

    @Test
    fun effective_systemFollowsDevice() {
        // 液态玻璃是深色主题：系统深色保持，系统浅色切浅色双生。
        assertEquals(MuseThemeId.LIQUID_GLASS, effectiveThemeId(MuseThemeId.LIQUID_GLASS, ThemeMode.SYSTEM, true))
        assertEquals(MuseThemeId.MIUIX_MONET, effectiveThemeId(MuseThemeId.LIQUID_GLASS, ThemeMode.SYSTEM, false))
        // Miuix 是浅色主题：系统浅色保持，系统深色切深色双生。
        assertEquals(MuseThemeId.MIUIX_MONET, effectiveThemeId(MuseThemeId.MIUIX_MONET, ThemeMode.SYSTEM, false))
        assertEquals(MuseThemeId.LIQUID_GLASS, effectiveThemeId(MuseThemeId.MIUIX_MONET, ThemeMode.SYSTEM, true))
    }

    @Test
    fun effective_forcedModes_ignoreSystem() {
        assertEquals(MuseThemeId.MIUIX_MONET, effectiveThemeId(MuseThemeId.LIQUID_GLASS, ThemeMode.LIGHT, true))
        assertEquals(MuseThemeId.MATERIAL_YOU, effectiveThemeId(MuseThemeId.AMOLED, ThemeMode.LIGHT, true))
        assertEquals(MuseThemeId.LIQUID_GLASS, effectiveThemeId(MuseThemeId.MIUIX_MONET, ThemeMode.DARK, false))
        assertEquals(MuseThemeId.AMOLED, effectiveThemeId(MuseThemeId.MATERIAL_YOU, ThemeMode.DARK, false))
    }

    @Test
    fun effective_alreadyMatchingTheme_unchanged() {
        assertEquals(MuseThemeId.AMOLED, effectiveThemeId(MuseThemeId.AMOLED, ThemeMode.DARK, false))
        assertEquals(MuseThemeId.MATERIAL_YOU, effectiveThemeId(MuseThemeId.MATERIAL_YOU, ThemeMode.LIGHT, true))
        assertEquals(MuseThemeId.WALLPAPER, effectiveThemeId(MuseThemeId.WALLPAPER, ThemeMode.DARK, false))
        assertEquals(MuseThemeId.MIUIX_MONET, effectiveThemeId(MuseThemeId.WALLPAPER, ThemeMode.LIGHT, true))
    }

    @Test
    fun twins_roundTrip() {
        assertEquals(MuseThemeId.LIQUID_GLASS, darkTwinOf(lightTwinOf(MuseThemeId.LIQUID_GLASS)))
        assertEquals(MuseThemeId.AMOLED, darkTwinOf(lightTwinOf(MuseThemeId.AMOLED)))
        assertEquals(MuseThemeId.MIUIX_MONET, lightTwinOf(darkTwinOf(MuseThemeId.MIUIX_MONET)))
    }
}
