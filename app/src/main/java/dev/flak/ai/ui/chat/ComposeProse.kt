package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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

/**
 * One element of a prose block: a paragraph, a heading or a list item (its [marker] drawn apart, at a fixed width, so its lines
 * hang under its first word). Each is its own text: within one AnnotatedString a line break between two paragraph styles became
 * an empty paragraph, and a loose list showed an empty line or two between its items (Pixel 10 rc.53, 13:28).
 */
internal data class ProseElement(val text: AnnotatedString, val marker: String? = null, val depth: Int = 0, val heading: Int = 0)

internal fun proseElements(markdown: String, styles: ProseStyles, onCitation: (Int) -> Unit = {}, openUrl: (String) -> Unit = {}): List<ProseElement> {
    val source = TASK.replace(markdown) { m -> m.groupValues[1] + (if (m.groupValues[2].isBlank()) "☐ " else "☑ ") }
    return Builder(styles, onCitation, openUrl).apply { blocks(parser.parse(source), depth = 0) }.out
}

/** The block's text as one string (tests, and what a copy of it reads): elements on their own lines, markers before items. */
internal fun proseAnnotated(markdown: String, styles: ProseStyles, onCitation: (Int) -> Unit = {}, openUrl: (String) -> Unit = {}): AnnotatedString =
    buildAnnotatedString {
        proseElements(markdown, styles, onCitation, openUrl).forEachIndexed { i, e ->
            if (i > 0) append('\n')
            e.marker?.let { append(it); append("  ") }
            append(e.text)
        }
    }

private class Builder(
    val styles: ProseStyles,
    val onCitation: (Int) -> Unit,
    val openUrl: (String) -> Unit,
) {
    val out = mutableListOf<ProseElement>()

    private fun element(marker: String? = null, depth: Int = 0, heading: Int = 0, body: AnnotatedString.Builder.() -> Unit) {
        out += ProseElement(buildAnnotatedString(body), marker, depth, heading)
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
            is Paragraph -> element(depth = depth) { inlines(node) }
            is Heading -> element(heading = node.level) { inlines(node) }
            is BulletList -> items(node, depth) { "•" }
            is OrderedList -> { var n = node.startNumber; items(node, depth) { "${n++}." } }
            is BlockQuote -> blocks(node, depth)
            else -> element(depth = depth) { append(node.literalText()) }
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
                    if (child is Paragraph) element(if (firstChild) prefix else "", depth + 1) { inlines(child) }
                    else block(child, depth + 1)
                    firstChild = false
                    child = child.next
                }
            }
            item = item.next
        }
    }

    private fun AnnotatedString.Builder.inlines(parent: Node) {
        var node = parent.firstChild
        while (node != null) {
            inline(node)
            node = node.next
        }
    }

    private fun AnnotatedString.Builder.inline(node: Node) {
        when (node) {
            is Text -> append(node.literal)
            is SoftLineBreak -> append(' ')
            is HardLineBreak -> append('\n')
            is Emphasis -> styled(SpanStyle(fontStyle = FontStyle.Italic)) { inlines(node) }
            is StrongEmphasis -> styled(SpanStyle(fontWeight = FontWeight.SemiBold)) { inlines(node) }
            is Strikethrough -> styled(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inlines(node) }
            is Code -> styled(SpanStyle(fontFamily = FontFamily.Monospace, background = styles.codeBackground, fontSize = 0.92.em)) { append('\u2009'); append(node.literal); append('\u2009') }
            is Link -> {
                val destination = node.destination.orEmpty()
                val annotation = if (destination.startsWith("flak-source:"))
                    LinkAnnotation.Clickable(destination, TextLinkStyles(SpanStyle(color = styles.link))) { destination.substringAfter(':').toIntOrNull()?.let(onCitation) }
                else LinkAnnotation.Clickable(destination, TextLinkStyles(SpanStyle(color = styles.link, textDecoration = TextDecoration.Underline))) { openUrl(destination) }
                pushLink(annotation); inlines(node); pop()
            }
            is Image -> append(node.title?.takeIf { it.isNotBlank() } ?: node.firstChild?.literalText().orEmpty())
            is HtmlInline -> append(node.literal)
            else -> inlines(node)
        }
    }

    private inline fun AnnotatedString.Builder.styled(style: SpanStyle, body: AnnotatedString.Builder.() -> Unit) {
        pushStyle(style); body(); pop()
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
 * One prose block as Compose text: each paragraph, heading and list item its own text, a list item's marker in a column of fixed
 * width so its lines hang under its first word. [wasLive]: the block streamed — its words break greedily, so a word arriving
 * never moves the earlier ones to another line. A quote has a bar at its start, as Markwon drew it.
 */
@Composable
internal fun ComposeProse(markdown: String, kind: ProseKind, onCitation: (Int) -> Unit, wasLive: Boolean, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    val scheme = MaterialTheme.colorScheme
    val styles = ProseStyles(scheme.primary, scheme.surfaceVariant.copy(alpha = 0.7f), color.copy(alpha = 0.72f))
    val uri = LocalUriHandler.current
    val citation = rememberUpdatedState(onCitation)
    val elements = remember(markdown, styles) {
        proseElements(markdown, styles, onCitation = { citation.value(it) }, openUrl = { runCatching { uri.openUri(it) } })
    }
    val base = MaterialTheme.typography.bodyLarge
    val quote = kind == ProseKind.BLOCK_QUOTE
    val style: TextStyle = base.copy(color = if (quote) color.copy(alpha = 0.85f) else color, lineBreak = if (wasLive) LineBreak.Simple else LineBreak.Paragraph)
    val bar = scheme.outlineVariant
    androidx.compose.foundation.layout.Column(
        modifier.testTag("compose-prose")
            .then(if (quote) Modifier.drawBehind { drawLine(bar, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), 3.dp.toPx()) }.padding(start = 14.dp) else Modifier),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
    ) {
        elements.forEach { e ->
            val textStyle = if (e.heading > 0) style.copy(fontWeight = FontWeight.SemiBold, fontSize = base.fontSize * when (e.heading) { 1 -> 1.3f; 2 -> 1.2f; 3 -> 1.1f; else -> 1f }) else style
            if (e.marker == null) BasicText(e.text, Modifier.padding(start = (MARKER_WIDTH * e.depth)), style = textStyle)
            else androidx.compose.foundation.layout.Row(Modifier.padding(start = MARKER_WIDTH * (e.depth - 1))) {
                BasicText(e.marker, Modifier.width(MARKER_WIDTH), style = textStyle.copy(color = styles.muted))
                BasicText(e.text, Modifier.weight(1f), style = textStyle)
            }
        }
    }
}

/** The column a list item's marker stands in («•», «12.»), and how much each nesting level moves in. */
private val MARKER_WIDTH = 24.dp
