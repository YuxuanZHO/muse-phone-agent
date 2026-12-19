package com.droidbridge.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 路线 C 第二批（B2 长按引用 / B3 指纹门敏感词）纯函数单测：
 * isSensitiveInstruction() 与 quoteMessageText() 都在 ChatUiState.kt，
 * 不依赖 Context/Compose，可在 JVM 单测里钉住。
 */
class ChatBatch2Test {

    // ---- B3：指纹门敏感词 ----

    @Test
    fun sensitive_deleteWords_gate() {
        assertTrue(isSensitiveInstruction("把这条消息删除"))
        assertTrue(isSensitiveInstruction("删掉这条"))
        assertTrue(isSensitiveInstruction("清空聊天记录"))
        assertTrue(isSensitiveInstruction("卸载这个应用"))
    }

    @Test
    fun sensitive_deviceThreat_gate() {
        assertTrue(isSensitiveInstruction("帮我格式化手机"))
        assertTrue(isSensitiveInstruction("刷机教程发我"))
        assertTrue(isSensitiveInstruction("冻结这个账号"))
    }

    @Test
    fun sensitive_money_gate() {
        assertTrue(isSensitiveInstruction("给羽转账 100 块"))
        assertTrue(isSensitiveInstruction("帮我支付这笔订单"))
        assertTrue(isSensitiveInstruction("付款码发我"))
        assertTrue(isSensitiveInstruction("给这个号充值 50"))
        assertTrue(isSensitiveInstruction("提现到银行卡"))
        assertTrue(isSensitiveInstruction("购买这件商品"))
        assertTrue(isSensitiveInstruction("这个月扣费了多少"))
    }

    @Test
    fun sensitive_account_gate() {
        assertTrue(isSensitiveInstruction("我的密码是多少"))
        assertTrue(isSensitiveInstruction("验证码发过来"))
    }

    @Test
    fun sensitive_benignText_noGate() {
        // 日常聊天免指纹：问候/状态查询/许愿都不应弹验证。
        assertFalse(isSensitiveInstruction("你好"))
        assertFalse(isSensitiveInstruction("查看手机状态"))
        assertFalse(isSensitiveInstruction("许个愿：每天早上 9 点提醒我"))
        assertFalse(isSensitiveInstruction("今天天气怎么样"))
        assertFalse(isSensitiveInstruction("连不上网怎么办"))
        assertFalse(isSensitiveInstruction(""))
        assertFalse(isSensitiveInstruction("   "))
    }

    @Test
    fun sensitive_wordList_isNotEmpty() {
        // 词表为空 = 指纹门整体失效；钉住它不被误清空。
        assertTrue(SENSITIVE_WORDS.isNotEmpty())
    }

    // ---- B2：长按菜单「引用」格式 ----

    @Test
    fun quote_singleLine() {
        assertEquals("> 你好\n", quoteMessageText("你好"))
    }

    @Test
    fun quote_multiLine_prefixesEveryLine() {
        assertEquals("> 第一行\n> 第二行\n", quoteMessageText("第一行\n第二行"))
    }

    @Test
    fun quote_emptyText_stillAQuotePrefix() {
        assertEquals("> \n", quoteMessageText(""))
    }
}
