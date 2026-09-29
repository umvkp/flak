@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.chat

import android.content.Context
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.util.TypedValue
import android.widget.TextView
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.flak.ai.domain.Citation
import dev.flak.ai.ui.MarkdownGrammar
import dev.flak.ai.ui.components.copyToClipboard
import dev.flak.ai.ui.theme.LocalDarkTheme
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.LinkResolverDef
import io.noties.markwon.Markwon
import io.noties.markwon.MarkwonConfiguration
import io.noties.markwon.ext.latex.JLatexMathPlugin
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.inlineparser.MarkwonInlineParserPlugin
import io.noties.markwon.syntax.Prism4jThemeDarkula
import io.noties.markwon.syntax.Prism4jThemeDefault
import io.noties.markwon.syntax.SyntaxHighlightPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One Markwon per theme; building it per message would dominate list scrolling cost. */
class MarkdownRenderer(context: Context, dark: Boolean, textSizePx: Float) {
    val markwon: Markwon =
        Markwon.builder(context)
            .usePlugin(TablePlugin.create(context))
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(MarkwonInlineParserPlugin.create())
            .usePlugin(JLatexMathPlugin.create(textSizePx) { b -> b.inlinesEnabled(true) })
            .usePlugin(SyntaxHighlightPlugin.create(MarkdownGrammar.create(), if (dark) Prism4jThemeDarkula.create() else Prism4jThemeDefault.create()))
            .usePlugin(
                object : AbstractMarkwonPlugin() {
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
    fun parse(markdown: String): Spanned =
        synchronized(this) { cache.get(markdown) ?: markwon.toMarkdown(markdown).also { cache.put(markdown, it) } }

    /** Already-rendered blocks (e.g. scrolled back into view) come back instantly at full height. */
    fun cached(markdown: String): Spanned? = synchronized(this) { cache.get(markdown) }

    private val cache = android.util.LruCache<String, Spanned>(400)
}

val LocalMarkdown = staticCompositionLocalOf<MarkdownRenderer?> { null }

@Composable
fun rememberMarkdownRenderer(): MarkdownRenderer {
    val context = LocalContext.current
    val dark = LocalDarkTheme.current
    val size = with(LocalDensity.current) { 16.sp.toPx() }
    return remember(dark, size) { MarkdownRenderer(context, dark, size) }
}

sealed interface Segment {
    data class Prose(val text: String) : Segment

    data class Code(val language: String, val code: String, val closed: Boolean) : Segment
}

/** Splits fenced code out of Markdown; an unterminated fence (while streaming) is still code. */
fun segments(text: String): List<Segment> {
    val out = mutableListOf<Segment>()
    val lines = text.split('\n')
    val prose = StringBuilder()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val fence = Regex("^\\s*(```+|~~~+)\\s*([\\w#+.-]*)\\s*$").find(line)
        if (fence != null) {
            if (prose.isNotEmpty()) {
                out += Segment.Prose(prose.toString().trimEnd('\n'))
                prose.clear()
            }
            val marker = fence.groupValues[1]
            val language = fence.groupValues[2]
            val code = StringBuilder()
            i++
            var closed = false
            while (i < lines.size) {
                if (lines[i].trim().startsWith(marker) && lines[i].trim().trim(marker[0]).isBlank()) {
                    closed = true
                    break
                }
                code.append(lines[i]).append('\n')
                i++
            }
            out += Segment.Code(language, code.toString().trimEnd('\n'), closed)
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
 * Splits prose at blank lines into independently renderable blocks. Display-math blocks ($$ … $$)
 * and list items separated by blank lines stay intact enough to render identically.
 */
fun proseBlocks(text: String): List<String> {
    val blocks = mutableListOf<String>()
    val current = StringBuilder()
    var math = false
    for (line in text.split('\n')) {
        val t = line.trim()
        // "$$ x $$" on one line is self-contained; a bare "$$" opens or closes a block.
        if (t.startsWith("$$") && !(t.length > 4 && t.endsWith("$$"))) math = !math
        if (line.isBlank() && !math) {
            if (current.isNotBlank()) blocks += current.toString().trimEnd('\n')
            current.clear()
        } else current.append(line).append('\n')
    }
    if (current.isNotBlank()) blocks += current.toString().trimEnd('\n')
    // A list continuing after a blank line must stay with its list so numbering and nesting hold.
    val merged = mutableListOf<String>()
    val listLine = Regex("^\\s*([-*+]|\\d{1,9}[.)])\\s")
    for (b in blocks) {
        val prev = merged.lastOrNull()
        if (prev != null && listLine.containsMatchIn(prev.lineSequence().last()) && (listLine.containsMatchIn(b) || b.startsWith("  ") || b.startsWith("\t"))) merged[merged.lastIndex] = prev + "\n\n" + b
        else merged += b
    }
    return merged
}

/** Marks inline numeric citations as links so a tap opens the source card. */
fun linkCitations(text: String, count: Int): String =
    if (count == 0) text
    else
        Regex("\\[(\\d{1,3})\\](?!\\()").replace(text) { m ->
            val n = m.groupValues[1].toInt()
            if (n in 1..count) "[${m.value}](flak-source:$n)" else m.value
        }

@Composable
fun Markdown(
    text: String,
    modifier: Modifier = Modifier,
    citations: List<Citation> = emptyList(),
    streaming: Boolean = false,
    onCitation: (Int) -> Unit = {},
) {
    // Prose is split into paragraph blocks so that while streaming only the last block changes and
    // is re-parsed; finished blocks keep their already rendered spans.
    val parts = remember(text) { segments(text).flatMap { s -> if (s is Segment.Prose) proseBlocks(s.text).map { Segment.Prose(it) } else listOf(s) } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        parts.forEachIndexed { index, part ->
            val last = index == parts.lastIndex
            when (part) {
                is Segment.Prose ->
                    MarkdownText(
                        linkCitations(part.text, citations.size) + if (streaming && last) " ▍" else "",
                        onCitation,
                    )
                is Segment.Code -> CodeBlock(part.language, part.code)
            }
        }
        if (parts.isEmpty() && streaming) MarkdownText("▍", onCitation)
    }
}

@Composable
private fun MarkdownText(markdown: String, onCitation: (Int) -> Unit) {
    val renderer = LocalMarkdown.current ?: rememberMarkdownRenderer()
    val color = LocalContentColor.current
    val link = MaterialTheme.colorScheme.primary
    val handler by rememberUpdatedState(onCitation)
    // Parse off the main thread; keep the last rendered text while the next one is prepared.
    // Cached or short text renders synchronously, so an item has its final height on its first frame
    // (no pop-in while scrolling); long uncached text is parsed off the main thread.
    var rendered by remember { mutableStateOf(renderer.cached(markdown) ?: if (markdown.length < 1500) renderer.parse(markdown) else null) }
    LaunchedEffect(markdown, renderer) {
        // The synchronous small-text path above only ever runs once, for this composable's first
        // frame (so a scrolled-back item has its final height immediately, no pop-in). Every later
        // change — every token during real streaming — must never re-parse on the main thread: a
        // growing string parsed from scratch on every ~50 ms tick is exactly what turns streaming
        // jerky, however short the text still is.
        rendered = renderer.cached(markdown) ?: withContext(Dispatchers.Default) { renderer.parse(markdown) }
    }
    AndroidView(
        factory = { context ->
            TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setLineSpacing(0f, 1.3f)
                setTextIsSelectable(true)
                movementMethod = LinkMovementMethod.getInstance()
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
            view.setTextColor(color.toArgb())
            view.setLinkTextColor(link.toArgb())
            rendered?.let { renderer.markwon.setParsedMarkdown(view, it) }
        },
        modifier = Modifier,
    )
}

@Composable
fun CodeBlock(language: String, code: String) {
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
        produceState<Spanned?>(null, code, language, renderer) {
            value = withContext(Dispatchers.Default) { renderer.parse("```$language\n$code\n```") }
        }
    val color = MaterialTheme.colorScheme.onSurface
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact), color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(language.ifBlank { "code" }, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                IconButton({
                    copyToClipboard(context, code, language)
                    copied = true
                }) {
                    Icon(if (copied) Icons.Default.Check else Icons.Default.ContentCopy, if (copied) "Скопійовано" else "Копіювати код", Modifier.size(18.dp))
                }
            }
            Box(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 14.dp)) {
                AndroidView(
                    factory = {
                        TextView(it).apply {
                            typeface = android.graphics.Typeface.MONOSPACE
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, codeText?.sizeSp ?: 13.5f)
                            setTextIsSelectable(true)
                            setHorizontallyScrolling(true)
                        }
                    },
                    update = { view ->
                        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, codeText?.sizeSp ?: 13.5f)
                        if (codeText != null) {
                            view.typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, codeText.weight, false)
                            val desired = codeText.lineHeightSp * view.resources.displayMetrics.scaledDensity
                            view.setLineSpacing((desired - view.paint.fontSpacing).coerceAtLeast(0f), 1f)
                        } else {
                            view.typeface = android.graphics.Typeface.MONOSPACE
                            view.setLineSpacing(0f, 1f)
                        }
                        view.setTextColor(color.toArgb())
                        val spans = highlighted
                        if (spans != null) {
                            renderer.markwon.setParsedMarkdown(view, spans)
                            view.setBackgroundColor(Color.Transparent.toArgb())
                        } else view.text = code
                    },
                )
            }
        }
    }
}
