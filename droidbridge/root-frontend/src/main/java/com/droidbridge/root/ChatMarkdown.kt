package com.droidbridge.root

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Markdown 渲染（纯前端升级第二步）：只负责把 [parseMarkdown] 的块画
 * 出来。Muse/接待员回复走这里；用户自己发的消息仍是纯文本（不渲染，
 * 避免用户输入的 * 号被误读成格式）。
 *
 * 代码块深色底（12dp 圆角）+ 语言标签 + 一键复制；thinking/tool 围栏
 * 渲染为默认收起的胶囊条（「思考过程 ›」/「已完成执行 ›」），点开才看全文。
 * paragraphSpacing：助手无气泡排版用 12dp 段间距，其余调用方默认 6dp。
 */
@Composable
fun MarkdownContent(blocks: List<MdBlock>, modifier: Modifier = Modifier, paragraphSpacing: Dp = 6.dp) {
    val palette = LocalMuseAppearance.current.palette
    Column(modifier, verticalArrangement = Arrangement.spacedBy(paragraphSpacing)) {
        blocks.forEach { block ->
            when (block) {
                is MdBlock.Heading -> Text(
                    annotatedSpans(block.spans, palette.text),
                    style = when (block.level) {
                        1 -> MaterialTheme.typography.titleLarge
                        2 -> MaterialTheme.typography.titleMedium
                        else -> MaterialTheme.typography.titleSmall
                    },
                    fontWeight = FontWeight.Bold,
                    color = palette.text,
                    modifier = Modifier.padding(top = 4.dp),
                )
                is MdBlock.Paragraph -> Text(
                    annotatedSpans(block.spans, palette.text),
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.text,
                )
                is MdBlock.Code -> MarkdownCodeBlock(language = block.language, code = block.code)
                is MdBlock.Collapsible -> CollapsiblePanel(
                    title = if (block.kind == "thinking") "思考过程" else "已完成执行",
                    text = block.text,
                )
                is MdBlock.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Box(
                        Modifier.padding(end = 8.dp)
                            .background(palette.accent, RoundedCornerShape(2.dp))
                            .padding(horizontal = 1.5.dp)
                            .fillMaxHeight(),
                    ) {}
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        block.lines.forEach { line ->
                            Text(
                                annotatedSpans(line, palette.subText),
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.subText,
                            )
                        }
                    }
                }
                is MdBlock.BulletList -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    block.items.forEach { item ->
                        Row {
                            Text("•  ", style = MaterialTheme.typography.bodyLarge, color = palette.text)
                            Text(
                                annotatedSpans(item, palette.text),
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.text,
                            )
                        }
                    }
                }
                is MdBlock.OrderedList -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    block.items.forEachIndexed { index, item ->
                        Row {
                            Text("${index + 1}.  ", style = MaterialTheme.typography.bodyLarge, color = palette.text)
                            Text(
                                annotatedSpans(item, palette.text),
                                style = MaterialTheme.typography.bodyLarge,
                                color = palette.text,
                            )
                        }
                    }
                }
                is MdBlock.Table -> MarkdownTable(block)
                MdBlock.Divider -> HorizontalDivider(
                    color = palette.outline,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
        }
    }
}

/** 代码块：深色底（规范 §2，12dp 圆角）+ 语言标签 + 一键复制。 */
@Composable
private fun MarkdownCodeBlock(language: String, code: String) {
    val palette = LocalMuseAppearance.current.palette
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    // 深色底浅/深主题统一：palette 没有代码块专用色，GitHub 式深色块是
    // 规范 §2 明文要求的唯一例外；正文用浅色、复制动作用 palette.accent。
    val codeBg = Color(0xFF23262D)
    val codeText = Color(0xFFE8EAED)
    val shape = RoundedCornerShape(12.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape)
            .background(codeBg, shape),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                language.ifEmpty { "代码" },
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.65f),
            )
            Text(
                if (copied) "已复制" else "复制",
                style = MaterialTheme.typography.labelMedium,
                color = palette.accent,
                modifier = Modifier
                    .clickable {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    }
                    .testTag("markdown:copy-code"),
            )
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.12f))
        Text(
            code,
            fontFamily = FontFamily.Monospace,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = codeText,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                .horizontalScroll(rememberScrollState()),
        )
    }
}

/** 折叠胶囊条（规范 §2）：默认收起，单行胶囊 + 状态点 +「›」；点按展开看全文。 */
@Composable
private fun CollapsiblePanel(title: String, text: String) {
    val palette = LocalMuseAppearance.current.palette
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(50)
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clip(shape)
                // v6.4：折叠胶囊深色不透明 + 1dp 淡亮描边；浅色沿用原半透。
                .background(
                    palette.card.copy(alpha = museCardFillAlpha(palette.dark, palette.cardAlpha, 0.6f, palette.glass)),
                    shape,
                )
                .border(1.dp, palette.outline.copy(alpha = if (palette.dark) 1f else 0.6f), shape)
                .clickable { expanded = !expanded }
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("markdown:collapsible"),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(
                    Modifier.size(7.dp).clip(CircleShape).background(palette.ok, CircleShape),
                )
                Text(title, style = MaterialTheme.typography.labelLarge, color = palette.subText)
            }
            Text(
                if (expanded) "⌄" else "›",
                style = MaterialTheme.typography.labelLarge,
                color = palette.faint,
            )
        }
        if (expanded) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.subText,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 8.dp),
            )
        }
    }
}

/** 行内 span → AnnotatedString：粗/斜/代码/删除线/链接（链接只着色加下划线，不自动跳转）。 */
private fun annotatedSpans(spans: List<InlineSpan>, defaultColor: androidx.compose.ui.graphics.Color): AnnotatedString =
    buildAnnotatedString {
        spans.forEach { span ->
            withStyle(
                SpanStyle(
                    fontWeight = if (span.bold) FontWeight.Bold else null,
                    fontStyle = if (span.italic) FontStyle.Italic else null,
                    fontFamily = if (span.code) FontFamily.Monospace else null,
                    fontSize = if (span.code) 14.sp else androidx.compose.ui.unit.TextUnit.Unspecified,
                    background = if (span.code) androidx.compose.ui.graphics.Color.Gray.copy(alpha = 0.18f) else androidx.compose.ui.graphics.Color.Unspecified,
                    textDecoration = when {
                        span.strike -> TextDecoration.LineThrough
                        span.link != null -> TextDecoration.Underline
                        else -> null
                    },
                ),
            ) { append(span.text) }
        }
    }

@Composable
private fun MarkdownTable(table: MdBlock.Table) {
    val palette = LocalMuseAppearance.current.palette
    val scroll = rememberScrollState()
    Column(
        Modifier.fillMaxWidth().horizontalScroll(scroll)
            .clip(RoundedCornerShape(8.dp))
            .border(0.5.dp, palette.outline, RoundedCornerShape(8.dp)),
    ) {
        Row(Modifier.background(palette.card.copy(alpha = 0.6f))) {
            table.headers.forEach { header ->
                Text(
                    header,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = palette.text,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }
        HorizontalDivider(color = palette.outline)
        table.rows.forEach { row ->
            Row {
                row.forEach { cell ->
                    Text(
                        cell,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.text,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            HorizontalDivider(color = palette.outline.copy(alpha = 0.5f))
        }
    }
}
