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
}
