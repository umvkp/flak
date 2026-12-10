package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.appendInlineContent
import dev.flak.ai.domain.Citation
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
private val TASK = Regex("""(?m)^(\s*(?:[-*+]|\d{1,9}[.)])\s+)\[([ xX])\]\s""")

/** The styles a block's text uses; colours from the theme. */
internal data class ProseStyles(val link: Color, val codeBackground: Color, val muted: Color)

/** The padding inside an inline code span's background: it never parts from the code at a line break (UI-24). */
internal const val CODE_PAD = '\u202F'

/**
 * One element of a prose block: a paragraph, a heading or a list item (its [marker] drawn apart, at a fixed width, so its lines
 * hang under its first word). Each is its own text: within one AnnotatedString a line break between two paragraph styles became
 * an empty paragraph, and a loose list showed an empty line or two between its items (Pixel 10 rc.53, 13:28).
 */
internal data class ProseElement(val text: AnnotatedString, val marker: String? = null, val depth: Int = 0, val heading: Int = 0,
    /** How many quotes it stands in: each has its own bar. */
    val quote: Int = 0,
    /** The source pills in its text, in order: the text holds each as inline content «pill:N» (UI-60). */
    val pills: List<SourcePill> = emptyList())

internal fun proseElements(markdown: String, styles: ProseStyles, onCitation: (Int) -> Unit = {}, openUrl: (String) -> Unit = {},
    /** The reply's sources when it draws them as pills (UI-60); null keeps every link a link. */
    sources: List<Citation>? = null): List<ProseElement> {
    // MD-04: «[^1]» and its note are text here too, as on the Markwon view (footnotesAsText).
    val source = footnotesAsText(TASK.replace(markdown) { m -> m.groupValues[1] + (if (m.groupValues[2].isBlank()) "☐ " else "☑ ") })
    return Builder(styles, onCitation, openUrl, sources).apply { blocks(parser.parse(source), depth = 0) }.out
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
    val sources: List<Citation>?,
) {
    val out = mutableListOf<ProseElement>()

    /** The pills of the element being built. */
    private var pills = mutableListOf<SourcePill>()

    /** Inside a Markdown link: its text is that link's, never a second one (MD-06). */
    private var inLink = false

    /** How many quotes the current block stands in. */
    private var quote = 0

    private fun element(marker: String? = null, depth: Int = 0, heading: Int = 0, body: AnnotatedString.Builder.() -> Unit) {
        pills = mutableListOf()
        val text = buildAnnotatedString(body)
        out += ProseElement(text, marker, depth, heading, quote, pills)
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
            is BulletList -> items(node, depth, bullet = true) { "•" }
            is OrderedList -> { var n = node.startNumber; items(node, depth) { "${n++}." } }
            is BlockQuote -> { quote++; blocks(node, depth); quote-- }
            // A link's definition (MD-05 puts it ahead of the block that names it) is no text: as an element it was an empty line.
            is org.commonmark.node.LinkReferenceDefinition -> Unit
            // A13/A16 (the fixture on Compose): these blocks hold their text as a literal, not as children — they were empty lines.
            is org.commonmark.node.IndentedCodeBlock, is org.commonmark.node.FencedCodeBlock -> element(depth = depth) {
                styled(SpanStyle(fontFamily = FontFamily.Monospace, background = styles.codeBackground, fontSize = 0.92.em)) { append(node.codeLiteral().trimEnd('\n')) }
            }
            // Raw HTML stays text, as on the Markwon view; a comment is the source's own note.
            is org.commonmark.node.HtmlBlock -> node.literal.trimEnd().takeUnless { it.startsWith("<!--") && it.endsWith("-->") }?.let { element(depth = depth) { append(it) } }
            else -> element(depth = depth) { append(node.literalText()) }
        }
    }

    private inline fun items(list: Node, depth: Int, bullet: Boolean = false, marker: () -> String) {
        var item = list.firstChild
        while (item != null) {
            if (item is ListItem) {
                var prefix = marker()
                // A task's box is a bulleted item's marker, as ChatGPT draws it: «•» and «☐» together were two markers.
                val first = (item.firstChild as? Paragraph)?.firstChild as? Text
                val box = first?.literal?.take(2)?.takeIf { bullet && (it == "☐ " || it == "☑ ") }
                if (box != null) { prefix = box.trim(); first.literal = first.literal.drop(2) }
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
        // Adjacent text nodes are one text: an escape («Головна\\_сторінка») splits it, and an address read in parts broke there.
        val run = StringBuilder()
        fun flush() { if (run.isNotEmpty()) { if (inLink) append(run.toString()) else linkified(run.toString()); run.clear() } }
        var node = parent.firstChild
        while (node != null) {
            val group = if (sources != null && !inLink) sourceRun(node) else null
            if (group != null) {
                // UI-60: «… публікацій ([we.ua](…), [zebra.com](…))» — the parentheses go with the links they held; one pill stands there.
                val after = group.first.next
                val wrapped = run.endsWith("(") && (after as? Text)?.literal?.startsWith(")") == true
                if (wrapped) run.setLength(run.length - 1)
                if (run.isNotEmpty() && !run.last().isWhitespace()) run.append(' ')
                flush()
                pills += SourcePill(group.second.distinctBy { it.url })
                appendInlineContent("pill:${pills.lastIndex}", pills.last().label)
                if (wrapped) { run.append((after as Text).literal.drop(1)); node = after.next } else node = after
                continue
            }
            if (node is Text) run.append(node.literal) else { flush(); inline(node) }
            node = node.next
        }
        flush()
    }

    /** The source a link cites, when it cites one (UI-60). */
    private fun cited(node: Node?): Citation? = (node as? Link)?.let { citedSource(it.destination.orEmpty(), it.literalText(), sources.orEmpty()) }

    /**
     * Links citing sources one after another — side by side, or parted only by «,» or «;» — from [first]: its last link and their
     * sources, or null when [first] cites none.
     */
    private fun sourceRun(first: Node): Pair<Node, List<Citation>>? {
        var last = first
        val found = mutableListOf(cited(first) ?: return null)
        while (true) {
            val next = last.next
            val gap = (next as? Text)?.literal
            val following = if (gap != null && SOURCE_GAP.matches(gap)) next.next else next
            found += cited(following) ?: break
            last = following!!
        }
        return last to found
    }

    private fun AnnotatedString.Builder.inline(node: Node) {
        when (node) {
            is Text -> append(node.literal)
            is SoftLineBreak -> append(' ')
            is HardLineBreak -> append('\n')
            is Emphasis -> styled(SpanStyle(fontStyle = FontStyle.Italic)) { inlines(node) }
            // Bold, as Markwon's StyleSpan(BOLD): SemiBold in the reply's own colour barely stood out from the text on Pixel 10
            // (the user, 2026-10-25: «виділення ключових пунктів майже не видно»).
            is StrongEmphasis -> styled(SpanStyle(fontWeight = FontWeight.Bold)) { inlines(node) }
            is Strikethrough -> styled(SpanStyle(textDecoration = TextDecoration.LineThrough)) { inlines(node) }
            // Its padding is a narrow NO-BREAK space: a thin space (U+2009) is a break opportunity, so a code span that began a line
            // left its padding at the end of the line before and its background started at its first letter (Pixel 10 rc.20, main
            // chat: «withTimeoutOrNull», «cancelAndJoin» at a line start, UI-24).
            is Code -> styled(SpanStyle(fontFamily = FontFamily.Monospace, background = styles.codeBackground, fontSize = 0.92.em)) { append(CODE_PAD); append(node.literal); append(CODE_PAD) }
            is Link -> {
                val destination = node.destination.orEmpty()
                // MD-02: a destination a tap may not open is its text, as on the Markwon view.
                if (!MarkdownRenderer.opensSafely(destination)) { inlines(node); return }
                val annotation = if (destination.startsWith("flak-source:"))
                    LinkAnnotation.Clickable(destination, TextLinkStyles(SpanStyle(color = styles.link))) { destination.substringAfter(':').toIntOrNull()?.let(onCitation) }
                else LinkAnnotation.Clickable(destination, TextLinkStyles(SpanStyle(color = styles.link, textDecoration = TextDecoration.Underline))) { openUrl(destination) }
                pushLink(annotation); inLink = true; inlines(node); inLink = false; pop()
            }
            is Image -> append(node.title?.takeIf { it.isNotBlank() } ?: node.firstChild?.literalText().orEmpty())
            is HtmlInline -> append(node.literal)
            else -> inlines(node)
        }
    }

    /**
     * MD-06/MD-09: a bare address in the text is a link, as the Markwon view's Linkify makes it (Pixel 10, 8.1.5: the main chat
     * draws on Compose and showed «https://…», «www.…» and an e-mail as plain text). One reading of what an address is for both.
     */
    private fun AnnotatedString.Builder.linkified(text: String) {
        var at = 0
        for ((range, url) in bareAddresses(text)) {
            append(text.substring(at, range.first))
            pushLink(LinkAnnotation.Clickable(url, TextLinkStyles(SpanStyle(color = styles.link, textDecoration = TextDecoration.Underline))) { openUrl(url) })
            append(text.substring(range)); pop()
            at = range.last + 1
        }
        append(text.substring(at))
    }

    private inline fun AnnotatedString.Builder.styled(style: SpanStyle, body: AnnotatedString.Builder.() -> Unit) {
        pushStyle(style); body(); pop()
    }
}

/** What may stand between two sources of one place: a comma, a semicolon, spaces. */
private val SOURCE_GAP = Regex("""\s*[,;]?\s*""")

private fun Node.codeLiteral(): String = when (this) {
    is org.commonmark.node.IndentedCodeBlock -> literal
    is org.commonmark.node.FencedCodeBlock -> literal
    else -> ""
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
 * width so its lines hang under its first word. A quote has a bar at its start, as Markwon drew it.
 *
 * Every block breaks its lines greedily ([LineBreak.Simple], Compose's own default): a word arriving never moves the earlier
 * ones to another line, and a block composed again — scrolled back into the list, the chat opened again — has the lines it was
 * shown with. UI-41: a block that had never streamed in this composition was broken by the paragraph strategy, and the list forgets
 * a reply scrolled off the screen; when it came back, its words moved to other lines («шрифт рухається в сторони»).
 */
@Composable
internal fun ComposeProse(markdown: String, kind: ProseKind, onCitation: (Int) -> Unit, modifier: Modifier = Modifier,
    /** The block is the streamed tail now: the words it gains fade in ([fadedIn]). */
    live: Boolean = false) {
    val color = LocalContentColor.current
    val scheme = MaterialTheme.colorScheme
    val styles = ProseStyles(scheme.primary, scheme.surfaceVariant.copy(alpha = 0.7f), color.copy(alpha = 0.72f))
    val uri = LocalUriHandler.current
    val citation = rememberUpdatedState(onCitation)
    val sources = LocalReplySources.current?.citations
    val elements = remember(markdown, styles, sources) {
        proseElements(markdown, styles, onCitation = { citation.value(it) }, openUrl = { runCatching { uri.openUri(withScheme(it)) } }, sources = sources)
    }
    val base = ChatSurfaceTokens.proseStyle()
    val quote = kind == ProseKind.BLOCK_QUOTE
    val style: TextStyle = base.copy(color = if (quote) color.copy(alpha = 0.85f) else color, lineBreak = LineBreak.Simple)
    val bar = scheme.outlineVariant
    androidx.compose.foundation.layout.Column(
        modifier.testTag("compose-prose")
            .then(if (quote) Modifier.drawBehind { drawLine(bar, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), 3.dp.toPx()) }.padding(start = QUOTE_INSET) else Modifier),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp),
    ) {
        elements.forEachIndexed { i, e ->
            // A heading's line grows with its letters: on the page's 24 sp line a 22 sp heading's wrapped lines touched.
            val textStyle = if (e.heading > 0) (when (e.heading) { 1 -> 1.3f; 2 -> 1.2f; 3 -> 1.1f; else -> 1f }).let { k ->
                style.copy(fontWeight = FontWeight.Bold, fontSize = base.fontSize * k, lineHeight = base.lineHeight * k) } else style
            // Each element keeps its own fade by its place: a new element that comes while the reply streams fades in from its first word.
            androidx.compose.runtime.key(i) {
                val text = fadedIn(e.text, live, textStyle.color)
                // A quote inside the block's own has a bar of its own, joined to the one of the element above it at the same depth.
                val inner = (e.quote - if (quote) 1 else 0).coerceAtLeast(0)
                val joined = (elements.getOrNull(i - 1)?.quote ?: 0) - (if (quote) 1 else 0)
                androidx.compose.foundation.layout.Box(if (inner == 0) Modifier else Modifier.drawBehind {
                    for (level in 0 until inner) {
                        val x = (1.5.dp + QUOTE_INSET * level).toPx()
                        drawLine(bar, Offset(x, if (level < joined) -4.dp.toPx() else 0f), Offset(x, size.height), 3.dp.toPx())
                    }
                }.padding(start = QUOTE_INSET * inner)) {
                    val inline = pillContent(e.pills)
                    if (e.marker == null) BasicText(text, Modifier.padding(start = (MARKER_WIDTH * e.depth)), style = textStyle, inlineContent = inline)
                    else androidx.compose.foundation.layout.Row(Modifier.padding(start = MARKER_WIDTH * (e.depth - 1))) {
                        // UIR-09 (audit 9.5.0): a wide marker («10.», «100.» at a large font) never wraps onto two lines; the item text moves right.
                        BasicText(fadedIn(AnnotatedString(e.marker), live, styles.muted), Modifier.widthIn(min = MARKER_WIDTH).padding(end = 4.dp), style = textStyle.copy(color = styles.muted), softWrap = false, maxLines = 1)
                        BasicText(text, Modifier.weight(1f), style = textStyle, inlineContent = inline)
                    }
                }
            }
        }
    }
}

/** How far a quote's text stands from its bar's start. */
private val QUOTE_INSET = 14.dp

/** The column a list item's marker stands in («•», «12.»), and how much each nesting level moves in. */
private val MARKER_WIDTH = 24.dp

/** UIR-10 (audit 9.5.0): «[сайт](example.com/docs)» drew a link that opened nothing; an address without a scheme is https. */
internal fun withScheme(url: String): String = if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(url.trim())) url.trim() else "https://" + url.trim().removePrefix("//")

