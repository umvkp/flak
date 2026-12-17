package dev.flak.ai

import dev.flak.ai.domain.character.AdultMoment
import dev.flak.ai.domain.character.state.Activity
import dev.flak.ai.domain.character.state.EngineStateCodec
import dev.flak.ai.domain.character.state.Phase
import dev.flak.ai.domain.character.state.Signals
import dev.flak.ai.domain.character.state.StateTurn
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Refactor stage 3.4: the State Engine in a chat turn — the service call's SIGNALS line, the state kept on her reply. */
class StateTurnTest {
    @Test fun theSignalsLineIsRead() {
        val answer = "NONE\nINTIMATE_SINCE: none\nSIGNALS: initiative=2 tenderness=3 conflict=0 repair=no sleep=yes topic_shift=no climax=no"
        assertEquals(Signals(initiative = 2, tenderness = 3, goingToSleep = true), StateTurn.parse(answer))
        assertEquals("out of range is clamped", Signals(initiative = 3, conflict = 0), StateTurn.parse("SIGNALS: initiative=9 conflict=-1"))
        assertNull("no line: time only passes", StateTurn.parse("AROUSED\nINTIMATE_SINCE: 3"))
        assertNull(StateTurn.parse("SIGNALS: —"))
        assertNull(StateTurn.parse(null))
    }

    @Test fun thePromptAsksForSignalsOnlyWithTheExperiment() {
        val lines = listOf("User: привіт", "Оля: привіт)", "User: я спати")
        val before = AdultMoment.prompt("Оля", lines, clock = true)
        assertFalse(before.contains("SIGNALS"))
        assertTrue(before.contains("Answer with exactly two lines"))
        val with = AdultMoment.prompt("Оля", lines, clock = true, signals = true)
        assertTrue(with.contains("SIGNALS: initiative=<0-3>") && with.contains("exactly three lines"))
        assertEquals("the rest of the prompt is the same", before.substringAfter("\n\n"), with.substringAfter("\n\n"))
    }

    @Test fun theStateChainsFromReplyToReply() {
        val evening = java.time.LocalDateTime.of(2026, 12, 10, 23, 10).atZone(StateTurn.engine.config.zone).toInstant().toEpochMilli()
        val first = StateTurn.step(null, Signals(goingToSleep = true), evening)
        assertEquals(Activity.FALLING_ASLEEP, first.activity)
        val meta = JSONObject().put("contextSubstagesMs", JSONObject().put(StateTurn.META_KEY, EngineStateCodec.encode(first))).toString()
        val stored = StateTurn.recorded(meta)
        val later = StateTurn.step(stored, null, evening + 30 * 60_000L)
        assertEquals("half an hour later, no message read: asleep", Activity.ASLEEP, later.activity)
        assertEquals(Phase.NONE, later.phase)
        assertNull(StateTurn.recorded("{}"))
        assertNull(StateTurn.recorded("not json"))
    }

    @Test fun theEngineFollowsAChangeOfTimeZone() {
        val saved = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Kyiv"))
            assertEquals(java.time.ZoneId.of("Europe/Kyiv"), StateTurn.engine.config.zone)
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            assertEquals(java.time.ZoneId.of("America/New_York"), StateTurn.engine.config.zone)
        } finally { java.util.TimeZone.setDefault(saved) }
    }
}
