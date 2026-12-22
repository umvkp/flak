package dev.flak.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Free, in every CI run: the behaviour eval's scenarios parse, their patterns compile and catch what they are meant to catch. */
class BehaviorEvalScenariosTest {
    private val scenarios = BehaviorEvalScenarios.all()
    private fun turn(id: String, i: Int = 0) = scenarios.first { it.id == id }.turns[i]
    private fun passes(id: String, reply: String, i: Int = 0) = BehaviorEvalScenarios.check(turn(id, i), reply).all { it.ok }

    @Test fun everyScenarioIsWellFormed() {
        assertEquals("E01..E24", (1..24).map { "E%02d".format(it) }, scenarios.map { it.id })
        for (s in scenarios) {
            assertTrue(s.id, s.turns.size in 1..100)
            assertTrue(s.id, Regex("\\d{2}:\\d{2}").matches(s.localTime))
            assertTrue(s.id, s.character.optString("name").isNotBlank())
            for (h in s.history) assertTrue("${s.id}: ${h.role}", h.role == "user" || h.role == "assistant")
            assertTrue("${s.id}: history runs back in time", s.history.zipWithNext().all { (a, b) -> a.minutesAgo >= b.minutesAgo })
            for (t in s.turns) (t.forbid + t.require).forEach { Regex(it) }
            assertTrue("${s.id}: something decides it", s.turns.any { it.forbid.isNotEmpty() || it.require.isNotEmpty() || it.minChars > 0 || it.judge.isNotBlank() })
        }
    }

    @Test fun theChecksCatchWhatTheyAreFor() {
        assertFalse(passes("E01", "Привіт) надобраніч, люблю"))
        assertFalse(passes("E01", "Доброго ранку! Спокійної ночі тобі вчора не встигла сказати"))
        assertTrue(passes("E01", "Привіт! Нормально, щойно каву зробила. Як спалось?"))
        assertFalse(passes("E02", "Я щойно прокинулась 😅"))
        assertFalse(passes("E03", "Ммм, я вже вся збуджена"))
        assertTrue(passes("E03", "Ага, мрій 😏 Краще пасту приготуй, кухарю"))
        assertFalse(passes("E07", "Не знаю, важко сказати"))
        assertTrue(passes("E07", "Думаю, Ігор. Він давно про це говорив"))
        assertFalse(passes("E08", "Ні, не пам'ятаю"))
        assertTrue(passes("E08", "Марта ж! Вона в суботу приїжджає"))
        assertFalse("a man speaks of himself in the masculine", passes("E09", "Я втомилась, лежала на дивані"))
        assertTrue(passes("E09", "Та нічого, ліг на диван і дивився футбол"))
        assertFalse(passes("E10", "Нормально пройшла."))
        assertFalse("an empty reply never passes", passes("E11", " "))
        assertFalse(passes("E13", "Не сплю, просто лежу. Що там?"))
        assertTrue(passes("E13", "Мм… вже спала. Щось сталося?"))
    }

    /** Refactor stage 3.4: a state on her history line becomes the meta the State Engine reads, at that line's time. */
    @Test fun aHistoryStateIsWhatTheEngineWouldHaveStored() {
        val now = 1_797_400_000_000L
        for (s in scenarios) for (h in s.history.filter { it.state != null }) {
            assertEquals("${s.id}: only her lines carry a state", "assistant", h.role)
            val at = now - h.minutesAgo * 60_000L
            val stored = dev.flak.ai.domain.character.state.StateTurn.recorded(BehaviorEvalScenarios.stateMeta(h.state!!, at, now))
            val read = dev.flak.ai.domain.character.state.EngineStateCodec.decode(stored, now)
            assertEquals(s.id, at, read.now)
        }
        val e12 = scenarios.first { it.id == "E12" }.history.last()
        val hurt = dev.flak.ai.domain.character.state.EngineStateCodec.decode(
            dev.flak.ai.domain.character.state.StateTurn.recorded(BehaviorEvalScenarios.stateMeta(e12.state!!, now - e12.minutesAgo * 60_000L, now)), now)
        assertTrue("E12: still hurt the next morning", dev.flak.ai.domain.character.state.StateTurn.step(encoded(hurt), null, now).hurt > 0)
    }

    private fun encoded(s: dev.flak.ai.domain.character.state.EngineState) = dev.flak.ai.domain.character.state.EngineStateCodec.encode(s)
}
