package com.droidbridge.root

/**
 * 轻量 Markdown 解析（纯函数，可单测；不引新库——离线构建拉不到
 * Markwon/commonmark，回复文本量小，手写解析器足够）：
 * 块级：标题（#）、代码围栏（```lang，可含 thinking/tool 折叠块）、
 * 引用（>）、无序/有序列表、表格（| … |）、分割线（---）、段落。
 * 行内：**粗体**、*斜体*、`行内代码`、[文本](链接)、~~删除线~~。
 *
 * 约定：围栏语言为 thinking 或 tool / tool-output 时，渲染层折叠为
 * 「思考过程」/「工具输出」面板（默认收起），而不是直接贴出大段内容。
 */
sealed interface MdBlock {
    data class Heading(val level: Int, val spans: List<InlineSpan>) : MdBlock
    data class Paragraph(val spans: List<InlineSpan>) : MdBlock
    data class Code(val language: String, val code: String) : MdBlock
    /** 折叠面板：kind = "thinking"（思考过程）或 "tool"（工具输出）。 */
    data class Collapsible(val kind: String, val text: String) : MdBlock
    data class Quote(val lines: List<List<InlineSpan>>) : MdBlock
    data class BulletList(val items: List<List<InlineSpan>>) : MdBlock
    data class OrderedList(val items: List<List<InlineSpan>>) : MdBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MdBlock
    data object Divider : MdBlock
}

data class InlineSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
)

fun parseMarkdown(text: String): List<MdBlock> {
    val lines = text.replace("\r\n", "\n").lines()
    val blocks = mutableListOf<MdBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> i++
            trimmed.startsWith("```") -> {
                val lang = trimmed.removePrefix("```").trim().lowercase()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    code.appendLine(lines[i])
                    i++
                }
                i++ // 跳过收尾围栏（没有也无妨）
                val body = code.toString().removeSuffix("\n")
                when (lang) {
                    "thinking" -> blocks += MdBlock.Collapsible("thinking", body)
                    "tool", "tool-output", "tool_output" -> blocks += MdBlock.Collapsible("tool", body)
                    else -> blocks += MdBlock.Code(lang, body)
                }
            }
            trimmed == "---" || trimmed == "***" || trimmed == "___" -> {
                blocks += MdBlock.Divider
                i++
            }
            trimmed.startsWith("#") -> {
                val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                val content = trimmed.drop(level).trim()
                if (content.isNotEmpty()) blocks += MdBlock.Heading(level, parseInline(content))
                i++
            }
            trimmed.startsWith(">") -> {
                val quoteLines = mutableListOf<List<InlineSpan>>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    quoteLines += parseInline(lines[i].trim().removePrefix(">").trim())
                    i++
                }
                blocks += MdBlock.Quote(quoteLines)
            }
            isTableRow(trimmed) && i + 1 < lines.size && isTableSeparator(lines[i + 1].trim()) -> {
                val headers = splitTableRow(trimmed)
                val rows = mutableListOf<List<String>>()
                i += 2
                while (i < lines.size && isTableRow(lines[i].trim())) {
                    rows += splitTableRow(lines[i].trim())
                    i++
                }
                blocks += MdBlock.Table(headers, rows)
            }
            trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("+ ") -> {
                val items = mutableListOf<List<InlineSpan>>()
                while (i < lines.size) {
                    val t = lines[i].trim()
                    if (t.startsWith("- ") || t.startsWith("* ") || t.startsWith("+ ")) {
                        items += parseInline(t.drop(2).trim())
                        i++
                    } else break
                }
                blocks += MdBlock.BulletList(items)
            }
            orderedListNumber(trimmed) != null -> {
                val items = mutableListOf<List<InlineSpan>>()
                while (i < lines.size && orderedListNumber(lines[i].trim()) != null) {
                    val t = lines[i].trim()
                    items += parseInline(t.substringAfter(". ").trim())
                    i++
                }
                blocks += MdBlock.OrderedList(items)
            }
            else -> {
                // 段落：连续非空行合并（软换行拼空格），遇块级标记即断。
                val para = StringBuilder(trimmed)
                i++
                while (i < lines.size) {
                    val t = lines[i].trim()
                    if (t.isEmpty() || t.startsWith("```") || t.startsWith("#") ||
                        t.startsWith(">") || t.startsWith("- ") || t.startsWith("* ") ||
                        t.startsWith("+ ") || orderedListNumber(t) != null ||
                        t == "---" || (isTableRow(t) && i + 1 < lines.size && isTableSeparator(lines[i + 1].trim()))
                    ) break
                    para.append(' ').append(t)
                    i++
                }
                blocks += MdBlock.Paragraph(parseInline(para.toString()))
            }
        }
    }
    return blocks
}

private fun isTableRow(trimmed: String): Boolean =
    trimmed.startsWith("|") && trimmed.endsWith("|") && trimmed.count { it == '|' } >= 2

private fun isTableSeparator(trimmed: String): Boolean =
    trimmed.startsWith("|") && trimmed.endsWith("|") &&
        trimmed.trim('|').split("|").all { it.trim().matches(Regex(":?-{3,}:?")) }

