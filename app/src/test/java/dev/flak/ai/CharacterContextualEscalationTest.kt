package dev.flak.ai

import dev.flak.ai.domain.character.AdultWordsSection
import dev.flak.ai.domain.character.CharacterPsychology
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.StateDelta
import dev.flak.ai.domain.character.StateSnapshot
import org.junit.Assert.*
import org.junit.Test

/**
 * Verifies contextual escalation rules:
 * - single neutral words, greetings, or compliments never escalate directly to arousal;
 * - multi-turn jumps (`blank -> aroused`, `stirring -> aroused`) are clamped without mutual sexual context;
 * - mutual sexual context and progressive stirring allow natural escalation to `aroused` and settling to `afterglow`.
 */
class CharacterContextualEscalationTest {
    @Test
    fun singleNeutralWordsGreetingsAndComplimentsAreIdentifiedAsNonSexualTurns() {
        val neutralTurns = listOf(
            "Привіт",
            "Зай",
            "Ти дуже гарна",
            "Ок",
            "Як ти?",
            "Красунечка",
            "You look pretty",
            "Hi",
            "Добрий вечір, сонце",
        )
        neutralTurns.forEach { line ->
            assertTrue("«$line» must be classified as non-sexual", CharacterPsychology.isClearlyNonSexualTurn(line))
        }

        val sexualTurns = listOf(
            "Хочу тебе прямо зараз",
            "Секс",
            "Зніми все і йди в ліжко",
            "Want you naked",
            "Цілую твої груди",
        )
        sexualTurns.forEach { line ->
            assertFalse("«$line» must not be misclassified as neutral", CharacterPsychology.isClearlyNonSexualTurn(line))
        }
    }

    @Test
    fun nudgeClampsTwoTurnBypassToStirringWhenAllowDirectArousalIsFalse() {
        for (start in listOf("", "fondness", "flirtatious", "romantic", "stirring")) {
            val next = StateSnapshot(desire = start).nudge(StateDelta(desire = "aroused"), allowDirectArousal = false)
            assertEquals("start=$start cannot jump straight to aroused without intimate context", "stirring", next.desire)

            val spontaneous = StateSnapshot(desire = start).nudge(StateDelta(desire = "spontaneous"), allowDirectArousal = false)
            assertEquals("start=$start cannot jump straight to spontaneous without intimate context", "stirring", spontaneous.desire)
        }
        // Biological refractory/inhibited states must NOT promote back to stirring on non-intimate turns
        for (inhibited in listOf("afterglow", "dampened")) {
            assertEquals(inhibited, StateSnapshot(desire = inhibited).nudge(StateDelta(desire = "aroused"), allowDirectArousal = false).desire)
            assertEquals(inhibited, StateSnapshot(desire = inhibited).nudge(StateDelta(desire = "spontaneous"), allowDirectArousal = false).desire)
        }

        val mutualStep = StateSnapshot(desire = "stirring").nudge(StateDelta(desire = "aroused"), allowDirectArousal = true)
        assertEquals("aroused", mutualStep.desire)

        val cooled = mutualStep.nudge(StateDelta(desire = "afterglow"), allowDirectArousal = false)
        assertEquals("afterglow", cooled.desire)
    }

    @Test
    fun afterglowAndBrakesBlockImmediateReEscalationWhileMutualTurnAllowsStirringOrSexualEscalation() {
        val rel = Relationship(label = "couple", closeness = 0.8, trust = 0.8)

        val afterglow = StateSnapshot(mood = "calm", desire = "afterglow")
        assertTrue(CharacterPsychology.hasSexualInhibition(afterglow, rel))
        assertEquals(
            AdultWordsSection.Moment.NONE,
            CharacterPsychology.effectiveSpeechMoment(AdultWordsSection.Moment.AROUSED, afterglow, rel, latestUserText = "Хочу тебе"),
        )

        val partnerAccommodation = StateSnapshot(mood = "warm", desire = "fondness", willingness = "affectionate_for_partner")
        assertTrue(CharacterPsychology.hasSexualInhibition(partnerAccommodation, rel))
        assertEquals(
            AdultWordsSection.Moment.NONE,
            CharacterPsychology.effectiveSpeechMoment(AdultWordsSection.Moment.AROUSED, partnerAccommodation, rel, latestUserText = "Привіт"),
        )

        val mutualAroused = StateSnapshot(mood = "passionate", desire = "stirring")
        assertFalse(CharacterPsychology.hasSexualInhibition(mutualAroused, rel))
        assertEquals(
            AdultWordsSection.Moment.AROUSED,
            CharacterPsychology.effectiveSpeechMoment(AdultWordsSection.Moment.AROUSED, mutualAroused, rel, latestUserText = "Хочу тебе"),
        )
    }

    @Test
    fun templatePromptsPreserveLengthContractsAndStateSeparation() {
        assertTrue("WILL <= 600 chars (actual ${CharacterTemplateText.WILL.length})", CharacterTemplateText.WILL.length <= 600)
        assertTrue("FEELING <= 800 chars (actual ${CharacterTemplateText.FEELING.length})", CharacterTemplateText.FEELING.length <= 800)
        val guidance = Relationship.roleGuidance("partner", person = true).orEmpty()
        assertTrue(guidance.contains("Separate fondness, playful flirting, romantic tenderness, physical attraction, and deeper excitement"))
        assertTrue(guidance.contains("without faking instant passion"))
        assertFalse(guidance.contains("instant peak lust"))
    }

    @Test
    fun coupleGuidanceRespondsDirectlyWithoutGenericMoodHedging() {
        val guidance = Relationship.roleGuidance("beloved", person = true).orEmpty()
        listOf(
            "simply not in the mood",
            "when timing and mood call for them",
            "gently pause (slow warmth first)",
        ).forEach { hedging ->
            assertFalse("Couple guidance must not prompt «$hedging»: $guidance", guidance.contains(hedging, ignoreCase = true))
        }
        assertTrue("Couple guidance should discourage generic mood hedging: $guidance",
            guidance.contains("directly") && guidance.contains("mood", ignoreCase = true))
        assertTrue(CharacterTemplateText.WILL.contains("so a yes is not automatic"))
        assertTrue(CharacterTemplateText.WILL.contains("cheeky"))
        assertFalse("WILL must not repeat mood hedging: ${CharacterTemplateText.WILL}",
            CharacterTemplateText.WILL.contains("pausing without faking heat"))
    }
}
