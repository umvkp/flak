package dev.flak.ai

import dev.flak.ai.domain.character.AdultWordsSection
import dev.flak.ai.domain.character.CharacterPsychology
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.StateSnapshot
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Verifies emotional continuity and clean separation between non-aroused affection states
 * (`fondness`, `flirtatious`, `romantic`), gradual physical states (`stirring`, `aroused`),
 * recovery (`afterglow`), and rupture/repair continuity.
 */
class CharacterEmotionalContinuityTest {
    @Test
    fun desireStatesSeparateWarmthFlirtationRomanceStirringAndArousal() {
        val ordered = listOf("fondness", "flirtatious", "romantic", "stirring", "aroused", "afterglow", "dampened")
        ordered.forEach { state ->
            assertEquals(state, CharacterPsychology.normalizeDesire(state))
            assertNotNull("describeDesire($state) should be non-null", CharacterPsychology.describeDesire(state))
        }
        assertTrue("fondness is non-aroused", "fondness" in CharacterPsychology.NON_AROUSED_DESIRE)
        assertTrue("flirtatious is non-aroused", "flirtatious" in CharacterPsychology.NON_AROUSED_DESIRE)
        assertTrue("romantic is non-aroused", "romantic" in CharacterPsychology.NON_AROUSED_DESIRE)
        assertFalse("stirring is physical attraction", "stirring" in CharacterPsychology.NON_AROUSED_DESIRE)
        assertFalse("aroused is not in NON_AROUSED_DESIRE", "aroused" in CharacterPsychology.NON_AROUSED_DESIRE)
        assertFalse("fondness stays outside 1h transient decay", "fondness" in CharacterPsychology.TRANSIENT_POSITIVE_DESIRE)
    }

    @Test
    fun fondnessPersistsAcrossPauseWhileTransientStatesDecayNaturally() {
        val twoHoursMs = 2 * 3_600_000L
        val fondness = StateSnapshot(desire = "fondness").decay(twoHoursMs, baselineEnergy = 0.7, baselineMood = "calm")
        assertEquals("affectionate fondness should persist across a 2h pause", "fondness", fondness.desire)

        for (transient in listOf("flirtatious", "romantic", "stirring", "aroused", "afterglow")) {
            val decayed = StateSnapshot(desire = transient).decay(twoHoursMs, baselineEnergy = 0.7, baselineMood = "calm")
            assertEquals("$transient should fade after a 2h pause", "", decayed.desire)
        }

        val stillDampened = StateSnapshot(desire = "dampened").decay(twoHoursMs, baselineEnergy = 0.7, baselineMood = "calm")
        assertEquals("dampened lasts through 2h within half-life", "dampened", stillDampened.desire)
        val cooledDampened = StateSnapshot(desire = "dampened").decay(7 * 3_600_000L, baselineEnergy = 0.7, baselineMood = "calm")
        assertEquals("dampened clears after half-life", "", cooledDampened.desire)
    }

    @Test
    fun unrepairedRuptureHoldsResidualTensionFloorAndSlowsTrustRecovery() {
        val strained = Relationship(label = "couple", familiarity = 0.6, trust = 0.45, tension = 0.75, closeness = 0.7, strain = 0.30)
        val unrepaired = strained.decay(48 * 3_600_000L, hasUnrepairedRupture = true)
        assertTrue("unrepaired rupture keeps tension >= BASE_TENSION + 0.15 (${unrepaired.tension})",
            unrepaired.tension >= Relationship.BASE_TENSION + 0.15 - 1e-4)
        assertTrue("unrepaired rupture leaves at least half of strain (${unrepaired.strain})",
            (unrepaired.strain ?: 0.0) >= 0.149)

        val repaired = strained.decay(48 * 3_600_000L, hasUnrepairedRupture = false)
        assertTrue("repaired tension decays closer to baseline than unrepaired", repaired.tension < unrepaired.tension)
        assertTrue("repaired trust recovers more than unrepaired trust", repaired.trust > unrepaired.trust)
    }

    @Test
    fun parseDesireDeltaSupportsSeparatedStatesWithoutNullWipes() {
        assertEquals("fondness", CharacterPsychology.parseDesireDelta(JSONObject().put("desire", "fondness")))
        assertEquals("flirtatious", CharacterPsychology.parseDesireDelta(JSONObject().put("desire", "flirtatious")))
        assertEquals("romantic", CharacterPsychology.parseDesireDelta(JSONObject().put("desire", "romantic")))
        assertEquals("afterglow", CharacterPsychology.parseDesireDelta(JSONObject().put("desire", "afterglow")))
        assertNull(CharacterPsychology.parseDesireDelta(JSONObject().put("desire", "unchanged")))
        assertNull(CharacterPsychology.parseDesireDelta(JSONObject()))
        assertEquals("", CharacterPsychology.parseDesireDelta(JSONObject().put("desire", "clear")))
    }

    @Test
    fun neutralTurnsDoNotEnableArousedAdultSpeechWhenStateIsCalmOrWarm() {
        val rel = Relationship(label = "couple", closeness = 0.8, trust = 0.75)
        for (desire in listOf("", "fondness", "flirtatious", "romantic")) {
            val snap = StateSnapshot(mood = "warm", desire = desire)
            assertEquals(
                "desire=$desire must stay NONE on neutral turn",
                AdultWordsSection.Moment.NONE,
                CharacterPsychology.effectiveSpeechMoment(
                    classified = AdultWordsSection.Moment.AROUSED,
                    snapshot = snap,
                    relationship = rel,
                    latestUserText = "Як минув твій день?",
                ),
            )
        }
    }
}
