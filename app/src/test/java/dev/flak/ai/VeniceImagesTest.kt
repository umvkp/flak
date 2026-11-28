package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.Support
import dev.flak.ai.domain.visual.ImagePromptBudget
import dev.flak.ai.domain.visual.maxReferences
import dev.flak.ai.domain.visual.referenceInput
import dev.flak.ai.network.ImageRequest
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * IMG-50: Venice's own image API (the user, 2026-10-19: «Venice для фото» — Seedream's moderation refused much of what they asked
 * for, and their Venice key was in FlaK). Its catalog lists image and edit models under their own types; a picture without a
 * reference goes to `image/generate`, one with references to `image/multi-edit`, which answers with the picture itself; both get
 * `safe_mode: false` unless the user's own parameters set it.
 */
@RunWith(RobolectricTestRunner::class)
class VeniceImagesTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val credentials by lazy { FakeCredentials(context) }
    private val client by lazy { ProviderClient(credentials, TestServer.client()) }
    private val provider by lazy {
        ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST)).also { credentials.put(it.id, "venice-key") }
    }
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 2, 3, 4)

    private fun list(vararg models: JSONObject) = MockResponse().setBody(JSONObject().put("object", "list").put("data", JSONArray(models.toList())).toString())

    private val imageModel = JSONObject().put("id", "lustify-sdxl").put("type", "image").put("object", "model")
        .put("model_spec", JSONObject().put("name", "Lustify SDXL").put("constraints", JSONObject()
            .put("promptCharacterLimit", 7500).put("aspectRatios", JSONArray().put("1:1").put("9:16")).put("widthHeightDivisor", 8)))
    private val editModel = JSONObject().put("id", "qwen-edit-uncensored").put("type", "inpaint").put("object", "model")
        .put("model_spec", JSONObject().put("name", "Qwen Edit Uncensored").put("constraints", JSONObject()
            .put("promptCharacterLimit", 32768).put("aspectRatios", JSONArray().put("auto").put("9:16")).put("combineImages", true).put("maxInputImages", 3)))

    private fun catalog(): List<ModelInfo> = runBlocking {
        TestServer.handler = { r ->
            when {
                r.path!!.contains("api_keys/rate_limits") -> MockResponse().setBody("{\"data\":{}}")
                r.path!!.endsWith("/models?type=image") -> list(imageModel)
                r.path!!.endsWith("/models?type=inpaint") -> list(editModel)
                r.path!!.endsWith("/models") -> list(JSONObject().put("id", "venice-uncensored").put("type", "text").put("object", "model").put("model_spec", JSONObject()))
                else -> MockResponse().setResponseCode(404)
            }
        }
        client.models(provider).map { ModelInfo.parse(it.raw) }
    }

    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test
    fun theCatalogListsVeniceImageAndEditModels() {
        val models = catalog()
        val image = models.single { it.id == "lustify-sdxl" }
        val edit = models.single { it.id == "qwen-edit-uncensored" }
        assertEquals(ModelApi.IMAGES, image.api)
        assertEquals(ModelApi.IMAGES, edit.api)
        assertTrue(image.capabilities.images && edit.capabilities.images)
        assertEquals("a generation model takes no reference", Support.UNSUPPORTED, image.referenceInput())
        assertEquals("an edit model takes her face", Support.SUPPORTED, edit.referenceInput())
        assertEquals(3, edit.maxReferences())
        assertEquals("the prompt budget reads Venice's own limit", 7500, ImagePromptBudget.limit(image))
        assertTrue("the text model stays", models.any { it.id == "venice-uncensored" && it.api == ModelApi.CHAT })
    }

    @Test
    fun aPictureWithoutAReferenceGoesToGenerateUncensored() = runBlocking {
        val image = catalog().single { it.id == "lustify-sdxl" }
        var body = JSONObject()
        var path = ""
        TestServer.handler = { r ->
            path = r.path!!; body = JSONObject(r.body.readUtf8())
            MockResponse().setBody(JSONObject().put("id", "g1").put("images", JSONArray().put(java.util.Base64.getEncoder().encodeToString(png))).put("timing", JSONObject()).toString())
        }
        val prompt = "Subject: Character 2. " + "a long photographic description. ".repeat(60)
        val result = client.generateImages(provider, ImageRequest(image, prompt, parameters = JSONObject().put("aspect_ratio", "9:16").put("size", "1024x1024")))
        assertTrue(path, path.endsWith("/v1/image/generate"))
        assertEquals("the whole prompt, longer than the OpenAI-compatible 1 500", prompt, body.getString("prompt"))
        assertFalse("no blurring", body.getBoolean("safe_mode"))
        assertEquals("9:16", body.getString("aspect_ratio"))
        assertFalse("only fields the endpoint accepts", body.has("size"))
        assertEquals("data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png), result.images.single().second)
    }

    @Test
    fun herFaceGoesToMultiEditAndThePictureComesBackAsBytes() = runBlocking {
        val edit = catalog().single { it.id == "qwen-edit-uncensored" }
        var body = JSONObject()
        var path = ""
        TestServer.handler = { r ->
            path = r.path!!; body = JSONObject(r.body.readUtf8())
            MockResponse().setHeader("Content-Type", "image/png").setHeader("x-venice-is-blurred", "false").setBody(Buffer().write(png))
        }
        val face = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png)
        val meta = mutableMapOf<String, String>()
        val result = client.generateImages(provider, ImageRequest(edit, "Subject: Character 2 in the shower", listOf(face), responseMetadata = { k, v -> meta[k] = v }))
        assertTrue(path, path.endsWith("/v1/image/multi-edit"))
        assertEquals("qwen-edit-uncensored", body.getString("modelId"))
        assertEquals(face, body.getJSONArray("images").getString(0))
        assertFalse(body.getBoolean("safe_mode"))
        val (mime, url) = result.images.single()
        assertEquals("image/png", mime)
        assertArrayEquals("the picture survives as bytes", png, java.util.Base64.getDecoder().decode(url.substringAfter(',')))
        assertEquals("false", meta["blurred"])
    }

    @Test
    fun theUsersOwnSafeModeWins() = runBlocking {
        val image = catalog().single { it.id == "lustify-sdxl" }
        var body = JSONObject()
        TestServer.handler = { r ->
            body = JSONObject(r.body.readUtf8())
            MockResponse().setBody(JSONObject().put("images", JSONArray().put(java.util.Base64.getEncoder().encodeToString(png))).put("timing", JSONObject()).toString())
        }
        client.generateImages(provider, ImageRequest(image, "a landscape", rawParameters = "{\"safe_mode\":true}"))
        assertTrue(body.getBoolean("safe_mode"))
    }

    @Test
    fun aReferenceToAGenerationModelIsRefusedBeforeAnyRequest() = runBlocking {
        val image = catalog().single { it.id == "lustify-sdxl" }
        val before = TestServer.requests.size
        val face = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(png)
        val failure = runCatching { client.generateImages(provider, ImageRequest(image, "Character 2", listOf(face))) }.exceptionOrNull()
        assertTrue("$failure", failure is ApiFailure && failure.raw.contains("edit model"))
        assertEquals("nothing paid was sent", before, TestServer.requests.size)
    }
}
