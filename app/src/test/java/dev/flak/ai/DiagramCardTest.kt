package dev.flak.ai

import dev.flak.ai.ui.chat.parseMermaidFlowchart
import org.junit.Assert.*
import org.junit.Test

class DiagramCardTest {
    @Test fun parsesFlowchartIntoLayersAndBidirectionalEdges() {
        val raw = """
            flowchart TD
                Web["FlaK Web\nReact + TypeScript"] <--> DB["IndexedDB\nІсторія, персонажі"]
                Web <--> API["LLM API\nOpenRouter, Gemini, Claude"]
                DB --> Backend["FlaK Backend\nAPI Gateway · Sync"]
                API --> Backend
        """.trimIndent()
        val parsed = parseMermaidFlowchart(raw)!!
        assertEquals(3, parsed.layers.size)
        assertEquals(listOf("Web"), parsed.layers[0].map { it.id })
        assertEquals("FlaK Web", parsed.layers[0][0].title)
        assertEquals("React + TypeScript", parsed.layers[0][0].subtitle)
        assertEquals(listOf("DB", "API"), parsed.layers[1].map { it.id })
        assertEquals(listOf("Backend"), parsed.layers[2].map { it.id })
        assertTrue(parsed.edges.any { it.from == "Web" && it.to == "DB" && it.bidirectional })
    }

    @Test fun unsupportedDiagramReturnsNullForCodeBlockFallback() {
        assertNull(parseMermaidFlowchart("sequenceDiagram\nA->>B: Hi"))
        assertNull(parseMermaidFlowchart("flowchart TD\nA"))
    }

    /** UIR-04 (audit 9.5.0): lines with a labelled arrow or a chain were skipped, and the diagram was drawn without those branches. */
    @Test fun labelledArrowsAndChainsKeepEveryBranch() {
        val parsed = parseMermaidFlowchart("flowchart TD\nA[Запит] --> B{Є фото?}\nB -->|Так| C[Показати]\nB -- Ні --> D[Відповісти] --> E[Кінець]\nC ==> E")!!
        assertEquals(listOf("A>B:", "B>C:Так", "B>D:Ні", "D>E:", "C>E:"), parsed.edges.map { "${it.from}>${it.to}:${it.label}" })
        assertEquals(setOf("A", "B", "C", "D", "E"), parsed.layers.flatten().map { it.id }.toSet())
    }

    @Test fun aDiagramWithALineThatCannotBeReadIsShownAsItsCode() {
        assertNull(parseMermaidFlowchart("flowchart TD\nA --> B\nB --> C & D"))
    }
}
