@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import android.content.Context
import android.text.Selection
import android.text.Spannable
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.material.icons.Icons
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.layout
import androidx.compose.ui.viewinterop.AndroidView
import dev.flak.ai.R
import dev.flak.ai.domain.Citation
import dev.flak.ai.ui.MarkdownGrammar
import dev.flak.ai.ui.components.copyToClipboard
import dev.flak.ai.ui.theme.LocalDarkTheme
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.LinkResolverDef
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import io.noties.markwon.syntax.Prism4jThemeDarkula
import io.noties.markwon.syntax.Prism4jThemeDefault
import io.noties.markwon.syntax.SyntaxHighlightPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy

/**
 * MD-03: inline `$$…$$` math read from where the `$` stands. A `$` that opens no closed `$$…$$` is the text «$» (a price,
 * a shell variable), never the start of a search for the next `$$`.
 */
private class InlineMath : io.noties.markwon.inlineparser.InlineProcessor() {
    override fun specialCharacter() = '$'

    override fun parse(): org.commonmark.node.Node {
        if (input.startsWith("$$", index)) {
            val end = input.indexOf("$$", index + 2)
            if (end > index + 2 && input.substring(index + 2, end).isNotBlank()) {
                val latex = input.substring(index + 2, end)
                index = end + 2
                return io.noties.markwon.ext.latex.JLatexMathNode().apply { latex(latex) }
            }
            index += 2
            return text("$$")
        }
        index += 1
        return text("$")
    }
}

private val LATEX_SIGN = Regex("[\\\\^_{}=+<>]|\\d")
private val INLINE_LATEX = Regex("\\\\\\((.+?)\\\\\\)")

/**
 * MD-08: LaTeX's own delimiters, as DeepSeek and ChatGPT write them — «\(a^2\)» inline, «\[» … «\]» as a block — are the
 * `$$` math FlaK draws. Only what reads as math is: «\[не посилання\]» is an escaped bracket of words, and code spans keep
 * their text (fences never reach here).
 */
internal fun latexDelimiters(prose: String): String {
    if (!prose.contains("\\(") && !prose.contains("\\[")) return prose
    val lines = prose.split('\n').toMutableList()
    var open = -1
    for (i in lines.indices) {
        val line = lines[i]
        val t = line.trim()
        val indent = line.takeWhile { it == ' ' }
        when {
            open < 0 && t == "\\[" -> open = i
            open >= 0 && t == "\\]" -> {
                if ((open + 1 until i).any { LATEX_SIGN.containsMatchIn(lines[it]) }) { lines[open] = "$indent$$"; lines[i] = "$indent$$" }
                open = -1
            }
            open < 0 && t.length > 4 && t.startsWith("\\[") && t.endsWith("\\]") && LATEX_SIGN.containsMatchIn(t.substring(2, t.length - 2)) ->
                lines[i] = "$indent$$\n$indent" + t.substring(2, t.length - 2).trim() + "\n$indent$$"
            else -> lines[i] = inlineLatex(line)
        }
    }
    return lines.joinToString("\n")
}

private val INLINE_CODE_BACKTICK = Regex("(`+)[\\s\\S]*?\\1")
private val TABLE_MARKDOWN_STRIP = Regex("[*_`~]")

/** «\(…\)» outside code spans on one line. */
private fun inlineLatex(line: String): String {
    if (!line.contains("\\(")) return line
    // Code spans keep their text: only the parts between backtick runs are read.
    val out = StringBuilder()
    var at = 0
    for (m in INLINE_CODE_BACKTICK.findAll(line)) {
        out.append(math(line.substring(at, m.range.first))).append(m.value)
        at = m.range.last + 1
    }
    return out.append(math(line.substring(at))).toString()
}

private fun math(text: String) = INLINE_LATEX.replace(text) { m ->
    val latex = m.groupValues[1]
    if (latex.isNotBlank() && LATEX_SIGN.containsMatchIn(latex)) "$$" + latex.trim() + "$$" else m.value
}

/**
 * MD-04: a footnote («Текст[^1]», «[^1]: примітка») is no CommonMark; Markwon read its definition as a link reference and the
 * note's text disappeared. Outside code spans `[^` is shown as written, so the mark and the note stay text.
 */
internal fun footnotesAsText(markdown: String): String {
    if (!markdown.contains("[^")) return markdown
    val out = StringBuilder(markdown.length + 8)
    var i = 0
    while (i < markdown.length) {
        if (markdown[i] == '`') {
            var run = 0
            while (i + run < markdown.length && markdown[i + run] == '`') run++
            val fence = "`".repeat(run)
            val close = markdown.indexOf(fence, i + run)
            val stop = if (close < 0) i + run else close + run
            out.append(markdown, i, stop)
            i = stop
            continue
        }
        if (markdown.startsWith("[^", i) && (i == 0 || markdown[i - 1] != '\\')) out.append('\\')
        out.append(markdown[i])
        i++
    }
    return out.toString()
}

/** What a reply's Markdown is drawn as: footnotes kept as text (MD-04), an address without the full stop after it (MD-06). */
internal fun Markwon.spanned(markdown: String): Spanned = toMarkdown(footnotesAsText(markdown)).also {
    oneLinkPerPlace(it)
    withoutTrailingPunctuation(it, configuration())
}

private const val SENTENCE_END = ".,;:!?"

/**
 * The bare addresses of [text] (web and e-mail, no phone numbers: a sum or a date read as one), each with the address it opens:
 * LinkifyCompat, as Markwon's LinkifyPlugin (useCompat) reads them, with the punctuation that ends the sentence left out (fixture B06).
 * Used by the Compose prose (MD-09); the Markwon view gets the same from its plugin and [withoutTrailingPunctuation].
 */
internal fun bareAddresses(text: String): List<Pair<IntRange, String>> {
    val s = android.text.SpannableString(text)
    if (!androidx.core.text.util.LinkifyCompat.addLinks(s, android.text.util.Linkify.WEB_URLS or android.text.util.Linkify.EMAIL_ADDRESSES)) return emptyList()
    return s.getSpans(0, s.length, android.text.style.URLSpan::class.java).sortedBy { s.getSpanStart(it) }.mapNotNull { span ->
        val start = s.getSpanStart(span)
        var end = s.getSpanEnd(span)
        var url = span.url
        while (end > start + 1 && text[end - 1] in SENTENCE_END && url.endsWith(text[end - 1])) { end--; url = url.dropLast(1) }
        if (MarkdownRenderer.opensSafely(url)) (start until end) to url else null
    }
}

