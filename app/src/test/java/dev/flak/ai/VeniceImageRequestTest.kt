package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.ParamSpec
import dev.flak.ai.network.ImageRequest
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.network.VeniceImages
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
 * VEN-03: an `image/generate` request carries only what the chosen model's constraints publish (live catalog of 2026-11-14):
 * Qwen Image 3 takes aspect ratios and 1K/2K, never width/height; Z-Image Turbo and Venice SD35 are pixel models (divisor 8 and
 * 16, steps up to 8 and 30); Seedream 5.5 takes a transparent background; Grok Imagine low/medium quality.
 */
@RunWith(RobolectricTestRunner::class)
class VeniceImageRequestTest {
    private val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
    private val models by lazy {
        val data = JSONObject(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText()).getJSONArray("data")
        VeniceCatalog.entries(data, now).map { ModelInfo.parse(it, true) }.associateBy { it.id }
    }
    private fun body(id: String, params: JSONObject): JSONObject { val m = models.getValue(id); return VeniceImages.generateBody(m.raw, m.id, "a photo", params) }
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10)
    private val webp = "RIFF".toByteArray() + byteArrayOf(0, 0, 0, 0) + "WEBPVP8 ".toByteArray()

    @Test fun eachModelOffersOnlyItsOwnParameters() {
        fun names(id: String) = models.getValue(id).params.map { it.name }.toSet()
        val qwen = names("qwen-image-3")
        assertTrue(qwen.containsAll(setOf("aspect_ratio", "resolution", "steps", "safe_mode")))
        assertFalse("an aspect-ratio model never offers width/height", "width" in qwen || "height" in qwen)
        assertFalse("no quality tiers listed", "quality" in qwen)
        assertFalse("no transparent background", "transparent_background" in qwen)
        val turbo = names("z-image-turbo")
        assertTrue(turbo.containsAll(setOf("width", "height")))
        assertFalse("a pixel model never offers an aspect ratio", "aspect_ratio" in turbo)
        assertEquals(8.0, (models.getValue("z-image-turbo").param("steps") as ParamSpec.Range).max, 0.0)
        assertTrue("transparent_background" in names("seedream-v5-5"))
        assertEquals(listOf("low", "medium"), (models.getValue("grok-imagine-image-2-0").param("quality") as ParamSpec.Choice).values)
        val edit = names("qwen-edit-uncensored")
        assertTrue("input_references" in edit && "aspect_ratio" in edit)
        assertFalse("an edit model takes no generate-only field", "steps" in edit || "format" in edit || "variants" in edit)
    }

    @Test fun anAspectRatioModelGetsARatioItListsNeverWidthAndHeight() {
        val b = body("qwen-image-3", JSONObject().put("aspect_ratio", "3:4").put("width", 1024).put("height", 1024).put("quality", "high").put("foo", 1))
        assertEquals("3:4", b.getString("aspect_ratio"))
        assertFalse(b.has("width") || b.has("height"))
        assertFalse("quality is not one of its fields", b.has("quality"))
        assertFalse("nothing unknown", b.has("foo"))
        assertEquals("the nearest ratio it lists", "9:16", body("qwen-image-3", JSONObject().put("aspect_ratio", "9:21")).getString("aspect_ratio"))
        assertEquals("a size becomes its ratio", "2:3", body("qwen-image-3", JSONObject().put("size", "1024x1536")).getString("aspect_ratio"))
        assertFalse("«size» itself is never sent", body("qwen-image-3", JSONObject().put("size", "1024x1536")).has("size"))
    }

    @Test fun aPixelModelGetsWidthAndHeightInItsDivisorAndStepsWithinItsMaximum() {
        val b = body("z-image-turbo", JSONObject().put("aspect_ratio", "3:4").put("steps", 30))
        assertFalse(b.has("aspect_ratio"))
        val w = b.getInt("width"); val h = b.getInt("height")
        assertTrue("$w×$h", w % 8 == 0 && h % 8 == 0 && w < h && maxOf(w, h) <= VeniceImages.MAX_SIDE)
        assertEquals(3.0 / 4, w.toDouble() / h, 0.02)
        assertEquals("steps capped at its maximum", 8, b.getInt("steps"))
        val sd = body("venice-sd35", JSONObject().put("size", "1536x1024"))
        assertTrue(sd.getInt("width") % 16 == 0 && sd.getInt("height") % 16 == 0 && sd.getInt("width") > sd.getInt("height"))
        val asked = body("z-image-turbo", JSONObject().put("width", 768).put("height", 1024))
        assertEquals("width and height the user set stay", 768, asked.getInt("width"))
    }

    /**
     * Verify of 8.6.15: an entry saved before 8.6.15 (or added by hand) has the `aspect_ratio` enum but no `venice_constraints`; the
     * ratio the photo pipeline sets must not bring width/height with it (Qwen answers 400 to both).
     */
    @Test fun anEntrySavedBeforeTheConstraintsKeepsItsRatioAndNeverGetsWidthAndHeight() {
        val stale = JSONObject().put("id", "qwen-image-3").put("_api", "images").put("venice_type", "image")
            .put("supported_parameters", JSONObject()
                .put("aspect_ratio", JSONObject().put("type", "enum").put("values", JSONArray().put("1:1").put("9:16").put("3:4")))
                .put("safe_mode", JSONObject().put("type", "boolean")))
        val b = VeniceImages.generateBody(stale, "qwen-image-3", "a photo", JSONObject().put("aspect_ratio", "3:4"))
        assertEquals("3:4", b.getString("aspect_ratio"))
        assertFalse("$b", b.has("width") || b.has("height"))
        assertEquals("the nearest ratio it declares", "9:16", VeniceImages.generateBody(stale, "qwen-image-3", "a photo", JSONObject().put("aspect_ratio", "9:21")).getString("aspect_ratio"))
    }

    @Test fun aTransparentBackgroundOnlyWhereSupportedAndNeverInJpeg() {
        val seedream = body("seedream-v5-5", JSONObject().put("transparent_background", true).put("format", "jpeg"))
        assertTrue(seedream.getBoolean("transparent_background"))
        assertEquals("png", seedream.getString("format"))
        assertFalse(body("qwen-image-3", JSONObject().put("transparent_background", true)).has("transparent_background"))
        assertEquals("medium", body("grok-imagine-image-2-0", JSONObject().put("quality", "medium")).getString("quality"))
    }

    @Test fun safeModeIsTheUsersAndOffByDefault() {
        assertFalse(body("lustify-v8", JSONObject()).getBoolean("safe_mode"))
        assertTrue(body("lustify-v8", JSONObject().put("safe_mode", true)).getBoolean("safe_mode"))
    }

    @Test fun picturesAreTypedByTheirBytesAndANonPictureIsLeftOut() {
        val enc = java.util.Base64.getEncoder()
        val answer = JSONObject().put("images", JSONArray().put(enc.encodeToString(webp)).put(enc.encodeToString("<html>oops</html>".toByteArray())).put(enc.encodeToString(png)))
            .put("content_policy_violation_count", 1)
        val pictures = VeniceImages.generated(answer, "png")
        assertEquals("a partial answer keeps what came", listOf("image/webp", "image/png"), pictures.map { it.first })
        assertTrue(pictures[0].second.startsWith("data:image/webp;base64,"))
        assertNull(VeniceImages.picture(ByteArray(0)))
    }

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val credentials by lazy { FakeCredentials(context) }
    private val client by lazy { ProviderClient(credentials, TestServer.client()) }
    private val provider by lazy {
        ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST)).also { credentials.put(it.id, "venice-key") }
    }
    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test fun theRequestSentCarriesOnlyTheModelsFields() = runBlocking {
        var sent = JSONObject()
        TestServer.handler = { r ->
            sent = JSONObject(r.body.readUtf8())
            MockResponse().setBody(JSONObject().put("images", JSONArray().put(java.util.Base64.getEncoder().encodeToString(png))).put("timing", JSONObject()).toString())
        }
        val result = client.generateImages(provider, ImageRequest(models.getValue("qwen-image-3"), "a photo",
            parameters = JSONObject().put("aspect_ratio", "3:4").put("size", "1024x1024"), rawParameters = "{\"steps\":40}"))
        assertEquals(setOf("model", "prompt", "format", "safe_mode", "aspect_ratio", "steps"), sent.keys().asSequence().toSet())
        assertEquals("image/png", result.images.single().first)
        // A field the model does not take, set by hand, is refused before anything paid is sent.
        val before = TestServer.requests.size
        val refused = runCatching { client.generateImages(provider, ImageRequest(models.getValue("qwen-image-3"), "a photo", rawParameters = "{\"width\":512}")) }.exceptionOrNull()
        assertTrue("$refused", refused is IllegalArgumentException)
        assertEquals(before, TestServer.requests.size)
    }

    /**
     * IMG-134 / IMG-156: her photo is asked at 2K whenever a generator offers 2K (else the largest size at its smallest price),
     * while FAST asks its smallest size (`1K`), and Seedream 4.x keeps 4K.
     */
    @Test fun aPhotoIsAskedAtItsLargestSizeThatCostsNoMore() {
        val c = dev.flak.ai.domain.character.CharacterImagePromptCompiler
        fun res(id: String, profile: String = "BALANCED") = c.parameters(profile, "PORTRAIT", models.getValue(id)).optString("resolution")
        assertEquals("2K at the 1K price", "2K", res("qwen-image-3-edit"))
        assertEquals("2K costs as 1K, 4K more", "2K", res("minimax-h3-image-edit"))
        assertEquals("IMG-156: 2K-capable generator gets 2K under BALANCED too", "2K", res("qwen-image-3-pro-edit"))
        assertEquals("the user's FAST asks its smallest", "1K", res("qwen-image-3-pro-edit", "FAST"))
        assertEquals("the user's HIGH asks its largest", "2K", res("qwen-image-3-pro-edit", "HIGH"))
        assertEquals("IMG-142: Seedream 5.5 on Venice asks 2K like 5 Pro", "2K", res("seedream-v5-5"))
        val seedream4 = ModelInfo.parse(JSONObject().put("id", "bytedance-seed/seedream-4.5").put("_api", "images")
            .put("supported_parameters", JSONObject().put("resolution", JSONObject().put("type", "enum").put("values", JSONArray().put("2K").put("4K")))), true)
        // T2 (2026-12-03): Seedream 4.x at 4K came out over-smoothed; 2K like the rest.
        assertEquals("2K", c.parameters("BALANCED", "PORTRAIT", seedream4).optString("resolution"))
        // IMG-141 / IMG-156: Seedream 5 Pro and all other 2K-capable Venice edit models ask 2K under BALANCED; FAST asks 1K.
        val pro = JSONObject(models.getValue("qwen-image-3-pro-edit").raw.toString())
        val proEdit = VeniceCatalog.entries(JSONArray().put(JSONObject(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText())
            .getJSONArray("data").let { data -> (0 until data.length()).map { data.getJSONObject(it) }.first { it.getString("id") == "qwen-image-3-pro-edit" } }
            .put("id", "seedream-v5-pro-edit").put("name", "Seedream V5 Pro").also { e ->
                e.getJSONObject("model_spec").getJSONObject("pricing").put("resolutions", JSONObject()
                    .put("1K", JSONObject().put("usd", 0.06)).put("2K", JSONObject().put("usd", 0.11)))
            }), now).map { ModelInfo.parse(it, true) }.single()
        assertEquals("2K", c.parameters("BALANCED", "PORTRAIT", proEdit).optString("resolution"))
        assertEquals("1K", c.parameters("FAST", "PORTRAIT", proEdit).optString("resolution"))
        assertEquals("2K", c.parameters("BALANCED", "PORTRAIT", ModelInfo.parse(pro, true)).optString("resolution"))
        val body = VeniceImages.editBody("qwen-image-3-edit", "a photo", listOf("data:image/png;base64,AA=="), c.parameters("BALANCED", "PORTRAIT", models.getValue("qwen-image-3-edit")))
        assertEquals("the edit request carries it", "2K", body.getString("resolution"))
        assertEquals("3:4", body.getString("aspect_ratio"))
    }

    // VEN-08: an edit model with Venice's prompt-optimization thinking is asked to skip it; one without it gets no such field.
    @Test
    fun anEditModelThatRewritesThePromptIsAskedNotTo() {
        val now = System.currentTimeMillis()
        val data = JSONObject(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText()).getJSONArray("data")
        val models = VeniceCatalog.entries(data, now).associateBy { it.optString("id") }
        val qwen = models.getValue("qwen-image-3-pro-edit"); val plain = models.getValue("qwen-edit-uncensored")
        assertTrue(VeniceImages.optimizesPrompt(qwen)); assertFalse(VeniceImages.optimizesPrompt(plain))
        val ref = listOf("data:image/png;base64,AA==")
        assertTrue(VeniceImages.editBody("qwen-image-3-pro-edit", "p", ref, JSONObject(), VeniceImages.optimizesPrompt(qwen)).getBoolean("disable_prompt_optimization_thinking"))
        assertFalse(VeniceImages.editBody("qwen-edit-uncensored", "p", ref, JSONObject(), VeniceImages.optimizesPrompt(plain)).has("disable_prompt_optimization_thinking"))
        assertFalse("the user's own raw parameter wins", VeniceImages.editBody("qwen-image-3-pro-edit", "p", ref,
            JSONObject().put("disable_prompt_optimization_thinking", false), true).getBoolean("disable_prompt_optimization_thinking"))
    }
}