/** How long a newly shown word takes to become fully opaque (after Gemini and Claude: the text flows in, it does not pop). */
internal const val WORD_FADE_MS = 360L

/**
 * A portion is opaque once this many characters of the reply are shown after it, however young it is: the soft front is a few
 * words. Faded by time alone, a fast reply (~800 characters a second) had about 200 characters — three to four lines, several
 * short list items — fading at once, the whole end of the reply shimmering (the user, 2026-10-21: «коли швидко зявляється
 * текст таке враження наче миготить», UI-25).
 */
internal const val FADE_CHARS = 24

/**
 * How much of the reply the reveal shows now (SmoothMarkdown), read by every fading text of it: a word is measured against the
 * text shown after it in the whole reply, not only in its own paragraph or list item. A plain field, as [WordFade]'s: written
 * while the reply composes, read by its texts in the same pass.
 */
internal class RevealFront { var shown = 0 }

internal val LocalRevealFront = staticCompositionLocalOf<RevealFront?> { null }

/**
 * [text] with its newest characters fading in: each portion the reveal adds (a word or a few) starts transparent and becomes
 * opaque over [WORD_FADE_MS], or sooner once [FADE_CHARS] characters are shown after it, so the reply's front is a soft
 * gradient over its last words instead of whole words popping in (the user, 2026-10-19: «анімація ривками», Pixel 10 recording
 * 04:47). Only portions added while [live] fade; a reply opened later is shown as it is.
 *
 * Always ends opaque: a portion's alpha depends only on its age on the frame clock and on the most text ever shown after it,
 * both of which only grow, the frames tick while any portion is still fading, and a portion that is opaque is dropped — then
 * the text is returned unstyled. LetterFade (rc.13–rc.30, TextView spans) left letters faded after the reply ended; here
 * nothing outlives its fade.
 */
