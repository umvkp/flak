package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.domain.ChatRequest
import dev.flak.ai.domain.Dialect
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.domain.StreamParser
import dev.flak.ai.network.CloudflareWorkersAi
import dev.flak.ai.network.ConnectionStatus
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
        assertNull(CloudflareWorkersAi.accountBase("https://api.cloudflare.com/client/v4/accounts/abc/ai/run"))
    }

    @Test
    fun theConnectionTestListsTheModelsTheOpenAiEndpointsCanRun() = runBlocking {
        TestServer.handler = { r ->
            when {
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
