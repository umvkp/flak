package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * VEN-01: the catalog as Venice publishes it. The fixture is a slice of the live, keyless `GET /models?type=all` of 2026-11-14
 * (18 of 413 models: every type, an uncensored text model, a deprecated one, pixel, aspect-ratio, resolution and quality image
 * models, an edit model), plus one model marked offline and fields Venice does not have yet.
 */
@RunWith(RobolectricTestRunner::class)
class VeniceCatalogTest {
    private fun fixture(name: String) = javaClass.classLoader!!.getResource("fixtures/venice/$name")!!.readText()
    private val all by lazy { JSONObject(fixture("models_all.json")).getJSONArray("data") }
    private val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
    private fun models(at: Long = now) = VeniceCatalog.entries(all, at).map { ModelInfo.parse(it, it.optString("_api") == "images") }
    private fun model(id: String) = models().single { it.id == id }

    @Test fun onlyWhatFlaKRunsIsOfferedAndNeverAnOfflineModel() {
        val allModels = models()
        val ids = allModels.map { it.id }.toSet()
        assertTrue(ids.containsAll(listOf("venice-uncensored-1-2", "grok-4-7", "qwen-3-8-27b", "z-image-turbo", "qwen-image-3", "qwen-edit-uncensored", "gemini-omni-flash-1-1-text-to-video", "text-embedding-bge-m3")))
        assertFalse("offline", "fixture-offline-model" in ids)
        val vid = allModels.single { it.id == "gemini-omni-flash-1-1-text-to-video" }
        assertEquals(ModelApi.VIDEOS, vid.api)
        assertTrue("Venice video model must be executable", vid.executableVideo)
        listOf("tts-kokoro", "upscaler", "nvidia/parakeet-tdt-0.6b-v3", "ace-step-15").forEach {
            assertFalse("$it is no chat, image, video or embedding model", it in ids)
        }
    }

    @Test fun aModelPastItsRemovalDateIsGone() {
        assertTrue(models().any { it.id == "gemma-4-uncensored" })
        assertFalse(models(java.time.Instant.parse("2026-11-18T00:00:01Z").toEpochMilli()).any { it.id == "gemma-4-uncensored" })
    }

    @Test fun aTextModelCarriesItsSpec() {
        val grok = model("grok-4-7")
        assertEquals(ModelApi.CHAT, grok.api)
        assertEquals("Grok 4.7", grok.name)
        assertEquals(500_000, grok.context)
        assertEquals(200_000, grok.maxOutput)
        assertTrue(grok.capabilities.vision && grok.capabilities.tools && grok.capabilities.reasoning && grok.capabilities.structuredOutput)
        assertEquals(listOf("low", "medium", "high", "xhigh"), grok.reasoning.efforts)
        assertEquals("high", grok.reasoning.defaultEffort)
        assertTrue("no «none» among its efforts: FlaK never asks for none", grok.reasoning.mandatory)
        assertEquals(2.27e-6, grok.pricing.prompt!!, 1e-12)
        assertEquals(6.8e-6, grok.pricing.completion!!, 1e-12)
        val qwen = model("qwen-3-8-27b")
        assertFalse("«none» among its efforts", qwen.reasoning.mandatory)
        assertFalse("«none» is the switch, not an effort level", "none" in qwen.reasoning.efforts)
        assertTrue(qwen.capabilities.videoInput)
        val uncensored = model("venice-uncensored-1-2")
        assertFalse(uncensored.reasoning.supported)
        assertEquals(128_000, uncensored.context)
        assertTrue(uncensored.raw.getJSONObject(VeniceCatalog.BLOCK).getBoolean("uncensored"))
        assertEquals("private", uncensored.raw.getJSONObject(VeniceCatalog.BLOCK).getString("privacy"))
    }

    @Test fun modelsAreSplitByPurpose() {
        val byId = models().associateBy { it.id }
        assertEquals(ModelApi.IMAGES, byId["z-image-turbo"]!!.api)
        assertEquals(ModelApi.IMAGES, byId["qwen-edit-uncensored"]!!.api)
        assertEquals(ModelApi.EMBEDDINGS, byId["text-embedding-bge-m3"]!!.api)
        assertFalse("an image model is no chat model", byId["z-image-turbo"]!!.capabilities.text)
        assertFalse("an embedding model is no chat model", byId["text-embedding-bge-m3"]!!.capabilities.text)
        assertFalse("a text model makes no picture", byId["grok-4-7"]!!.capabilities.images)
        assertEquals("the prompt budget reads Venice's own limit", 7500, ImagePromptBudget.limit(byId["z-image-turbo"]!!))
        assertEquals("a flat price per picture", 0.01, byId["z-image-turbo"]!!.pricing.image!!, 1e-9)
        assertEquals("the lowest resolution's price", 0.04, byId["qwen-image-3"]!!.pricing.image!!, 1e-9)
    }

