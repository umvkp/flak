package dev.flak.ai

import dev.flak.ai.domain.visual.RuntimeClaimGuard
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RuntimeClaimGuardTest {
    @Test fun existingPhotoDiscussionIsNotAnOperation() {
        listOf("Це ж фото raw", "Це фото виглядає як RAW", "Тут немає ретуші", "Це оброблене фото", "Можна змінити світло пізніше").forEach {
            assertTrue(it, RuntimeClaimGuard.candidates(it).isEmpty())
            assertTrue(RuntimeClaimGuard.unsupportedSpans(it, JSONObject().put("unsupported_runtime_claim", true)).isEmpty())
        }
    }

    @Test fun onlyUnsupportedCompletedActionClauseIsCorrected() {
        val claim = "Я щойно відредагувала це фото."
        val prose = "Світло тут природне. $claim Теплі тони добре пасують кадру."
        val decision = JSONObject().put("unsupported_spans", JSONArray().put(JSONObject().put("text", claim).put("rule", "unsupported completed action")))
        val corrected = RuntimeClaimGuard.suppress(prose, RuntimeClaimGuard.unsupportedSpans(prose, decision))
        assertFalse(corrected.contains(claim))
        assertTrue(corrected.contains("Світло тут природне"))
        assertTrue(corrected.contains("Теплі тони добре пасують"))
    }

    @Test fun verifierFailureKeepsOrdinaryReply() {
        val prose = "Це фото виглядає як RAW: м’яке світло й природна текстура."
        assertEquals(prose, RuntimeClaimGuard.suppress(prose, RuntimeClaimGuard.unsupportedSpans(prose, null)))
    }
}
