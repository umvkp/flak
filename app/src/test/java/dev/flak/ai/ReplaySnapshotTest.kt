package dev.flak.ai

import dev.flak.ai.domain.visual.ReplaySnapshot
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReplaySnapshotTest {
    private fun payload() = JSONObject().put("providerId", "p").put("modelId", "m").put("prompt", "original scene")
        .put("references", JSONArray().put("image/png|face.png")).put("parameters", JSONObject().put("size", "1024x1024"))
        .put("raw", "{\"seed\":17}")

    @Test fun onlyAnUnsentAttemptOnItsOwnGeneratorCanReplayTheExactPayload() {
        val snapshot = JSONObject().put("providerPayload", payload()).put(ReplaySnapshot.DELIVERY, "NOT_SENT")
        assertNotNull(ReplaySnapshot.exactPayload(snapshot, "p", "m"))
        assertNull(ReplaySnapshot.exactPayload(snapshot, "p", "other"))
        assertNull(ReplaySnapshot.exactPayload(snapshot, "other", "m"))
        for (delivery in listOf("UNKNOWN", "PROVIDER_RESPONSE", "COMPLETED", "")) {
            snapshot.put(ReplaySnapshot.DELIVERY, delivery)
            assertNull(delivery, ReplaySnapshot.exactPayload(snapshot, "p", "m"))
        }
    }

    @Test fun rebuildingKeepsTheSceneAndOriginalWordsAndDoesNotMutateTheFailure() {
        val source = JSONObject().put("providerPayload", payload()).put("scene", JSONObject().put("location", "user's kitchen"))
        val stamped = ReplaySnapshot.stamped(source, "UNKNOWN", "original request")
        val rebuilt = ReplaySnapshot.withoutPayload(stamped)
        assertEquals("original request", rebuilt.getString(ReplaySnapshot.REQUEST_WORDS))
        assertEquals("user's kitchen", rebuilt.getJSONObject("scene").getString("location"))
        assertTrue(source.has("providerPayload"))
        assertFalse(source.has(ReplaySnapshot.REQUEST_WORDS))
        assertFalse(rebuilt.has("providerPayload"))
    }

}
