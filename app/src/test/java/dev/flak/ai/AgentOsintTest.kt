package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.DocumentParser
import dev.flak.ai.domain.GenerationOptions
import dev.flak.ai.domain.ToolCatalog
import dev.flak.ai.domain.WEB_SERVER_TOOL
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.network.HtmlCharset
import dev.flak.ai.network.PageReader
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Agent System for open-source research (FlaK 4.0, 2026-10-11): the agent searches with its own queries as a
 * tool on every step, reads pages in the charset they declare and in parts, reads linked documents, and the
 * OSINT template is a starting configuration of existing tools.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentOsintTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    @Before fun setUp() { hilt.inject(); TestServer.reset() }

    @Test fun aPageIsReadInTheCharsetItDeclares() {
        val html = """<html><head><meta http-equiv="Content-Type" content="text/html; charset=windows-1251"><title>Реєстр</title></head><body>Державний реєстр юридичних осіб</body></html>"""
        val bytes = html.toByteArray(charset("windows-1251"))
        assertTrue(HtmlCharset.decode(bytes, null).contains("Державний реєстр"))
        val page = PageReader.extract(bytes, "text/html".toMediaType(), "registry", "https://example.org/registry", null)
        assertEquals("Реєстр", page.title)
        assertTrue(page.text.contains("юридичних осіб"))
        // The header charset wins; without either, UTF-8.
        assertTrue(HtmlCharset.decode(bytes, charset("windows-1251")).contains("Державний"))
        assertEquals("Привіт", HtmlCharset.decode("Привіт".toByteArray(), null))
    }

    @Test fun aLongPageIsReadInParts() {
        val text = (1..5000).joinToString(" ") { "слово$it" }
        val page = PageReader.Page("t", "", text)
        val first = page.slice(0)
        assertEquals(text.length, first.getInt("total_chars"))
        assertEquals(PageReader.PAGE_CHARS, first.getInt("next_offset"))
        var offset = 0
        val read = StringBuilder()
        while (true) {
            val part = page.slice(offset)
            read.append(part.getString("text"))
            if (!part.has("next_offset")) break
            offset = part.getInt("next_offset")
        }
        assertEquals(text, read.toString())
    }

    @Test fun aLinkedDocumentIsParsedAsADocument() {
        val parser = object : DocumentParser { override fun parse(name: String, bytes: ByteArray) = "DOC_TEXT of $name" }
        val pdf = "%PDF-1.7 binary".toByteArray()
        assertEquals("DOC_TEXT of report.pdf", PageReader.extract(pdf, "application/pdf".toMediaType(), "report.pdf", "https://x.org/report.pdf", parser).text)
        // A server that sends a PDF as a generic binary, under a path without an extension.
        assertEquals("DOC_TEXT of download.pdf", PageReader.extract(pdf, "application/octet-stream".toMediaType(), "download", "https://x.org/download", parser).text)
        assertEquals("{\"a\":1}", PageReader.extract("{\"a\":1}".toByteArray(), "application/json".toMediaType(), "a", "https://x.org/a", parser).text)
    }

    /** The agent searches as a tool on every step it decides to; the per-request plugin never rides along. */
    @Test fun anAgentOnOpenRouterSearchesAsATool() {
        val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8()).also { bodies += it }
            if (bodies.size == 1) TestServer.sse(
                JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                    JSONObject().put("index", 0).put("id", "c1").put("function", JSONObject().put("name", "calculator").put("arguments", "{\"expression\":\"2+2\"}"))))))).toString(),
                Fixtures.finish("tool_calls"), "[DONE]")
            else TestServer.sse(Fixtures.chunk("Звіт готовий."), Fixtures.finish(), "[DONE]")
        }
        val answer = runBlocking {
            val provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            val agent = Agent(id = "osint", name = "OSINT", instruction = "Знайди відкриті дані.", tools = "calculator")
            dao.save(agent)
            val c = Conversation.agent(agent).also { dao.save(it) }
            dao.save(Message(conversationId = c.id, role = "user", text = "Хто володіє компанією «Приклад»?"))
            withTimeout(20_000) { engine.generate(c, provider, model, ChatSettings(options = GenerationOptions(webSearch = true)))!!.join() }
            withTimeout(20_000) { engine.background.first { it == 0 } }
            dao.history(c.id).last { it.role == "assistant" }
        }
        assertEquals("Completed", answer.status)
        val steps = bodies.filter { it.optBoolean("stream") }
        assertEquals("two steps of one run", 2, steps.size)
        steps.forEach { b ->
            assertFalse("no per-request search plugin: $b", b.has("plugins"))
            val tools = b.getJSONArray("tools").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            assertTrue("the agent's own search tool", tools.any { it.optString("type") == WEB_SERVER_TOOL })
        }
    }

    @Test fun theOsintTemplateUsesExistingTools() {
        val osint = Templates.agents.single { it.key == "osint" }
        val known = ToolCatalog.all.map { it.name }.toSet()
        assertTrue(osint.tools.toString(), osint.tools.all { it in known })
        assertTrue(osint.tools.containsAll(listOf("web_search", "url_reader")))
        assertTrue(osint.sections.getValue("WORKFLOW").contains("update_plan"))
    }

    /** The same read again in one answer (a repeated search or page part) gets the result it already had. */
    @Test fun aRepeatedReadInOneAnswerIsNotFetchedAgain() {
        val cache = dev.flak.ai.domain.ReadCache()
        val search = dev.flak.ai.domain.ToolCall("1", "web_search", "{\"query\":\"Приклад ТОВ власник\"}")
        assertNull(cache.answer(search))
        cache.keep(search, "[results]")
        assertEquals("[results]", cache.answer(search.copy(id = "2")))
        // AGT-12: the model is told it is the same call, so it does not go round in a circle until its step limit.
        assertEquals(dev.flak.ai.domain.ReadCache.REPEATED + "[results]", cache.repeated(search.copy(id = "2")))
        assertNull(cache.repeated(search.copy(arguments = "{\"query\":\"інший запит\"}")))
        // Arguments in another order are the same call; another offset is another read.
        val page = dev.flak.ai.domain.ToolCall("3", "url_reader", "{\"url\":\"https://x.org\",\"offset\":0}")
        cache.keep(page, "part 1")
        assertEquals("part 1", cache.answer(page.copy(arguments = "{\"offset\":0,\"url\":\"https://x.org\"}")))
        assertNull(cache.answer(page.copy(arguments = "{\"url\":\"https://x.org\",\"offset\":16000}")))
        // A failure is tried again; live data is never kept.
        val failed = dev.flak.ai.domain.ToolCall("4", "web_search", "{\"query\":\"x\"}")
        cache.keep(failed, "Tool failed: timeout")
        assertNull(cache.answer(failed))
        val time = dev.flak.ai.domain.ToolCall("5", "current_datetime", "{}")
        cache.keep(time, "now")
        assertNull(cache.answer(time))
    }
}
