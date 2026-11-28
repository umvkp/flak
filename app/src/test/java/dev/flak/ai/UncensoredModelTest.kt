package dev.flak.ai

import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.Uncensored
import dev.flak.ai.domain.uncensored
import dev.flak.ai.network.VeniceCatalog
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** VEN-02: one tested answer to «is this model uncensored?» — only what a provider or FlaK's overrides confirm. */
@RunWith(RobolectricTestRunner::class)
class UncensoredModelTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource("fixtures/venice/$name")!!.readText()
    private val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
    private fun venice(most: Set<String> = emptySet()) =
        VeniceCatalog.entries(JSONObject(fixture("models_all.json")).getJSONArray("data"), now, most).map { ModelInfo.parse(it) }.associateBy { it.id }
    private fun plain(id: String, name: String = id, description: String = "") =
        ModelInfo.parse(JSONObject().put("id", id).put("name", name).put("description", description))

    @Test fun veniceSaysItItself() {
        val m = venice()
        // model_spec.uncensored on 80 of 413 live models; the fixture's uncensored ones.
        listOf("venice-uncensored-1-2", "qwen-3-8-27b", "gemma-4-uncensored", "qwen-image-3", "lustify-v8", "qwen-edit-uncensored").forEach {
            assertTrue("$it is marked by Venice", m.getValue(it).uncensored)
        }
        // Not marked by Venice and nothing in its name: an ordinary model, however permissive its provider.
        listOf("grok-4-7", "z-image-turbo", "venice-sd35", "text-embedding-bge-m3").forEach { assertFalse("$it is not confirmed", m.getValue(it).uncensored) }
    }

    @Test fun theMostUncensoredTraitMarksTheModelItNames() {
        val traits = JSONObject(fixture("traits_image.json"))
        val most = VeniceCatalog.mostUncensored(traits)
        assertEquals(setOf("lustify-v8"), most)
        // A model Venice names most_uncensored but whose spec says nothing: marked through the trait alone.
        val bare = VeniceCatalog.entries(org.json.JSONArray().put(JSONObject().put("id", "zz-plain").put("type", "image")
            .put("model_spec", JSONObject().put("name", "ZZ").put("constraints", JSONObject()))), now, setOf("zz-plain")).single()
        assertTrue(ModelInfo.parse(bare, true).uncensored)
        assertTrue("a trait of its own", ModelInfo.parse(JSONObject().put("id", "t").put(VeniceCatalog.BLOCK, JSONObject().put("traits", org.json.JSONArray().put("most_uncensored")))).uncensored)
    }

    @Test fun theWordCountsOnlyAsAWholeWordAndNeverNegated() {
        assertTrue(plain("cognitivecomputations/dolphin-mistral-24b-venice-edition", "Venice: Uncensored (free)").uncensored)
        assertTrue(plain("some/llama-3-8b-abliterated").uncensored)
        assertTrue(plain("x/m", "M", "An uncensored model for open roleplay.").uncensored)
        assertFalse("a part of another word", plain("x/censored-model", "Censored").uncensored)
        assertFalse(plain("x/uncensoredish", "Uncensoredish").uncensored)
        assertFalse("negated", plain("x/m", "M", "This is not an uncensored model.").uncensored)
        assertFalse("nothing said", plain("openai/gpt-6", "GPT-6", "A frontier model.").uncensored)
    }

    @Test fun anOverrideDecidesBothWays() {
        val unknown = plain("vendor/quiet-model")
        assertTrue(Uncensored.of(unknown, mapOf("vendor/quiet-model" to true)))
        val named = plain("vendor/uncensored-x")
        assertFalse(Uncensored.of(named, mapOf("vendor/uncensored-x" to false)))
        assertTrue(Uncensored.OVERRIDES.isEmpty())
    }
}
