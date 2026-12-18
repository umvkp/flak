package dev.flak.ai.spec

import dev.flak.ai.data.Character
import dev.flak.ai.domain.character.AdultWordsSection
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.CharacterTemplateText
import dev.flak.ai.domain.character.state.Activity
import dev.flak.ai.domain.character.state.Phase
import dev.flak.ai.domain.character.state.StateEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** RFC 2026-12-11 § 3: the prompt's open conflicts with the State Engine (PC-01, PC-02), and its facts in her language and gender. */
@RunWith(RobolectricTestRunner::class)
class PromptConflictsTest {
    private val her = Character(id = "h", name = "Ann", adultWords = true, instructions = "Ти Ann, жива дівчина.",
        profile = CharacterProfile(gender = "female").toJson().toString())

    /** PC-01: «match the heat» made any hint a race; the pace is the engine's. */
    @Test fun pc01TheTextingVoiceNeverMatchesTheHeatAtOnce() {
        val voice = CharacterTemplateText.textingVoice("Ann", hasExamples = false, gender = "female")
        assertFalse(voice, voice.contains("match the heat"))
        assertTrue("she still plays along: $voice", voice.contains("play along"))
    }

    /** PC-02: with the engine short of intimacy, one label never makes her «збуджена»; the register for the moment stays. */
    @Test fun pc02OneLabelNeverSaysSheIsArousedAgainstTheEngine() {
        val uk = AdultWordsSection.now(her, "Ukrainian", AdultWordsSection.Moment.AROUSED, aroused = false)!!
        assertFalse(uk, uk.contains("збуджена"))
        assertTrue(uk, uk.contains("пиши грубо, прямо і з матами, називай"))
        val ru = AdultWordsSection.now(her, "Russian", AdultWordsSection.Moment.AROUSED, aroused = false)!!
        assertFalse(ru, ru.contains("возбуждена"))
        val en = AdultWordsSection.now(her, "English", AdultWordsSection.Moment.AROUSED, aroused = false)!!
        assertFalse(en, en.contains("aroused"))
        val engaged = AdultWordsSection.now(her, "Ukrainian", AdultWordsSection.Moment.AROUSED, aroused = true)!!
        assertTrue("in intimacy the engine confirms it: $engaged", engaged.contains("Ти зараз збуджена:"))
    }

    /** The facts in Russian are Russian and in her gender; Ukrainian ones did not change. */
    @Test fun theEngineSaysItsFactsInRussianInHerGender() {
        val engine = StateEngine()
        val now = java.time.ZonedDateTime.of(2026, 12, 18, 23, 40, 0, 0, engine.config.zone).toInstant().toEpochMilli()
        val state = engine.start(now).copy(phase = Phase.AFTERGLOW, sleepPressure = 0.9, activity = Activity.AWAKE, hurt = 0.4, letdown = true)
        val she = engine.facts(state, "Russian")
        assertTrue(she, she.startsWith("Сейчас 23:40."))
        assertTrue(she, she.contains("устала") && she.contains("расслаблена") && she.contains("обижена"))
        val he = engine.facts(state, "Russian", masculine = true)
        assertTrue(he, he.contains("устал ") && he.contains("расслаблен.") && he.contains("обижен:"))
        assertTrue(engine.facts(state, "Ukrainian").startsWith("Зараз 23:40."))
    }
}