private fun splitTableRow(trimmed: String): List<String> =
    trimmed.trim('|').split("|").map { it.trim() }

private fun orderedListNumber(trimmed: String): Int? {
    val match = Regex("""^(\d+)\.\s""").find(trimmed) ?: return null
    return match.groupValues[1].toIntOrNull()
}

/**
 * 行内解析：手写单遍扫描，替代原来的单条正则。
 *
 * 正则版的兼容性问题（已实测）：`*` 斜体分支 `[^*]+` 会跨过 `**` 粗体
 * 开头——如 `5 * 3 = 15，**[转 Muse]**` 里斜体先吞掉 `* 3 = 15，*`，
 * 粗体开头被吃掉，剩下 `*[转 Muse]*` 变斜体、尾部 `*` 原样泄漏。
 * 扫描版按优先级处理：先 `**`/`__` 粗体、`~~` 删除线，再 `*`/`_` 斜体，
 * 且斜体开/闭标记绝不取 `**` 的一部分；粗体用 indexOf 找收尾 `**`，
 * 内容里可含单个 `*`（如 `**a*b**`）。未闭合的标记原样保留为文本。
 * 嵌套（如粗体里再套斜体）仍不支持——回复文本里极少，宁可少渲染不错渲染。
 */
fun parseInline(text: String): List<InlineSpan> {
    if (text.isEmpty()) return emptyList()
    val spans = mutableListOf<InlineSpan>()
    val plain = StringBuilder()
    fun flush() {
        if (plain.isNotEmpty()) {
            spans += InlineSpan(plain.toString())
            plain.clear()
        }
    }
    var i = 0
    while (i < text.length) {
        when {
            text[i] == '`' -> {
                val close = text.indexOf('`', i + 1).takeIf { it > i + 1 && text.indexOf('\n', i + 1).let { nl -> nl == -1 || nl > it } } ?: -1
                if (close == -1) {
                    plain.append('`')
                    i++
                } else {
                    flush()
                    spans += InlineSpan(text.substring(i + 1, close), code = true)
                    i = close + 1
                }
            }
            text.startsWith("**", i) -> {
                val close = text.indexOf("**", i + 2)
                if (close == -1 || close == i + 2) {
                    plain.append("**")
                    i += 2
                } else {
                    flush()
                    spans += InlineSpan(text.substring(i + 2, close), bold = true)
                    i = close + 2
                }
            }
            text.startsWith("__", i) -> {
                val close = text.indexOf("__", i + 2)
                if (close == -1 || close == i + 2) {
                    plain.append("__")
                    i += 2
                } else {
                    flush()
                    spans += InlineSpan(text.substring(i + 2, close), bold = true)
                    i = close + 2
                }
            }
            text.startsWith("~~", i) -> {
                val close = text.indexOf("~~", i + 2)
                if (close == -1 || close == i + 2) {
                    plain.append("~~")
                    i += 2
                } else {
                    flush()
                    spans += InlineSpan(text.substring(i + 2, close), strike = true)
                    i = close + 2
                }
            }
            text[i] == '*' -> {
                // 斜体：收尾必须是单个 `*`（前后都不再是 `*`），否则会把
                // 后面的 `**粗体**` 开头当成斜体收尾吃掉。
                val close = findSingleMarker(text, i + 1, '*')
                if (close == -1) {
                    plain.append('*')
                    i++
                } else {
                    flush()
                    spans += InlineSpan(text.substring(i + 1, close), italic = true)
                    i = close + 1
                }
            }
            text[i] == '_' -> {
                val close = findSingleMarker(text, i + 1, '_')
                if (close == -1) {
                    plain.append('_')
                    i++
                } else {
                    flush()
                    spans += InlineSpan(text.substring(i + 1, close), italic = true)
                    i = close + 1
                }
            }
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                val link = if (closeBracket > i + 1 && closeBracket + 1 < text.length &&
                    text[closeBracket + 1] == '('
                ) {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2 &&
                        text.substring(closeBracket + 2, closeParen).none { it.isWhitespace() }
                    ) {
                        text.substring(i + 1, closeBracket) to text.substring(closeBracket + 2, closeParen)
                    } else null
                } else null
                if (link == null) {
                    plain.append('[')
                    i++
                } else {
                    flush()
                    spans += InlineSpan(link.first, link = link.second)
                    i = text.indexOf(')', closeBracket + 2) + 1
                }
            }
            else -> {
                plain.append(text[i])
                i++
            }
        }
    }
    flush()
    return spans.filter { it.text.isNotEmpty() }
}

/**
 * 找单个行内标记的收尾：该字符本身出现、且前后都不是同一字符
 * （即不是 `**`/`__` 的一部分），内容非空、无换行。找不到返回 -1。
 */
private fun findSingleMarker(text: String, from: Int, marker: Char): Int {
    var j = from
    while (j < text.length) {
        val c = text[j]
        if (c == '\n') return -1
        if (c == marker && (j == from || text[j - 1] != marker) &&
            (j + 1 >= text.length || text[j + 1] != marker) && j > from
        ) return j
        j++
    }
    return -1
}
