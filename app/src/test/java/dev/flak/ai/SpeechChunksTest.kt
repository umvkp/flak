package dev.flak.ai

import dev.flak.ai.ui.chat.speechChunks
import org.junit.Assert.*
import org.junit.Test

/** CVM-05 (audit 9.5.0): a reply longer than the system voice takes goes in sentence-sized parts, nothing lost. */
class SpeechChunksTest {
    @Test fun aLongReplyIsSplitAfterSentencesWithinTheLimit() {
        val sentence = "Це одне речення про наш день, щоб текст був довгим. "
        val text = sentence.repeat(180).trim()
        val parts = speechChunks(text, 3900)
        assertTrue("several parts: ${parts.size}", parts.size >= 2)
        assertTrue(parts.all { it.length <= 3900 })
        assertTrue("cut after a sentence", parts.dropLast(1).all { it.endsWith(".") })
        assertEquals(text.replace(Regex("\\s+"), " "), parts.joinToString(" ").replace(Regex("\\s+"), " "))
        assertEquals(listOf("Коротко."), speechChunks("Коротко.", 3900))
    }
}
