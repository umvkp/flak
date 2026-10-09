package dev.flak.ai

import java.io.File
import org.junit.Assert.*
import org.junit.Test

/**
 * Source guard for the Pixel 10 crash after «Згенерувати ще раз» (3.0.0-rc.1, a279661): an effect
 * that calls `LazyListState.scrollToItem`/`animateScrollToItem` forces a remeasure at once and can
 * resume while the list is mid-layout («layout state is not idle before measure starts»). Effects in
 * the chat UI use `requestScrollToItem`; an effect declared inside `BoxWithConstraints` (created
 * during measure) never scrolls. Robolectric does not reproduce the race itself (RegenerateUiTest
 * passes on the old code too), so this guard is what keeps it from coming back.
 */
class ChatScrollEffectGuardTest {
    private val forcedScroll = Regex("""\.(scrollToItem|animateScrollToItem)\s*\(""")
    private val anyScroll = Regex("""\.(scrollToItem|animateScrollToItem|requestScrollToItem|scrollBy|animateScrollBy)\s*\(""")

    /** Comments and string literals blanked out (same length), so braces and calls in them never count. */
    private fun code(src: String): String {
        val out = StringBuilder(src)
        var i = 0
        while (i < src.length) {
            when {
                src.startsWith("//", i) -> { val end = src.indexOf('\n', i).let { if (it < 0) src.length else it }; for (k in i until end) out[k] = ' '; i = end }
                src.startsWith("/*", i) -> { val end = src.indexOf("*/", i + 2).let { if (it < 0) src.length else it + 2 }; for (k in i until end) if (out[k] != '\n') out[k] = ' '; i = end }
                src.startsWith("\"\"\"", i) -> { val end = src.indexOf("\"\"\"", i + 3).let { if (it < 0) src.length else it + 3 }; for (k in i until end) if (out[k] != '\n') out[k] = ' '; i = end }
                src[i] == '"' -> { var k = i + 1; while (k < src.length && src[k] != '"' && src[k] != '\n') { if (src[k] == '\\') k++; k++ }; for (j in i..minOf(k, src.length - 1)) out[j] = ' '; i = k + 1 }
                src[i] == '\'' && i + 2 < src.length -> { val end = if (src[i + 1] == '\\') src.indexOf('\'', i + 2) else i + 2; if (end > 0 && src[end] == '\'') { for (j in i..end) out[j] = ' '; i = end + 1 } else i++ }
                else -> i++
            }
        }
        return out.toString()
    }

    /** The `{ … }` block that starts at or after [from] (the trailing lambda of a call), as a range. */
    private fun block(code: String, from: Int): IntRange? {
        // Skip the call's own (…) argument list first.
        var i = from
        if (i < code.length && code[i] == '(') {
            var depth = 0
            while (i < code.length) {
                if (code[i] == '(') depth++ else if (code[i] == ')') { depth--; if (depth == 0) { i++; break } }
                i++
            }
        }
        while (i < code.length && code[i].isWhitespace()) i++
        if (i >= code.length || code[i] != '{') return null
        var depth = 0
        for (k in i until code.length) {
            if (code[k] == '{') depth++ else if (code[k] == '}') { depth--; if (depth == 0) return i..k }
        }
        return null
    }

    private fun blocksOf(code: String, call: String): List<IntRange> =
        Regex("""\b$call\s*(?=[({])""").findAll(code).mapNotNull { m -> block(code, m.range.last + 1) }.toList()

    private fun line(src: String, at: Int) = src.substring(0, at).count { it == '\n' } + 1

    /** Every violation in [src]: a forced scroll in an effect, or any scroll in an effect inside BoxWithConstraints. */
    fun violations(name: String, src: String): List<String> {
        val code = code(src)
        val effects = blocksOf(code, "LaunchedEffect")
        val out = mutableListOf<String>()
        effects.forEach { e ->
            forcedScroll.findAll(code.substring(e.first, e.last + 1)).forEach { m ->
                out += "$name:${line(src, e.first + m.range.first)} ${m.value} inside LaunchedEffect (use requestScrollToItem)"
            }
        }
        blocksOf(code, "BoxWithConstraints").forEach { box ->
            effects.filter { it.first > box.first && it.last < box.last }.forEach { e ->
                if (anyScroll.containsMatchIn(code.substring(e.first, e.last + 1)))
                    out += "$name:${line(src, e.first)} a scrolling LaunchedEffect inside BoxWithConstraints"
            }
        }
        return out
    }

    @Test
    fun chatUiEffectsNeverForceAScrollAndNeverScrollFromBoxWithConstraints() {
        val dir = File("src/main/java/dev/flak/ai/ui/chat")
        val files = dir.listFiles { f -> f.extension == "kt" }.orEmpty()
        assertTrue("chat UI sources found", files.any { it.name == "ChatScreen.kt" })
        val found = files.sortedBy { it.name }.flatMap { violations(it.name, it.readText()) }
        assertTrue(found.joinToString("\n"), found.isEmpty())
    }

    @Test
    fun theGuardCatchesTheShapeThatCrashedAndAcceptsTheFix() {
        val crashed = """
            LaunchedEffect(items.lastOrNull()?.key) {
                if (inserted && follow) list.scrollToItem(0, 0)
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                LaunchedEffect(follow, bottomInset) {
                    if (follow) list.requestScrollToItem(0, 0)
                }
                LazyColumn(state = list) { }
            }
        """.trimIndent()
        val found = violations("old", crashed)
        assertEquals(found.joinToString("\n"), 2, found.size)
        assertTrue(found[0].contains("scrollToItem"))
        assertTrue(found[1].contains("BoxWithConstraints"))

        val fixed = """
            LaunchedEffect(items.lastOrNull()?.key) {
                // scrollToItem( in a comment does not count
                if (inserted && follow) list.requestScrollToItem(0, 0)
            }
            IconButton(onClick = { scope.launch { list.scrollToItem(0, 0) } }) { }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                LazyColumn(state = list) { }
            }
        """.trimIndent()
        assertEquals(emptyList<String>(), violations("fixed", fixed))
    }
}