@Composable
internal fun fadedIn(text: AnnotatedString, live: Boolean, color: Color): AnnotatedString {
    val fade = remember { WordFade(if (live) 0 else text.length) }
    val clock = androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    fade.observe(text.length, live, clock.longValue, LocalRevealFront.current?.shown ?: -1)
    // One frame loop per run of fades, started again for every run (UI-22). Keyed on whether it was fading, the loop that ended
    // with the last fade was never started for the next portion when this composition read «fading» before apply() ended it:
    // on Pixel 10 the loop resumes after the frame's recomposition, and the second sentence of each paragraph of Character 1's reply
    // (sentences a second apart, LAT-01) stayed transparent for good, its place laid out — «занадто великі відступи».
    androidx.compose.runtime.LaunchedEffect(fade.runs) {
        while (fade.fading) androidx.compose.runtime.withFrameNanos { now -> clock.longValue = now / 1_000_000 }
    }
    return fade.apply(text, color, clock.longValue)
}

/**
 * The fading portions of one text: where each starts and ends, the frame time (ms) it was first shown, the most characters
 * ever shown after it (a text cut back for a frame never makes a word fainter again) and the reply's [RevealFront] when it came.
 */
internal class WordFade(private var seen: Int) {
    private val portions = ArrayList<LongArray>()
    /** A plain field, not state: it is written while composing and read by the frame loop. */
    @Volatile var fading = false
        private set

