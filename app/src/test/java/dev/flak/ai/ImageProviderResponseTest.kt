package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ApiFailure
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.network.ImageRequest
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

@RunWith(RobolectricTestRunner::class)
class ImageProviderResponseTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val client by lazy { ProviderClient(FakeCredentials(context), TestServer.client()) }
    private val provider get() = ProviderEntity(name = "OpenRouter", baseUrl = TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
    private val model = ModelInfo.parse(JSONObject().put("id", "vendor/image-a").put("_api", "images"))

    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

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
        assertEquals("UnsupportedFeature", error.kind)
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
}
