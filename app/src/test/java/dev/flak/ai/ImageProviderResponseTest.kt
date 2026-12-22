package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.network.ImageInput
import dev.flak.ai.network.ImageRequest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.File
import dev.flak.ai.ui.components.saveImageToGallery
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.imageRequestPath
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.TestServer
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageProviderResponseTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val client by lazy { ProviderClient(FakeCredentials(context), TestServer.client()) }
    private val provider get() = ProviderEntity(name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
    private val model = ModelInfo.parse(JSONObject().put("id", "vendor/image-a").put("_api", "images"))

    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test fun seedreamReceivesOpaque2kPngAndTheGalleryKeepsTheReturnedPixels() = runBlocking {
        val width = 1536
        val height = 2048
        val file = File(context.cacheDir, "opaque-2k.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.setHasAlpha(false)
        val random = java.util.Random(37)
        val row = IntArray(width)
        for (y in 0 until height) {
            for (x in row.indices) row[x] = random.nextInt() or 0xff000000.toInt()
            bitmap.setPixels(row, 0, width, 0, y, width, 1)
        }
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        assertTrue(file.length() > 4L * 1024 * 1024)
        val reference = ImageInput.dataUrl("image/png|${file.absolutePath}")
        // A separate response makes it impossible for an accidental reference echo to pass.
        for (y in 0 until height) bitmap.setPixels(row, 0, width, 0, y, width, 1)
        val response = java.io.ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val encoded = Base64.encodeToString(response, Base64.NO_WRAP)
        TestServer.handler = { MockResponse().setBody("""{"data":[{"b64_json":"$encoded","media_type":"image/png"}]}""") }
        val model = ModelInfo.parse(JSONObject().put("id", "bytedance-seed/seedream-5-0-pro").put("_api", "images"))
        val result = client.generateImages(provider, ImageRequest(model, "portrait", references = listOf(reference)))
        val request = JSONObject(TestServer.requests.single().body.clone().readUtf8())
        val wire = request.getJSONArray("input_references").getJSONObject(0).getJSONObject("image_url").getString("url")
        assertTrue(wire.startsWith("data:image/png;base64,"))
        assertFalse(ImageInput.prepare(file).reencoded)
        val payload = Base64.decode(wire.substringAfter(','), Base64.DEFAULT)
        assertTrue(BitmapFactory.decodeFile(file.path).sameAs(BitmapFactory.decodeByteArray(payload, 0, payload.size)))
        assertEquals("png", request.getString("output_format"))
        val (mime, stored) = dev.flak.ai.domain.MediaStore(context).store(result.images.single().second)
        assertEquals("image/png", mime)
        val uri = saveImageToGallery(context, stored, mime)
        val saved = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val original = BitmapFactory.decodeByteArray(response, 0, response.size)
        assertTrue(original.sameAs(BitmapFactory.decodeFile(stored.path)))
        assertTrue(original.sameAs(BitmapFactory.decodeByteArray(saved, 0, saved.size)))
        assertArrayEquals(stored.readBytes(), saved)
    }

    @Test fun legacyOpenRouterImagePathUsesCurrentImagesEndpointWithoutChangingCustomPaths() {
        assertEquals("images", imageRequestPath(provider))
        assertEquals("custom/images", imageRequestPath(provider.copy(imagePath = "custom/images")))
        assertEquals("images/generations", imageRequestPath(provider.copy(baseUrl = "https://other.example/v1")))
    }

    @Test fun successfulImageResponseReportsStatusAndCountWithoutSendingPromptToDiagnostics() = runBlocking {
        TestServer.handler = { MockResponse().setBody("""{"data":[{"b64_json":"AQID","media_type":"image/png"}]}""") }
        val stages = mutableMapOf<String, Long>()
        val details = mutableMapOf<String, String>()
        val result = client.generateImages(provider, ImageRequest(model, "private prompt", networkStage = { key, value -> stages[key] = value },
            responseMetadata = { key, value -> details[key] = value }))
        assertEquals(1, result.images.size)
        assertEquals(200L, stages["httpStatus"])
        assertEquals(1L, stages["imageCount"])
        assertEquals("data", details["schema"])
        assertEquals("1", details["hasData"])
        assertEquals("/v1/images", TestServer.requests.single().path)
    }

    @Test fun pendingBodyIsRecognizedWithoutGuessingACompletedImageOrRetrying() = runBlocking {
        TestServer.handler = { MockResponse().setBody("""{"id":"gen-42","status":"pending","data":[]}""") }
        val details = mutableMapOf<String, String>()
        val error = runCatching {
            client.generateImages(provider, ImageRequest(model, "private prompt", responseMetadata = { key, value -> details[key] = value }))
        }.exceptionOrNull() as ApiFailure
        // The audit of 9.2.4 (B-06): a job the provider accepted and is still running is an ambiguous delivery (blocks a blind
        // re-send), never «unsupported». Still nothing guessed and no second request.
        assertEquals("RecoveryRequired", error.kind)
        assertEquals("pending", details["providerStatus"])
        assertEquals("gen-42", details["generationId"])
        assertEquals(1, TestServer.requests.size)
    }

    @Test fun successfulHttpWithoutImageIsClassifiedAsProviderEmptyResponse() = runBlocking {
        TestServer.handler = { MockResponse().setBody("""{"data":[],"status":"completed"}""") }
        val stages = mutableMapOf<String, Long>()
        val error = runCatching {
            client.generateImages(provider, ImageRequest(model, "private prompt", networkStage = { key, value -> stages[key] = value }))
        }.exceptionOrNull() as ApiFailure
        assertEquals("EmptyResponse", error.kind)
        assertEquals(200L, stages["httpStatus"])
        assertFalse(error.raw.contains("private prompt"))
    }

    @Test fun malformedSuccessfulResponseAndHttpRejectionHaveDifferentSignals() = runBlocking {
        val stages = mutableMapOf<String, Long>()
        TestServer.handler = { MockResponse().setBody("not json") }
        val request = ImageRequest(model, "private prompt", networkStage = { key, value -> stages[key] = value })
        val parseError = runCatching { client.generateImages(provider, request) }.exceptionOrNull() as ApiFailure
        assertEquals("ProviderError", parseError.kind)
        assertEquals(1L, stages["responseParseError"])
        TestServer.handler = { MockResponse().setResponseCode(429).setBody("""{"error":"rate limit"}""") }
        val rejection = runCatching { client.generateImages(provider, request) }.exceptionOrNull() as ApiFailure
        assertEquals(429, rejection.status)
        assertEquals(429L, stages["httpStatus"])
    }

    @Test fun successfulHttpWithErrorObjectKeepsTheProviderMessageForDiagnosticsWithoutPayloads() = runBlocking {
        val payload = "data:image/png;base64," + "A".repeat(120)
        TestServer.handler = {
            MockResponse().setBody("""{"error":{"code":"moderation_blocked","message":"Prompt flagged by safety filter $payload sk-${"x".repeat(60)}"},"data":[]}""")
        }
        val details = mutableMapOf<String, String>()
        val error = runCatching {
            client.generateImages(provider, ImageRequest(model, "private prompt", responseMetadata = { key, value -> details[key] = value }))
        }.exceptionOrNull() as ApiFailure
        assertEquals("ProviderError", error.kind)
        assertEquals(200, error.status)
        assertEquals("moderation_blocked", details["errorCode"])
        val message = details.getValue("errorMessage")
        assertTrue(message, message.startsWith("Prompt flagged by safety filter"))
        assertFalse(message, message.contains("base64,A"))
        assertFalse(message, message.contains("x".repeat(60)))
        assertTrue(error.raw.contains("moderation_blocked"))
        assertEquals(1, TestServer.requests.size)
    }

    /**
     * IMG-142 (the user, 2026-11-15: «шкіра аі пластик»): OpenRouter answers Seedream 5.x with a JPEG of quality 75 (0.5–1 bit a
     * pixel) unless asked; `output_format: png` gives the picture itself (measured: 5.7 MB PNG against 0.36 MB JPEG at 1536×2048).
     * Seedream 4.5 already comes at quality 95 and other models are not asked; an output format the user set is kept.
     */
    @Test fun seedreamFiveOnOpenRouterIsAskedForThePictureWithoutJpegLoss() = runBlocking {
        TestServer.handler = { MockResponse().setBody("""{"data":[{"b64_json":"AQID","media_type":"image/png"}]}""") }
        fun sent() = JSONObject(TestServer.requests.last().body.clone().readUtf8())
        fun info(id: String) = ModelInfo.parse(JSONObject().put("id", id).put("_api", "images"))
        client.generateImages(provider, ImageRequest(info("bytedance-seed/seedream-5-0-pro"), "prompt"))
        assertEquals("png", sent().optString("output_format"))
        client.generateImages(provider, ImageRequest(info("bytedance-seed/seedream-5-5"), "prompt"))
        assertEquals("png", sent().optString("output_format"))
        client.generateImages(provider, ImageRequest(info("bytedance-seed/seedream-4.5"), "prompt"))
        assertFalse(sent().has("output_format"))
        client.generateImages(provider, ImageRequest(info("openai/gpt-image-2"), "prompt"))
        assertFalse(sent().has("output_format"))
        client.generateImages(provider, ImageRequest(info("bytedance-seed/seedream-5-0-pro"), "prompt", parameters = JSONObject().put("output_format", "jpeg")))
        assertEquals("jpeg", sent().optString("output_format"))
    }

    /** IMG-70: GPT Image 2 on OpenRouter refused Character 1's PNG reference as «unsupported mimetype», the JPEG beside it passed. */
    @Test fun anOpenAiImageModelGetsItsPngReferencesAsJpegOthersAsTheyAre() = runBlocking {
        val bitmap = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.TRANSPARENT) }
        val pngBytes = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val png = "data:image/png;base64," + android.util.Base64.encodeToString(pngBytes, android.util.Base64.NO_WRAP)
        val jpeg = "data:image/jpeg;base64,/9j/AAAA"
        TestServer.handler = { MockResponse().setBody("""{"data":[{"b64_json":"AQID","media_type":"image/png"}]}""") }
        fun sent() = JSONObject(TestServer.requests.last().body.clone().readUtf8()).getJSONArray("input_references")
            .let { refs -> (0 until refs.length()).map { refs.getJSONObject(it).getJSONObject("image_url").getString("url") } }

        val openAi = ModelInfo.parse(JSONObject().put("id", "openai/gpt-image-2").put("_api", "images"))
        client.generateImages(provider, ImageRequest(openAi, "prompt", references = listOf(jpeg, png)))
        val toOpenAi = sent()
        assertEquals(jpeg, toOpenAi[0])
        assertTrue(toOpenAi[1].startsWith("data:image/jpeg;base64,"))
        val decoded = android.util.Base64.decode(toOpenAi[1].substringAfter(','), android.util.Base64.DEFAULT)
        assertEquals(0xFF.toByte(), decoded[0]); assertEquals(0xD8.toByte(), decoded[1])
        val flat = android.graphics.BitmapFactory.decodeByteArray(decoded, 0, decoded.size)
        assertEquals(8, flat.width)
        assertEquals(android.graphics.Color.WHITE, flat.getPixel(4, 4) or 0x00030303)

        client.generateImages(provider, ImageRequest(model, "prompt", references = listOf(jpeg, png)))
        assertEquals(listOf(jpeg, png), sent())

        TestServer.handler = { MockResponse().setBody("""{"choices":[{"message":{"images":[{"image_url":{"url":"data:image/png;base64,AQID"}}]}}]}""") }
        val chatImage = ModelInfo.parse(JSONObject().put("id", "openai/gpt-5-image").put("_api", "chat"))
        client.generateImages(provider, ImageRequest(chatImage, "prompt", references = listOf(png)))
        val parts = JSONObject(TestServer.requests.last().body.clone().readUtf8()).getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        val urls = (0 until parts.length()).map { parts.getJSONObject(it) }.filter { it.optString("type") == "image_url" }.map { it.getJSONObject("image_url").getString("url") }
        assertEquals(1, urls.size)
        assertTrue(urls[0].startsWith("data:image/jpeg;base64,"))
    }
}
