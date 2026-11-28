package dev.flak.ai

import android.text.Spanned
import android.text.style.URLSpan
import dev.flak.ai.ui.chat.MarkdownRenderer
import dev.flak.ai.ui.chat.MessageBlock
import dev.flak.ai.ui.chat.MessageContent
import dev.flak.ai.ui.chat.ProseKind
import dev.flak.ai.ui.chat.Segment
import dev.flak.ai.ui.chat.linkCitations
import dev.flak.ai.ui.chat.proseAndTables
import dev.flak.ai.ui.chat.segments
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Renderer cases the existing MessageContentTest/MarkdownTableTest/CodeBlockRenderingTest do not
 * cover: GFM delimiter rows with short dashes, fences inside list items, tables inside code,
 * streaming partial fences and tables, inline code, nested quotes and lists, links and citations,
 * and Unicode (RTL, ZWJ emoji, combining marks) through every stage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MarkdownGapsTest {
    private val renderer by lazy { MarkdownRenderer(RuntimeEnvironment.getApplication(), false, 42f) }

    private fun blocks(text: String, streaming: Boolean = false) = MessageContent.parse(text, streaming).blocks

    // --- Tables -------------------------------------------------------------------------------

    /**
     * GFM accepts one or more dashes per delimiter cell (`|-|-|`, `|:-|-:|`). Models write them;
     * FlaK required three, so such a table fell through to Markwon's own table inside the prose
     * TextView instead of the table block with its one horizontal viewport.
     */
    @Test fun shortDashDelimiterRowsAreStillOneTableBlock() {
        listOf("|-|-|", "| - | - |", "|:-|-:|", "| :-: | -- |", "--|--").forEach { delimiter ->
            val parts = proseAndTables("| Модель | Ціна |\n$delimiter\n| Alpha | 1 |")
            val table = parts.singleOrNull() as? Segment.Table
            assertNotNull("delimiter '$delimiter' → $parts", table)
            assertEquals(listOf("Модель", "Ціна"), table!!.headers)
            assertEquals(listOf(listOf("Alpha", "1")), table.rows)
        }
    }

    @Test fun aPipeInProseOrAListIsNotATable() {
        assertTrue(proseAndTables("a | b\nзвичайний текст").none { it is Segment.Table })
        assertTrue(proseAndTables("- a | b\n- c | d").none { it is Segment.Table })
        assertTrue("a thematic break under a pipe line is no delimiter row", proseAndTables("x | y\n---").none { it is Segment.Table })
    }

    @Test fun aTableInsideFencedCodeStaysRawCode() {
        val raw = "| a | b |\n|---|---|\n| 1 | 2 |"
        val parsed = blocks("```markdown\n$raw\n```")
        assertEquals(1, parsed.size)
        assertEquals(raw, (parsed.single() as MessageBlock.Code).rawCode)
    }

    @Test fun rowsWithMissingOrExtraCellsKeepTheHeaderWidth() {
        val table = proseAndTables("| a | b | c |\n|---|---|---|\n| 1 | 2 |\n| 1 | 2 | 3 | 4 |").single() as Segment.Table
        assertEquals(listOf(listOf("1", "2", ""), listOf("1", "2", "3")), table.rows)
    }

    // --- Fenced code --------------------------------------------------------------------------

    /**
     * CommonMark: a fence indented N spaces (in a list item) removes up to N spaces from each
     * content line. The list indentation was kept in the code, so «Копіювати код» copied it too.
     */
    @Test fun aFenceInsideAListItemCopiesTheCodeWithoutTheListIndentation() {
        val text = "1. Встановіть:\n   ```bash\n   npm install\n     --save flak\n   ```\n2. Запустіть."
        val code = segments(text).filterIsInstance<Segment.Code>().single()
        assertEquals("bash", code.language)
        assertEquals("npm install\n  --save flak", code.code)
        assertTrue(code.closed)
        // Less-indented content lines lose only what they have.
        assertEquals("a\nb", (segments("  ```\n a\nb\n  ```").single() as Segment.Code).code)
        // An unindented fence keeps every space (CodeBlockRenderingTest).
        assertEquals("    val x = 1", (segments("```kotlin\n    val x = 1\n```").single() as Segment.Code).code)
    }

    @Test fun longerAndTildeFencesCloseOnlyOnTheirOwnMarker() {
        val inner = "```kotlin\nval x = 1\n```"
        assertEquals(inner, (segments("````md\n$inner\n````").single() as Segment.Code).code)
        assertEquals("a ``` b\n```", (segments("~~~\na ``` b\n```\n~~~").single() as Segment.Code).code)
        val unclosed = segments("```\nonly code").single() as Segment.Code
        assertFalse(unclosed.closed)
        assertEquals("only code", unclosed.code)
    }

    // --- Streaming ----------------------------------------------------------------------------

    @Test fun partialFencesWhileStreamingNeverMoveTheBlocksBeforeThem() {
        val steps = listOf("Вступ.\n\n`", "Вступ.\n\n``", "Вступ.\n\n```", "Вступ.\n\n```py", "Вступ.\n\n```python\nprint(", "Вступ.\n\n```python\nprint(1)\n``")
        val parsed = steps.map { blocks(it, streaming = true) }
        val introIds = parsed.map { it.first().id }.toSet()
        assertEquals("the intro keeps one id while the fence forms: $introIds", 1, introIds.size)
        assertTrue(parsed.all { (it.first() as MessageBlock.Prose).markdown == "Вступ." })
        // Once the fence line is there, the tail is code (open) and its text is the raw code so far.
        val code = parsed.last().last() as MessageBlock.Code
        assertEquals("python", code.language)
        assertFalse(code.closed)
        // A closing fence being typed is no line of the code (Pixel 10, 4.2.0-rc.25: the block lost that line when the fence closed).
        assertEquals("print(1)", code.rawCode)
        val done = blocks("Вступ.\n\n```python\nprint(1)\n```\n\nКінець.")
        assertEquals("print(1)", (done[1] as MessageBlock.Code).rawCode)
        assertTrue((done[1] as MessageBlock.Code).closed)
        assertEquals(introIds.single(), done.first().id)
    }

    @Test fun aStreamingTableBecomesATableOnlyWithItsDelimiterRow() {
        val header = blocks("Порівняння:\n\n| Модель | Ціна |", streaming = true)
        assertTrue(header.none { it is MessageBlock.Table })
        val half = blocks("Порівняння:\n\n| Модель | Ціна |\n| --", streaming = true)
        assertTrue(half.none { it is MessageBlock.Table })
        val table = blocks("Порівняння:\n\n| Модель | Ціна |\n| --- | --- |\n| Alpha | 1", streaming = true)
        assertEquals(listOf(listOf("Alpha", "1")), (table.last() as MessageBlock.Table).rows)
        assertEquals(header.first().id, table.first().id)
    }

    // --- Inline code, quotes, lists -----------------------------------------------------------

    @Test fun inlineCodeKeepsItsTextLiterally() {
        val spanned = renderer.parse("Виклик `a*b*c` і ``x`y`` та `<b>`.")
        // Markwon pads inline code with no-break spaces; the code text itself is literal.
        assertEquals("Виклик a*b*c і x`y та <b>.", spanned.toString().replace("\u00a0", ""))
        val code = spanned.getSpans(0, spanned.length, io.noties.markwon.core.spans.CodeSpan::class.java)
        assertEquals(3, code.size)
        assertTrue("no emphasis inside inline code",
            spanned.getSpans(0, spanned.length, io.noties.markwon.core.spans.EmphasisSpan::class.java).isEmpty())
    }

    @Test fun nestedQuotesAndAQuotedListAreOneQuoteBlock() {
        val parsed = blocks("> Перший рівень\n>> Другий рівень\n> - пункт у цитаті\n> - ще один\n\nПісля.")
        assertEquals(2, parsed.size)
        assertEquals(ProseKind.BLOCK_QUOTE, (parsed[0] as MessageBlock.Prose).kind)
        val quote = renderer.parse((parsed[0] as MessageBlock.Prose).markdown)
        assertTrue(quote.getSpans(0, quote.length, io.noties.markwon.core.spans.BlockQuoteSpan::class.java).size >= 2)
        assertEquals(ProseKind.PARAGRAPH, (parsed[1] as MessageBlock.Prose).kind)
    }

    @Test fun threeLevelMixedListsStayOneBlockAndKeepTheirStartNumber() {
        val source = "3. Третій крок\n   - підпункт\n     1. глибоко\n     2. ще глибше\n   - другий підпункт\n4. Четвертий крок"
        val parsed = blocks(source)
        assertEquals(1, parsed.size)
        assertEquals(ProseKind.ORDERED_LIST, (parsed.single() as MessageBlock.Prose).kind)
        val spanned = renderer.parse(source)
        assertTrue(spanned.toString().contains("глибоко"))
        val ordered = spanned.getSpans(0, spanned.length, io.noties.markwon.core.spans.OrderedListItemSpan::class.java)
        assertEquals("3., 4., 1., 2. — four numbered items", 4, ordered.size)
    }

    // --- Links and citations ------------------------------------------------------------------

    @Test fun linksBecomeUrlSpansAndCitationsBecomeSourceLinksOnce() {
        val spanned = renderer.parse("Див. [документацію](https://example.com/a_b?x=1) і <https://flak.dev>.")
        val urls = spanned.getSpans(0, spanned.length, URLSpan::class.java).sortedBy { spanned.getSpanStart(it) }.map { it.url }
        assertEquals(listOf("https://example.com/a_b?x=1", "https://flak.dev"), urls)
        assertEquals("Див. документацію і https://flak.dev.", spanned.toString())

        assertEquals("Факт [[1]](flak-source:1), ще [3] і [2](https://x.y).", linkCitations("Факт [1], ще [3] і [2](https://x.y).", 2))
        assertEquals("no sources, nothing changes", "Факт [1].", linkCitations("Факт [1].", 0))
        val cited = renderer.parse(linkCitations("Факт [1].", 1))
        assertEquals(listOf("flak-source:1"), cited.getSpans(0, cited.length, URLSpan::class.java).map { it.url })
    }

    // --- Unicode ------------------------------------------------------------------------------

    @Test fun rtlEmojiAndCombiningMarksSurviveEveryStage() {
        val family = "👨‍👩‍👧"
        val flag = "🇺🇦"
        val skin = "👋🏽"
        val combining = "\u0438\u0306" // и + combining breve
        val rtl = "שלום עולם مرحبا بالعالم"
        val prose = "$rtl **$family** $flag $skin $combining"
        assertEquals("$rtl $family $flag $skin $combining", renderer.parse(prose).toString())

        val table = proseAndTables("| $rtl | $family |\n| --- | --- |\n| $flag | $combining |").single() as Segment.Table
        assertEquals(listOf(rtl, family), table.headers)
        assertEquals(listOf(listOf(flag, combining)), table.rows)

        val code = "val s = \"$rtl $family\" // $skin"
        assertEquals(code, (segments("```kotlin\n$code\n```").single() as Segment.Code).code)

        // Streaming cuts can land anywhere; an emoji split from its modifier never breaks the parse.
        val text = "Привіт $family $skin $rtl"
        for (cut in 1..text.length) {
            val parsed = blocks(text.substring(0, cut), streaming = true)
            assertEquals(text.substring(0, cut).trimEnd(), (parsed.single() as MessageBlock.Prose).markdown.trimEnd())
        }
    }

    @Suppress("unused") private fun Spanned.plain() = toString()
}
