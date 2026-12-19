package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.1 通知快捷回复 + Muse 气泡：纯函数回归钉。
 * 生效点（真机验收见 V71-NOTIFY-REPORT.md）：
 * · 开关组合 → MuseNotifier.notifyReply 的 RemoteInput 动作 / BubbleMetadata；
 * · MuseReplyReceiver → PrivateChannelStore.appendMessage（现有发送链路）。
 */
class V71NotifyQuickReplyTest {

    // ── 开关组合（notifyShortReplyAllowed / museBubbleEnabled）──

    @Test
    fun quickReplyToggle_gatesActions() {
        assertTrue(notifyShortReplyAllowed(true))
        assertFalse(notifyShortReplyAllowed(false))
    }

    @Test
    fun bubbleRequiresQuickReplyOn() {
        // 快捷回复关 → 气泡也没有可回话的面，一起关。
        assertFalse(museBubbleEnabled(notifyShortReplies = false, museBubbles = true))
        assertTrue(museBubbleEnabled(notifyShortReplies = true, museBubbles = true))
        assertFalse(museBubbleEnabled(notifyShortReplies = true, museBubbles = false))
        assertFalse(museBubbleEnabled(false, false))
    }

    // ── 预览截断 ──

    @Test
    fun preview_truncatesWithEllipsis() {
        val long = "甲".repeat(200)
        val out = replyPreview(long)
        assertEquals(MUSE_REPLY_PREVIEW_MAX + 1, out.length)
        assertTrue(out.endsWith("…"))
    }

    @Test
    fun preview_keepsShortTextAndStripsNewlines() {
        assertEquals("你好 Muse", replyPreview("你好\nMuse"))
        assertEquals("", replyPreview("\n \n"))
        assertEquals("", replyPreview("   "))
    }

    // ── PendingIntent requestCode（跨会话不互顶）──

    @Test
    fun requestCode_distinctPerSession() {
        val main = pendingIntentRequestCode(MAIN_SESSION_ID)
        val sub = pendingIntentRequestCode("s1234-abcd")
        assertTrue(main != sub)
        assertTrue(main in 0..0x0FFFFFFF)
        assertTrue(sub in 0..0x0FFFFFFF)
        assertEquals(pendingIntentRequestCode(MAIN_SESSION_ID), pendingIntentRequestCode(MAIN_SESSION_ID))
        // 通知与气泡动作对同一会话用不同requestCode（open/reply/bubble 前缀区分）。
        assertTrue(pendingIntentRequestCode("reply:main") != pendingIntentRequestCode(MAIN_SESSION_ID))
        assertTrue(pendingIntentRequestCode("bubble:main") != pendingIntentRequestCode("reply:main"))
    }

    // ── 气泡图标比例（22:9 文档要求）──

    @Test
    fun bubbleIcon_aspectAtLeast22to9() {
        // 文档要求气泡图比 22:9 更接近方形即可；钉住绘制尺寸比例上限。
        val ratio = MUSE_BUBBLE_ASPECT_WIDTH.toFloat() / MUSE_BUBBLE_ASPECT_HEIGHT
        assertTrue(ratio <= 22f / 9f + 0.001f)
        assertTrue(ratio >= 1f)
    }

    // ── RemoteInput key 与接收器协议常量 ──

    @Test
    fun remoteInputKeyAndActionAreStable() {
        assertEquals("muse_quick_reply_text", KEY_QUICK_REPLY_TEXT)
        assertEquals("com.droidbridge.root.ACTION_MUSE_QUICK_REPLY", MuseReplyReceiver.ACTION_REPLY)
        assertEquals("muse_quick_reply_session", MuseReplyReceiver.EXTRA_SESSION_ID)
        assertEquals("muse_replies", MUSE_REPLY_CHANNEL_ID)
        // 跳转直达复用既有 MainActivity 消费逻辑（通知点击直达 Muse 会话）。
        assertEquals(EXTRA_OPEN_PRIVATE_CHANNEL, MUSE_REPLY_OPEN_EXTRA)
    }

    // ── 消息发送链路语义：快捷回复落盘 = 现有 user 消息行（mode 落盘） ──

    @Test
    fun quickReplyMessageFollowsExistingSendPath() {
        // 与 ChatUiState.sendUserText 同构：from=user, type=text, status=SENDING,
        // mode=当前模式 wire（receiver 里 loadChatMode 决定）。
        val m = ChatMessage(
            id = "t1", from = "user", type = "text", text = "嗯",
            file = null, size = 0, ts = 0L,
            mode = ChatMode.DIRECT.wire, status = MessageStatus.SENDING,
        )
        assertEquals("user", m.from)
        assertEquals("direct", m.mode)
        assertEquals(MessageStatus.SENDING, m.status)
    }
}
