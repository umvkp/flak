package dev.flak.ai

import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.TimeoutSource
import dev.flak.ai.domain.normalized
import dev.flak.ai.domain.visual.ScenePreparationFailed
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Refactor stage 3, step 0 (RFC 2.1): the three waits that all ended in the same «Час очікування вичерпано» card each
 * say what did not come in time — the silent stream (T1), the preparation before the model call (T2), the photo's
 * scene brief (T3) — and a provider's own timeout keeps the old card.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TimeoutSourceTest {
    private fun timeout(raw: String) = NormalizedError(ErrorKind.Timeout, "m", "Venice", raw = raw)

    @Test
    fun eachOwnWaitIsReadBackFromTheStoredError() {
        for (source in TimeoutSource.entries) {
            val stored = JSONObject(timeout("${source.marker} stage=X").toJson().toString())
            assertEquals(source, NormalizedError.from(stored)!!.timeoutSource)
        }
        assertNull("a socket timeout is none of FlaK's own waits", timeout("SocketTimeoutException").timeoutSource)
        assertNull("only a timeout has a timeout source", NormalizedError(ErrorKind.NetworkError, "m", raw = TimeoutSource.STREAM_SILENT.marker).timeoutSource)
    }

    @Test
    fun theCardSaysWhichWaitRanOut() {
        val cards = (TimeoutSource.entries.map { timeout(it.marker) } + timeout("")).map { FailurePresenter.present(it, FailureOperation.ANSWER) }
        cards.forEach { assertEquals(FailureCategory.TIMEOUT, it.category) }
        assertEquals("five different explanations", 5, cards.map { it.explanation }.toSet().size)
        assertEquals("Venice не відповідає", cards[0].title)
        assertTrue(cards[0].explanation, cards[0].explanation.contains("жодного слова"))
        assertEquals("Відповідь обірвалася", cards[1].title)
        assertTrue(cards[1].explanation, cards[1].explanation.contains("збережено"))
        assertEquals("Відповідь не встигла підготуватися", cards[2].title)
        assertEquals("Сцену фото не описано вчасно", cards[3].title)
        assertTrue(cards[3].explanation, cards[3].explanation.contains("генератор фото не запускався"))
        assertEquals("a provider's own timeout keeps the old card, with a way out", "Час очікування вичерпано. Спробуйте ще раз або оберіть іншу модель.", cards[4].explanation)
    }

    @Test
    fun aSceneBriefThatDidNotComeIsMarkedAsSuchButANetworkFailureStaysNetwork() {
        val late = ScenePreparationFailed(java.io.InterruptedIOException("no answer in 45 s")).normalized("Venice")
        assertEquals(ErrorKind.Timeout, late.kind)
        assertEquals(TimeoutSource.SCENE_BRIEF, late.timeoutSource)
        assertTrue(late.message, late.message.startsWith("Не вдалося підготувати сцену фото"))
        assertEquals(TimeoutSource.SCENE_BRIEF, ScenePreparationFailed(null).normalized("Venice").timeoutSource)
        val offline = ScenePreparationFailed(java.net.UnknownHostException("api.venice.ai")).normalized("Venice")
        assertEquals(ErrorKind.NetworkError, offline.kind)
        assertNull(offline.timeoutSource)
    }
}
