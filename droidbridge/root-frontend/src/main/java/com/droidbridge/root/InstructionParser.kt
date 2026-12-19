package com.droidbridge.root

/**
 * 离线中文指令解析（纯 Kotlin，不依赖 Android / 网络 / 模型）：
 * 用户一句话（私密频道、许愿机、本地语音转文字都可能送来）解析成
 * [ParsedInstruction]，供本地规则引擎直接执行。解析不了的返回 UNKNOWN，
 * 路由器会把它交给本地模型或云端 Muse，不在这里猜。
 *
 * 只认下面这些确定模式，不做语义联想；包名只写确认过的两个，
 * 没确认过的 App 不编包名（返回 app 名、packageName 为 null，
 * 执行层再报“未知应用”，不许靠猜包名去启动别的应用）。
 */
object InstructionParser {

    /** 已确认的包名：微信、QQ（影子屏真机验证过的两个发送目标）。 */
    fun appPackage(app: String?): String? = when (app?.trim()) {
        "微信" -> "com.tencent.mm"
        "QQ" -> "com.tencent.mobileqq"
        else -> null
    }

    fun parse(rawText: String): ParsedInstruction {
        val text = rawText.trim()
        if (text.isEmpty()) return ParsedInstruction(InstructionKind.UNKNOWN, raw = rawText, confidence = 0f)

        // 用微信给妹妹发消息：你好 / 发QQ给羽：明天见
        Regex("""^(?:用|通过|在)?(微信|QQ)\s*给\s*(.+?)\s*发(?:送)?(?:消息|信息|微信|QQ)?[:：]?\s*(.+)$""")
            .matchEntire(text)?.let {
                val (app, contact, body) = it.destructured
                if (contact.isNotBlank() && body.isNotBlank()) {
                    return ParsedInstruction(
                        InstructionKind.SEND_MESSAGE, app = app, packageName = appPackage(app),
                        contact = contact.trim(), text = body.trim(), raw = rawText,
                    )
                }
            }
        // 发微信给妹妹：你好
        Regex("""^发(?:送)?(微信|QQ)?给\s*(.+?)[:：]?\s*(.+)$""")
            .matchEntire(text)?.let {
                val (app, contact, body) = it.destructured
                if (contact.isNotBlank() && body.isNotBlank()) {
                    return ParsedInstruction(
                        InstructionKind.SEND_MESSAGE,
                        app = app.ifEmpty { null }, packageName = appPackage(app.ifEmpty { null }),
                        contact = contact.trim(), text = body.trim(), raw = rawText,
                    )
                }
            }
        // 给妹妹发消息：你好 / 给羽发：明天见
        Regex("""^给\s*(.+?)\s*发(?:送)?(?:消息|信息|微信|QQ)?[:：]?\s*(.+)$""")
            .matchEntire(text)?.let {
                val (contact, body) = it.destructured
                if (contact.isNotBlank() && body.isNotBlank()) {
                    return ParsedInstruction(
                        InstructionKind.SEND_MESSAGE,
                        contact = contact.trim(), text = body.trim(), raw = rawText,
                    )
                }
            }
        // 打开微信 / 启动QQ
        Regex("""^(?:打开|启动|开)\s*(.+?)\s*$""").matchEntire(text)?.let {
            val app = it.groupValues[1].trim()
            if (app.isNotEmpty()) {
                return ParsedInstruction(
                    InstructionKind.LAUNCH_APP, app = app, packageName = appPackage(app), raw = rawText,
                )
            }
        }
        // 点“发送” / 点击登录
        Regex("""^(?:点|点击|按)\s*[“"']?(.+?)[”"']?\s*$""").matchEntire(text)?.let {
            val target = it.groupValues[1].trim()
            if (target.isNotEmpty()) {
                return ParsedInstruction(InstructionKind.TAP_TEXT, text = target, raw = rawText)
            }
        }
        // 输入：你好 / 打字 明天见
        Regex("""^(?:输入|打字|填写)\s*[:：]?\s*(.+)$""").matchEntire(text)?.let {
            val body = it.groupValues[1].trim()
            if (body.isNotEmpty()) {
                return ParsedInstruction(InstructionKind.INPUT_TEXT, text = body, raw = rawText)
            }
        }
        // 返回 / 主页（Android 标准键）
        when (text) {
            "返回", "回退" -> return ParsedInstruction(
                InstructionKind.PRESS_KEY, keyCode = 4, raw = rawText,
            )
            "主页", "回主页", "回桌面" -> return ParsedInstruction(
                InstructionKind.PRESS_KEY, keyCode = 3, raw = rawText,
            )
        }
        // 等5秒
        Regex("""^(?:等|等待|稍等)\s*(\d+)\s*秒\s*$""").matchEntire(text)?.let {
            val seconds = it.groupValues[1].toLongOrNull() ?: 0L
            return ParsedInstruction(
                InstructionKind.WAIT, waitMs = (seconds * 1000).coerceIn(0, 60_000), raw = rawText,
            )
        }
        // 截图 / 看看屏幕
        if (text == "截图" || text == "截屏" || text == "看看屏幕" || text == "看一下屏幕") {
            return ParsedInstruction(InstructionKind.SCREENSHOT, raw = rawText)
        }
        // 每天早上9点游戏签到 / 帮我签到（宽松命中：签到要模型看屏决策，只标 0.5）
        if ("签到" in text || "打卡" in text) {
            val app = listOf("微信", "QQ").firstOrNull { it in text }
            return ParsedInstruction(
                InstructionKind.CHECK_IN, app = app, packageName = appPackage(app),
                raw = rawText, confidence = 0.5f,
            )
        }
        return ParsedInstruction(InstructionKind.UNKNOWN, raw = rawText, confidence = 0f)
    }
}