/**
 * Linkify also reads the text of a Markdown link: «<https://flak.dev>» or «[https://a.b](https://c.d)» got a second span
 * over the first. Where two links cover one place, the one Linkify read from the text goes; the Markdown one stays.
 */
private fun oneLinkPerPlace(text: Spanned) {
    if (text !is android.text.Spannable) return
    val spans = text.getSpans(0, text.length, android.text.style.URLSpan::class.java).toMutableList()
    fun fromText(span: android.text.style.URLSpan): Boolean {
        val shown = text.substring(text.getSpanStart(span), text.getSpanEnd(span))
        return span.url == shown || span.url.endsWith("://$shown") || span.url == "mailto:$shown"
    }
    for (span in spans.toList()) {
        if (span !in spans) continue
        val start = text.getSpanStart(span)
        val end = text.getSpanEnd(span)
        val other = spans.firstOrNull { it !== span && text.getSpanStart(it) < end && start < text.getSpanEnd(it) } ?: continue
        val drop = if (fromText(span)) span else if (fromText(other)) other else continue
        text.removeSpan(drop)
        spans.remove(drop)
    }
}

/**
 * Android's Linkify takes the full stop after «https://example.org/test.» into the address (fixture B06): a tap opened
 * another page. A link whose text is the address itself ends before the punctuation that ends the sentence.
 */
private fun withoutTrailingPunctuation(text: Spanned, configuration: io.noties.markwon.MarkwonConfiguration) {
    if (text !is android.text.Spannable) return
    for (span in text.getSpans(0, text.length, android.text.style.URLSpan::class.java)) {
        val start = text.getSpanStart(span)
        val end = text.getSpanEnd(span)
        var cut = end
        while (cut > start + 1 && text[cut - 1] in SENTENCE_END) cut--
        val dropped = end - cut
        if (dropped == 0 || !span.url.endsWith(text.substring(cut, end))) continue
        val flags = text.getSpanFlags(span)
        text.removeSpan(span)
        text.setSpan(io.noties.markwon.core.spans.LinkSpan(configuration.theme(), span.url.dropLast(dropped), configuration.linkResolver()), start, cut, flags)
    }
}

/** One Markwon per theme; building it per message would dominate list scrolling cost. */
class MarkdownRenderer(private val context: Context, private val dark: Boolean, private val textSizePx: Float) {
    val markwon: Markwon = build()

