package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.Link
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.Text
import org.commonmark.parser.Parser

/**
 * The reply's prose drawn by Compose (ExperimentalFeature.COMPOSE_TEXT), as ChatGPT draws its own (MessageMarkdownContent on
 * Compose text: TextAnnotatedStringElement, MultiParagraphLayoutCache — docs/MAIN_CHAT_CHATGPT_ANALYSIS.md). Each prose block is
 * parsed in the frame it is shown: a block of a few kilobytes takes well under a millisecond, so the text never waits for a
 * background parse (the TextView path showed the reveal a parse later, at an uneven pace — main chat audit, 2026-10-18), and the
 * list measures it like any Compose text (no view height read back as state, no drag handed over to the list). Code and tables
 * keep their own surfaces; a block with LaTeX keeps the Markwon view, which draws formulas.
 */
val LocalComposeProse = staticCompositionLocalOf { false }

/** LaTeX that only the Markwon view draws (JLatexMathPlugin). */
private val LATEX = Regex("""\$\$|\\\(|\\\[""")

internal fun drawsWithCompose(markdown: String) = !LATEX.containsMatchIn(markdown)

private val parser: Parser = Parser.builder().extensions(listOf(StrikethroughExtension.create())).build()

/** `- [ ]` / `- [x]` before the parse: shown as the box it means (Markwon's task list). */
private val TASK = Regex("""(?m)^(\s*[-*+]\s+)\[([ xX])\]\s""")

/** The styles a block's text uses; colours from the theme. */
internal data class ProseStyles(val link: Color, val codeBackground: Color, val muted: Color)

internal fun proseAnnotated(markdown: String, styles: ProseStyles, onCitation: (Int) -> Unit = {}, openUrl: (String) -> Unit = {}): AnnotatedString {
    val source = TASK.replace(markdown) { m -> m.groupValues[1] + (if (m.groupValues[2].isBlank()) "☐ " else "☑ ") }
    val document = parser.parse(source)
    return buildAnnotatedString { Builder(this, styles, onCitation, openUrl).blocks(document, depth = 0) }
}

