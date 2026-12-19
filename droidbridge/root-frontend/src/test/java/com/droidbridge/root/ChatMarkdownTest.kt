package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Markdown 解析纯函数单测（Markdown.kt）：块级与行内，不依赖
 * Context/Compose，可在 JVM 单测里钉住。
 */
class ChatMarkdownTest {

    @Test
    fun heading_levels() {
        val blocks = parseMarkdown("# 一级\n## 二级\n### 三级\n正文")
        assertEquals(4, blocks.size)
        assertEquals(MdBlock.Heading(1, listOf(InlineSpan("一级"))), blocks[0])
        assertEquals(MdBlock.Heading(2, listOf(InlineSpan("二级"))), blocks[1])
        assertEquals(MdBlock.Heading(3, listOf(InlineSpan("三级"))), blocks[2])
        assertTrue(blocks[3] is MdBlock.Paragraph)
    }

    @Test
    fun codeBlock_languageAndBody() {
        val blocks = parseMarkdown("```kotlin\nval x = 1\nprintln(x)\n```")
        assertEquals(1, blocks.size)
        val code = blocks[0] as MdBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("val x = 1\nprintln(x)", code.code)
    }

    @Test
    fun thinkingAndToolFences_becomeCollapsible() {
        val blocks = parseMarkdown("```thinking\n先想想\n```\n```tool\nls /sdcard\n```")
        assertEquals(2, blocks.size)
        assertEquals(MdBlock.Collapsible("thinking", "先想想"), blocks[0])
        assertEquals(MdBlock.Collapsible("tool", "ls /sdcard"), blocks[1])
    }

    @Test
    fun quote_bullet_ordered_table_divider() {
        val blocks = parseMarkdown(
            "> 引用一行\n> 引用二行\n\n- 苹果\n- 香蕉\n\n1. 第一步\n2. 第二步\n\n| 名称 | 价格 |\n| --- | --- |\n| 手机 | 100 |\n\n---\n尾巴",
        )
        assertEquals(6, blocks.size)
        assertTrue(blocks[0] is MdBlock.Quote)
        assertEquals(2, (blocks[0] as MdBlock.Quote).lines.size)
        assertEquals(2, (blocks[1] as MdBlock.BulletList).items.size)
        assertEquals(2, (blocks[2] as MdBlock.OrderedList).items.size)
        val table = blocks[3] as MdBlock.Table
        assertEquals(listOf("名称", "价格"), table.headers)
        assertEquals(listOf(listOf("手机", "100")), table.rows)
        assertEquals(MdBlock.Divider, blocks[4])
        assertTrue(blocks[5] is MdBlock.Paragraph)
    }

    @Test
    fun inline_boldItalicCodeLinkStrike() {
        val spans = parseInline("这是 **粗体** 和 *斜体* 与 `代码` 还有 [链接](https://example.com) 以及 ~~删除~~ 结束")
        assertEquals(InlineSpan("这是 "), spans[0])
        assertEquals(InlineSpan("粗体", bold = true), spans[1])
        assertEquals(InlineSpan("斜体", italic = true), spans[3])
        assertEquals(InlineSpan("代码", code = true), spans[5])
        assertEquals(InlineSpan("链接", link = "https://example.com"), spans[7])
        assertEquals(InlineSpan("删除", strike = true), spans[9])
    }

    @Test
    fun bold_transferMarker_rendersBold_noAsteriskLeak() {
        // v6.2：接待员 **[转 Muse]** 必须渲染成粗体，不漏星号。
        val spans = parseInline("**[转 Muse]**")
        assertEquals(listOf(InlineSpan("[转 Muse]", bold = true)), spans)
    }

    @Test
    fun bold_afterSingleStar_notEatenByItalic() {
        // v6.2 回归：前面出现单个 `*`（如乘法）时，斜体分支不得吞掉
        // 后面 `**[转 Muse]**` 的粗体开头；粗体标记 `**` 不得漏出
        //（单个乘号 `*` 是正文，理应保留）。
        val spans = parseInline("5 * 3 = 15，**[转 Muse]** 已转交")
        assertTrue(spans.any { it.text == "[转 Muse]" && it.bold })
        assertTrue(spans.none { it.text.contains("**") })
    }

    @Test
    fun bold_withSingleStarInside() {
        val spans = parseInline("**a*b**")
        assertEquals(listOf(InlineSpan("a*b", bold = true)), spans)
    }

    @Test
    fun unmatchedBold_staysLiteral() {
        val spans = parseInline("**未闭合")
        assertEquals(listOf(InlineSpan("**未闭合")), spans)
    }

    @Test
    fun mixedInline_noAsteriskLeak() {
        val spans = parseInline("这是 **粗体** 和 *斜体* 与 `代码` 还有 [链接](https://example.com) 以及 ~~删除~~ 结束")
        assertTrue(spans.none { it.text.contains('*') || it.text.contains('`') })
    }

    @Test
    fun paragraph_softLinesMerge() {
        val blocks = parseMarkdown("第一行\n第二行\n\n新段落")
        assertEquals(2, blocks.size)
        val first = (blocks[0] as MdBlock.Paragraph).spans
        assertEquals("第一行 第二行", first.joinToString("") { it.text })
    }

    @Test
    fun plainText_isSingleParagraph() {
        val blocks = parseMarkdown("你好，我是 Muse")
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is MdBlock.Paragraph)
    }

    @Test
    fun emptyText_noBlocks() {
        assertTrue(parseMarkdown("").isEmpty())
        assertTrue(parseMarkdown("  \n\n  ").isEmpty())
    }
}
