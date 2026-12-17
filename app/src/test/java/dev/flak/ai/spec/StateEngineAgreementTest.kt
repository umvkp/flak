package dev.flak.ai.spec

import dev.flak.ai.domain.character.state.EngineStateCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * Refactor stage 3 step 3: the production State Engine agrees with the reference model of the specification on 2000 random messages
 * and silences (any drift is a change of an approved number), and its stored state reads back as it was written.
 */
class StateEngineAgreementTest {
    private val production = StateEngines.current()
    private val reference = ReferenceStateEngine(production.config)
    private val start = LocalDateTime.of(2026, 12, 10, 18, 0).atZone(production.config.zone).toInstant().toEpochMilli()

    @Test fun theProductionEngineAgreesWithTheReferenceStepForStep() {
        val random = java.util.Random(7)
        var p = production.start(start)
        var r = reference.start(start)
        repeat(2000) { i ->
            val now = p.now + (1 + random.nextInt(if (random.nextInt(10) == 0) 600 * 60 else 600)) * 1_000L
            if (random.nextInt(5) == 0) {
                p = production.advance(p, now); r = reference.advance(r, now)
            } else {
                val signals = Signals(
                    initiative = random.nextInt(4), tenderness = random.nextInt(4), conflict = if (random.nextInt(8) == 0) random.nextInt(4) else 0,
                    repair = random.nextInt(12) == 0, goingToSleep = random.nextInt(15) == 0, topicShift = random.nextInt(6) == 0,
                    climaxCue = random.nextInt(4) == 0,
                )
                p = production.step(p, signals, now); r = reference.step(r, signals, now)
            }
            assertEquals("step $i", r, p)
            assertEquals("facts at step $i", reference.facts(r, "Ukrainian"), production.facts(p, "Ukrainian"))
        }
    }

    @Test fun aStoredStateReadsBackAsItWas() {
        val random = java.util.Random(11)
        var s = production.start(start)
        repeat(300) {
            s = production.step(s, Signals(initiative = random.nextInt(4), conflict = random.nextInt(3), goingToSleep = random.nextInt(9) == 0), s.now + random.nextInt(900_000) + 1_000L)
            assertEquals(s, EngineStateCodec.decode(EngineStateCodec.encode(s), s.now))
        }
    }

    @Test fun anUnreadableOrFutureStateStartsAfresh() {
        assertEquals(EngineState(now = start), EngineStateCodec.decode("", start))
        assertEquals(EngineState(now = start), EngineStateCodec.decode("{\"now\":\"x\"}", start))
        val future = EngineStateCodec.encode(EngineState(now = start + 60_000L, arousal = 0.9))
        assertEquals(EngineState(now = start), EngineStateCodec.decode(future, start))
        val wild = "{\"now\":$start,\"arousal\":7,\"phase\":\"NOPE\",\"activity\":\"ASLEEP\",\"hurt\":-2}"
        val read = EngineStateCodec.decode(wild, start)
        assertEquals(1.0, read.arousal, 0.0)
        assertEquals(Phase.NONE, read.phase)
        assertEquals(Activity.ASLEEP, read.activity)
        assertEquals(0.0, read.hurt, 0.0)
    }

    /** 2026-12-16 eval: a first state at 23:40 was as rested as at noon. Her day is behind her; the evening says she is tired. */
    @Test fun aFirstStateHasHerDayBehindIt() {
        fun at(h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, 10, h, m).atZone(production.config.zone).toInstant().toEpochMilli()
        assertEquals(0.0, production.start(at(7, 30)).sleepPressure, 1e-9)
        assertTrue(production.start(at(14)).sleepPressure < 0.5)
        assertTrue(production.start(at(22, 30)).sleepPressure >= 0.85)
        assertEquals(0.9, production.start(at(2)).sleepPressure, 1e-9)
        assertFalse(production.facts(production.start(at(10)), "Ukrainian").contains("втомлена"))
        assertTrue(production.facts(production.start(at(23, 40)), "Ukrainian").contains("втомлена"))
        assertFalse("asleep is no «tired»", production.facts(production.start(at(23, 40)).copy(activity = Activity.ASLEEP), "Ukrainian").contains("втомлена"))
    }

    @Test fun aManIsToldHisStateInTheMasculine() {
        fun at(h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, 10, h, m).atZone(production.config.zone).toInstant().toEpochMilli()
        val night = production.start(at(23, 40)).copy(hurt = 0.6, hurtSince = at(23))
        val him = production.facts(night, "Ukrainian", masculine = true)
        assertTrue(him, him.contains("втомлений") && him.contains("ображений"))
        assertFalse(him, Regex("(?U)\\b(втомлена|ображена|сонна|розслаблена)\\b").containsMatchIn(him))
        val woken = production.facts(night.copy(activity = Activity.WAKING), "Ukrainian", masculine = true)
        assertTrue(woken, woken.contains("сонний"))
        assertEquals(reference.facts(night, "Ukrainian", true), him)
    }
}
