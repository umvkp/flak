package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.Mention
import dev.flak.ai.domain.UsageReport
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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pixel 10, 2026-10-10: «@Марк AI v3.3» asked in Character 2's chat to research what she costs on
 * OpenRouter answered with general guesses. Root cause: Mark's tools (calculator, date, web search,
 * page reader) reach nothing FlaK recorded, so no tool could answer. Every agent now gets the
 * read-only `flak_usage` tool over FlaK's own usage rows; the numbers it returns are the recorded
 * ones, provider-reported cost kept apart from FlaK's estimate, and never any message text.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentUsageToolTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var characters: CharacterDao

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()

    private fun toolCall(name: String, arguments: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", "call_usage").put("function", JSONObject().put("name", name).put("arguments", arguments))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    private fun JSONObject.offers(tool: String) = optJSONArray("tools")?.toString()?.contains("\"$tool\"") == true
    private fun JSONObject.toolResult() = getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }.lastOrNull { it.optString("role") == "tool" }?.optString("content")

    private lateinit var provider: ProviderEntity

    @Before fun setUp(): Unit = runBlocking {
        hilt.inject()
        TestServer.reset()
        provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
    }

    private fun usage(chat: String, kind: String, model: String, prompt: Int, completion: Int, cost: Double?, cached: Int = 0) = runBlocking {
        val raw = JSONObject().put("prompt_tokens", prompt).put("completion_tokens", completion)
            .put("prompt_tokens_details", JSONObject().put("cached_tokens", cached))
        cost?.let { raw.put("cost", it) }
        dao.save(Usage(conversationId = chat, provider = provider.name, model = model, raw = raw.toString(), latencyMs = 100, kind = kind))
    }

    @Test fun markInCharacter 2sChatReadsHerRecordedUsageInsteadOfGuessing() {
        val mark = Agent(id = "mark", name = "Марк", instruction = "KIRK_INSTRUCTION", tools = "calculator,current_datetime,web_search,url_reader",
            model = "${provider.id}|google/gemini-3.8-flash")
        val character2 = Character(id = "character2", name = "Character 2", instructions = "Ти Character 2.")
        val chat = Conversation.character(character2).copy(title = "Character 2")
        val other = Conversation.character(character2).copy(title = "Character 2 2")
        val main = Conversation(title = "Інше")
        runBlocking { dao.save(mark); characters.save(character2); dao.save(chat); dao.save(other); dao.save(main) }
        usage(chat.id, "chat", "fireworks/ember-1", 16_000, 150, 0.0556, cached = 2_000)
        usage(chat.id, "decision", "fireworks/ember-1", 2_000, 20, 0.007)
        usage(other.id, "extraction", "fireworks/ember-1", 1_700, 80, 0.006)
        // No reported cost: FlaK estimates it from the catalog price (Opus 5.5: $4/M in, $0.20/M cache read, $20/M out).
        usage(other.id, "summary", "anthropic/claude-opus-5.5", 1_000_000, 10_000, null, cached = 500_000)
        usage(main.id, "chat", "fireworks/ember-1", 50_000, 500, 1.0)

        TestServer.handler = { r ->
            val b = JSONObject(r.body.clone().readUtf8()); bodies += b
            when {
                b.toString().contains("CHARACTER_TURN_DECISION") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
                    .put("message", JSONObject().put("role", "assistant").put("content", Fixtures.characterDecision(b.toString()).toString())))).toString())
                b.toString().contains("KIRK_INSTRUCTION") && b.toolResult() == null -> toolCall("flak_usage", """{"scope":"this_character","group_by":"purpose","days":0}""")
                else -> TestServer.sse(Fixtures.chunk("KIRK_REPORT"), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "@Марк досліди, скільки Character 2 коштує на OpenRouter",
                meta = JSONObject().put(Mention.KEY, Mention(Mention.AGENT, mark.id, mark.name).toJson()).toString()))
            withTimeout(30_000) { engine.generate(dao.conversation(chat.id)!!, provider, dao.catalog(provider.id).first { it.id == "google/gemini-3.8-flash" }, ChatSettings())!!.join() }
        }
        val markBodies = bodies.filter { it.toString().contains("KIRK_INSTRUCTION") }
        assertTrue("Mark is offered flak_usage although his own list does not name it", markBodies.first().offers("flak_usage"))
        val leading = markBodies.first().getJSONArray("messages").getJSONObject(0).getString("content")
        assertTrue("the agent knows where it runs and not to present guesses as findings", leading.contains(dev.flak.ai.domain.context.AGENT_RUNTIME_NOTE))
        val result = JSONObject(markBodies.last().toolResult()!!)
        val total = result.getJSONObject("total")
        assertEquals("both of Character 2's chats, not the other chat", 4, total.getInt("requests"))
        assertEquals(0.0556 + 0.007 + 0.006, total.getDouble("reported_cost_usd"), 1e-6)
        assertEquals("reported and estimated are separate", 3, total.getInt("requests_with_reported_cost"))
        assertEquals(500_000 * 0.000004 + 500_000 * 0.0000002 + 10_000 * 0.00002, total.getDouble("estimated_cost_usd"), 1e-6)
        assertEquals(1, total.getInt("requests_with_estimated_cost"))
        val purposes = result.getJSONArray("groups").let { g -> (0 until g.length()).map { g.getJSONObject(it).getString("key") } }.toSet()
        assertEquals(setOf("chat", "decision", "extraction", "summary"), purposes)
        assertFalse("numbers only: no message text", result.toString().contains("досліди"))
        val answer = runBlocking { dao.history(chat.id).last { it.role == "assistant" } }
        assertTrue(answer.text.contains("KIRK_REPORT"))
    }

    @Test fun estimateUsesTheCacheReadPriceAndReportedCostWins() {
        val row = Usage(conversationId = "c", provider = "p", model = "m", latencyMs = 0,
            raw = JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 100).put("prompt_tokens_details", JSONObject().put("cached_tokens", 800)).toString())
        val price = UsageReport.Price(0.000003, 0.000015, 0.0000003)
        assertEquals(200 * 0.000003 + 800 * 0.0000003 + 100 * 0.000015, UsageReport.totals(row, price).estimatedCost, 1e-12)
        val reported = row.copy(raw = JSONObject(row.raw).put("cost", 0.01).toString())
        UsageReport.totals(reported, price).let { assertEquals(0.01, it.reportedCost, 1e-12); assertEquals(0.0, it.estimatedCost, 0.0) }
        assertEquals(1, UsageReport.totals(row, null).unpricedRequests)
    }
}