private class Builder(
    val out: AnnotatedString.Builder,
    val styles: ProseStyles,
    val onCitation: (Int) -> Unit,
    val openUrl: (String) -> Unit,
) {
    private var first = true

    /** One paragraph of the result, its own line-level style (hanging indent of a list item). */
    private fun paragraph(style: ParagraphStyle = ParagraphStyle(), prefix: String = "", body: () -> Unit) {
        if (!first) out.append('\n')
        first = false
        out.pushStyle(style)
        if (prefix.isNotEmpty()) out.withStyle(SpanStyle(color = styles.muted)) { append(prefix) }
        body()
        out.pop()
    }

    fun blocks(parent: Node, depth: Int) {
        var node = parent.firstChild
        while (node != null) {
            block(node, depth)
            node = node.next
        }
    }

    private fun block(node: Node, depth: Int) {
        when (node) {
            is Paragraph -> paragraph(indent(depth)) { inlines(node) }
            is Heading -> paragraph {
                out.withStyle(SpanStyle(fontWeight = FontWeight.SemiBold, fontSize = when (node.level) { 1 -> 1.3.em; 2 -> 1.2.em; 3 -> 1.1.em; else -> 1.em })) { inlines(node) }
            }
            is BulletList -> items(node, depth) { "•  " }
            is OrderedList -> { var n = node.startNumber; items(node, depth) { "${n++}.  " } }
            is BlockQuote -> blocks(node, depth)
            else -> paragraph(indent(depth)) { out.append(node.literalText()) }
        }
    }

    private inline fun items(list: Node, depth: Int, marker: () -> String) {
        var item = list.firstChild
        while (item != null) {
            if (item is ListItem) {
                val prefix = marker()
                var child = item.firstChild
                var firstChild = true
                while (child != null) {
                    if (child is Paragraph) {
                        val style = ParagraphStyle(textIndent = TextIndent(firstLine = indentEm(depth), restLine = indentEm(depth + 1)))
                        paragraph(style, if (firstChild) prefix else "") { inlines(child) }
                    } else block(child, depth + 1)
                    firstChild = false
                    child = child.next
                }
            }
            item = item.next
        }
    }

    private fun indentEm(depth: Int): TextUnit = (depth * 1.4).em
    private fun indent(depth: Int) = if (depth == 0) ParagraphStyle() else ParagraphStyle(textIndent = TextIndent(indentEm(depth), indentEm(depth)))

    private fun inlines(parent: Node) {
        var node = parent.firstChild
        while (node != null) {
            inline(node)
            node = node.next
        }
    }

    private fun inline(node: Node) {
        when (node) {
            is Text -> out.append(node.literal)
            is SoftLineBreak -> out.append(' ')
            is HardLineBreak -> out.append('\n')
            is Emphasis -> out.withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inlines(node) }
            is StrongEmphasis -> out.withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { inlines(node) }
            is Strikethrough -> out.withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inlines(node) }
            is Code -> out.withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = styles.codeBackground, fontSize = 0.92.em)) { append(' '); append(node.literal); append(' ') }
            is Link -> {
                val destination = node.destination.orEmpty()
                val annotation = if (destination.startsWith("flak-source:"))
                    LinkAnnotation.Clickable(destination, TextLinkStyles(SpanStyle(color = styles.link))) { destination.substringAfter(':').toIntOrNull()?.let(onCitation) }
                else LinkAnnotation.Clickable(destination, TextLinkStyles(SpanStyle(color = styles.link, textDecoration = TextDecoration.Underline))) { openUrl(destination) }
                out.withLink(annotation) { inlines(node) }
            }
            is Image -> out.append(node.title?.takeIf { it.isNotBlank() } ?: node.firstChild?.literalText().orEmpty())
            is HtmlInline -> out.append(node.literal)
            else -> inlines(node)
        }
    }

    private inline fun AnnotatedString.Builder.withStyle(style: SpanStyle, body: AnnotatedString.Builder.() -> Unit) {
        pushStyle(style); body(); pop()
    }

    private inline fun AnnotatedString.Builder.withLink(link: LinkAnnotation, body: AnnotatedString.Builder.() -> Unit) {
        pushLink(link); body(); pop()
    }
}

private fun Node.literalText(): String = buildString {
    fun walk(n: Node) {
        when (n) {
            is Text -> append(n.literal)
            is Code -> append(n.literal)
            is SoftLineBreak -> append(' ')
            is HardLineBreak -> append('\n')
            else -> { var c = n.firstChild; while (c != null) { walk(c); c = c.next } }
        }
    }
    walk(this@literalText)
}

/**
 * One prose block as Compose text. [live]: the streamed tail — its words break greedily, so a word arriving never moves the
 * earlier ones to another line ([wasLive] keeps that once it has streamed, as the TextView path did). A quote has a bar at its
 * start, as Markwon drew it.
 */
@Composable
internal fun ComposeProse(markdown: String, kind: ProseKind, onCitation: (Int) -> Unit, wasLive: Boolean, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    val scheme = MaterialTheme.colorScheme
    val styles = ProseStyles(scheme.primary, scheme.surfaceVariant.copy(alpha = 0.7f), color.copy(alpha = 0.72f))
    val uri = LocalUriHandler.current
    val citation = rememberUpdatedState(onCitation)
    val text = remember(markdown, styles) {
        proseAnnotated(markdown, styles, onCitation = { citation.value(it) }, openUrl = { runCatching { uri.openUri(it) } })
    }
    val base = MaterialTheme.typography.bodyLarge
    val style: TextStyle = base.copy(color = color, lineBreak = if (wasLive) LineBreak.Simple else LineBreak.Paragraph)
    val quote = kind == ProseKind.BLOCK_QUOTE
    val bar = scheme.outlineVariant
    BasicText(
        text,
        modifier.testTag("compose-prose")
            .then(if (quote) Modifier.drawBehind { drawLine(bar, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), 3.dp.toPx()) }.padding(start = 14.dp) else Modifier),
        style = if (quote) style.copy(color = color.copy(alpha = 0.85f)) else style,
    )
}
