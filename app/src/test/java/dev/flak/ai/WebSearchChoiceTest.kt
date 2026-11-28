package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.LocalTools
import dev.flak.ai.domain.ToolCall
import dev.flak.ai.domain.web.WebService
import dev.flak.ai.domain.web.WebServices
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The search engine and the page reader the user picks are the ones FlaK's tools use, and «Де шукати в чатах →
 * Вибраний пошуковик» makes an OpenRouter chat search through them instead of OpenRouter's own search. Mock server only.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class WebSearchChoiceTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var localTools: LocalTools

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val webOn = ChatSettings.resolve(mapOf("web" to "true"), ChatConfig(), canWeb = true)

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        WebService.entries.forEach { WebServices.endpoints[it] = TestServer.namedBaseUrl() + "/" + it.name.lowercase() }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/firecrawl/search") -> MockResponse().setBody(JSONObject().put("success", true).put("data", JSONObject().put("web",
                    JSONArray().put(JSONObject().put("url", "https://fc.example/a").put("title", "FC").put("description", "FIRECRAWL_HIT")))).toString())
                r.path!!.contains("/tabstack") -> MockResponse().setBody(JSONObject().put("url", "https://example.com/x").put("content", "TABSTACK_TEXT " + "x".repeat(40))
                    .put("metadata", JSONObject().put("title", "Page")).toString())
                r.path!!.endsWith("/chat/completions") && body.contains("\"stream\":true") -> { bodies += body; TestServer.sse(Fixtures.chunk("Ага."), Fixtures.finish(), "[DONE]") }
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            prefs.removeWithPrefix("searchBackend", "searchEndpoint", "webReader", "webSearchVia", "web.")
            prefs.set("searchBackend", WebService.FIRECRAWL.id)
            credentials.put(WebService.FIRECRAWL.secretId, "fc-key")
        }
    }

    @After fun tearDown() {
        WebServices.endpoints.clear()
        runBlocking { prefs.removeWithPrefix("searchBackend", "searchEndpoint", "webReader", "webSearchVia", "web.") }
    }

    @Test fun theWebSearchToolSearchesThroughTheChosenEngine() = runBlocking {
        assertTrue(localTools.searchConfigured())
        val out = JSONArray(localTools.run(ToolCall("1", "web_search", JSONObject().put("query", "новини").toString()), null))
        assertEquals("FIRECRAWL_HIT", out.getJSONObject(0).getString("snippet"))
        assertFalse(out.getJSONObject(0).getBoolean("fetched"))
        assertTrue(TestServer.requests.any { it.path!!.contains("/firecrawl/search") && it.getHeader("Authorization") == "Bearer fc-key" })
        // Without its key the chosen engine is a configuration error, never a silent switch to DuckDuckGo.
        credentials.remove(WebService.FIRECRAWL.secretId)
        assertFalse(localTools.searchConfigured())
    }

    @Test fun theUrlReaderReadsThroughTheChosenReader() = runBlocking {
        prefs.set(WebService.READER_KEY, WebService.TABSTACK.id)
        credentials.put(WebService.TABSTACK.secretId, "ts-key")
        val out = JSONObject(localTools.run(ToolCall("1", "url_reader", JSONObject().put("url", "https://example.com/x").toString()), null))
        assertEquals("Tabstack (Mozilla)", out.getString("via"))
        assertTrue(out.getString("text").startsWith("TABSTACK_TEXT"))
        assertTrue(out.getBoolean("fetched"))
        assertEquals(0, out.getInt("offset"))
        // A private address never goes to the reading service.
        val local = runCatching { localTools.run(ToolCall("2", "url_reader", JSONObject().put("url", "https://192.168.0.1/").toString()), null) }
        assertTrue(local.isFailure)
        assertEquals(1, TestServer.requests.count { it.path!!.contains("/tabstack") })
    }

    private fun offeredTools(): Pair<List<String>, List<String>> = runBlocking {
        val provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
        val model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
        val c = Conversation(title = "Пошук").also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Знайди новини про FlaK"))
        val before = bodies.size
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, webOn, false)!!.join(); engine.background.first { it == 0 } }
        val o = JSONObject(bodies.drop(before).first())
        val tools = o.optJSONArray("tools") ?: JSONArray()
        val functions = (0 until tools.length()).mapNotNull { tools.getJSONObject(it).optJSONObject("function")?.optString("name") }
        val types = (0 until tools.length()).map { tools.getJSONObject(it).optString("type") }
        functions to types
    }

    /** Default «as before»: an OpenRouter chat searches through OpenRouter. «Вибраний пошуковик»: through FlaK's tools. */
    @Test fun anOpenRouterChatSearchesThroughTheChosenEngineWhenTheUserSaysSo() {
        val (asBefore, asBeforeTypes) = offeredTools()
        assertFalse(asBefore.contains("web_search"))
        assertTrue(asBeforeTypes.toString(), asBeforeTypes.contains("openrouter:web_search") || bodies.last().contains("\"plugins\""))
        runBlocking { prefs.set(WebService.VIA_KEY, WebService.VIA_FLAK) }
        val (flak, flakTypes) = offeredTools()
        assertTrue(flak.toString(), flak.contains("web_search"))
        assertTrue(flak.contains("url_reader"))
        assertFalse(flakTypes.contains("openrouter:web_search"))
    }
}