    /** How many runs of fades have started: a portion that comes when none is fading starts a new one, with its own frame loop. */
    var runs = 0
        private set

    /** The frame time the clock stood at when the last run ended: it stands still until the new run's first frame. */
    private var stoodAt = -1L

    /** The reply's revealed length at the latest observe; -1 outside a reply, where this text's own length is the measure. */
    private var front = -1

    /** [now] is the latest frame time (ms), 0 before the first frame; [front] the reply's [RevealFront.shown], or -1. */
    fun observe(length: Int, live: Boolean, now: Long, front: Int = -1) {
        this.front = front
        if (length < seen) {
            portions.removeAll { it[0] >= length }
            portions.forEach { if (it[1] > length) it[1] = length.toLong() }
            seen = length
        }
        if (length > seen) {
            // Between runs the clock stands at the last run's final frame: a portion started at that time was already «old» at the
            // next frame and popped in whole, with no fade. It starts at the first frame of its run instead.
            if (live) portions += longArrayOf(seen.toLong(), length.toLong(), if (now == 0L || !fading) STARTED_AT_FIRST_FRAME else now, 0L, front.toLong())
            if (!fading) stoodAt = now
            seen = length
        }
        if (portions.isNotEmpty() && !fading) { fading = true; runs++ }
    }

