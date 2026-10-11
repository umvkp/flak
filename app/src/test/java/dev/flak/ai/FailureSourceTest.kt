package dev.flak.ai

import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.adult.AdultGenerationRefused
import dev.flak.ai.domain.normalized
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A failure says who decided: FlaK itself (validation, its own check), the provider, or the
 * connection. Regression (RC10): FlaK's own check was presented as «Provider content policy».
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FailureSourceTest {
    private fun view(e: NormalizedError) = FailurePresenter.present(e, FailureOperation.IMAGE)

    @Test fun flaksOwnCheckIsNeverAProviderRefusal() {
        val e = AdultGenerationRefused().normalized("OpenRouter")
        assertFalse(FailurePresenter.isContentBlock(e))
        assertNull("no provider verdict, so no moderation correction either", FailurePresenter.imageKind(e))
        val v = view(e)
        assertEquals(FailureCategory.LOCAL_SAFETY, v.category)
        assertEquals(FailureSource.LOCAL, v.source)
        assertEquals("FlaK", v.provider)
        assertFalse(v.typeLabel.contains("Provider"))
    }

    @Test fun providerRefusalsStayTheProviders() {
        val moderation = NormalizedError(ErrorKind.InvalidRequest, "Your request was rejected by the safety system.", "OpenRouter", status = 400,
            raw = """{"error":{"message":"Black Forest Labs rejected this request: flagged by moderation","metadata":{"provider_name":"Black Forest Labs"}}}""")
        val v = view(moderation)
        assertEquals(FailureCategory.CONTENT_BLOCKED, v.category)
        assertEquals(FailureSource.PROVIDER, v.source)
        assertEquals("Black Forest Labs", v.downstream)
        assertEquals("OpenRouter", v.gateway)
        // A stream that ended on the provider's safety stop, with no HTTP error, is the provider's too.
        assertEquals(FailureSource.PROVIDER, view(NormalizedError(ErrorKind.EmptyResponse, "finish_reason: content_filter", "Google")).source)
        assertEquals(FailureSource.PROVIDER, view(NormalizedError(ErrorKind.RateLimited, "slow down", "OpenRouter", status = 429)).source)
    }

    @Test fun transportAndLocalValidationAreTheirOwn() {
        assertEquals(FailureSource.TRANSPORT, view(NormalizedError(ErrorKind.NetworkError, "java.net.ConnectException", "OpenRouter")).source)
        assertEquals(FailureSource.TRANSPORT, view(NormalizedError(ErrorKind.Timeout, "timeout", "OpenRouter")).source)
        assertEquals(FailureSource.TRANSPORT, view(NormalizedError(ErrorKind.Interrupted, "process ended")).source)
        assertEquals(FailureSource.LOCAL, FailurePresenter.present(NormalizedError(ErrorKind.Unknown, "no model"), FailureOperation.IMAGE, noImageModel = true).source)
        assertEquals(FailureSource.LOCAL, view(NormalizedError(ErrorKind.ReferentNotFound, "Зображення не знайдено")).source)
        assertEquals(FailureSource.LOCAL, view(NormalizedError(ErrorKind.PhotoPolicyHold, "photo limit")).source)
    }
}
