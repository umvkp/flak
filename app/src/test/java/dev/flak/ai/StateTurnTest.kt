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
        assertEquals("half an hour later a message, unread, still wakes her", Activity.WAKING, later.activity)
        assertEquals(Phase.NONE, later.phase)
        assertNull(StateTurn.recorded("{}"))
        // E11 (eval 2026-12-17): no state stored, «good night» at 00:26, «ти спиш?» at 03:05 — she was asleep, the message wakes her.
        val goodNight = java.time.LocalDateTime.of(2026, 12, 11, 0, 26).atZone(StateTurn.engine.config.zone).toInstant().toEpochMilli()
        assertEquals(Activity.WAKING, StateTurn.step(null, Signals(), goodNight + 159 * 60_000L, lastAt = goodNight).activity)
        assertEquals("a fresh start in the day stays awake", Activity.AWAKE, StateTurn.step(null, Signals(), evening - 9 * 3_600_000L, lastAt = evening - 10 * 3_600_000L).activity)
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

    /** An ordinary turn stays one paid request: only a line that may move her state, or a state still moving, is read. */
    @Test fun onlyATurnThatMayMoveHerStateIsRead() {
        val now = 1_797_400_000_000L
        assertFalse(StateTurn.worthAsking(listOf("Оля: як день?", "User: Нормально, на роботі завал"), null, now))
        assertFalse(StateTurn.worthAsking(listOf("User: Привіт, як ти?"), null, now))
        assertTrue(StateTurn.worthAsking(listOf("User: Все, я спати"), null, now))
        assertTrue(StateTurn.worthAsking(listOf("User: Вибач, я був різкий"), null, now))
        assertTrue(StateTurn.worthAsking(listOf("User: Та ну тебе, з тобою неможливо говорити"), null, now))
        assertTrue("E03", StateTurn.worthAsking(listOf("User: а можна я прийду і приготую. В фартуху на голе тіло 😏"), null, now))
        assertTrue(StateTurn.worthAsking(listOf("User: ну ти й дражниш 😏"), null, now))
        assertFalse(StateTurn.worthAsking(listOf("User: голова болить після наради"), null, now))
        assertTrue("her own good night", StateTurn.worthAsking(listOf("Оля: Добраніч ❤️", "User: ❤️"), null, now))
        val calm = EngineStateCodec.encode(StateTurn.engine.start(now - 60_000L))
        assertFalse(StateTurn.worthAsking(listOf("User: що на вечерю?"), calm, now))
        val hurt = EngineStateCodec.encode(StateTurn.engine.start(now - 60_000L).copy(hurt = 0.6, hurtSince = now - 60_000L))
        assertTrue("a hurt still open: an apology must be read", StateTurn.worthAsking(listOf("User: що на вечерю?"), hurt, now))
    }

    @Test fun theClockSaysWhatIsBetweenThemWhenItKnows() {
        val now = 1_797_400_000_000L
        val s = StateTurn.engine.start(now).copy(hurt = 0.6, hurtSince = now)
        val without = StateTurn.engine.facts(s, "Ukrainian", phase = false)
        assertFalse(without, without.contains("Близькості") || without.contains("флірт"))
        assertTrue(without, without.contains("ображена") && !without.contains("  "))
    }

    /** The owner, 2026-12-18: «не вистачає моментів коли вона як дівчина може образитися що я не приїхав». */
    @Test fun aBrokenPromiseHurtsHerAndAnApologyMakesUp() {
        assertEquals(Signals(letdown = true), StateTurn.parse("NONE\nINTIMATE_SINCE: none\nSIGNALS: initiative=0 tenderness=0 conflict=0 repair=no letdown=yes"))
        val noon = java.time.LocalDateTime.of(2026, 12, 10, 13, 0).atZone(StateTurn.engine.config.zone).toInstant().toEpochMilli()
        val let = StateTurn.step(null, Signals(letdown = true), noon)
        assertTrue(let.hurt > 0 && let.letdown)
        val facts = StateTurn.engine.facts(let, "Ukrainian")
        assertTrue(facts, facts.contains("ображена") && facts.contains("домовленість") && !facts.contains("сварк"))
        val sorry = StateTurn.step(EngineStateCodec.encode(let), Signals(repair = true), noon + 600_000L)
        assertTrue(sorry.hurt > 0 && sorry.hurt < let.hurt && sorry.letdown)
        val later = StateTurn.step(EngineStateCodec.encode(sorry), null, noon + 4 * 3_600_000L)
        assertEquals(0.0, later.hurt, 0.0)
        assertFalse(later.letdown)
        val withApology = StateTurn.step(null, Signals(letdown = true, repair = true), noon)
        assertTrue("an apology with it leaves her a little disappointed", withApology.hurt in 0.1..0.3)
        assertEquals("kept as it was", let, EngineStateCodec.decode(EngineStateCodec.encode(let), let.now))
    }

    @Test fun aCancelledVisitIsReadAndAPromiseBeforeAPauseIsSeen() {
        listOf("Сорі, сьогодні не приїду", "не зможу ввечері", "я забув зовсім", "давай перенесемо", "sorry, can't make it").forEach {
            assertTrue(it, StateTurn.worthAsking(listOf(it), null, System.currentTimeMillis()))
        }
        assertFalse("відмінно is no cancellation", StateTurn.worthAsking(listOf("відмінно"), null, System.currentTimeMillis()))
        listOf("буду о 19", "приїду ввечері", "наберу тебе після роботи", "I'll call you tonight").forEach { assertTrue(it, StateTurn.promises(it)) }
        listOf("як справи?", "я на роботі").forEach { assertFalse(it, StateTurn.promises(it)) }
        val earlier = listOf("[18:02] User: буду о 19", "[18:03] Оля: чекаю)")
        val with = AdultMoment.prompt("Оля", listOf("User: привіт"), clock = true, signals = true, earlier = earlier, nowAt = "22:40")
        assertTrue(with, with.contains("[18:02] User: буду о 19") && with.contains("Now it is 22:40") && with.contains("letdown="))
        val off = AdultMoment.prompt("Оля", listOf("User: привіт"), clock = true, earlier = earlier, nowAt = "22:40")
        assertFalse("without the State Engine the prompt is as before", off.contains("18:02"))
    }

    @Test fun stateFactsForbidPrematurePeakAndAllowItAtPeak() {
        val now = java.time.LocalDateTime.of(2026, 12, 10, 21, 0).atZone(StateTurn.engine.config.zone).toInstant().toEpochMilli()
        val base = StateTurn.engine.start(now)
        val intimate = StateTurn.engine.facts(base.copy(phase = Phase.INTIMATE, intimateSince = now - 60_000L, arousal = 0.5), "Ukrainian")
        assertTrue(intimate, intimate.contains("до піку й оргазму ще далеко") && intimate.contains("фізично неможлива"))
        val plateau = StateTurn.engine.facts(base.copy(phase = Phase.PLATEAU, intimateSince = now - 10 * 60_000L, arousal = 0.8), "Ukrainian")
        assertTrue(plateau, plateau.contains("ще не настали"))
        val peak = StateTurn.engine.facts(base.copy(phase = Phase.PEAK, intimateSince = now - 20 * 60_000L, arousal = 0.95), "Ukrainian")
        assertTrue(peak, peak.contains("дозріло до оргазму"))
        val after = StateTurn.engine.facts(base.copy(phase = Phase.AFTERGLOW, intimateSince = now - 25 * 60_000L), "Ukrainian")
        assertTrue(after, after.contains("Новий оргазм одразу неможливий"))
    }

    @Test fun promptTreatsPlayfulBanterAndPhotoCritiqueAsNoConflictAndVoiceAddsPlayfulSpark() {
        assertTrue(StateTurn.PROMPT.contains("playful teasing"))
        assertTrue(StateTurn.PROMPT.contains("factual feedback about a generated photo"))
        val awake = StateTurn.engine.start(java.time.LocalDateTime.of(2026, 12, 10, 14, 0).atZone(StateTurn.engine.config.zone).toInstant().toEpochMilli())
        assertTrue(StateTurn.voice(awake, "", "teasing").contains("cheeky banter"))
        assertTrue(StateTurn.voice(awake, "", "").contains("playful spark"))
    }
}
