package dev.flak.ai

import dev.flak.ai.ui.chat.Segment
import dev.flak.ai.ui.chat.proseAndTables
import org.junit.Assert.*
import org.junit.Test

class MarkdownTableTest {
    @Test fun gfmTableIsOneSemanticBlockBetweenParagraphs() {
        val parts = proseAndTables("Перед таблицею.\n\n| Модель | Провайдер |\n| --- | :---: |\n| GPT | OpenAI |\n| Claude | Anthropic |\n\nПісля таблиці.")
        assertEquals(3, parts.size)
        val table = parts[1] as Segment.Table
        assertEquals(listOf("Модель", "Провайдер"), table.headers)
        assertEquals(listOf(listOf("GPT", "OpenAI"), listOf("Claude", "Anthropic")), table.rows)
        assertTrue(parts.first() is Segment.Prose)
        assertTrue(parts.last() is Segment.Prose)
    }

    @Test fun escapedPipeAndInlineCodeDoNotCreateExtraColumns() {
        val table = proseAndTables("| Name | Value |\n| --- | --- |\n| `a|b` | one\\|two |").single() as Segment.Table
        assertEquals(2, table.headers.size)
        assertEquals(listOf("`a|b`", "one\\|two"), table.rows.single())
    }
}
