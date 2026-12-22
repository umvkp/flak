package dev.flak.ai

import dev.flak.ai.domain.character.ConversationRhythm
import org.junit.Assert.*
import org.junit.Test

class ConversationRhythmTest {
    private val prompts = listOf("Як справи?", "А на роботі?", "Що ввечері?))")
    private val short = listOf("ок", "так", "поки не знаю")
    @Test fun aConversationCanPauseWithoutInterpretingBrevityAsAnger() {
        val cue = ConversationRhythm.cue(prompts, short)!!
        assertTrue(cue.contains("stand alone"))
        assertFalse(cue.contains(short.last()))
        assertTrue(ConversationRhythm.cue(prompts, short + "А ти?")!!.contains("question"))
    }

    @Test fun ordinaryRepliesQuotationsAndOneOffQuestionsAreLeftAlone() {
        assertNull(ConversationRhythm.cue(prompts.take(2), short))
        assertNull(ConversationRhythm.cue(prompts + "Я теж.", short))
        assertNull(ConversationRhythm.cue(prompts + "Вона сказала «Де ти?»", short))
        assertNull(ConversationRhythm.cue(prompts, short + ""))
    }

    @Test fun lengthMismatchRequiresAStreak() {
        val long = List(3) { "слово ".repeat(55) }
        assertTrue(ConversationRhythm.cue(long, short)!!.contains("brief"))
        assertNull(ConversationRhythm.cue(long, short + "Як це працює?"))
        assertNull(ConversationRhythm.cue(long + "гаразд", short))
    }

    @Test fun twoWallsOfTextTriggerBrevityOnCasualMessagesOnly() {
        val walls = List(2) { "абзац ".repeat(70) }
        assertTrue(ConversationRhythm.cue(walls, listOf("як ти там?"))!!.contains("brief"))
        assertNull(ConversationRhythm.cue(walls, listOf("розкажи детальніше про це")))
        assertNull(ConversationRhythm.cue(walls, listOf("explain how that works")))
        assertNull(ConversationRhythm.cue(listOf(walls.first(), "коротко"), listOf("ок")))
    }
}