    private fun build(): Markwon =
        Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .usePlugin(StrikethroughPlugin.create())
            // «- [x] done» / «- [ ] todo» as checkboxes, not raw brackets (formatting gallery, 2026-10-15).
            .usePlugin(io.noties.markwon.ext.tasklist.TaskListPlugin.create(context))
            // MD-06: a bare address («https://…», «www.…», an e-mail) is a link, as in ChatGPT; code keeps its text. No phone
            // numbers: a sum or a date read as one.
            .usePlugin(io.noties.markwon.linkify.LinkifyPlugin.create(android.text.util.Linkify.WEB_URLS or android.text.util.Linkify.EMAIL_ADDRESSES, true))
            .usePlugin(MarkwonInlineParserPlugin.create())
            // MD-03: before JLatexMathPlugin, so its own `$$` processor never runs (it searched ahead for a `$$` and dropped
            // the text in between: «Ціна $5 і $$y$$ після» was «y після»).
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configure(registry: io.noties.markwon.MarkwonPlugin.Registry) {
                    registry.require(MarkwonInlineParserPlugin::class.java) { it.factoryBuilder().addInlineProcessor(InlineMath()) }
                }
            })
            .usePlugin(JLatexMathPlugin.create(textSizePx) { b -> b.inlinesEnabled(true) })
            .usePlugin(SyntaxHighlightPlugin.create(MarkdownGrammar.create(), if (dark) Prism4jThemeDarkula.create() else Prism4jThemeDefault.create()))
            .usePlugin(
                object : AbstractMarkwonPlugin() {
                    override fun configureTheme(builder: MarkwonTheme.Builder) {
                        // Keep headings distinct without Markwon's oversized H1/H2 or the
                        // underline it draws below H1. The surrounding chat surface stays FlaK.
                        builder.headingTextSizeMultipliers(floatArrayOf(1.4f, 1.25f, 1.1f, 1f, 1f, 1f))
                        builder.headingBreakHeight(0)
                    }

                    // MD-02 (formatting fixture G01, 2026-10-26): a link is made only for a destination a tap may open — web,
                    // mail, phone, FlaK's own source marks, or one with no scheme. «javascript:», «data:», «file:», «content:»,
                    // «intent:» stay their text: a tap handed them to ACTION_VIEW (a file:// URI crashes the app on Android 7+).
                    override fun configureSpansFactory(builder: io.noties.markwon.MarkwonSpansFactory.Builder) {
                        val link = builder.getFactory(org.commonmark.node.Link::class.java) ?: return
                        builder.setFactory(org.commonmark.node.Link::class.java) { configuration, props ->
                            if (opensSafely(io.noties.markwon.core.CoreProps.LINK_DESTINATION.get(props).orEmpty())) link.getSpans(configuration, props) else null
                        }
                    }

                    override fun configureConfiguration(builder: MarkwonConfiguration.Builder) {
                        builder.linkResolver { view, link ->
                            @Suppress("UNCHECKED_CAST")
                            val handler = view.getTag(dev.flak.ai.R.id.markdown_link_handler) as? (String) -> Boolean
                            if (handler?.invoke(link) != true) LinkResolverDef().resolve(view, link)
                        }
                    }
                }
            )
            .build()

    /**
     * Markwon plugins (tables in particular) keep per-render visitor state, so one shared instance
     * must never parse two documents concurrently.
     */
    companion object {
        private val SCHEME = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*):")
        private val SAFE_SCHEMES = setOf("http", "https", "mailto", "tel", "flak-source")

        /** MD-02: a destination a tap may hand to the system. */
        internal fun opensSafely(destination: String): Boolean {
            val scheme = SCHEME.find(destination.trim())?.groupValues?.get(1)?.lowercase() ?: return true
            return scheme in SAFE_SCHEMES
        }
    }

    fun parse(markdown: String): Spanned {
        cache.get(markdown)?.let { return it }
        parsing.lock()
        try {
            return cache.get(markdown) ?: markwon.spanned(markdown).also { cache.put(markdown, it) }
        } finally {
            parsing.unlock()
        }
    }

    /**
     * For the main thread's first frame: parses only when no background parse holds Markwon, else
     * null (the caller parses off the main thread). The cache read and this used to share one lock
     * with every background parse, so the main thread waited behind each streamed token's re-parse.
     */
    fun parseNow(markdown: String): Spanned? {
        cache.get(markdown)?.let { return it }
        if (!parsing.tryLock()) return null
        try {
            return cache.get(markdown) ?: markwon.spanned(markdown).also { cache.put(markdown, it) }
        } finally {
            parsing.unlock()
        }
    }

    /** Already-rendered blocks (e.g. scrolled back into view) come back instantly at full height. LruCache is thread-safe. */
    fun cached(markdown: String): Spanned? = cache.get(markdown)

    /** A streamed prefix superseded by a longer text of the same block: it only pushed finished messages out of the cache. */
    fun forget(markdown: String) { cache.remove(markdown) }

    /**
     * The main chat's streamed tail is parsed up to 60 times a second (StreamReveal). It has its own Markwon:
     * on the shared one it held the lock that a block scrolled into view needs for its first frame. Never
     * cached: each prefix is shown once.
     */
    fun parseLive(markdown: String): Spanned {
        liveParsing.lock()
        try {
            return live.spanned(markdown)
        } finally {
            liveParsing.unlock()
        }
    }

    /** [parseLive] for the main thread's first frame: null while a background parse holds the live Markwon. */
    fun parseLiveNow(markdown: String): Spanned? {
        if (!liveParsing.tryLock()) return null
        try {
            return live.spanned(markdown)
        } finally {
            liveParsing.unlock()
        }
    }

    /**
     * The first frame of a block that has no parse yet (a block created while the reply streams, a long reply scrolled
     * back): its own Markwon, used on the main thread only, so a background parse never leaves the block empty. Empty, it
     * had no height until its parse came back: on Pixel 10 the blocks after a code block came back one by one and the
     * reply grew back from a screen shorter (4.2.0-rc.25).
     */
    fun parseFirstFrame(markdown: String): Spanned? {
        cached(markdown)?.let { return it }
        parseNow(markdown)?.let { return it }
        if (markdown.length > FIRST_FRAME_CHARS || !firstFrameParsing.tryLock()) return null
        try {
            return firstFrame.spanned(markdown).also { cache.put(markdown, it) }
        } finally {
            firstFrameParsing.unlock()
        }
    }

    private val firstFrame by lazy { build() }
    private val firstFrameParsing = java.util.concurrent.locks.ReentrantLock()

    private val live by lazy { build() }
    private val liveParsing = java.util.concurrent.locks.ReentrantLock()
    private val parsing = java.util.concurrent.locks.ReentrantLock()

    // Bound by source characters instead of item count: a few long streamed answers could
    // otherwise retain hundreds of full documents after the user had left the chat.
    private val cache = object : android.util.LruCache<String, Spanned>(1_000_000) {
        override fun sizeOf(key: String, value: Spanned): Int = key.length + value.length
    }
}

val LocalMarkdown = staticCompositionLocalOf<MarkdownRenderer?> { null }

@Composable
fun rememberMarkdownRenderer(): MarkdownRenderer {
    val context = LocalContext.current
    val dark = LocalDarkTheme.current
    val bodySize = ChatSurfaceTokens.proseStyle().fontSize
    val size = with(LocalDensity.current) { bodySize.toPx() }
    return remember(dark, size) { MarkdownRenderer(context, dark, size) }
}

sealed interface Segment {
    data class Prose(val text: String) : Segment

    data class Code(val language: String, val code: String, val closed: Boolean) : Segment

    data class Table(val headers: List<String>, val rows: List<List<String>>) : Segment
}

/** A fence and its language; what some models add after it («title="Main.kt"», «:src/app.ts», «{1,2}») is no part of the code (UIR-03). */
private val FENCE_LINE = Regex("^\\s*(```+|~~~+)\\s*([\\w#+.-]*)[^`~]*$")
private val RULE_LINE = Regex("^ {0,3}(?:\\*{3,}|-{3,}|_{3,})\\s*$")
private val LIST_LINE = Regex("^\\s*([-*+]|\\d{1,9}[.)])\\s")
private val TOP_HEADING = Regex("^ {0,3}#{1,6}(\\s.*)?$")

private val BULLET_LIST_PREFIX = Regex("^[-*+]\\s")
private val ORDERED_LIST_PREFIX = Regex("^\\d{1,9}[.)]\\s")

/** "bullet" or "number" for an unindented list item; indented (nested) items belong to their parent. */
private fun topListKind(line: String): String? = when {
    BULLET_LIST_PREFIX.containsMatchIn(line) -> "bullet"
    ORDERED_LIST_PREFIX.containsMatchIn(line) -> "number"
    else -> null
}
// GFM: one or more dashes per delimiter cell (`|-|-|`, `|:-|-:|`). Requiring three let such tables
// fall through to Markwon's own table inside the prose TextView, without the one table viewport.
private val TABLE_DELIMITER = Regex(":?-+:?")

/** A table cell's side padding: with the rule between columns, 12 dp keeps a date apart from the text beside it. */
private val TABLE_CELL_PADDING = 12.dp

