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
}
