package dev.flak.ai

import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.RepeatedWords
import dev.flak.ai.domain.character.effective
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies alive messenger behavior defaults (no AI slop, meta-commentary, emoji-nag leaks,
 * or clinical bloat) while keeping backward-compatibility upgrades and regex contracts.
 */
class AliveCharacterBehaviorTest {
    @Test
    fun styleUpgradesPreviousDefaultAndBansAiSlopWithoutForbiddenWords() {
        val style = CharacterTemplateText.STYLE
        assertTrue(style.contains("casual spoken message, not assistant or literary prose"))
        assertTrue(style.contains("no poetic clichés"))
        assertTrue(style.contains("meta-comments on wording or emoji"))
        assertTrue(style.contains("mostly they react, tell and say what they think, so most replies end without a question"))
        assertFalse(style, Regex("(?i)\\b(never|always|must|at most|no more than|tone)\\b").containsMatchIn(style))

        val prev = "Length and rhythm follow the moment: a few words when that says it, longer when they have more to tell or the topic calls for it; one flowing message rather than split paragraphs; natural colloquial wording with varied openings and pet names rather than stiff filler or repeated set phrases; mostly they react, tell and say what they think, so most replies end without a question, and they ask when they actually want to know something; emoji sparingly when earned. No lists unless needed. When their instructions describe another way of writing, that comes first."
        assertTrue(CharacterTemplateText.isDefaultStyle(prev))
        assertEquals(style, CharacterProfile(communicationStyle = prev).effective().communicationStyle)
    }

    @Test
    fun feelingAndCoupleGuidanceStayConciseNaturalAndWithinContracts() {
        val feeling = CharacterTemplateText.FEELING
        assertTrue("FEELING <= 560 chars (was ${feeling.length})", feeling.length <= 560)
        assertTrue(feeling.contains("spontaneity, stubbornness or friction"))
        assertTrue(feeling.contains("peaks and cools afterward"))
        assertFalse("no slow-down norm (T3)", feeling.contains("warms gradually"))
        assertFalse(
            feeling,
            Regex("(?i)(\\blove|romant|tender|affection|moral|ethic|boundar|consent|jealous|will of|decide|order|never|must|\\btone\\b)")
                .containsMatchIn(feeling),
        )

        val couple = Relationship.roleGuidance("beloved", person = true).orEmpty()
        assertTrue("Couple guidance should stay concise (<= 1100 chars, was ${couple.length})", couple.length <= 1100)
        assertTrue(couple.contains("Separate fondness, playful flirting, romantic tenderness, physical attraction, and deeper excitement"))
        assertTrue(couple.contains("without faking instant passion"))
        assertTrue(couple.contains("jealousy", ignoreCase = true) && couple.contains("cools down"))
    }

    @Test
    fun repeatedWordsSkipsEmojiNagAndFlags3InARowFormulasSilently() {
        val emojiReplies = listOf(
            "Та ти гониш 😏",
            "Ого, серйозно зараз? 🙃",
            "Ну добре, потім розкажеш 🙈",
            "Ладно, я вже вийшла з дому ☺️",
        )
        assertNull(
            "Pure emoji variety without repeated words/phrases should not trigger a nagging note",
            RepeatedWords.note(emojiReplies, "", listOf("Як ти?", "Що робиш?", "Де ти?")),
        )

        val threeStreak = listOf(
            "Ввечері нагадаю тобі про це, обіцяю.",
            "Добре, але ввечері нагадаю ще раз.",
            "Ага, запишу й ввечері нагадаю.",
        )
        val streakNote = RepeatedWords.note(threeStreak, "Любить нагадувати про обіцянки", listOf("Привіт", "Йду", "Ок"))!!
        assertTrue("3-in-a-row 2-word formula caught: $streakNote", streakNote.contains("ввечері нагадаю"))
        assertTrue("Silent instruction present: $streakNote", streakNote.contains("Apply silently without mentioning or commenting on this note."))
        assertFalse("Never emit emoji nag: $streakNote", streakNote.contains("Your last four replies all carried emoji"))
    }
}
