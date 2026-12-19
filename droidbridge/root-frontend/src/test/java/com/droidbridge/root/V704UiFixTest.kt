package com.droidbridge.root

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v7.0.4 UI 回归钉：悬浮输入框与左上角设置栏消失（v7.0.3 回归）。
 *
 * 根因：v7.0.2 修「白色主题输入胶囊多出两个角」时，把 LiquidGlassBox 玻璃
 * 路径的内容层改成了 `Box(Modifier.matchParentSize().clip(shape)) { content() }`。
 * Compose 的 Box 中 matchParentSize 子项不参与父容器尺寸测量；当外层 Box 的
 * 子项全是 matchParentSize（背景层 / 高光层 / 内容层）时，外层 Box 高度塌成 0
 * → 悬浮输入胶囊（MuseChatInput）与顶栏胶囊（MinimalChatTopBar，含左上角
 * 设置/抽屉入口）整块不可见。修复：内容层去掉 matchParentSize，改为正常参与
 * 测量撑出高度，同时保留同一 shape 裁剪。
 *
 * 属于 Compose 测量期行为，JVM 单测无法真跑组合；按 V701Crash3 同口径以源码级
 * 门禁钉住，防止 matchParentSize 回潮，并钉住输入框/设置入口的接线仍存在。
 */
class V704UiFixTest {

    private fun src(name: String): String {
        val f = File("src/main/java/com/droidbridge/root/$name")
        return f.takeIf { it.exists() }?.readText()
            ?: File("../src/main/java/com/droidbridge/root/$name").readText()
    }

    @Test
    fun liquidGlass_contentLayer_mustNotUseMatchParentSize() {
        val s = src("LiquidGlass.kt")
        assertFalse(
            "LiquidGlass.kt 玻璃路径内容层又用了 matchParentSize——Box 里全是 " +
                "matchParentSize 子项会塌成 0 高，悬浮输入框/顶栏设置栏消失回潮 " +
                "（见 V704-UI-FIX-REPORT.md）",
            s.contains("Box(Modifier.matchParentSize().clip(shape)) { content() }"),
        )
        assertTrue(
            "LiquidGlass.kt 内容层应正常参与测量并按 shape 裁剪",
            s.contains(".fillMaxWidth()") && s.contains("glassShapeBounds.clipContent"),
        )
        assertTrue(
            "V704 根因注释应留在 LiquidGlass.kt 内容层处",
            s.contains("V704") || s.contains("v7.0.4"),
        )
    }

    @Test
    fun liquidGlass_backgroundLayers_keepMatchParentSize() {
        // 背景层/高光层仍需 matchParentSize 贴满内容撑出的胶囊尺寸。
        val s = src("LiquidGlass.kt")
        assertTrue(s.contains("Modifier.matchParentSize().clip(shape)"))
        assertTrue(s.contains("LiquidGlassHighlight(shape = shape, style = style, modifier = Modifier.matchParentSize())"))
    }

    @Test
    fun chatInput_andTopBarSettingsEntry_remainWired() {
        // 悬浮输入框仍在 AiChatUi 底部栏里；左上角设置/抽屉入口仍在聊天顶栏。
        val chat = src("AiChatUi.kt")
        assertTrue(chat.contains("MuseChatInput("))
        assertTrue(chat.contains("chat:open-drawer"))
        // 输入控件本体仍在 DesignSystem.kt（LiquidGlassBox 胶囊 + BasicTextField）。
        val ds = src("DesignSystem.kt")
        assertTrue(ds.contains("fun MuseChatInput("))
        assertTrue(ds.contains("BasicTextField("))
    }

    @Test
    fun chatListPadding_andInputGeometry_untouched() {
        // 回归修复只动 LiquidGlass 内容层测量，不动列表留白与输入栏几何。
        assertEqualsCompat(64, CHAT_LIST_TOP_PAD)
        assertEqualsCompat(120, CHAT_LIST_BOTTOM_PAD)
        assertEqualsCompat(12f, bottomBarGeometry(true).horizontalMarginDp)
        assertEqualsCompat(10f, bottomBarGeometry(true).bottomMarginDp)
        assertEqualsCompat(28f, bottomBarGeometry(true).cornerRadiusDp)
    }

    private fun assertEqualsCompat(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }

    private fun assertEqualsCompat(expected: Float, actual: Float) {
        org.junit.Assert.assertEquals(expected, actual, 0.0001f)
    }
}