/** Splits fenced code out of Markdown; an unterminated fence (while streaming) is still code. */
fun segments(text: String): List<Segment> {
    val out = mutableListOf<Segment>()
    val lines = text.split('\n')
    val prose = StringBuilder()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val fence = FENCE_LINE.find(line)
        if (fence != null) {
            if (prose.isNotEmpty()) {
                out += Segment.Prose(prose.toString().trimEnd('\n'))
                prose.clear()
            }
            val marker = fence.groupValues[1]
            val language = fence.groupValues[2]
            // CommonMark: a fence indented N spaces (inside a list item) removes up to N spaces of
            // indentation from each content line. Kept, it was copied with the code.
            val indent = line.takeWhile { it == ' ' }.length
            val code = mutableListOf<String>()
            i++
            var closed = false
            while (i < lines.size) {
                if (lines[i].trim().startsWith(marker) && lines[i].trim().trim(marker[0]).isBlank()) {
                    closed = true
                    break
                }
                code += lines[i].let { l -> l.drop(minOf(indent, l.takeWhile { it == ' ' }.length)) }
                i++
            }
            // Joining the original lines removes only the structural newline immediately before
            // the closing fence. Intentional blank lines and indentation remain byte-for-byte.
            // An open fence (streaming) ends on the line being typed: an empty one is no line of the code yet. Shown, the
            // block was a line taller until the fence closed and then a line shorter (Pixel 10, 4.2.0-rc.25).
            if (!closed && code.size > 1 && code.last().isEmpty()) code.removeAt(code.lastIndex)
            out += Segment.Code(language, code.joinToString("\n"), closed)
            i++
        } else {
            prose.append(line).append('\n')
            i++
        }
    }
    if (prose.isNotBlank()) out += Segment.Prose(prose.toString().trimEnd('\n'))
    return out
}

/**
 * Splits prose into independently renderable blocks: at blank lines, and also where Markdown
 * starts a new block without one — a heading line, a paragraph followed by a list, a switch
 * between bulleted and numbered lists, or the start of a quote. Inside one block Markwon separates such parts with a full
 * empty line, which made a heading sit farther from its own text than from the previous section.
 * Every gap between blocks now comes from [ChatSurfaceTokens]. Display-math blocks ($$ … $$) and
 * list items separated by blank lines stay intact enough to render identically.
 */
fun proseBlocks(text: String): List<String> {
    val blocks = mutableListOf<String>()
    val current = StringBuilder()
    var math = false
    // UIR-08 (audit 9.5.0): the block's last non-blank line and its last list kind are kept as lines come, not read again from the
    // whole block for each new line — a 400-line list took 160 000 regex matches on the main thread at every streamed update.
    var previousLine = ""
    var currentKind: String? = null
    fun flush() {
        if (current.isNotBlank()) blocks += current.toString().trimEnd('\n')
        current.clear()
        previousLine = ""
        currentKind = null
    }
    for (line in text.split('\n')) {
        val t = line.trim()
        // A bare "$$" opens or closes a block; UIR-11: only an odd count of "$$" on the line does — «$$v_0$$ — швидкість» is a whole
        // formula with words after it, and it glued the rest of the reply into one block.
        if (t.startsWith("$$") && Regex("\\$\\$").findAll(t).count() % 2 == 1) math = !math
        if (line.isBlank() && !math) {
            flush()
            continue
        }
        if (!math && current.isNotBlank()) {
            val previous = previousLine
            val heading = TOP_HEADING.matches(line)
            val listKind = topListKind(line)
            // A top-level item after a paragraph, or a bulleted list after a numbered one.
            val newList = listKind != null && listKind != currentKind
            // A quote that starts right after other text; lazy continuation lines stay in the quote.
            val newQuote = line.trimStart().startsWith('>') && !previous.trimStart().startsWith('>')
            if (heading || TOP_HEADING.matches(previous) || newList || newQuote) flush()
        }
        // A rule is a block of its own: the text right under it was drawn as part of the line, that is, not at all (UIR-01).
        // «---» right under a paragraph makes that paragraph a heading, as Markdown has it.
        if (!math && RULE_LINE.matches(line) && (current.isBlank() || !t.startsWith('-'))) {
            flush()
            blocks += line.trim()
            continue
        }
        current.append(line).append('\n')
        if (line.isNotBlank()) previousLine = line
        topListKind(line)?.let { currentKind = it }
    }
    flush()
    // Keep loose list items and their indented continuation paragraphs in one Markdown document.
    // Looking only at the previous *last* line splits a multiline item from the next item,
    // which resets ordered numbering and loses nested-list indentation while streaming.
    val merged = mutableListOf<String>()
    for (b in blocks) {
        val prev = merged.lastOrNull()
        val first = b.lineSequence().firstOrNull().orEmpty()
        val prevKind = prev?.lineSequence()?.mapNotNull(::topListKind)?.lastOrNull()
        val continuesList = prev?.lineSequence()?.any { LIST_LINE.containsMatchIn(it) } == true &&
            ((LIST_LINE.containsMatchIn(first) && (topListKind(first) == null || topListKind(first) == prevKind)) ||
                first.startsWith("  ") || first.startsWith("\t"))
        val continuesQuote = prev?.lineSequence()?.lastOrNull()?.trimStart()?.startsWith('>') == true &&
            first.trimStart().startsWith('>')
        if (continuesList || continuesQuote) merged[merged.lastIndex] = prev + "\n\n" + b
        else merged += b
    }
    return merged
}

/** Tables are semantic blocks with one shared horizontal viewport, not Markwon line decorations. */
internal fun proseAndTables(text: String): List<Segment> {
    val lines = text.split('\n')
    val result = mutableListOf<Segment>()
    val prose = mutableListOf<String>()
    fun flush() {
        if (prose.isNotEmpty()) result += Segment.Prose(prose.joinToString("\n"))
        prose.clear()
    }
    var i = 0
    while (i < lines.size) {
        val header = tableCells(lines[i])
        val delimiter = lines.getOrNull(i + 1)?.let(::tableCells)
        if (header != null && delimiter != null && header.size == delimiter.size &&
            delimiter.all { it.matches(TABLE_DELIMITER) }) {
            flush()
            i += 2
            val rows = mutableListOf<List<String>>()
            while (i < lines.size) {
                val row = tableCells(lines[i]) ?: break
                rows += List(header.size) { column -> row.getOrElse(column) { "" } }
                i++
            }
            result += Segment.Table(header, rows)
        } else {
            prose += lines[i]
            i++
        }
    }
    flush()
    return result
}

private val BR = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)

