package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ChatRequest
import dev.flak.ai.domain.Dialect
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.domain.StreamParser
import dev.flak.ai.network.CloudflareWorkersAi
import dev.flak.ai.network.ConnectionStatus
import dev.flak.ai.network.ConnectionStep
import dev.flak.ai.network.ProviderClient
import dev.flak.ai.testing.FakeCredentials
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

/**
 * Cloudflare Workers AI through its OpenAI-compatible base URL. Chat answered 200, but the
 * connection test and the model catalog asked `…/ai/v1/models`, which Workers AI does not serve:
 * its 404 was shown as «Unsupported endpoint» and no model could be chosen.
 */
@RunWith(RobolectricTestRunner::class)
class CloudflareWorkersAiTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val credentials by lazy { FakeCredentials(context) }
    private val client by lazy { ProviderClient(credentials, TestServer.client()) }
    private val account = "0123456789abcdef"
    private val base by lazy { "https://${TestServer.CLOUDFLARE_HOST}:${TestServer.server.port}/client/v4/accounts/$account/ai/v1" }
    private val provider by lazy { ProviderEntity(id = "cf", name = "Cloudflare Workers AI", baseUrl = base).also { credentials.put(it.id, "cf-token") } }

    private fun model(name: String, task: String, context: String? = null) = JSONObject()
        .put("id", java.util.UUID.randomUUID().toString()).put("name", name).put("description", "$name model")
        .put("task", JSONObject().put("name", task))
        .put("properties", JSONArray().apply { context?.let { put(JSONObject().put("property_id", "context_window").put("value", it)) } })

    private fun page(vararg models: JSONObject) = MockResponse().setBody(JSONObject().put("success", true).put("errors", JSONArray()).put("result", JSONArray(models.toList())).toString())

    @Before fun before() = TestServer.reset()
    @After fun after() = TestServer.reset()

    @Test
    fun theAccountIsReadOnlyFromAWorkersAiOpenAiBase() {
        assertEquals("https://api.cloudflare.com/client/v4/accounts/abc/ai/v1".let { CloudflareWorkersAi.accountBase(it) }, "https://api.cloudflare.com/client/v4/accounts/abc")
        assertEquals("https://api.cloudflare.com/client/v4/accounts/abc", CloudflareWorkersAi.accountBase("https://api.cloudflare.com/client/v4/accounts/abc/ai/v1/"))
        assertNull(CloudflareWorkersAi.accountBase("https://api.openai.com/v1"))
        assertNull(CloudflareWorkersAi.accountBase("https://openrouter.ai/api/v1"))
        assertNull("AI Gateway has its own paths", CloudflareWorkersAi.accountBase("https://gateway.ai.cloudflare.com/v1/abc/gw/workers-ai/v1"))
        // What people paste is read as the same account (the native …/ai/run route included).
        assertEquals("https://api.cloudflare.com/client/v4/accounts/abc", CloudflareWorkersAi.accountBase("https://api.cloudflare.com/client/v4/accounts/abc/ai/run"))
    }

    @Test
    fun everyPastedFormOfTheWorkersAiUrlJoinsTheEndpointsOnce() {
        val root = "https://api.cloudflare.com/client/v4/accounts/abc/ai/v1"
        for (pasted in listOf(root, "$root/", "$root/chat/completions", "$root/chat/completions/", "$root/models", "$root/embeddings",
                "https://api.cloudflare.com/client/v4/accounts/abc", "https://api.cloudflare.com/client/v4/accounts/abc/ai",
                "https://api.cloudflare.com/client/v4/accounts/abc/ai/run/@cf/meta/llama-3.1-8b-instruct", "https://API.cloudflare.com/client/v4/accounts/abc/ai/v1"))
            assertEquals(pasted, root, CloudflareWorkersAi.openAiBase(pasted)?.replace("API.cloudflare.com", "api.cloudflare.com"))
        for (other in listOf("https://api.openai.com/v1", "https://openrouter.ai/api/v1", "https://gateway.ai.cloudflare.com/v1/abc/gw/workers-ai/v1",
                "https://api.cloudflare.com/client/v4/zones/abc", "https://example.com/client/v4/accounts/abc/ai/v1"))
            assertNull(other, CloudflareWorkersAi.openAiBase(other))
    }

    private fun verify(status: String = "active") = MockResponse().setBody(JSONObject().put("success", true).put("errors", JSONArray())
        .put("result", JSONObject().put("id", "t1").put("status", status)).toString())

    private fun completion() = MockResponse().setBody("""{"id":"c0","object":"chat.completion","model":"m","choices":[{"index":0,"message":{"role":"assistant","content":"p"},"finish_reason":"length"}],"usage":{"prompt_tokens":1,"completion_tokens":1}}""")

    private fun error(code: Int, cfCode: Int, message: String) = MockResponse().setResponseCode(code)
        .setBody("""{"success":false,"errors":[{"code":$cfCode,"message":"$message"}],"result":null}""")

    private val accountPath = "/client/v4/accounts/$account"

    @Test
    fun theConnectionCheckSeparatesKeyModelsAndGeneration() = runBlocking {
        TestServer.handler = { r ->
            val path = r.path!!
            when {
                path == "$accountPath/tokens/verify" -> verify()
                path.startsWith("$accountPath/ai/models/search") -> page(model("@cf/meta/llama-3.1-8b-instruct", "Text Generation"), model("@cf/baai/bge-m3", "Text Embeddings"))
                path == "$accountPath/ai/v1/chat/completions" -> completion()
                else -> error(404, 7000, "No route for that URI")
            }
        }
        val result = client.testConnection(provider)
        assertEquals(result.detail, ConnectionStatus.Connected, result.status)
        assertEquals(listOf(ConnectionStep.Kind.AUTH to true, ConnectionStep.Kind.MODELS to true, ConnectionStep.Kind.GENERATION to true),
            result.steps.map { it.kind to it.ok })
        assertTrue(result.catalogAvailable)
        val probe = TestServer.requests.single { it.path!!.endsWith("/chat/completions") }
        val body = JSONObject(probe.body.readUtf8())
        assertEquals("the first text model, not the embedding one", "@cf/meta/llama-3.1-8b-instruct", body.getString("model"))
        assertEquals("the cheapest possible generation", 1, body.getInt("max_tokens"))
        assertFalse(body.getBoolean("stream"))
        assertTrue("never GET /ai/v1/models", TestServer.requests.none { it.path!!.endsWith("/ai/v1/models") })
        assertTrue(TestServer.requests.all { it.getHeader("Authorization") == "Bearer cf-token" })
    }

    @Test
    fun aUserTokenIsVerifiedOnTheUserRoute() = runBlocking {
        TestServer.handler = { r ->
            val path = r.path!!
            when {
                path == "$accountPath/tokens/verify" -> error(401, 1000, "Invalid API Token")
                path == "/client/v4/user/tokens/verify" -> verify()
                path.startsWith("$accountPath/ai/models/search") -> page(model("@cf/meta/llama-3.1-8b-instruct", "Text Generation"))
                path.endsWith("/chat/completions") -> completion()
                else -> error(404, 7000, "No route for that URI")
            }
        }
        val result = client.testConnection(provider)
        assertEquals(result.detail, ConnectionStatus.Connected, result.status)
        assertEquals(true, result.steps.first { it.kind == ConnectionStep.Kind.AUTH }.ok)
    }

    @Test
    fun aKeyThatIsNotActiveStopsBeforeAnyModelOrPaidRequest() = runBlocking {
        TestServer.handler = { r -> if (r.path!!.endsWith("/tokens/verify")) verify("expired") else completion() }
        val result = client.testConnection(provider)
        assertEquals(ConnectionStatus.InvalidKey, result.status)
        assertTrue(result.detail, result.detail.contains("expired"))
        assertFalse(result.catalogAvailable)
        assertTrue("no catalog and no generation request", TestServer.requests.all { it.path!!.endsWith("/tokens/verify") })
    }

    @Test
    fun anUnreadableCatalogIsNotAnInvalidKeyAndHandAddedModelsStillGenerate() = runBlocking {
        TestServer.handler = { r ->
            val path = r.path!!
            when {
                path.endsWith("/tokens/verify") -> verify()
                path.contains("/ai/models/search") -> error(403, 10000, "Authentication error")
                path.endsWith("/ai/v1/chat/completions") -> completion()
                else -> error(404, 7000, "No route for that URI")
            }
        }
        val result = client.testConnection(provider, probeModel = "@cf/qwen/qwen3-30b-a3b-fp8")
        assertEquals(result.detail, ConnectionStatus.Connected, result.status)
        assertFalse("stored models must not be replaced by an empty list", result.catalogAvailable)
        assertEquals(false, result.steps.first { it.kind == ConnectionStep.Kind.MODELS }.ok)
        assertEquals(true, result.steps.first { it.kind == ConnectionStep.Kind.GENERATION }.ok)
        assertEquals("@cf/qwen/qwen3-30b-a3b-fp8", JSONObject(TestServer.requests.single { it.path!!.endsWith("/chat/completions") }.body.readUtf8()).getString("model"))

        TestServer.reset()
        TestServer.handler = { r -> if (r.path!!.endsWith("/tokens/verify")) verify() else error(403, 10000, "Authentication error") }
        val noModel = client.testConnection(provider)
        assertEquals(ConnectionStatus.Connected, noModel.status)
        assertNull("generation not checked without a model", noModel.steps.first { it.kind == ConnectionStep.Kind.GENERATION }.ok)
        assertTrue(TestServer.requests.none { it.path!!.endsWith("/chat/completions") })
    }

    @Test
    fun generationErrorsAreClassified() = runBlocking {
        fun run(chat: MockResponse): ConnectionStatus {
            TestServer.reset()
            TestServer.handler = { r ->
                when {
                    r.path!!.endsWith("/tokens/verify") -> verify()
                    r.path!!.contains("/ai/models/search") -> page(model("@cf/meta/llama-3.1-8b-instruct", "Text Generation"))
                    else -> chat
                }
            }
            return runBlocking { client.testConnection(provider).status }
        }
        assertEquals(ConnectionStatus.Unsupported, run(error(404, 7000, "No route for that URI")))
        assertEquals(ConnectionStatus.RateLimited, run(error(429, 3036, "Account limited")))
        assertEquals(ConnectionStatus.InvalidKey, run(error(403, 10000, "Authentication error")))
        assertEquals(ConnectionStatus.Failed, run(error(400, 5007, "No such model")))
    }

    @Test
    fun aPastedChatEndpointStreamsFromTheRightRoute() = runBlocking {
        val pasted = provider.copy(id = "cf2", baseUrl = "$base/chat/completions").also { credentials.put(it.id, "cf-token") }
        TestServer.handler = { r ->
            if (r.path == "$accountPath/ai/v1/chat/completions") TestServer.sse(
                """{"choices":[{"index":0,"delta":{"content":"Так"}}]}""",
                """{"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""", "[DONE]")
            else error(404, 7000, "No route for that URI")
        }
        val events = client.chat(pasted, ChatRequest("@cf/meta/llama-3.1-8b-instruct", JSONArray().put(JSONObject().put("role", "user").put("content", "?")))).toList()
        assertEquals("Так", events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value })
        val sent = TestServer.requests.single()
        assertEquals("the endpoint is joined once", "$accountPath/ai/v1/chat/completions", sent.path)
        assertTrue(JSONObject(sent.body.readUtf8()).getBoolean("stream"))
        assertEquals("Bearer cf-token", sent.getHeader("Authorization"))
    }

    @Test
    fun theConnectionTestListsTheModelsTheOpenAiEndpointsCanRun() = runBlocking {
        TestServer.handler = { r ->
            when {
                r.path!!.endsWith("/tokens/verify") -> verify()
                r.path!!.endsWith("/ai/v1/chat/completions") -> completion()
                r.path!!.startsWith("/client/v4/accounts/$account/ai/models/search") -> page(
                    model("@cf/openai/gpt-oss-20b", "Text Generation", "128000"),
                    model("@cf/baai/bge-m3", "Text Embeddings"),
                    model("@cf/black-forest-labs/flux-1-schnell", "Text-to-Image"),
                )
                else -> MockResponse().setResponseCode(404).setBody("""{"success":false,"errors":[{"code":7000,"message":"No route for that URI"}]}""")
            }
        }
        val result = client.testConnection(provider)
        assertEquals(result.detail, ConnectionStatus.Connected, result.status)
        assertEquals(2, result.models)
        val models = client.models(provider).associateBy { it.id }
        assertEquals(setOf("@cf/openai/gpt-oss-20b", "@cf/baai/bge-m3"), models.keys)
        assertEquals(128000, models.getValue("@cf/openai/gpt-oss-20b").context)
        val requests = TestServer.requests.map { it.path!! }
        assertTrue("never the missing OpenAI models route", requests.none { it.endsWith("/ai/v1/models") })
        assertTrue(TestServer.requests.all { it.getHeader("Authorization") == "Bearer cf-token" })
    }

    @Test
    fun everyPageOfTheCatalogIsRead() = runBlocking {
        TestServer.handler = { r ->
            val pageNo = Regex("page=(\\d+)").find(r.path!!.substringAfter("per_page"))?.groupValues?.get(1)?.toInt() ?: 1
            if (pageNo == 1) page(*(0 until CloudflareWorkersAi.PAGE_SIZE).map { model("@cf/vendor/model-$it", "Text Generation") }.toTypedArray())
            else page(model("@cf/vendor/last", "Text Generation"))
        }
        assertEquals(CloudflareWorkersAi.PAGE_SIZE + 1, client.models(provider).size)
    }

    @Test
    fun aRejectedListIsAnHonestErrorNotUnsupportedEndpoint() = runBlocking {
        TestServer.handler = { MockResponse().setBody("""{"success":false,"errors":[{"code":10000,"message":"Authentication error"}],"result":null}""") }
        val result = client.testConnection(provider)
        assertNotEquals(ConnectionStatus.Unsupported, result.status)
        assertNotEquals(ConnectionStatus.Connected, result.status)
        assertTrue(result.detail, result.detail.contains("Authentication error"))
    }

    @Test
    fun cloudflareErrorEnvelopesShowTheirOwnMessageAndOtherShapesAreUnchanged() {
        assertEquals("Authentication error", dev.flak.ai.domain.providerMessage("""{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}"""))
        assertEquals("bad key", dev.flak.ai.domain.providerMessage("""{"error":{"message":"bad key"},"errors":[{"message":"ignored"}]}"""))
        assertEquals("plain", dev.flak.ai.domain.providerMessage("""{"message":"plain"}"""))
    }

    @Test
    fun otherOpenAiCompatibleProvidersAndAnExplicitPathKeepTheirModelsRoute() = runBlocking {
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/models")) MockResponse().setBody("""{"data":[{"id":"some-model"}]}""")
            else MockResponse().setResponseCode(404)
        }
        val generic = ProviderEntity(id = "oa", name = "Compatible", baseUrl = TestServer.namedBaseUrl()).also { credentials.put(it.id, "k") }
        assertEquals(listOf("some-model"), client.models(generic).map { it.id })
        assertTrue(TestServer.requests.last().path!!.endsWith("/v1/models"))
        // A user who set a models path for this Cloudflare base gets exactly that path.
        val custom = provider.copy(modelsPath = "custom/models")
        assertEquals(listOf("some-model"), client.models(custom).map { it.id })
        assertTrue(TestServer.requests.last().path!!.endsWith("/ai/v1/custom/models"))
    }

    @Test
    fun chatGoesToTheOpenAiRouteAndReasoningContentNeverBecomesTheAnswer() = runBlocking {
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/ai/v1/chat/completions")) TestServer.sse(
                """{"id":"c1","object":"chat.completion.chunk","model":"@cf/openai/gpt-oss-20b","choices":[{"index":0,"delta":{"role":"assistant","reasoning_content":"The user greets me. "}}]}""",
                """{"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"reasoning_content":"Reply warmly."}}]}""",
                """{"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"Привіт! "}}]}""",
                """{"id":"c1","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"Чим допомогти?"},"finish_reason":"stop"}]}""",
                """{"id":"c1","object":"chat.completion.chunk","choices":[],"usage":{"prompt_tokens":12,"completion_tokens":20,"total_tokens":32}}""",
                "[DONE]",
            ) else MockResponse().setResponseCode(404)
        }
        val messages = JSONArray().put(JSONObject().put("role", "user").put("content", "Привіт"))
        val events = client.chat(provider, ChatRequest("@cf/openai/gpt-oss-20b", messages)).toList()
        assertEquals("Привіт! Чим допомогти?", events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value })
        assertTrue("reasoning is reported separately", events.filterIsInstance<StreamEvent.Reasoning>().sumOf { it.characters } > 0)
        assertTrue(events.filterIsInstance<StreamEvent.Text>().none { it.value.contains("Reply warmly") || it.value.contains("greets") })
        val sent = TestServer.requests.single { it.path!!.endsWith("/chat/completions") }
        assertEquals("POST", sent.method)
        assertEquals("@cf/openai/gpt-oss-20b", JSONObject(sent.body.readUtf8()).getString("model"))
    }

    @Test
    fun aNonStreamingWorkersAiMessageKeepsReasoningOutOfTheText() {
        // The shape a plain POST returns: content and reasoning_content side by side.
        val parser = StreamParser(Dialect.OPENAI_COMPATIBLE)
        val events = parser.accept("""{"id":"c2","object":"chat.completion","model":"@cf/openai/gpt-oss-20b","choices":[{"index":0,"message":{"role":"assistant","content":"Готово.","reasoning_content":"Think step by step first."},"finish_reason":"stop"}],"usage":{"prompt_tokens":5,"completion_tokens":9}}""") + parser.finish()
        assertEquals("Готово.", events.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value })
        assertTrue(events.filterIsInstance<StreamEvent.Reasoning>().isNotEmpty())
        // Reasoning alone is never promoted to an answer unless the model closed a think block.
        val onlyThinking = StreamParser(Dialect.OPENAI_COMPATIBLE)
        val thinking = onlyThinking.accept("""{"choices":[{"index":0,"message":{"role":"assistant","content":null,"reasoning_content":"Still thinking"},"finish_reason":"length"}]}""") + onlyThinking.finish()
        assertTrue(thinking.filterIsInstance<StreamEvent.Text>().isEmpty())
    }
}
