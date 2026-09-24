package dev.flak.ai

import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.*
import dev.flak.ai.domain.ModelAvailabilityService.ProviderHealth
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Exists ≠ capable ≠ provider connected ≠ available right now. */
class ModelAvailabilityTest {
    private fun resolve(model: String, providers: Map<String, ProviderHealth>, runtime: Map<String, Pair<ModelAvailability, Long>> = emptyMap(), userConfigured: Boolean = false) =
        ModelAvailabilityService.resolve("p|$model", "p", model, userConfigured, providers, runtime, 1_000_000)

    @Test
    fun statusLayers() {
        assertEquals(ModelAvailability.Unknown, resolve("a", emptyMap()))
        assertEquals(ModelAvailability.Checking, resolve("a", mapOf("p" to ProviderHealth(ModelAvailability.Checking))))
        val ok = mapOf("p" to ProviderHealth(ModelAvailability.Available, setOf("a"), 1))
        assertEquals(ModelAvailability.Available, resolve("a", ok))
        assertEquals(ModelAvailability.Unavailable(AvailabilityReasons.MODEL), resolve("gone", ok))
        assertEquals("hand-declared models are not judged by /models", ModelAvailability.Unknown, resolve("mine", ok, userConfigured = true))
        val badKey = mapOf("p" to ProviderHealth(ModelAvailability.Unavailable(AvailabilityReasons.INVALID_KEY)))
        assertEquals(ModelAvailability.Unavailable(AvailabilityReasons.INVALID_KEY), resolve("a", badKey))
        // Fresh evidence from a real request wins; stale evidence expires.
        assertEquals(ModelAvailability.Available, resolve("gone", ok, mapOf("p|gone" to (ModelAvailability.Available to 999_000L))))
        assertEquals(ModelAvailability.Unavailable(AvailabilityReasons.MODEL), resolve("gone", ok, mapOf("p|gone" to (ModelAvailability.Available to 0L))))
    }

    @Test
    fun reasonsFromProviderErrors() {
        assertEquals(AvailabilityReasons.INVALID_KEY, AvailabilityReasons.of(NormalizedError(ErrorKind.Unauthorized, "", status = 401)))
        assertEquals(AvailabilityReasons.DENIED, AvailabilityReasons.of(NormalizedError(ErrorKind.Unauthorized, "", status = 403)))
        assertEquals(AvailabilityReasons.UNREACHABLE, AvailabilityReasons.of(NormalizedError(ErrorKind.Timeout, "")))
        assertEquals(AvailabilityReasons.RATE_LIMITED, AvailabilityReasons.of(NormalizedError(ErrorKind.RateLimited, "", status = 429)))
        assertEquals(AvailabilityReasons.MODEL, AvailabilityReasons.of(NormalizedError(ErrorKind.InvalidRequest, "", status = 404)))
    }

    @Test
    fun localProviders() {
        fun p(url: String) = ProviderEntity(name = "x", baseUrl = url)
        listOf("https://localhost:11434/v1", "https://192.168.1.5/v1", "https://10.0.0.2/v1", "https://studio.local/v1", "https://172.20.1.1/v1").forEach { assertTrue(it, ProviderLocality.isLocal(p(it))) }
        listOf("https://openrouter.ai/api/v1", "https://api.openai.com/v1", "https://172.32.0.1/v1").forEach { assertFalse(it, ProviderLocality.isLocal(p(it))) }
    }

    @Test
    fun imageGenerationIsNotVision() {
        fun info(id: String) = ModelInfo.parse(JSONObject().put("id", id))
        val dalle = info("dall-e-3")
        assertTrue(dalle.capabilities.supportsImageGeneration)
        assertFalse(dalle.capabilities.supportsVision)
        assertEquals(ModelApi.IMAGES, dalle.api)
        val gpt = info("gpt-4.1")
        assertTrue(gpt.capabilities.supportsVision)
        assertFalse(gpt.capabilities.supportsImageGeneration)
        val flash = info("gemini-2.5-flash-image")
        assertTrue(flash.capabilities.supportsImageGeneration && flash.capabilities.supportsVision && flash.capabilities.supportsText)
        val edit = info("gpt-image-1")
        assertTrue(edit.capabilities.supportsImageEditing)
        assertEquals(ModelApi.EMBEDDINGS, info("text-embedding-3-small").api)
        // Unknown ids stay plain text models; nothing is invented.
        val unknown = info("my-local-model")
        assertFalse(unknown.capabilities.supportsVision || unknown.capabilities.supportsImageGeneration)
        // Provider metadata always wins over the registry.
        val declared = ModelInfo.parse(JSONObject().put("id", "gpt-4.1").put("architecture", JSONObject().put("input_modalities", org.json.JSONArray().put("text")).put("output_modalities", org.json.JSONArray().put("text"))))
        assertFalse(declared.capabilities.supportsVision)
    }
}
