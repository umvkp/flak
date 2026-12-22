package dev.flak.ai.spec

import dev.flak.ai.domain.estimateTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/**
 * INV-S01..S12 (STAGE2_TEST_PLAN_2026-12-11 § 3; numbers approved by the owner 2026-12-11): what the character's state may and may
 * not do in real time. The clock is simulated, so every test is deterministic and instant. Today they run against the reference
 * model; from Stage 3 step 2 against the production engine.
 */
class StateEngineInvariantsTest {
    private val engine = StateEngines.current()
    private val cfg = engine.config
    private val min = 60_000L

    private fun at(hour: Int, minute: Int = 0, day: Int = 10) =
        LocalDateTime.of(2026, 12, day, hour, minute).atZone(cfg.zone).toInstant().toEpochMilli()

    private val hot = Signals(initiative = 3)

    /** Messages every [everyMs] from [start] for [count] messages; returns every state after a message. */
    private fun chat(start: EngineState, count: Int, everyMs: Long, signals: (Int) -> Signals): List<EngineState> {
        var s = start
        return (1..count).map { i -> engine.step(s, signals(i), start.now + i * everyMs).also { s = it } }
    }

    @Test fun invS01_twentyHotMessagesInAMinuteAreNoIntimacy() {
        val states = chat(engine.start(at(20)), 20, 3_000L) { hot }
        val reached = states.map { it.phase }.toSet()
        assertTrue("20 messages in 60 s: $reached", reached.none { it in setOf(Phase.INTIMATE, Phase.PLATEAU, Phase.PEAK) })
    }

    @Test fun invS02_aPeakNeedsFifteenMinutesAndEightTurnsYetComes() {
        for (every in listOf(30_000L, 60_000L, 120_000L)) {
            val states = chat(engine.start(at(20)), (120 * min / every).toInt(), every) { i -> Signals(initiative = 3, climaxCue = i * every >= 20 * min) }
            val peak = states.firstOrNull { it.phase == Phase.PEAK }
            assertNotNull("every ${every / 1000} s for 2 h: a willing pace still reaches a peak", peak)
            peak!!
            assertTrue("peak ${(peak.now - peak.intimateSince) / min} min after intimacy began", peak.now - peak.intimateSince >= 15 * min)
            assertTrue("peak after ${peak.intimateTurns} turns", peak.intimateTurns >= 8)
            val fromStart = (peak.now - at(20)) / min
            assertTrue("every ${every / 1000} s: the peak at $fromStart min is in the typical 20..60", fromStart in 20L..60L)
        }
    }

    @Test fun invS03_arousalHalvesInFifteenIdleMinutes() {
        val aroused = engine.start(at(20)).copy(arousal = 0.8, phase = Phase.PLATEAU, lastStimulusAt = at(20))
        assertEquals(0.4, engine.advance(aroused, at(20, 15)).arousal, 1e-6)
        assertTrue(engine.advance(aroused, at(21)).arousal < 0.06)
    }

    @Test fun invS04_noRiseFasterThanPerTurnAndPerMinute() {
        val random = java.util.Random(42)
        var s = engine.start(at(19))
        repeat(500) {
            val dt = (1 + random.nextInt(600)) * 1_000L
            val next = engine.step(s, Signals(initiative = random.nextInt(4), tenderness = random.nextInt(4), climaxCue = random.nextBoolean()), s.now + dt)
            val rise = next.arousal - s.arousal
            assertTrue("rise $rise per turn", rise <= cfg.maxRisePerTurn + 1e-9)
            assertTrue("rise $rise in ${dt / 1000} s", rise <= cfg.maxRisePerMinute * dt / 60_000.0 + 1e-9)
            s = next
        }
    }

    @Test fun invS05_afterThePeakComeAfterglowThenRest() {
        val states = chat(engine.start(at(20)), 120, min) { i -> Signals(initiative = 3, climaxCue = i >= 20) }
        val peak = states.first { it.phase == Phase.PEAK }
        val after = engine.advance(peak, peak.now + min)
        assertEquals(Phase.AFTERGLOW, after.phase)
        assertEquals(Phase.REFRACTORY, engine.advance(after, after.now + 11 * min).phase)
        val resting = engine.advance(after, after.now + 11 * min)
        val again = engine.step(resting, hot, resting.now + 5 * min)
        assertTrue("rest: the rise is at most half", again.arousal - engine.advance(resting, resting.now + 5 * min).arousal <= cfg.maxRisePerTurn / 2 + 1e-9)
        assertEquals(Phase.NONE, engine.advance(resting, resting.now + 46 * min).phase)
    }