    fun apply(text: AnnotatedString, color: Color, now: Long): AnnotatedString {
        // A text cut back past every fading portion (a streamed prefix rewritten shorter) leaves none: the fade ends here too,
        // or the frame loop keyed on `fading` ran at the display rate for as long as the chat was open (UI-39).
        if (portions.isEmpty()) { fading = false; return text }
        portions.forEach {
            if (it[2] == STARTED_AT_FIRST_FRAME && now != 0L && now != stoodAt) it[2] = now
            it[3] = maxOf(it[3], if (front >= 0 && it[4] >= 0) front - it[4] else text.length - it[1])
        }
        portions.removeAll { it[3] >= FADE_CHARS || it[2] != STARTED_AT_FIRST_FRAME && now - it[2] >= WORD_FADE_MS }
        if (portions.isEmpty()) { fading = false; return text }
        val b = AnnotatedString.Builder(text)
        portions.forEach { p ->
            val start = p[0].toInt().coerceIn(0, text.length)
            val end = p[1].toInt().coerceIn(start, text.length)
            val age = if (p[2] == STARTED_AT_FIRST_FRAME) 0L else now - p[2]
            val t = (age.toFloat() / WORD_FADE_MS).coerceIn(0f, 1f)
            // Ease out: most of the way in the first half, the rest settles; the text shown after it brings it in sooner.
            val alpha = maxOf(1f - (1f - t) * (1f - t) * (1f - t), p[3].toFloat() / FADE_CHARS)
            if (end > start) b.addStyle(SpanStyle(color = color.copy(alpha = color.alpha * alpha)), start, end)
        }
        return b.toAnnotatedString()
    }

    private companion object {
        const val STARTED_AT_FIRST_FRAME = -1L
    }
}
