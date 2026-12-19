package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 回复摘要与挂接清理纯函数单测（ReplyStore.kt）：摘要只取首行、至多 60 字；
 * 图片/文件给固定文案；清理只保留消息与目标都在列表里的挂接。
 */
class ReplyStoreTest {

    private fun msg(id: String, text: String, type: String = "text") =
        ChatMessage(id, "user", type, text, null, 0, 1L)

    @Test
    fun summary_plainText() {
        assertEquals("你好", replySummary(msg("a", "你好")))
    }

    @Test
    fun summary_firstNonBlankLine_truncatedAt60() {
        assertEquals("x".repeat(60) + "…", replySummary(msg("a", "x".repeat(61))))
        assertEquals("第二行", replySummary(msg("a", "\n  \n第二行\n第三行")))
    }

    @Test
    fun summary_exactly60_noEllipsis() {
        assertEquals("x".repeat(60), replySummary(msg("a", "x".repeat(60))))
    }

    @Test
    fun summary_imageAndFile() {
        assertEquals("图片", replySummary(msg("a", "photo_1.jpg", "image")))
        assertEquals("文件：报告.pdf", replySummary(msg("a", "报告.pdf", "file")))
    }

    @Test
    fun summary_empty() {
        assertEquals("(空消息)", replySummary(msg("a", "   \n  ")))
    }

    @Test
    fun prune_keepsOnlyLinksWithBothEndsPresent() {
        val links = mapOf(
            "m1" to ReplyLink("m1", "m0", "你", "你好"),
            "m2" to ReplyLink("m2", "gone", "Muse", "hi"),
            "gone" to ReplyLink("gone", "m0", "你", "hi"),
        )
        val kept = pruneReplyLinks(links, setOf("m0", "m1", "m2"))
        assertEquals(setOf("m1"), kept.keys)
        assertTrue(kept["m1"]?.summary == "你好")
    }
}