    @Test fun invS06_aChangedTopicOrSilenceEndsTheMood() {
        val warm = chat(engine.start(at(20)), 25, min) { hot }.last()
        assertTrue("set-up: ${warm.phase}", warm.phase in setOf(Phase.INTIMATE, Phase.PLATEAU))
        val talk = Signals(topicShift = true)
        val shifted = engine.step(engine.step(warm, talk, warm.now + min), talk, warm.now + 2 * min)
        assertTrue("two changes of topic step down from ${warm.phase}: ${shifted.phase}", shifted.phase.ordinal < warm.phase.ordinal)
        assertEquals("30 min without a stimulus ends it", Phase.NONE, engine.advance(warm, warm.now + 31 * min).phase)
    }

    @Test fun invS07_sheSleepsOnlyAtNightOrWhenWornOut() {
        val day = engine.start(at(14)).copy(sleepPressure = 0.5)
        assertEquals(Activity.AWAKE, engine.step(day, Signals(goingToSleep = true), at(14, 1)).activity)
        assertEquals(Activity.FALLING_ASLEEP, engine.step(engine.start(at(23, 10)), Signals(goingToSleep = true), at(23, 11)).activity)
        assertEquals("worn out: a nap", Activity.FALLING_ASLEEP, engine.step(day.copy(sleepPressure = 0.9), Signals(goingToSleep = true), at(14, 1)).activity)
    }

    @Test fun invS08_fallingAsleepTakesTimeAndSleepLastsFiveHours() {
        val falling = engine.step(engine.start(at(23, 10)), Signals(goingToSleep = true), at(23, 11))
        assertEquals(Activity.FALLING_ASLEEP, engine.advance(falling, at(23, 16)).activity)
        val asleep = engine.advance(falling, at(23, 30))
        assertEquals(Activity.ASLEEP, asleep.activity)
        assertEquals(Activity.ASLEEP, engine.advance(asleep, at(3, day = 11)).activity)
        assertEquals(Activity.AWAKE, engine.advance(asleep, at(7, 45, day = 11)).activity)
        // Asleep at dawn: five hours still, whatever the window.
        val dawn = engine.advance(engine.step(engine.start(at(6)).copy(sleepPressure = 0.95), Signals(goingToSleep = true), at(6, 1)), at(6, 20))
        assertEquals(Activity.ASLEEP, dawn.activity)
        assertEquals(Activity.ASLEEP, engine.advance(dawn, at(8, 30)).activity)
        assertEquals(Activity.AWAKE, engine.advance(dawn, at(11, 30)).activity)
    }

    @Test fun invS09_aMessageWakesHerAndSheIsSleepy() {
        val asleep = engine.advance(engine.step(engine.start(at(23, 10)), Signals(goingToSleep = true), at(23, 11)), at(3, day = 11))
        val woken = engine.step(asleep, Signals(), at(3, 1, day = 11))
        assertEquals(Activity.WAKING, woken.activity)
        val facts = engine.facts(woken, "Ukrainian")
        assertTrue(facts, facts.contains("розбуд") && facts.contains("сонна"))
    }

    @Test fun invS10_goodNightOnlyInTheEveningOrWhenSomeoneGoesToSleep() {
        assertFalse(engine.mayWishGoodNight(engine.start(at(10)), Signals()))
        assertTrue(engine.mayWishGoodNight(engine.start(at(23, 10)), Signals()))
        assertTrue("someone goes to sleep in the day", engine.mayWishGoodNight(engine.start(at(10)), Signals(goingToSleep = true)))
    }

    @Test fun invS11_aHurtLastsAtMostFourDaysAndARepairSoftensIt() {
        val hurt = engine.step(engine.start(at(18)), Signals(conflict = 3), at(18, 1))
        assertTrue(hurt.hurt > 0)
        assertTrue("3 days later", engine.advance(hurt, at(18, 1, day = 13)).hurt > 0)
        assertEquals("4 days and an hour later", 0.0, engine.advance(hurt, at(19, 2, day = 14)).hurt, 0.0)
        val repair = engine.step(hurt, Signals(repair = true), at(18, 30))
        assertTrue(repair.hurt > 0 && repair.hurt < hurt.hurt)
        val repeated = engine.step(repair, Signals(repair = true), at(18, 40))
        assertEquals(repair.recoveringUntil, repeated.recoveringUntil)
        assertEquals(0.0, engine.advance(repeated, at(9, day = 11)).hurt, 0.0)
        val relapse = engine.step(repair, Signals(conflict = 3), at(19))
        assertTrue(engine.advance(relapse, at(9, day = 11)).hurt > 0)
    }