    @Test fun unknownFieldsAreIgnored() {
        val first = all.getJSONObject(0)
        assertTrue(first.has("brand_new_top_level") && first.getJSONObject("model_spec").has("futureField"))
        assertEquals("venice-uncensored-1-2", model("venice-uncensored-1-2").id)
        assertNull("no type FlaK knows", VeniceCatalog.entry(JSONObject().put("id", "x").put("type", "hologram").put("model_spec", JSONObject()), now))
        assertNotNull("no spec at all is still a text model", VeniceCatalog.entry(JSONObject().put("id", "bare").put("type", "text"), now))
    }

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val credentials by lazy { FakeCredentials(context) }
    private val client by lazy { ProviderClient(credentials, TestServer.client()) }
    private val provider by lazy {
        ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST)).also { credentials.put(it.id, "venice-key") }
    }

    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test fun theProviderReadsTheWholeCatalogInOneListing() = runBlocking {
        val paths = mutableListOf<String>()
        TestServer.handler = { r ->
            paths += r.path!!
            when {
                r.path!!.endsWith("/models?type=all") -> MockResponse().setBody(fixture("models_all.json"))
                r.path!!.contains("api_keys/rate_limits") -> MockResponse().setBody("{\"data\":{}}")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val catalog = client.models(provider).map { ModelInfo.parse(it.raw) }
        assertEquals("one listing of every model, no per-type listing", listOf("/v1/models?type=all"), paths.filter { "/models?" in it || it.endsWith("/models") })
        assertTrue("the keyless trait listings for the uncensored mark", paths.containsAll(listOf("/v1/models/traits?type=text", "/v1/models/traits?type=image")))
        assertTrue(catalog.any { it.id == "grok-4-7" && it.api == ModelApi.CHAT && it.context == 500_000 })
        assertTrue(catalog.any { it.id == "z-image-turbo" && it.api == ModelApi.IMAGES })
    }

    @Test fun whenTheWholeListingFailsThePerTypeListingsStillGiveACatalog() = runBlocking {
        val data = JSONObject(fixture("models_all.json")).getJSONArray("data")
        fun of(type: String) = MockResponse().setBody(JSONObject().put("data", JSONArray((0 until data.length()).map { data.getJSONObject(it) }.filter { it.optString("type") == type })).toString())
        TestServer.handler = { r ->
            val path = r.path!!
            when {
                path.endsWith("?type=all") -> MockResponse().setResponseCode(500).setBody("{\"error\":\"down\"}")
                path.contains("api_keys/rate_limits") -> MockResponse().setBody("{\"data\":{}}")
                path.endsWith("?type=image") -> of("image")
                path.endsWith("?type=inpaint") -> of("inpaint")
                path.endsWith("/models") -> of("text")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val catalog = client.models(provider).map { ModelInfo.parse(it.raw) }
        assertTrue(catalog.any { it.id == "grok-4-7" && it.context == 500_000 })
        assertTrue(catalog.any { it.id == "qwen-edit-uncensored" && it.api == ModelApi.IMAGES })
    }

    /**
     * Pixel 10 after the update to 8.6.15 (backup 2026-11-14 13:47): the 222 Venice models kept the 8.6.12 shape — the text listing's
     * own objects and image entries without the `venice` block — so no mark and no constraints until a refresh. Such a catalog is read
     * again once; a fresh one is not.
     */
    @Test fun aCatalogStoredByAnOlderFlaKIsReadAgain() {
        val text812 = JSONObject().put("id", "venice-uncensored-1-2").put("type", "text").put("object", "model").put("model_spec", JSONObject().put("name", "Venice Uncensored 1.2"))
        val image812 = JSONObject().put("id", "qwen-image-3-pro-edit").put("_api", "images").put("venice_type", "inpaint").put("max_prompt_length", 10000)
        assertTrue(VeniceCatalog.isStale(text812))
        assertTrue(VeniceCatalog.isStale(image812))
        val image815 = JSONObject(image812.toString()).put("venice", JSONObject().put("type", "inpaint").put("uncensored", true))
        assertTrue("8.6.15 wrote no resolution prices (IMG-134)", VeniceCatalog.isStale(image815))
        VeniceCatalog.entries(all, now).forEach { assertFalse("${it.optString("id")} is current", VeniceCatalog.isStale(it)) }
        assertFalse("another provider's model", VeniceCatalog.isStale(JSONObject().put("id", "openai/gpt-6").put("_api", "chat")))
        fun entry(raw: JSONObject) = dev.flak.ai.data.CatalogEntry(dev.flak.ai.data.ModelEntity("p", raw.getString("id"), raw.getString("id"), raw.toString(), false), ModelInfo.parse(raw), "P")
        val video = JSONObject().put("id", "v").put("_api", "videos").put("supported_durations", JSONArray().put(5))
        val current = VeniceCatalog.entries(all, now).map(::entry) + entry(video)
        val text = dev.flak.ai.data.ModelSlot.TEXT
        assertFalse(dev.flak.ai.ui.models.catalogIsOlderThanTheApp(current, text))
        assertTrue("from the text picker too", dev.flak.ai.ui.models.catalogIsOlderThanTheApp(current + entry(text812), text))
        val noVideo = VeniceCatalog.entries(all, now).map(::entry).filter { it.info.api != ModelApi.VIDEOS }
        assertFalse("no video models is the video picker's question only", dev.flak.ai.ui.models.catalogIsOlderThanTheApp(noVideo, text))
        assertTrue(dev.flak.ai.ui.models.catalogIsOlderThanTheApp(noVideo, dev.flak.ai.data.ModelSlot.VIDEO))
    }

    @Test fun onlyARefusedKeyStopsTheCatalog() = runBlocking {
        fun serve(keyStatus: Int) {
            TestServer.handler = { r ->
                when {
                    r.path!!.contains("api_keys/rate_limits") -> MockResponse().setResponseCode(keyStatus).setBody("{\"error\":\"x\"}")
                    r.path!!.endsWith("/models?type=all") -> MockResponse().setBody(fixture("models_all.json"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        serve(500)
        assertTrue("a key-status listing that is down leaves the catalog", client.models(provider).isNotEmpty())
        serve(404)
        assertTrue(client.models(provider).isNotEmpty())
        serve(401)
        assertTrue(runCatching { client.models(provider) }.isFailure)
    }
}
