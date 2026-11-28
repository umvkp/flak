package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ChatRequest
import dev.flak.ai.network.ConnectionStatus
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.GenerationOptions
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.normalized
import dev.flak.ai.domain.retryAfterMs
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.network.VeniceCatalog
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import kotlinx.coroutines.flow.toList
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

/** VEN-04: Venice's key check, its own chat fields, its statuses and the wait it names. */
@RunWith(RobolectricTestRunner::class)
class VeniceProviderTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val credentials by lazy { FakeCredentials(context) }
    private val client by lazy { ProviderClient(credentials, TestServer.client()) }
    private val provider by lazy {
        ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST)).also { credentials.put(it.id, "venice-secret-key-123") }
    }
    private val now = java.time.Instant.parse("2026-11-14T12:00:00Z").toEpochMilli()
    private fun model(id: String): ModelInfo {
        val data = JSONObject(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText()).getJSONArray("data")
        return VeniceCatalog.entries(data, now).map { ModelInfo.parse(it) }.single { it.id == id }
    }

    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test fun aWrongKeyIsAnInvalidKeyThoughTheModelListIsOpen() = runBlocking {
        TestServer.handler = { r ->
            when {
                r.path!!.contains("api_keys/rate_limits") -> MockResponse().setResponseCode(401).setBody("{\"error\":\"Authentication failed\"}")
                else -> MockResponse().setBody(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText())
            }
        }
        val result = client.testConnection(provider)
        assertEquals(ConnectionStatus.InvalidKey, result.status)
        assertFalse("the key never shows in what the user reads", result.detail.contains("venice-secret-key-123"))
    }

    private suspend fun chatBody(effort: String?, raw: String = "{}", id: String = "qwen-3-8-27b"): JSONObject {
        var body = JSONObject()
        TestServer.handler = { r ->
            body = JSONObject(r.body.readUtf8())
            TestServer.sse(Fixtures.chunk("ok"), Fixtures.finish(), "[DONE]")
        }
        val m = model(id)
        client.chat(provider, ChatRequest(m.id, JSONArray().put(JSONObject().put("role", "user").put("content", "hi")),
            options = GenerationOptions(reasoningEffort = effort), rawParameters = raw, info = m)).toList()
        return body
    }

    @Test fun veniceAddsNoSystemPromptOfItsOwnAndSkipsThinkingWhenAskedNone() = runBlocking {
        val plain = chatBody(null).getJSONObject("venice_parameters")
        assertFalse(plain.getBoolean("include_venice_system_prompt"))
        assertFalse(plain.has("disable_thinking"))
        assertTrue("no reasoning asked for a model that can think without it", chatBody("none").getJSONObject("venice_parameters").getBoolean("disable_thinking"))
        assertFalse("never for a model that must think", chatBody("none", id = "grok-4-7").getJSONObject("venice_parameters").has("disable_thinking"))
        val own = chatBody(null, raw = "{\"venice_parameters\":{\"include_venice_system_prompt\":true,\"enable_web_search\":\"auto\"}}").getJSONObject("venice_parameters")
        assertTrue("the user's own choice stays", own.getBoolean("include_venice_system_prompt"))
        assertEquals("auto", own.getString("enable_web_search"))
    }

    @Test fun eachStatusHasItsOwnMeaning() = runBlocking {
        fun category(code: Int, body: String) = runBlocking {
            TestServer.handler = { MockResponse().setResponseCode(code).setBody(body) }
            val e = runCatching { client.chat(provider, ChatRequest("x", JSONArray().put(JSONObject().put("role", "user").put("content", "hi")))).toList() }.exceptionOrNull()!!
            FailurePresenter.category(e.normalized("Venice"))
        }
        assertEquals(FailureCategory.AUTH, category(401, "{\"error\":\"Authentication failed\"}"))
        assertEquals(FailureCategory.INSUFFICIENT_BALANCE, category(402, "{\"error\":\"Insufficient USD or Diem balance\"}"))
        assertEquals(FailureCategory.ACCESS_DENIED, category(403, "{\"error\":\"This API key is restricted to configured IP addresses\"}"))
        assertEquals(FailureCategory.MODEL_UNAVAILABLE, category(404, "{\"error\":\"Model not found\"}"))
        assertEquals(FailureCategory.RATE_LIMIT, category(429, "{\"error\":\"Rate limit exceeded\"}"))
        assertEquals(FailureCategory.SERVER, category(500, "{\"error\":\"Inference failed\"}"))
        assertEquals(FailureCategory.MODEL_BUSY, category(503, "{\"error\":\"The model is at capacity\"}"))
        assertEquals("a content violation is the provider's refusal", FailureCategory.CONTENT_BLOCKED,
            category(422, "{\"error\":\"Your prompt violates the content policy of Venice.ai\",\"retryable\":false}"))
    }

    @Test fun theWaitIsReadFromTheHeaders() {
        val t = 1_800_000_000_000L
        assertEquals(2_000L, retryAfterMs({ if (it == "x-ratelimit-reset-requests") (t + 2_000).toString() else null }, t))
        assertEquals("seconds read as seconds", 3_000L, retryAfterMs({ if (it == "x-ratelimit-reset-requests") ((t + 3_000) / 1000).toString() else null }, t))
        assertEquals(5_000L, retryAfterMs({ if (it == "Retry-After") "5" else null }, t))
        assertNull("already past", retryAfterMs({ if (it == "x-ratelimit-reset-requests") (t - 1).toString() else null }, t))
        assertNull(retryAfterMs({ null }, t))
    }

    /** VEN-05: the key, the Authorization header, the prompt and the picture's bytes never reach logcat or an error FlaK keeps. */
    @Test fun noKeyPromptOrPictureInLogsOrErrors() = runBlocking {
        org.robolectric.shadows.ShadowLog.clear()
        val key = "venice-secret-key-123"
        val prompt = "PRIVATE-PROMPT-7f3a she is in the shower"
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 42, 42, 42)
        val b64 = java.util.Base64.getEncoder().encodeToString(png)
        // The provider echoes the key and the prompt back in its error, as some do.
        TestServer.handler = { r ->
            when {
                r.path!!.contains("/chat/completions") -> MockResponse().setResponseCode(401).setBody("{\"error\":\"Invalid key Bearer $key for prompt\"}")
                r.path!!.contains("image/generate") -> MockResponse().setBody(JSONObject().put("images", JSONArray().put(b64)).put("timing", JSONObject()).toString())
                else -> MockResponse().setResponseCode(500).setBody("{\"error\":\"$key\"}")
            }
        }
        val failure = runCatching { client.chat(provider, ChatRequest("x", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))).toList() }.exceptionOrNull()!!
        val kept = (failure as dev.flak.ai.domain.ApiFailure).details + failure.normalized("Venice").let { it.message + it.raw }
        assertFalse("the key is redacted in what FlaK keeps: $kept", kept.contains(key))
        client.generateImages(provider, dev.flak.ai.network.ImageRequest(model("z-image-turbo"), prompt))
        val logs = org.robolectric.shadows.ShadowLog.getLogs().joinToString("\n") { it.tag + ": " + it.msg + (it.throwable?.toString() ?: "") }
        listOf(key, "Bearer", prompt, b64).forEach { assertFalse("«${it.take(12)}…» in logcat", logs.contains(it)) }
    }
}