/** Split only pipes outside escaped text and inline backticks. */
private fun tableCells(line: String): List<String>? {
    val text = line.trim()
    if (!text.contains('|')) return null
    val cells = mutableListOf<String>()
    val cell = StringBuilder()
    var escaped = false
    var backticks = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i]
        when {
            // GFM: «\|» in a row is the pipe itself, inside code too (MD-07).
            // Outside code Markdown reads it so itself; inside code it would keep its backslash.
            escaped -> { if (ch == '|' && backticks > 0) cell.setLength(cell.length - 1); cell.append(ch); escaped = false }
            ch == '\\' -> { cell.append(ch); escaped = true }
            ch == '`' -> {
                val start = i
                while (i + 1 < text.length && text[i + 1] == '`') i++
                val count = i - start + 1
                backticks = if (backticks == count) 0 else if (backticks == 0) count else backticks
                repeat(count) { cell.append('`') }
            }
            ch == '|' && backticks == 0 -> { cells += cell.toString().trim(); cell.clear() }
            // «<br>» is how a model breaks a line in a cell (MD-07): a Markdown hard break, outside code.
            ch == '<' && backticks == 0 && BR.matchesAt(text, i) -> {
                cell.append("\\\n")
                i += BR.matchAt(text, i)!!.value.length - 1
            }
            else -> cell.append(ch)
        }
        i++
    }
    cells += cell.toString().trim()
    if (text.startsWith('|')) cells.removeAt(0)
    if (text.endsWith('|')) cells.removeAt(cells.lastIndex)
    return cells.takeIf { it.size >= 2 }
}

/** Marks inline numeric citations as links so a tap opens the source card. */
/** Compiled once: this ran on every recomposition of every prose block while a reply streamed. */
private val citationMarker = Regex("\\[(\\d{1,3})\\](?!\\()")

fun linkCitations(text: String, count: Int): String =
    if (count == 0) text
    else
        citationMarker.replace(text) { m ->
            val n = m.groupValues[1].toInt()
            if (n in 1..count) "[${m.value}](flak-source:$n)" else m.value
        }

private class StreamingBlocksCache {
    private var lastText: String = ""
    private var stableOffset: Int = 0
    private var stableBlocks: List<MessageBlock> = emptyList()

    fun blocks(text: String): List<MessageBlock> {
        if (lastText.isEmpty() || !text.startsWith(lastText)) clear()
        val cut = safeBoundary(text, stableOffset)
        if (cut > stableOffset) {
            val chunk = text.substring(stableOffset, cut)
            val added = MessageContent.parse(chunk, false).blocks
            val base = stableBlocks.size
            stableBlocks = stableBlocks + added.mapIndexed { i, b -> rekey(b, base + i) }
            stableOffset = cut
        }
        lastText = text
        if (stableOffset == 0) return MessageContent.parse(text, true).blocks
        val tail = MessageContent.parse(text.substring(stableOffset), true).blocks
        val base = stableBlocks.size
        return stableBlocks + tail.mapIndexed { i, b -> rekey(b, base + i) }
    }

    fun clear() {
        lastText = ""
        stableOffset = 0
        stableBlocks = emptyList()
    }

    private fun rekey(b: MessageBlock, index: Int): MessageBlock {
        val k = "block:$index"
        return when (b) {
            is MessageBlock.Prose -> b.copy(id = k)
            is MessageBlock.Code -> b.copy(id = k)
            is MessageBlock.Table -> b.copy(id = k)
        }
    }

    private fun safeBoundary(text: String, from: Int): Int {
        // Keep at least the trailing ~400 chars in the live tail so recent blocks/definitions stay flexible.
        val limit = text.length - 400
        if (limit <= from) return from
        var fence: String? = null
        var math = false
        var pos = from
        var lastSafe = from
        while (pos < limit) {
            val nl = text.indexOf('\n', pos)
            val end = if (nl < 0) text.length else nl
            val line = text.substring(pos, end)
            val trimmed = line.trim()
            val fenceMatch = FENCE_LINE.find(line)
            if (fence == null && fenceMatch != null) {
                fence = fenceMatch.groupValues[1]
            } else if (fence != null && trimmed.startsWith(fence) && trimmed.trim(fence[0]).isBlank()) {
                fence = null
            } else if (fence == null && trimmed.startsWith("$$") && !(trimmed.length > 4 && trimmed.endsWith("$$"))) {
                math = !math
            }
            if (nl < 0) break
            // Blank line between completed blocks outside fences/math.
            if (trimmed.isEmpty() && fence == null && !math && nl + 1 < limit) {
                val nextNl = text.indexOf('\n', nl + 1)
                val nextLine = text.substring(nl + 1, if (nextNl < 0) text.length else nextNl)
                val nextTrimmed = nextLine.trimStart()
                if (nextLine.isNotEmpty() &&
                    !nextLine.startsWith(' ') && !nextLine.startsWith('\t') &&
                    !nextTrimmed.startsWith('>') && !nextTrimmed.startsWith('|') &&
                    !nextTrimmed.startsWith("```") && !nextTrimmed.startsWith("~~~") &&
                    !nextTrimmed.startsWith("$$") && !nextTrimmed.startsWith('[') &&
                    !nextTrimmed.startsWith("---") && !nextTrimmed.startsWith("===") &&
                    !LIST_LINE.containsMatchIn(nextLine)
                ) {
                    lastSafe = nl + 1
                }
            }
            pos = nl + 1
        }
        return lastSafe
    }
}

