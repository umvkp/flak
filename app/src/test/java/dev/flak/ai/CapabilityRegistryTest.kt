package dev.flak.ai

import dev.flak.ai.domain.ModelInfo
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * DEVICE FAIL (this pass): the "Зображення" model-picker tab showed fewer image-capable models
 * than actually available. Root cause: for a provider whose plain OpenAI-style `/models` list
 * carries no modality metadata at all, `ModelInfo.parse()` falls back to `CapabilityRegistry.hint()`
 * — a manually maintained, inherently incomplete name-pattern registry — and several real
 * image-generation model families were simply missing from it, so they never got
 * `capabilities.images = true` and were filtered out of both the IMAGE tab (`ModelSlot.IMAGE.accepts`)
 * and the "Зображення" quick filter (`supportsImageGeneration`), which read the exact same field.
 * This locks in the families this pass added, against regressing back out silently; it does not
 * claim the list is now exhaustive — a provider that omits modality metadata for an even newer
 * model family will still need a new pattern added here.
 */
class CapabilityRegistryTest {
    /** No `architecture`/modalities at all: the plain OpenAI-style shape this registry exists for. */
    private fun bareCatalogEntry(id: String) = JSONObject().put("id", id)

    private fun imageCapable(id: String) = assertTrue("$id must be recognized as image-capable", ModelInfo.parse(bareCatalogEntry(id)).capabilities.images)

    @Test
    fun knownImageOnlyFamiliesAreRecognizedWithoutPublishedModalities() {
        listOf(
            "black-forest-labs/flux-1.1-pro", "stability-ai/stable-diffusion-3.5", "playground-v3",
            "luma/photon-1", "nvidia/sana", "hidream-i1-full", "kwai-kolors/kolors", "tencent/hunyuan-image-2.1",
            "vectorspacelab/omnigen-v1", "fal-ai/aura-flow", "pixart-alpha/pixart-sigma", "qwen/qwen-image",
            "amazon/titan-image-generator-v2", "adobe/firefly-image-3", "leonardo/phoenix-1.0", "alpha-vllm/lumina-image-2.0",
        ).forEach(::imageCapable)
    }

    @Test
    fun knownDualTextAndImageChatFamiliesAreRecognizedWithoutPublishedModalities() {
        listOf("google/gemini-2.5-flash-image", "google/nano-banana", "deepseek-ai/janus-pro-7b", "bytedance/bagel").forEach { id ->
            val info = ModelInfo.parse(bareCatalogEntry(id))
            assertTrue("$id must be image-capable", info.capabilities.images)
            assertTrue("$id must still be usable as a text model", info.capabilities.text)
        }
    }

    @Test
    fun imageEditableFamiliesCarryInputReferences() {
        listOf("gpt-image-1", "flux-1-kontext-pro", "seedream-3.0", "hidream-e1-full").forEach { id ->
            assertTrue("$id must accept image references (editing)", ModelInfo.parse(bareCatalogEntry(id)).capabilities.imageEditing)
        }
    }

    /** Provider-published modalities always win — the fallback registry never overrides real data. */
    @Test
    fun aProviderThatPublishesTextOnlyModalitiesIsNeverOverriddenByANameMatch() {
        val o = bareCatalogEntry("some-provider/flux-branded-chat-model").put("architecture", JSONObject().put("input_modalities", org.json.JSONArray().put("text")).put("output_modalities", org.json.JSONArray().put("text")))
        assertFalse("published text-only modalities must win over a name that merely contains \"flux\"", ModelInfo.parse(o).capabilities.images)
    }
}