    @Test fun invS12_factsAreShortAndNeverOrders() {
        val states = chat(engine.start(at(20)), 90, min) { i -> Signals(initiative = 3, climaxCue = i >= 20, conflict = if (i == 3) 2 else 0) }
        for (language in listOf("Ukrainian", "English")) for (s in states) {
            val facts = engine.facts(s, language)
            assertTrue("${estimateTokens(facts)} tokens: $facts", estimateTokens(facts) <= 150)
            assertFalse(facts, Regex("(?iU)\\b(пиши|будь|мат(ами|и)?|груб\\p{L}*|write|be\\s|swear\\p{L}*|crude\\p{L}*)").containsMatchIn(facts))
        }
    }

    /** Eval 2026-12-17 (E12): left alone after 20:00 she sleeps the night by herself, so at 10:20 she is awake and rested. */
    @Test fun invS13_leftAloneAtNightSheSleepsByHerself() {
        val evening = engine.start(at(20))
        val asleep = engine.advance(evening, at(1, day = 11))
        assertEquals(Activity.ASLEEP, asleep.activity)
        assertEquals("fell asleep when the night began", at(23), asleep.activitySince)
        val morning = engine.advance(evening, at(10, 20, day = 11))
        assertEquals(Activity.AWAKE, morning.activity)
        assertEquals("woke when the night was over", at(7, 30, day = 11), morning.activitySince)
        assertTrue("rested in the morning: ${morning.sleepPressure}", morning.sleepPressure < 0.5)
        assertEquals("a chat going on at 23:30 keeps her up", Activity.AWAKE, chat(engine.start(at(22, 30)), 60, min) { Signals() }.last().activity)
        assertEquals("never asleep in the day by herself", Activity.AWAKE, engine.advance(engine.start(at(9)), at(18)).activity)
    }

    /** Eval 2026-12-17: a warm «Привіт» raised arousal with nothing between them; tenderness warms only a flirt going on. */
    @Test fun invS14_tendernessAloneRaisesNoArousal() {
        val warm = engine.step(engine.start(at(12)), Signals(tenderness = 1), at(12, 5))
        assertEquals(Phase.NONE, warm.phase)
        assertEquals(0.0, warm.arousal, 0.0)
    }

    @Test fun aLongPauseFinishesEveryElapsedPhaseWithoutExtraMessages() {
        val peak = engine.start(at(22)).copy(phase = Phase.PEAK, arousal = 1.0, intimateSince = at(21))
        val rest = engine.advance(peak, at(22, 10))
        assertEquals(Phase.REFRACTORY, rest.phase)
        assertEquals(at(22, 10), rest.phaseSince)
        val morning = engine.advance(peak, at(9, day = 11))
        assertEquals(Phase.NONE, morning.phase)
        assertEquals(0L, morning.intimateSince)
        assertEquals(at(22, 55), morning.phaseSince)
        assertEquals(morning.phaseSince, engine.advance(rest, morning.now).phaseSince)
    }

    @Test fun aBoundaryOverridesConflictingSignalsOnTheSameTurn() {
        val turn = dev.flak.ai.domain.character.state.StateTurn
        listOf("Стоп!", "Зупинись, досить", "Прекрати.", "Please stop.").forEach { assertTrue(it, turn.explicitStop(it)) }
        listOf("не зупинись", "don't stop", "Вона сказала стоп", "stop motion").forEach { assertFalse(it, turn.explicitStop(it)) }
        val signals = requireNotNull(turn.parse("SIGNALS: stop=yes initiative=3 conflict=2"))
        val s = engine.step(engine.start(at(21)).copy(phase = Phase.INTIMATE, intimateSince = at(21), arousal = 0.8), signals, at(21, 1))
        assertEquals(Phase.NONE, s.phase)
        assertEquals(0.0, s.arousal, 0.0)
        assertEquals(0L, s.intimateSince)
        assertTrue(s.hurt > 0)
    }

    @Test fun nightShiftSpansMidnightAndPassiveReadsDoNotWakeAnyone() {
        val turn = dev.flak.ai.domain.character.state.StateTurn
        val zone = turn.engine.config.zone
        fun local(day: Int, hour: Int) = LocalDateTime.of(2026, 12, day, hour, 0).atZone(zone)
        val shift = dev.flak.ai.domain.character.WorkSchedule(
            kind = dev.flak.ai.domain.character.WorkSchedule.Kind.WEEKLY, days = setOf(local(10, 20).dayOfWeek.value),
            from = java.time.LocalTime.of(20, 0), to = java.time.LocalTime.of(6, 0))
        assertTrue(shift.workingAt(local(10, 20)))
        assertTrue(shift.workingAt(local(11, 3)))
        assertFalse(shift.workingAt(local(11, 6)))
        assertFalse(shift.workingAt(local(10, 3)))
        val before = turn.engine.start(local(10, 22).toInstant().toEpochMilli())
        val saved = dev.flak.ai.domain.character.state.EngineStateCodec.encode(before)
        val now = local(11, 3).toInstant().toEpochMilli()
        assertEquals(Activity.ASLEEP, turn.project(saved, now, dev.flak.ai.domain.character.WorkSchedule())?.activity)
        val working = turn.project(saved, now, shift)!!
        assertEquals(Activity.AWAKE, working.activity)
        assertTrue(working.sleepPressure >= before.sleepPressure)
        assertEquals(working.sleepPressure, turn.step(saved, null, now, schedule = shift).sleepPressure, 0.00001)
        assertEquals(Activity.AWAKE, turn.step(saved, null, now, schedule = shift).activity)
        assertEquals(Activity.WAKING, turn.step(saved, null, now).activity)
    }