@Composable
fun Markdown(
    text: String,
    modifier: Modifier = Modifier,
    citations: List<Citation> = emptyList(),
    streaming: Boolean = false,
    onCitation: (Int) -> Unit = {},
    selectionId: String? = null,
    smooth: Boolean = false,
) {
    // The same provider-neutral block model drives completed and streaming messages. Completed
    // blocks keep their IDs and cached spans while only the unfinished tail changes.
    val streamCache = remember { StreamingBlocksCache() }
    val parsed = remember(text, streaming, streamCache) {
        if (streaming) streamCache.blocks(text)
        else {
            streamCache.clear()
            MessageContent.parse(text, false).blocks
        }
    }
    // Main chat: the caret before the first text is block 0 itself, so the first words go into the same TextView.
    val parts = if (smooth && streaming && parsed.isEmpty()) listOf(MessageBlock.Prose("block:0", ProseKind.PARAGRAPH, "")) else parsed
    val composeProse = LocalComposeProse.current
    // With Compose text the whole reply is one selection (ChatGPT: DocumentSelection over the message).
    val body: @Composable () -> Unit = { Column(modifier) {
        parts.forEachIndexed { index, part ->
            val last = index == parts.lastIndex
            if (index > 0) {
                val previous = parts[index - 1]
                val startsSection = part is MessageBlock.Code || part is MessageBlock.Table ||
                    (part is MessageBlock.Prose && (part.kind == ProseKind.HEADING || part.kind == ProseKind.BLOCK_QUOTE))
                val afterMediaBlock = previous is MessageBlock.Code || previous is MessageBlock.Table
                Spacer(Modifier.height(if (startsSection || afterMediaBlock) ChatSurfaceTokens.documentSectionGap else ChatSurfaceTokens.documentBlockGap))
            }
            // Main chat (SmoothMarkdown): a block keeps its place-based identity when the next block starts
            // and when the reply ends. With the content ID a finished tail got a new TextView, which had no
            // text (and no height) until its parse came back, and the thread jumped.
            val id = if (smooth) "block:$index" else part.id
            key(id) {
                when (part) {
                    // A rule spans the reply: as a TextView span it was as wide as its text, a dot (formatting gallery).
                    is MessageBlock.Prose -> if (part.kind == ProseKind.HORIZONTAL_RULE)
                        androidx.compose.material3.HorizontalDivider(Modifier.fillMaxWidth().padding(vertical = ChatSurfaceTokens.ruleGap).testTag("markdown-rule"),
                            color = MaterialTheme.colorScheme.outlineVariant)
                    else if (composeProse && drawsWithCompose(part.markdown)) {
                        val live = smooth && streaming && last
                        ComposeProse(linkCitations(if (live) liveTail(part.markdown) else part.markdown, citations.size),
                            part.kind, onCitation, live = live)
                    }
                    else {
                        val live = smooth && streaming && last
                        MarkdownText(
                            linkCitations(if (live) liveTail(part.markdown) else part.markdown, citations.size),
                            onCitation,
                            selectionKey = selectionId?.let { "$it:$id" },
                            smooth = smooth,
                            live = live,
                        )
                    }
                    // UI-61: a ```cards block is drawn as cards; ```mermaid flowcharts as visual diagrams; any other language is code.
                    is MessageBlock.Code -> when {
                        part.language.equals("cards", ignoreCase = true) -> InfoCards(part.rawCode)
                        part.language.equals("mermaid", ignoreCase = true) -> MermaidDiagramCard(part.rawCode)
                        else -> CodeBlock(part.language, part.rawCode, part.closed)
                    }
                    is MessageBlock.Table -> MarkdownTable(part, onCitation, selectionId?.let { "$it:$id" })
                }
            }
        }
        // No caret at the end of a streaming reply (the user, 2026-10-18: «курсор блимає … можна його приховати?»; ChatGPT shows
        // none): the text itself is what moves, and before the first word the writing row says the reply is coming.
    } }
    if (composeProse) androidx.compose.foundation.text.selection.SelectionContainer { body() } else body()
}

/** Up to how many characters a block is parsed on the main thread for its first frame (a few ms on Pixel 10). */
internal const val FIRST_FRAME_CHARS = 6000

/** Where the main chat parses its text off the main thread; tests run it in place to see every frame. */
@androidx.annotation.VisibleForTesting
internal var smoothParseDispatcher: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.Default

/**
 * [smooth]: the main chat. The newest text is parsed whatever arrives meanwhile, and its result is shown (a
 * change used to cancel the parse in flight, so a long streamed block showed only when a parse finished
 * between two saves). [live]: the streamed tail, parsed on its own Markwon and never cached. A block that was
 * live breaks its lines greedily for as long as it is shown, so appended text never moves earlier words to
 * another line.
 */
