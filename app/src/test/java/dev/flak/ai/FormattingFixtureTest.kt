package dev.flak.ai

import android.text.Spanned
import android.text.style.StrikethroughSpan
import android.text.style.URLSpan
import dev.flak.ai.ui.chat.MarkdownRenderer
import dev.flak.ai.ui.chat.MessageBlock
import dev.flak.ai.ui.chat.MessageContent
import dev.flak.ai.ui.chat.ProseKind
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * MD-01 (the user's formatting fixture, 2026-10-26, `docs/FORMATTING_AUDIT_2026-10-26.md`): the whole document, as one reply
 * and as it streams, goes through FlaK's block parser and Markwon without a crash, losing no text and running nothing. Each
 * case below is one row of the capability matrix: what FlaK draws natively, what as an extension, what stays readable text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FormattingFixtureTest {
    private val fixture by lazy { javaClass.classLoader!!.getResource("fixtures/formatting/FlaK_Markdown_Formatting_Test_Fixture.md")!!.readText() }
    private val renderer by lazy { MarkdownRenderer(RuntimeEnvironment.getApplication(), false, 42f) }

    private fun section(id: String): String {
        val start = fixture.indexOf("### $id.")
        require(start >= 0) { id }
        val end = Regex("\\n### [A-H]\\d\\d\\.|\\n## [A-H]\\. ").find(fixture, start + 4)?.range?.first ?: fixture.length
        return fixture.substring(start, end)
    }

    private fun blocks(text: String, streaming: Boolean = false) = MessageContent.parse(text, streaming).blocks
    private fun render(b: MessageBlock.Prose): Spanned = renderer.parse(b.markdown)
    private fun rendered(text: String) = blocks(text).filterIsInstance<MessageBlock.Prose>().joinToString("\n") { render(it).toString() }

    @Test fun theWholeFixtureRendersAndEveryCodeBlockKeepsItsRawText() {
        val parsed = blocks(fixture)
        assertTrue(parsed.size > 100)
        parsed.filterIsInstance<MessageBlock.Prose>().forEach { render(it) }
        // Raw-code copy: what is inside a fence is the block's text, byte for byte.
        val kotlin = section("C04")
        val code = parsed.filterIsInstance<MessageBlock.Code>().first { it.language == "kotlin" }
        assertTrue(kotlin.contains(code.rawCode))
        assertTrue("languages are read from the fence", parsed.filterIsInstance<MessageBlock.Code>().map { it.language }.containsAll(
            listOf("python", "javascript", "kotlin", "java", "swift", "c", "cpp", "rust", "go", "bash", "sql", "json", "yaml", "xml")))
    }

    @Test fun everyPrefixOfTheFixtureStreamsWithoutACrash() {
        var at = 0
        while (at < fixture.length) {
            at = minOf(fixture.length, at + 97)
            blocks(fixture.substring(0, at), streaming = true).filterIsInstance<MessageBlock.Prose>().lastOrNull()?.let { render(it) }
        }
    }

    @Test fun nativeCommonMark() {
        val headings = blocks(section("A01")).filterIsInstance<MessageBlock.Prose>().filter { it.kind == ProseKind.HEADING }
        assertEquals("six ATX levels", 6, headings.count { it.markdown.trimStart().startsWith("#") && !it.markdown.contains("A01") })
        val emphasis = rendered(section("A04"))
        assertFalse("no raw ** left", emphasis.contains("**"))
        val lists = blocks(section("A05")).filterIsInstance<MessageBlock.Prose>().map { it.kind }
        assertTrue(ProseKind.ORDERED_LIST in lists && ProseKind.UNORDERED_LIST in lists)
        assertTrue(blocks(section("A07")).filterIsInstance<MessageBlock.Prose>().any { it.kind == ProseKind.BLOCK_QUOTE })
        val links = blocks(section("A09")).filterIsInstance<MessageBlock.Prose>().flatMap { render(it).let { s -> s.getSpans(0, s.length, URLSpan::class.java).map { u -> u.url } } }
        assertTrue(links.toString(), links.any { it.startsWith("https://") })
        val unicode = section("A15")
        val shown = rendered(unicode)
        listOf("Їжак", "ґ", "🦔").forEach { if (unicode.contains(it)) assertTrue(it, shown.contains(it)) }
    }

    @Test fun gfmExtensions() {
        val strike = blocks(section("B01")).filterIsInstance<MessageBlock.Prose>().map(::render)
        assertTrue(strike.any { it.getSpans(0, it.length, StrikethroughSpan::class.java).isNotEmpty() })
        assertTrue(blocks(section("B02")).filterIsInstance<MessageBlock.Prose>().any { it.kind == ProseKind.CHECKLIST })
        val table = blocks(section("B03")).filterIsInstance<MessageBlock.Table>().single()
        assertTrue("an empty cell stays a cell", table.rows.any { row -> row.any { it.isBlank() } } || table.rows.all { it.size == table.headers.size })
        val pipes = blocks(section("B04")).filterIsInstance<MessageBlock.Table>().single()
        assertTrue("an escaped pipe is text in its cell", pipes.rows.flatten().any { it.contains("|") })
        assertTrue(blocks(section("B05")).filterIsInstance<MessageBlock.Table>().single().headers.size >= 6)
    }

    @Test fun rawHtmlAndDangerousUrlsAreInert() {
        val html = renderer.parse(section("A16")).toString()
        assertFalse("a script never reaches the view as markup to run", html.contains("<script"))
        // G01 is a fenced sample: it stays code, every character copyable.
        val g01 = blocks(section("G01")).filterIsInstance<MessageBlock.Code>().single()
        assertTrue(g01.rawCode.contains("javascript:alert"))
        // Submitted as raw input, no link with a script, data or file scheme is made.
        val raw = renderer.parse(g01.rawCode)
        val urls = raw.getSpans(0, raw.length, URLSpan::class.java).map { it.url.lowercase() }
        assertTrue(urls.toString(), urls.isEmpty())
        assertTrue("the text of such a link stays", raw.toString().contains("Небезпечна схема"))
        listOf("https://example.org", "http://x", "mailto:a@b.c", "tel:+380", "flak-source:2", "#anchor", "docs/a.md").forEach { assertTrue(it, MarkdownRenderer.opensSafely(it)) }
        listOf("javascript:alert(1)", " JavaScript:x", "data:text/html,x", "file:///sdcard/x", "content://x", "intent://x#Intent;end", "vbscript:x").forEach { assertFalse(it, MarkdownRenderer.opensSafely(it)) }
        val web = renderer.parse("[FlaK](https://example.org) і [джерело](flak-source:1)")
        assertEquals(setOf("https://example.org", "flak-source:1"), web.getSpans(0, web.length, URLSpan::class.java).map { it.url }.toSet())
    }

    @Test fun brokenInputStaysLocal() {
        // G03/G04 submitted on their own, each line separately and together.
        val unclosed = blocks("Текст перед кодом.\n```python\nprint(\"Часткова відповідь\")")
        assertEquals("print(\"Часткова відповідь\")", (unclosed.last() as MessageBlock.Code).rawCode)
        assertFalse((unclosed.last() as MessageBlock.Code).closed)
        listOf("**Незавершене виділення", "[Назва](https://example.org", "$$ \\frac{1}{", "**Незавершене виділення\n[Назва](https://example.org\n$$ \\frac{1}{")
            .forEach { input -> blocks(input).filterIsInstance<MessageBlock.Prose>().forEach { assertTrue(render(it).toString().isNotBlank()) } }
        val mermaid = blocks("```mermaid\nflowchart LR\n    A -->\n```").single() as MessageBlock.Code
        assertEquals("without Mermaid it is a code block with its source", "mermaid", mermaid.language)
        val json = blocks(section("G02")).filterIsInstance<MessageBlock.Code>()
        assertEquals(listOf("json", "xml"), json.map { it.language })
    }

    @Test fun mathIsDrawnNotLeftAsDollars() {
        // ext-latex: $$…$$ blocks and inline $$…$$ become images; currency like «$5» stays text.
        val math = blocks(section("E02")).filterIsInstance<MessageBlock.Prose>().map(::render)
        assertTrue(math.any { s -> s.getSpans(0, s.length, Any::class.java).any { it.javaClass.name.contains("latex", ignoreCase = true) } })
    }

    /** MD-03: a price before inline math is no lost text. */
    @Test fun aDollarThatOpensNoMathStaysText() {
        assertEquals("Ціна \$5 і \$10.", renderer.parse("Ціна \$5 і \$10.").toString())
        val mixed = renderer.parse("Ціна \$5 і \$\$y\$\$ після")
        assertTrue(mixed.toString(), mixed.toString().startsWith("Ціна \$5 і "))
        assertTrue(mixed.toString().endsWith(" після"))
        assertEquals(1, mixed.getSpans(0, mixed.length, Any::class.java).count { it.javaClass.name.contains("Latex") })
        val two = renderer.parse("a \$\$x\$\$ b \$\$z\$\$ c")
        assertEquals(2, two.getSpans(0, two.length, Any::class.java).count { it.javaClass.name.contains("Latex") })
        assertEquals("an empty pair is text", "\$\$\$\$ x", renderer.parse("\$\$\$\$ x").toString())
        assertEquals("echo \$HOME", renderer.parse("echo \$HOME").toString())
    }

    /** MD-04: a footnote's mark and note stay text; code keeps its characters. */
    @Test fun aFootnoteKeepsItsNote() {
        val s = renderer.parse("Текст[^1]\n\n[^1]: Примітка до тексту").toString()
        assertTrue(s, s.contains("[^1]") && s.contains("Примітка до тексту"))
        assertEquals("`a[^1]`", dev.flak.ai.ui.chat.footnotesAsText("`a[^1]`"))
        assertEquals("[посилання][ref]\n\n[ref]: https://example.org", dev.flak.ai.ui.chat.footnotesAsText("[посилання][ref]\n\n[ref]: https://example.org"))
        val ref = renderer.parse("[посилання][ref]\n\n[ref]: https://example.org")
        assertEquals("a reference link still works", listOf("https://example.org"), ref.getSpans(0, ref.length, URLSpan::class.java).map { it.url })
        val e06 = section("E06")
        blocks(e06).filterIsInstance<MessageBlock.Prose>().forEach { render(it) }
    }
}