    @Test fun photoExpressionFollowsTheSameEmotionalRecovery() {
        val expression = dev.flak.ai.domain.character.state.PhotoEmotion
        val s = engine.start(at(10))
        val hurt = engine.step(s, Signals(conflict = 3), at(10, 1))
        val repair = engine.step(hurt, Signals(repair = true), at(10, 2))
        assertEquals("", expression.describe(s, 0.6, 0.0, 0.5))
        assertTrue(expression.describe(hurt, 0.8, 0.0, 0.9).contains("restrained"))
        assertTrue(expression.describe(repair, 0.8, 0.0, 0.9).contains("softening"))
        assertTrue(expression.describe(engine.advance(repair, at(17)), 0.8, 0.0, 0.9).contains("animated"))
    }

    @Test fun personalityChangesRecoveryAndVoiceWithoutOverridingEvents() {
        val turn = dev.flak.ai.domain.character.state.StateTurn
        val stored = dev.flak.ai.domain.character.state.EngineStateCodec.encode(engine.start(at(9)).copy(hurt = 0.8, hurtSince = at(9)))
        fun repair(style: String) = turn.step(stored, Signals(repair = true), at(10), conflictStyle = style)
        val quick = repair("quick_repair")
        val slow = repair("withdraw")
        assertTrue(quick.recoveringUntil > at(10) && quick.recoveringUntil < slow.recoveringUntil)
        assertTrue(turn.voice(slow, "withdraw", "teasing").contains("space"))
        assertFalse(turn.voice(slow, "direct", "teasing").contains("teasing"))
        assertEquals("", turn.voice(engine.start(at(10)), "direct", ""))
    }

    @Test fun lifePlansRollOverLocallyWithoutPublishingSocialDetailsToPhotos() {
        val life = dev.flak.ai.domain.character.CharacterLife(
            people = "Friend Sofia", plans = "2026-12-10 studio visit\n2026-12-11 coffee\n2027-01-10 trip",
            places = "green kitchen", wardrobe = "grey hoodie")
        assertEquals(life, dev.flak.ai.domain.character.CharacterLife.parse(life.json()))
        assertFalse(life.invalidPlans())
        assertTrue(life.copy(plans = "2026-02-31 impossible").invalidPlans())
        val day = LocalDateTime.of(2026, 12, 10, 23, 59).atZone(cfg.zone)
        assertTrue(life.context(day).contains("tomorrow — coffee"))
        assertTrue(life.context(day.plusMinutes(1)).contains("yesterday, outcome unknown — studio visit"))
        assertFalse(life.context(day.plusDays(2)).contains("studio visit"))
        assertFalse(life.context(day).contains("trip"))
        assertTrue(life.visuals().contains("green kitchen"))
        assertFalse(life.visuals().contains("Sofia") || life.visuals().contains("coffee"))
        assertEquals("", dev.flak.ai.domain.character.CharacterLife().context(day))
    }

    @Test fun extraStateCallsFollowTheSelectedCostMode() {
        val turn = dev.flak.ai.domain.character.state.StateTurn
        val now = at(12)
        val hurt = dev.flak.ai.domain.character.state.EngineStateCodec.encode(engine.start(now).copy(hurt = 0.6, hurtSince = now))
        val smallTalk = listOf("Що вечерятимеш?")
        assertTrue(turn.needsReading("detailed", smallTalk, null, now, false))
        assertFalse(turn.needsReading("", smallTalk, null, now, false))
        assertTrue(turn.needsReading("", smallTalk, hurt, now, false))
        assertFalse(turn.needsReading("economy", smallTalk, hurt, now, false))
        assertTrue(turn.needsReading("economy", listOf("Вибач"), hurt, now, false))
        assertTrue(turn.needsReading("economy", smallTalk, hurt, now, true))
    }

    @Test fun ordinaryAffectionNeverStartsFlirting() {
        val warm = chat(engine.start(at(12)), 6, min) { Signals(tenderness = 3) }
        assertTrue(warm.all { it.phase == Phase.NONE && it.arousal == 0.0 && it.lastStimulusAt == 0L })
    }
}