@Composable
private fun MarkdownText(markdown: String, onCitation: (Int) -> Unit, modifier: Modifier = Modifier, selectionKey: String? = null, textSizeSp: Float? = null, bold: Boolean = false, smooth: Boolean = false, live: Boolean = false) {
    val renderer = LocalMarkdown.current ?: rememberMarkdownRenderer()
    val color = LocalContentColor.current
    val link = MaterialTheme.colorScheme.primary
    val bodyStyle = ChatSurfaceTokens.proseStyle()
    val sizeSp = textSizeSp ?: bodyStyle.fontSize.value
    val lineHeightSp = if (textSizeSp == null) bodyStyle.lineHeight.value else textSizeSp * 1.5f
    val letterSpacingEm = if (textSizeSp == null && bodyStyle.fontSize.value > 0f)
        bodyStyle.letterSpacing.value / bodyStyle.fontSize.value else 0f
    val density = LocalDensity.current
    val lineHeightPx = with(density) { lineHeightSp.sp.toPx().toInt() }
    val handler by rememberUpdatedState(onCitation)
    val selection = LocalChatSelectionState.current
    // Parse off the main thread; keep the last rendered text while the next one is prepared.
    // Cached or short text renders synchronously, so an item has its final height on its first frame
    // (no pop-in while scrolling); long uncached text is parsed off the main thread.
    var rendered by remember {
        mutableStateOf(renderer.cached(markdown) ?: if (live) renderer.parseLiveNow(markdown) ?: renderer.parseFirstFrame(markdown) else renderer.parseFirstFrame(markdown))
    }
    var renderedSource by remember { mutableStateOf<String?>(null) }
    if (smooth) {
        val source = rememberUpdatedState(markdown to live)
        LaunchedEffect(renderer) {
            // conflate: while one parse runs, only the newest text waits; every finished parse is shown.
            snapshotFlow { source.value }.conflate().collect { (text, transient) ->
                if (text == renderedSource) return@collect
                rendered = renderer.cached(text) ?: withContext(smoothParseDispatcher) { if (transient) renderer.parseLive(text) else renderer.parse(text) }
                renderedSource = text
            }
        }
    } else LaunchedEffect(markdown, renderer) {
        // The synchronous small-text path above only ever runs once, for this composable's first
        // frame (so a scrolled-back item has its final height immediately, no pop-in). Every later
        // change — every token during real streaming — must never re-parse on the main thread: a
        // growing string parsed from scratch on every ~50 ms tick is exactly what turns streaming
        // jerky, however short the text still is.
        rendered = renderer.cached(markdown) ?: withContext(Dispatchers.Default) { renderer.parse(markdown) }
        val previous = renderedSource
        renderedSource = markdown
        if (previous != null && previous != markdown && markdown.startsWith(previous)) renderer.forget(previous)
    }
    // The app runs inside a SharedTransitionLayout (image transitions), so the chat list is also measured in a lookahead
    // pass, and LazyListState takes its scroll bounds from that pass. New text set on the view asks Compose only for the
    // ordinary remeasure: the lookahead size of a streamed reply stayed at its height from the last recomposition while
    // the reply grew, the list saw no content past the screen and pulled every scroll back to the end (Pixel 10 rc.24
    // 23:03, «історія London»; 1 456 px seen by the list, 11 236 px drawn). The view's height is read as state here, so a
    // change remeasures this node in both passes.
    val viewHeight = remember { mutableIntStateOf(-1) }
    AndroidView(
        factory = { context ->
            ChatTextView(context).apply {
                onHeight = { viewHeight.intValue = it }
                setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
                lineHeight = lineHeightPx
                letterSpacing = letterSpacingEm
                includeFontPadding = false
                // UI-41: lines broken greedily, as ComposeProse breaks them — a view made again for a block (scrolled back) has its lines.
                breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_SIMPLE
                setTextIsSelectable(true)
                movementMethod = LinkMovementMethod.getInstance()
                if (selection != null && selectionKey != null) {
                    fun capture() {
                        selection.capture(selectionKey, Selection.getSelectionStart(text), Selection.getSelectionEnd(text))
                    }
                    addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(view: View) = Unit
                        override fun onViewDetachedFromWindow(view: View) = capture()
                    })
                    customSelectionActionModeCallback = object : ActionMode.Callback {
                        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                            selection.activate(selectionKey)
                            capture()
                            return true
                        }
                        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean { capture(); return false }
                        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean { capture(); return false }
                        override fun onDestroyActionMode(mode: ActionMode) { capture() }
                    }
                }
                setTag(
                    dev.flak.ai.R.id.markdown_link_handler,
                    { link: String ->
                        if (link.startsWith("flak-source:")) {
                            link.substringAfter(':').toIntOrNull()?.let { handler(it) }
                            true
                        } else false
                    },
                )
            }
        },
        update = { view ->
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
            view.lineHeight = lineHeightPx
            view.letterSpacing = letterSpacingEm
            view.setTypeface(android.graphics.Typeface.DEFAULT, if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            view.setTextColor(color.toArgb())
            view.setLinkTextColor(link.toArgb())
            rendered?.let { parsed ->
                if (view.getTag(dev.flak.ai.R.id.markdown_rendered) !== parsed) {
                    renderer.markwon.setParsedMarkdown(view, parsed)
                    view.setTag(dev.flak.ai.R.id.markdown_rendered, parsed)
                    if (selectionKey != null) selection?.range(selectionKey, view.text.length)?.let { range ->
                        (view.text as? Spannable)?.let { Selection.setSelection(it, range.first, range.last + 1) }
                    }
                }
            }
        },
        modifier = modifier.layout { measurable, constraints ->
            viewHeight.intValue
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        },
    )
}

@Composable
private fun MarkdownTable(table: MessageBlock.Table, onCitation: (Int) -> Unit, selectionKey: String?) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widths = remember(table, density.fontScale) {
        table.headers.indices.map { column ->
            val cells = listOf(table.headers[column]) + table.rows.map { it[column] }
            val maxPixels = cells.maxOf { cell ->
                measurer.measure(cell.replace(TABLE_MARKDOWN_STRIP, ""), style = TextStyle(fontSize = 14.sp), maxLines = 1).size.width
            }
            with(density) { maxPixels.toDp() + TABLE_CELL_PADDING * 2 }.coerceIn(88.dp, 240.dp)
        }
    }
    val divider = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    // MD-11 (Mark, 2026-10-26: «дати зливаються з текстом»): 16 dp between a source's «…20:01 UTC» and the date column's
    // «12.10», with nothing between them, read as one line. Columns have a rule between them, and the header row a tone of its own.
    val headerTone = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
    Box(Modifier.fillMaxWidth().clipToBounds().horizontalScroll(rememberScrollState()).testTag("markdown-table-viewport")) {
        Column(Modifier.width(widths.fold(0.dp) { total, width -> total + width }).testTag("markdown-table").drawBehind {
            var x = 0f
            widths.dropLast(1).forEach { width ->
                x += width.toPx()
                drawLine(divider, androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, size.height), strokeWidth = 1.dp.toPx())
            }
        }) {
            (listOf(table.headers) + table.rows).forEachIndexed { rowIndex, row ->
                Row(Modifier.fillMaxWidth().then(if (rowIndex == 0) Modifier.background(headerTone) else Modifier)) {
                    row.forEachIndexed { column, cell ->
                        Box(Modifier.width(widths[column]).padding(horizontal = TABLE_CELL_PADDING, vertical = 9.dp)) {
                            MarkdownText(cell, onCitation, modifier = Modifier.fillMaxWidth(), selectionKey = selectionKey?.let { "$it:$rowIndex:$column" },
                                textSizeSp = 14f, bold = rowIndex == 0)
                        }
                    }
                }
                if (rowIndex < table.rows.size) HorizontalDivider(color = divider)
            }
        }
    }
}

