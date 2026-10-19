package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Block A end to end: an agent loads a table into its chat and answers from SQL, in the turn's own chat. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentDatasetToolsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()

    private fun toolCall(id: String, name: String, arguments: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", id).put("function", JSONObject().put("name", name).put("arguments", arguments))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    private fun JSONObject.toolResults() = getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }.filter { it.optString("role") == "tool" }.map { it.optString("content") }

    private lateinit var provider: ProviderEntity

    @Before fun setUp(): Unit = runBlocking {
        hilt.inject()
        TestServer.reset()
        provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
    }

    @Test fun anAgentLoadsATableAndCountsItWithSql() {
        val csv = "account,platform\n" + (1..3_000).joinToString("\n") { "user$it,${if (it % 3 == 0) "telegram" else "instagram"}" }
        val agent = Agent(id = "osint", name = "OSINT", instruction = "OSINT_AGENT", tools = "dataset_import,dataset_query,dataset_describe",
            model = "${provider.id}|google/gemini-3.8-flash")
        val chat = Conversation.agent(agent)
        runBlocking { dao.save(agent); dao.save(chat) }
        TestServer.handler = { r ->
            val b = JSONObject(r.body.clone().readUtf8()); bodies += b
            val done = if (b.toString().contains("OSINT_AGENT")) b.toolResults().size else -1
            when (done) {
                0 -> toolCall("c1", "dataset_import", JSONObject().put("table", "accounts").put("text", csv).toString())
                1 -> toolCall("c2", "dataset_query", JSONObject().put("sql", "SELECT platform, COUNT(*) FROM accounts GROUP BY platform ORDER BY platform").toString())
                else -> TestServer.sse(Fixtures.chunk("REPORT"), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "Порахуй акаунти за платформами"))
            withTimeout(30_000) { engine.generate(dao.conversation(chat.id)!!, provider, dao.catalog(provider.id).first { it.id == "google/gemini-3.8-flash" }, ChatSettings())!!.join() }
        }
        val agentBodies = bodies.filter { it.toString().contains("OSINT_AGENT") }
        assertTrue("the agent is offered the data tools", agentBodies.first().optJSONArray("tools").toString().contains("\"dataset_query\""))
        val results = agentBodies.last().toolResults()
        assertEquals(3_000L, JSONObject(results[0]).getLong("total_rows"))
        val counts = JSONObject(results[1]).getJSONArray("rows")
        assertEquals(listOf("instagram", "telegram"), (0 until counts.length()).map { counts.getJSONArray(it).getString(0) })
        assertEquals(1_000L, counts.getJSONArray(1).getLong(1))
        assertTrue("the result is the count, not the rows", results[1].length < 500)
        assertTrue(runBlocking { dao.history(chat.id) }.last { it.role == "assistant" }.text.contains("REPORT"))
    }
}
