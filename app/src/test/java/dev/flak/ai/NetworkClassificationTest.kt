package dev.flak.ai

import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NetworkClassificationTest {
    private fun view(raw: String) = FailurePresenter.present(
        NormalizedError(ErrorKind.NetworkError, "I/O failed", "OpenRouter", "https://openrouter.ai/api/v1", raw = raw),
        FailureOperation.ANSWER,
    )

    @Test fun genericStreamIOExceptionIsNotPresentedAsOffline() {
        val result = view("IOException: unexpected end of stream")
        assertEquals(FailureCategory.NETWORK, result.category)
        assertEquals("Мережева помилка OpenRouter", result.title)
    }

    @Test fun dnsAndConnectionFailuresKeepSpecificClassification() {
        assertEquals(FailureCategory.DNS, view("UnknownHostException: Unable to resolve host").category)
        assertEquals(FailureCategory.NO_CONNECTION, view("ConnectException: connection refused").category)
    }

    /**
     * FAIL-03 (backup 2026-11-01, Character 1, 31.10 07:03): MiniMax Hailuo ended a video with «output new_sensitive (1027)», its
     * content moderation, and FlaK said «Провайдер повернув помилку» as for a technical fault.
     */
    @Test fun miniMaxsSensitiveVideoStatusIsAContentRefusal() {
        listOf("output new_sensitive (1027)", "input new_sensitive (1026)").forEach { raw ->
            val e = NormalizedError(ErrorKind.ProviderError, "Провайдер повернув помилку", "OpenRouter", raw = raw)
            assertEquals(raw, FailureCategory.CONTENT_BLOCKED, FailurePresenter.present(e, FailureOperation.IMAGE).category)
        }
        assertEquals(FailureCategory.NETWORK, view("IOException: sensitive data stream ended").category)
    }
}