@Composable
fun CodeBlock(language: String, code: String, closed: Boolean = true) {
    val context = LocalContext.current
    val codeText = dev.flak.ai.ui.theme.LocalThemeCodeText.current
    val renderer = LocalMarkdown.current ?: rememberMarkdownRenderer()
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }
    val highlighted by
        produceState<Spanned?>(null, code, language, renderer, closed) {
            // UIR-07 (audit 9.5.0): while the block is still streaming it is parsed after a short pause, without the cache: each
            // prefix went into the shared cache and pushed out tables and formulas, and every update parsed the whole block again.
            value = if (closed) withContext(Dispatchers.Default) { renderer.parse("```$language\n$code\n```") }
            else { delay(250); withContext(Dispatchers.Default) { renderer.parseLive("```$language\n$code\n```") } }
        }
    val color = MaterialTheme.colorScheme.onSurface
    val visibleCode = remember(highlighted, code) { foregroundOnlyAnnotatedCode(highlighted, code) }
    val codeBackground = ChatSurfaceTokens.codeSurface()
    Surface(
        shape = RoundedCornerShape(ChatSurfaceTokens.codeRadius),
        color = codeBackground,
        modifier = Modifier.fillMaxWidth().testTag("code-block"),
    ) {
        Column {
            Row(Modifier.fillMaxWidth().height(ChatSurfaceTokens.codeHeaderHeight).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(language.ifBlank { "code" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                IconButton({
                    copyToClipboard(context, code, language)
                    copied = true
                }) {
                    Icon(if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy, stringResource(if (copied) R.string.chat_copied else R.string.chat_copy_code), Modifier.size(18.dp))
                }
            }
            Box(Modifier.fillMaxWidth().clipToBounds().horizontalScroll(rememberScrollState()).testTag("code-body-viewport")) {
                SelectionContainer {
                    Text(
                        visibleCode,
                        modifier = Modifier.padding(
                        start = ChatSurfaceTokens.codeBodyHorizontalPadding,
                        end = ChatSurfaceTokens.codeBodyHorizontalPadding,
                        top = ChatSurfaceTokens.codeBodyVerticalPadding,
                        bottom = ChatSurfaceTokens.codeBodyVerticalPadding,
                        ),
                        color = color,
                        fontFamily = FontFamily.Monospace,
                        fontSize = (codeText?.sizeSp ?: 14f).sp,
                        lineHeight = (codeText?.lineHeightSp ?: 20.5f).sp,
                        fontWeight = FontWeight(codeText?.weight ?: 400),
                        softWrap = false,
                        overflow = TextOverflow.Visible,
                    )
                }
            }
        }
    }
}

/** Keep syntax color/weight only; fenced-code block decoration must never paint behind tokens. */
internal fun foregroundOnlyCodeSpans(parsed: Spanned?, rawCode: String): SpannableString {
    val clean = SpannableString(rawCode)
    if (parsed == null || rawCode.isEmpty()) return clean
    val text = parsed.toString()
    var offset = text.indexOf(rawCode)
    var covered = rawCode.length
    if (offset < 0) {
        // A streamed block: the last highlight is of a shorter prefix. Its colours stay on the part they cover; with
        // none the whole block lost its colours on every new token and got them back with the next parse (flicker).
        offset = text.indexOf(rawCode.take(32))
        if (offset < 0) return clean
        covered = 0
        while (covered < rawCode.length && offset + covered < text.length && text[offset + covered] == rawCode[covered]) covered++
    }
    parsed.getSpans(offset, offset + covered, Any::class.java).forEach { span ->
        if (span !is ForegroundColorSpan && span !is StyleSpan) return@forEach
        val start = (parsed.getSpanStart(span) - offset).coerceIn(0, covered)
        val end = (parsed.getSpanEnd(span) - offset).coerceIn(start, covered)
        if (start < end) clean.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    return clean
}

/** Compose text receives only lexical foreground/style spans; no block or token background. */
internal fun foregroundOnlyAnnotatedCode(parsed: Spanned?, rawCode: String): AnnotatedString {
    val foreground = foregroundOnlyCodeSpans(parsed, rawCode)
    return AnnotatedString.Builder(rawCode).apply {
        foreground.getSpans(0, foreground.length, Any::class.java).forEach { span ->
            val start = foreground.getSpanStart(span)
            val end = foreground.getSpanEnd(span)
            if (start >= end) return@forEach
            val style = when (span) {
                is ForegroundColorSpan -> SpanStyle(color = Color(span.foregroundColor))
                is StyleSpan -> SpanStyle(
                    fontWeight = if (span.style and android.graphics.Typeface.BOLD != 0) FontWeight.Bold else null,
                    fontStyle = if (span.style and android.graphics.Typeface.ITALIC != 0) FontStyle.Italic else null,
                )
                else -> null
            }
            if (style != null) addStyle(style, start, end)
        }
    }.toAnnotatedString()
}

/**
 * A reply's text inside the chat list. A selectable TextView reports every touch as its own, and inside a Compose list a
 * move reported as handled is no scroll: a drag that began on a reply's text did not move the chat (Pixel 10 rc.22 21:52 —
 * the user's drag over a reply stayed put, and holding it turned into a text selection). The view still sees every move, so
 * its own long press is cancelled once the finger travels, but a move is reported as its own only while it is selecting
 * text; otherwise the list takes the drag. Taps on links, long-press selection and the selection handles stay the view's.
 */
internal class ChatTextView(context: android.content.Context) : TextView(context) {
    private var downX = 0f
    private var downY = 0f
    private var scrolling = false
    private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

    override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { downX = event.x; downY = event.y; scrolling = false }
            android.view.MotionEvent.ACTION_MOVE ->
                if (!scrolling && !hasSelection() && kotlin.math.abs(event.y - downY) > slop && kotlin.math.abs(event.y - downY) > kotlin.math.abs(event.x - downX)) {
                    scrolling = true
                    // The drag is the list's: no long press, no link tap at the end of it.
                    val cancel = android.view.MotionEvent.obtain(event).apply { action = android.view.MotionEvent.ACTION_CANCEL }
                    super.dispatchTouchEvent(cancel)
                    cancel.recycle()
                }
        }
        if (scrolling) return false
        val handled = super.dispatchTouchEvent(event)
        // Before the drag is decided, a move is not reported as handled unless text is being selected: a move the list
        // sees as consumed cancels its own drag detection for the whole gesture.
        return if (event.actionMasked == android.view.MotionEvent.ACTION_MOVE && !hasSelection()) false else handled
    }

    /** Told every measured height; [MarkdownText] turns a change into a remeasure of the Compose node in every pass. */
    var onHeight: ((Int) -> Unit)? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        onHeight?.invoke(measuredHeight)
    }
}
