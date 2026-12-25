package com.wisephone.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/**
 * A deliberately small Markdown renderer covering what Claude's short answers use:
 * headings, bullet and numbered lists, **bold**, *italic*, `code`, [links](url) and bare URLs.
 * Links call [onLinkClick] so they open in the filtered browser, never an external app.
 */
@Composable
fun MarkdownText(markdown: String, onLinkClick: (String) -> Unit) {
    val linkColor = MaterialTheme.colorScheme.primary
    Column {
        markdown.lines().forEach { raw ->
            val line = raw.trimEnd()
            when {
                line.isBlank() -> Spacer(Modifier.height(6.dp))
                line.startsWith("#") -> {
                    val level = line.takeWhile { it == '#' }.length
                    val style = if (level <= 2) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall
                    Text(inline(line.drop(level).trim(), linkColor, onLinkClick), style = style,
                        modifier = Modifier.padding(top = 4.dp))
                }
                BULLET.matches(line) -> ListRow("•", BULLET.find(line)!!.groupValues[2], linkColor, onLinkClick,
                    indent = BULLET.find(line)!!.groupValues[1].length)
                NUMBERED.matches(line) -> {
                    val m = NUMBERED.find(line)!!
                    ListRow(m.groupValues[2] + ".", m.groupValues[3], linkColor, onLinkClick, indent = m.groupValues[1].length)
                }
                else -> Text(inline(line, linkColor, onLinkClick), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

@Composable
private fun ListRow(marker: String, text: String, linkColor: Color, onLinkClick: (String) -> Unit, indent: Int) {
    Row(Modifier.padding(start = (indent / 2 * 12).dp, top = 2.dp)) {
        Text(marker, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.width(8.dp))
        Text(inline(text, linkColor, onLinkClick), style = MaterialTheme.typography.bodyLarge)
    }
}

private val BULLET = Regex("^(\\s*)[-*+]\\s+(.*)$")
private val NUMBERED = Regex("^(\\s*)(\\d+)[.)]\\s+(.*)$")

// Order matters: links first, then code, bold, italic, bare URLs.
private val INLINE = Regex(
    "\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)" + // 1,2: [text](url)
        "|`([^`]+)`" + // 3: code
        "|\\*\\*([^*]+)\\*\\*" + // 4: bold
        "|\\*([^*]+)\\*" + // 5: italic
        "|(https?://[^\\s)]+)" // 6: bare url
)

private fun inline(text: String, linkColor: Color, onLinkClick: (String) -> Unit): AnnotatedString =
    buildAnnotatedString {
        val linkStyles = TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline))
        fun link(label: String, url: String) {
            withLink(LinkAnnotation.Clickable(url, linkStyles) { onLinkClick(url) }) { append(label) }
        }
        var last = 0
        for (m in INLINE.findAll(text)) {
            append(text.substring(last, m.range.first))
            val g = m.groupValues
            when {
                g[1].isNotEmpty() -> link(g[1], g[2])
                g[3].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(g[3]) }
                g[4].isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(g[4]) }
                g[5].isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(g[5]) }
                g[6].isNotEmpty() -> link(g[6], g[6])
            }
            last = m.range.last + 1
        }
        append(text.substring(last))
    }
