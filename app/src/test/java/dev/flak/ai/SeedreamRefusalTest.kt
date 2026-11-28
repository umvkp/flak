package dev.flak.ai

import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.ImageFailureKind
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.normalized
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * IMG-161 (backup 2026-11-24 06:38–06:39, Seedream 5.0 Pro through OpenRouter): what each failure of a photo is, from the exact
 * bodies the provider sent. A moderation refusal is the provider's decision, never a technical fault; an ordinary 400, a gateway
 * timeout and FlaK's own length check are their own; a refused photo is never offered as the same request to the same generator.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SeedreamRefusalTest {
    private val seedream = NormalizedError(ErrorKind.InvalidRequest, "Seedream blocked this request through content moderation.", "OpenRouter", status = 400,
        raw = """{"error":{"message":"Seedream blocked this request through content moderation.","code":400,"metadata":{"provider_name":"Seed"}}}""")

    @Test fun seedreamModerationThroughOpenRouterIsTheProvidersRefusal() {
        assertEquals(ImageFailureKind.CONTENT_POLICY, FailurePresenter.imageKind(seedream))
        val v = FailurePresenter.present(seedream, FailureOperation.IMAGE)
        assertEquals(FailureCategory.CONTENT_BLOCKED, v.category)
        assertEquals(FailureSource.PROVIDER, v.source)
        assertEquals("Seed", v.downstream)
        assertEquals("OpenRouter", v.gateway)
        assertTrue("the provider's own words: ${v.explanation}", v.explanation.contains("Seedream blocked this request through content moderation"))
        assertTrue("«Альтернатива» is offered", dev.flak.ai.ui.chat.alternativeOffered(v, imageFailure = true))
    }

    @Test fun anOrdinaryBadRequestATimeoutAndTheLengthCheckAreNotModeration() {
        val badParameter = NormalizedError(ErrorKind.InvalidRequest, "Invalid size: 4096x4096 is not supported", "OpenRouter", status = 400,
            raw = """{"error":{"message":"Invalid size: 4096x4096 is not supported","code":400,"metadata":{"provider_name":"Seed"}}}""")
        assertNotEquals(FailureCategory.CONTENT_BLOCKED, FailurePresenter.present(badParameter, FailureOperation.IMAGE).category)
        assertNotEquals(ImageFailureKind.CONTENT_POLICY, FailurePresenter.imageKind(badParameter))

        val gateway = NormalizedError(ErrorKind.Timeout, "HTTP 504 Gateway Timeout", "OpenRouter", status = 504)
        val gv = FailurePresenter.present(gateway, FailureOperation.IMAGE)
        assertNotEquals(FailureCategory.CONTENT_BLOCKED, gv.category)
        assertFalse("no «Альтернатива» for a timeout", dev.flak.ai.ui.chat.alternativeOffered(gv, imageFailure = true))

        val tooLong = dev.flak.ai.domain.visual.PromptTooLong("Обов'язковий контекст фото (1842 символів) перевищує ліміт моделі 1500").normalized("Venice")
        assertEquals(ImageFailureKind.PROMPT_TOO_LONG, FailurePresenter.imageKind(tooLong))
        val lv = FailurePresenter.present(tooLong, FailureOperation.IMAGE)
        assertEquals(FailureCategory.PROMPT_TOO_LONG, lv.category)
        assertNotEquals("FlaK's own check is never the provider's refusal", FailureSource.PROVIDER, lv.source)
    }
}
