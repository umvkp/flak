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

    /**
     * MD-05 (emulator, 2026-10-26, fixture A09): a reply is drawn block by block, so «[текст][мітка]» and the line
     * «[мітка]: адреса» two paragraphs below were in different blocks — the link and its definition both showed as raw text.
     */
    @Test fun aReferenceLinkFindsItsDefinitionInAnotherBlock() {
        val parsed = blocks(section("A09")).filterIsInstance<MessageBlock.Prose>()
        val shown = parsed.joinToString("\n") { render(it).toString() }
        assertFalse(shown, shown.contains("[commonmark-reference]"))
        assertFalse("the definition line is not shown", shown.contains("Довідник Markdown"))
        val link = parsed.map(::render).first { it.contains("Посилання через визначення") }
        assertEquals("no empty line after it", "Посилання через визначення", link.toString())
        assertEquals(listOf("https://spec.commonmark.org/0.31.2/"), link.getSpans(0, link.length, URLSpan::class.java).map { it.url })
        val code = blocks("`[a][b]`\n\n[b]: https://example.org").filterIsInstance<MessageBlock.Prose>().joinToString("\n") { render(it).toString() }
        assertTrue("code keeps its brackets", code.contains("[a][b]"))
        val fenced = blocks("Текст [a][b]\n\n```\n[b]: https://example.org\n```").filterIsInstance<MessageBlock.Prose>().map(::render).first()
        assertTrue("a definition inside code is code", fenced.getSpans(0, fenced.length, URLSpan::class.java).isEmpty())
        val item = blocks("- [пункт][r]\n- другий\n\n[r]: https://example.org").filterIsInstance<MessageBlock.Prose>().single()
        assertEquals("a list with a reference link is still a list", dev.flak.ai.ui.chat.ProseKind.UNORDERED_LIST, item.kind)
        val note = blocks("Текст[^1]\n\n[^1]: Примітка до тексту").filterIsInstance<MessageBlock.Prose>().joinToString("\n") { render(it).toString() }
        assertTrue("a footnote's note stays shown", note.contains("Примітка до тексту"))
    }

    /**
     * MD-06 (emulator, fixture B06): a bare address a model writes («https://…», «www.…», an e-mail) was plain text —
     * nothing to tap. It is a link, without the full stop after it; an address inside code stays code.
     */
    @Test fun aBareAddressIsALink() {
        val urls = blocks(section("B06")).filterIsInstance<MessageBlock.Prose>().map(::render)
            .flatMap { s -> s.getSpans(0, s.length, URLSpan::class.java).map { it.url } }
        assertTrue(urls.toString(), urls.containsAll(listOf("https://example.org/path?q=flak", "https://example.org/test", "mailto:qa@example.org")))
        assertTrue(urls.toString(), urls.any { it.endsWith("www.example.org") })
        val code = renderer.parse("Код: `https://example.org` і текст")
        assertTrue("an address in code is code", code.getSpans(0, code.length, URLSpan::class.java).isEmpty())
        val named = renderer.parse("[FlaK](https://flak.dev)")
        assertEquals("a named link keeps its one destination", listOf("https://flak.dev"), named.getSpans(0, named.length, URLSpan::class.java).map { it.url })
    }

    /** MD-09 (Pixel 10, 8.1.5, DeepSeek): «тут:\nhttps://uk.wikipedia.org/wiki/Головна_сторінка.» stayed text. */
    @Test fun aBareAddressWithACyrillicPathIsALink() {
        val s = renderer.parse("Головну сторінку Вікіпедії знайдете тут:\nhttps://uk.wikipedia.org/wiki/Головна_сторінка.")
        assertEquals(listOf("https://uk.wikipedia.org/wiki/Головна_сторінка"), s.getSpans(0, s.length, URLSpan::class.java).map { it.url })
    }

    /** MD-07 (emulator, fixture B04): «`x \| y`» in a table showed its backslash; «Рядок 1<br>Рядок 2» was «Рядок 1Рядок 2». */
    @Test fun aTableCellKeepsItsPipeAndItsLineBreak() {
        val table = blocks(section("B04")).filterIsInstance<MessageBlock.Table>().single()
        val row = { id: String -> table.rows.first { it[0] == id } }
        assertEquals("`x | y`", row("code-pipe")[1])
        assertEquals("x | y", renderer.parse(row("code-pipe")[1]).toString().trim())
        assertEquals("A | B", renderer.parse(row("pipe")[1]).toString())
        assertEquals("Рядок 1\nРядок 2", renderer.parse(row("multiline")[1]).toString().trim())
        val code = blocks("| a | b |\n| - | - |\n| `<br>` | x |").filterIsInstance<MessageBlock.Table>().single()
        assertEquals("a <br> inside code stays code", "`<br>`", code.rows[0][0])
    }

    /**
     * MD-08 (emulator, fixture E01/E02): «\(a^2 + b^2 = c^2\)» and «\[ \int_0^1 … \]», LaTeX's own delimiters that DeepSeek
     * and ChatGPT write, showed as raw text. They are math; an escaped bracket of plain words («\[не посилання\]») and code
     * stay as they are.
     */
    @Test fun latexDelimitersAreMath() {
        fun math(text: String) = blocks(text).filterIsInstance<MessageBlock.Prose>().map(::render)
            .sumOf { s -> s.getSpans(0, s.length, Any::class.java).count { it.javaClass.name.contains("JLatex") } }
        assertEquals(1, math("Інший delimiter: \\(a^2 + b^2 = c^2\\)."))
        assertEquals(1, math("\\[\n\\int_0^1 x^2\\,dx = \\frac{1}{3}\n\\]"))
        assertEquals(1, math("Текст\n\n\\[ \\frac{1}{3} \\]\n\nдалі"))
        assertEquals(2, math(section("E02")))
        assertEquals(0, math("\\[не посилання\\] і \\(дужки\\)"))
        assertEquals(0, math("Код: `\\(a^2\\)` і\n\n```\n\\[x^2\\]\n```"))
        assertTrue(rendered(section("A14")).contains("[не посилання]"))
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
