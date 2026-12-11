package dev.flak.ai.spec

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * INV-T01..T06 (STAGE2_TEST_PLAN_2026-12-11 § 3, RFC § 2 and § 5.4): one character turn on a virtual clock. The fakes wait in
 * virtual time, so a 130-second silence takes milliseconds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TurnTimeoutInvariantsTest {
    private val pipeline = TurnPipelines.current()

    private class Fake(
        val decideAfterMs: Long = 500,
        val decision: String? = "TEXT",
        /** Each chunk after its own pause. */
        val chunks: List<Pair<Long, String>> = listOf(1_000L to "Привіт", 400L to "! Я вже вдома."),
        val endAfterMs: Long = 0,
        val truthAfterMs: Long = 300,
        val briefAfterMs: Long = 2_000,
    ) : TurnServices {
        override suspend fun decide(): String? { delay(decideAfterMs); return decision }
        override fun reply() = flow { for ((pause, chunk) in chunks) { delay(pause); emit(chunk) }; delay(endAfterMs) }
        override suspend fun truthCheck(text: String): Boolean { delay(truthAfterMs); return true }
        override suspend fun sceneBrief(): String { delay(briefAfterMs); return "kitchen, morning light, making coffee" }
    }

    private suspend fun TestScope.turn(fake: Fake) = pipeline.run(fake) { testScheduler.currentTime }

    private fun assertNotTheSharedTimeout(message: String) {
        for (old in listOf("Timeout", "Час очікування вичерпано", "З'єднання")) assertFalse("«$message» is the old shared text", message.contains(old))
    }

    @Test fun invT01_aSilentProviderIsItsOwnFailure() = runTest {
        val silent = turn(Fake(chunks = listOf(130_000L to "Привіт")))
        assertEquals(TurnFailure.PROVIDER_SILENT, silent.failure)
        assertEquals("T1", silent.failure!!.source)
        assertTrue("the user waits at most the turn's budget, not 120 s more", silent.doneAtMs <= pipeline.budgetsFirstWord())
        assertTrue(silent.shown.isEmpty())
        assertNotTheSharedTimeout(silent.failure!!.message)

        val stopped = turn(Fake(chunks = listOf(1_000L to "Ну слухай,", 500L to " я тут подумала", 130_000L to " що…")))
        assertEquals("a reply that stopped halfway is told apart", TurnFailure.STREAM_STOPPED, stopped.failure)
        assertEquals("what she already said stays", "Ну слухай, я тут подумала", stopped.text)
        assertNotTheSharedTimeout(stopped.failure!!.message)
    }

    @Test fun invT02_aSlowDecisionNeverHoldsTheTurn() = runTest {
        val o = turn(Fake(decideAfterMs = 30_000, decision = "PHOTO"))
        assertNull("no answer in 6 s is a text turn", o.decision)
        assertNull(o.failure)
        assertEquals("Привіт! Я вже вдома.", o.text)
        assertTrue("first word ${o.firstWordAtMs} ms", o.firstWordAtMs!! <= 6_000 + 1_000)
    }

    @Test fun invT03_herTextIsVisibleWhileItStreamsAndATooCallTailIsCut() = runTest {
        val o = turn(Fake(
            chunks = listOf(
                1_000L to "Привіт", 1_000L to ", я вже вдома <3", 1_000L to " Зараз скину <too",
                200L to "l_call>{\"name\":\"send_photo\"}</tool_call>",
            ),
            endAfterMs = 30_000,
        ))
        assertNull(o.failure)
        assertTrue("first word ${o.firstWordAtMs} ms, reply ended ${o.replyEndedAtMs} ms", o.firstWordAtMs!! < o.replyEndedAtMs!!)
        assertTrue(o.firstWordAtMs!! <= 1_500)
        assertEquals("Привіт, я вже вдома <3 Зараз скину", o.text)
        for (s in o.shown) assertFalse("shown at ${s.atMs}: ${s.text}", s.text.contains("<too") || s.text.contains("send_photo"))
        assertTrue("«<3» is not held back as a tag", o.shown.any { it.text.endsWith("<3") })
    }

    @Test fun invT04_aHangingTruthCheckNeverHoldsTheReply() = runTest {
        val o = turn(Fake(chunks = listOf(1_000L to "Я надіслала тобі фото з кухні"), truthAfterMs = 60_000))
        assertNull(o.failure)
        assertEquals("Я надіслала тобі фото з кухні", o.text)
        assertFalse(o.truthChecked)
        assertTrue("held ${o.doneAtMs - o.replyEndedAtMs!!} ms after her reply", o.doneAtMs - o.replyEndedAtMs!! <= 8_000)

        val quick = turn(Fake(chunks = listOf(1_000L to "Я надіслала тобі фото з кухні")))
        assertTrue("a quick check still runs", quick.truthChecked)
        val plain = turn(Fake())
        assertFalse("no claim, no check", plain.truthChecked)
    }

    @Test fun invT05_theFirstVisibleWordOrAFailureComesWithinTheBudget() = runTest {
        for (decide in listOf(0L, 5_000L, 6_000L, 30_000L, 200_000L)) for (first in listOf(0L, 30_000L, 83_000L, 85_000L, 89_000L, 91_000L, 130_000L, 400_000L)) {
            val o = turn(Fake(decideAfterMs = decide, chunks = listOf(first to "Привіт")))
            val at = o.firstWordAtMs ?: o.doneAtMs
            assertTrue("decision $decide ms, first chunk $first ms: the user waited $at ms", at <= 90_000)
            if (o.firstWordAtMs == null) assertEquals("decision $decide, first $first", TurnFailure.PROVIDER_SILENT, o.failure)
        }
    }

    @Test fun invT06_aSceneBriefThatNeverAnswersIsItsOwnFailure() = runTest {
        val o = turn(Fake(decision = "PHOTO", chunks = listOf(1_000L to "Зараз, хвилинку"), briefAfterMs = 60_000))
        assertEquals(TurnFailure.SCENE_BRIEF_FAILED, o.photoFailure)
        assertTrue(o.photoFailure!!.message.startsWith("Не вдалося описати сцену"))
        assertNotTheSharedTimeout(o.photoFailure!!.message)
        assertNull("her text reply stays", o.failure)
        assertEquals("Зараз, хвилинку", o.text)

        val ok = turn(Fake(decision = "PHOTO"))
        assertNull(ok.photoFailure)
        assertEquals("kitchen, morning light, making coffee", ok.brief)
    }

    private fun TurnPipeline.budgetsFirstWord() = (this as? ReferenceTurnPipeline)?.budgets?.firstWordMs ?: TurnBudgets().firstWordMs
}
