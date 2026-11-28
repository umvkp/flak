package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.GenerationState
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
 * Assistant mode behaviour, as far as FlaK decides it. The model here is a script, so these tests
 * cannot judge the model's own choices; they pin what the runtime does around them, across a
 * conversation: small talk → a tool-heavy real task → small talk again, for the same character
 * with Assistant mode ON and OFF.
 *
 * - Small talk: no tool runs unless the model asks for one, no tool use is forced, and the reply
 *   reaches the user exactly as the character wrote it.
 * - The task: every tool call the model makes runs, its result returns to the model, and the turn
 *   ends with the character's own completed answer.
 * - Before, during and after tools the character's instructions, profile, relationship state and
 *   memories reach the model exactly as with Assistant mode OFF; the only difference is the
 *   abilities block, and nothing service-like is added to the history.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AssistantModeBehaviourTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    /** Model requests (service calls excluded), tagged with the character they belong to. */
    private val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private val searches = java.util.Collections.synchronizedList(mutableListOf<String>())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val webOn = ChatSettings.resolve(mapOf("web" to "true"), ChatConfig(), canWeb = true)

    private val greeting = "Привіт, коханий! Я так скучила. Як пройшов твій день?"
    private val taskReply = "Коханий, я все перевірила: «Леополіс» має найкращі відгуки, а «Гранд» дешевший на 900 грн за ніч. Я б обрала «Леополіс», там затишно, як ми любимо."
    private val afterReply = "Ой, я сьогодні пекла сирники й думала про нашу поїздку до Львова."

    private fun isService(body: String) = body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") ||
        body.contains("You maintain long-term memory") || body.contains("Update the earlier-conversation summary") || body.contains("WEB_LEARNING")

    private fun lastUser(o: JSONObject): String {
        val m = o.getJSONArray("messages")
        return (m.length() - 1 downTo 0).map { m.getJSONObject(it) }.first { it.optString("role") == "user" }.optString("content")
    }

    private fun toolCall(id: String, name: String, arguments: JSONObject): MockResponse {
        val call = JSONObject().put("index", 0).put("id", id).put("type", "function").put("function", JSONObject().put("name", name).put("arguments", arguments.toString()))
        return TestServer.sse(JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(call))))).toString(),
            Fixtures.finish("tool_calls"), "[DONE]")
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.endsWith("/search") -> { searches += body; MockResponse().setBody("""{"results":[{"title":"Hotels Lviv","url":"https://hotels.example/lviv","content":"Leopolis 4.8, Grand 4.3, Grand is 900 UAH cheaper"}]}""") }
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                isService(body) -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> {
                    val o = JSONObject(body)
                    requests += o
                    val tools = Regex("\"role\":\"tool\"").findAll(body).count()
                    val user = lastUser(o)
                    when {
                        // The task: two searches, then the answer in her own voice.
                        user.contains("готель") && tools == 0 -> toolCall("s1", "web_search", JSONObject().put("query", "готелі Львів листопад"))
                        user.contains("готель") && tools == 1 -> toolCall("s2", "web_search", JSONObject().put("query", "Леополіс Гранд Львів відгуки ціни"))
                        user.contains("готель") -> TestServer.sse(Fixtures.chunk(taskReply), Fixtures.finish(), "[DONE]")
                        user.contains("Дякую") -> TestServer.sse(Fixtures.chunk(afterReply), Fixtures.finish(), "[DONE]")
                        else -> TestServer.sse(Fixtures.chunk(greeting), Fixtures.finish(), "[DONE]")
                    }
                }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.baseUrl())
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            prefs.set("searchBackend", "Tavily")
            dev.flak.ai.domain.web.WebServices.endpoints[dev.flak.ai.domain.web.WebService.TAVILY] = TestServer.baseUrl() + "/search"
            (credentials as FakeCredentials).put("search", "test-key")
        }
    }

    @org.junit.After
    fun clearWebEndpoints() {
        dev.flak.ai.domain.web.WebServices.endpoints.clear()
    }

    private class Run(val conversation: Conversation, val turns: List<List<JSONObject>>)

    /** The same three-turn conversation for a Character 2 with Assistant mode [assistant]. */
    private fun converse(id: String, assistant: Boolean): Run = runBlocking {
        val ch = Character(id = id, name = "Character 2", assistantMode = assistant,
            instructions = "Ти Character 2, тепла й грайлива дівчина користувача. Звертаєшся до нього «коханий», говориш просто й ніжно.",
            profile = """{"personality":"warm, playful, caring","communicationStyle":"short, tender, a little teasing","relationshipLabel":"partner"}""")
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"happy"}""", relationship = """{"label":"partner","closeness":0.95,"trust":0.9,"familiarity":0.9}"""))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = "Ми плануємо поїздку до Львова в листопаді, готель ще не обрали", importance = 5))
        val c = Conversation.character(ch)
        dao.save(c)
        val turns = listOf("Привіт, сонце, як ти?", "Знайди нам готель у Львові на листопад і порівняй ціни", "Дякую, ти найкраща! А ти що робила сьогодні?").map { text ->
            dao.save(Message(conversationId = c.id, role = "user", text = text))
            val before = requests.size
            withTimeout(15_000) {
                engine.generate(dao.conversation(c.id)!!, provider, model, webOn, false)!!.join()
                engine.background.first { it == 0 }
            }
            requests.drop(before).toList()
        }
        Run(c, turns)
    }

    private fun system(o: JSONObject) = o.getJSONArray("messages").getJSONObject(0).getString("content")
    /** System sections, without the abilities block and the per-minute local time. */
    private fun persona(o: JSONObject) = system(o).split(Regex("\n(?=## )")).map { it.trim().replace(Regex("Local time: [^\n]*"), "") }
        .filterNot { it.startsWith("## Capabilities") }
    private fun replies(c: Conversation) = runBlocking { dao.recentHistory(c.id, 40).filter { it.role == "assistant" } }
    private fun toolRecords(c: Conversation) = runBlocking { dao.recentHistory(c.id, 40).filter { it.role == "tool" } }

    @Test
    fun smallTalkStaysTheCharacterAndRunsNoTool() {
        val run = converse("character2-talk", assistant = true)
        val first = run.turns[0]
        assertEquals("one model call, no tool loop", 1, first.size)
        val request = first.single()
        assertTrue("abilities are offered", request.toString().contains("\"web_search\""))
        assertFalse("tool use is never forced", request.has("tool_choice"))
        assertEquals("the reply reaches the user exactly as written", greeting, replies(run.conversation)[0].text)
        assertEquals(GenerationState.Completed.name, replies(run.conversation)[0].status)
    }

    @Test
    fun aRealTaskRunsEveryRequestedToolAndEndsWithHerOwnAnswer() {
        val run = converse("character2-task", assistant = true)
        val task = run.turns[1]
        assertEquals("search, search, answer", 3, task.size)
        assertEquals(2, searches.size)
        assertTrue("each result goes back to the model", task[1].toString().contains("Leopolis 4.8") && task[2].toString().contains("Leopolis 4.8"))
        val records = toolRecords(run.conversation)
        assertEquals(listOf("done", "done"), records.map { JSONObject(it.text).getString("status") })
        val answer = replies(run.conversation)[1]
        assertEquals(GenerationState.Completed.name, answer.status)
        assertEquals("her words, unedited by the runtime", taskReply, answer.text)
    }

    @Test
    fun afterAToolHeavyTaskNothingServiceLikeEntersTheConversation() {
        val run = converse("character2-after", assistant = true)
        val after = run.turns[2].single()
        val dialogue = after.getJSONArray("messages").let { m -> (1 until m.length()).map { m.getJSONObject(it) } }
        assertEquals("only the conversation itself: no tool rows, no runtime notes", listOf("user", "assistant", "user", "assistant", "user"), dialogue.map { it.getString("role") })
        assertEquals(listOf(greeting, taskReply), dialogue.filter { it.getString("role") == "assistant" }.map { it.getString("content") })
        assertFalse(after.toString().contains("Leopolis 4.8"))
        assertEquals(afterReply, replies(run.conversation)[2].text)
    }

    @Test
    fun personaRelationshipAndMemoriesAreTheSameBeforeDuringAndAfterToolsAsWithAssistantModeOff() {
        val on = converse("character2-on", assistant = true)
        val off = converse("character2-off", assistant = false)
        // Same steps in both runs: OFF keeps web search, so the scripted task runs the same tools.
        assertEquals(off.turns.map { it.size }, on.turns.map { it.size })
        on.turns.flatten().zip(off.turns.flatten()).forEachIndexed { step, (a, b) ->
            assertEquals("step $step: only the abilities block differs", persona(b), persona(a))
            assertTrue("step $step: abilities stay offered while tools run", system(a).contains("Also available: calculator"))
        }
        val all = on.turns.flatten().map(::system)
        for (s in all) {
            assertTrue(s.contains("Ти Character 2, тепла й грайлива"))
            assertTrue(s.contains("communicationStyle") || s.contains("short, tender"))
            assertTrue(s.contains("partner"))
        }
        // The trip memory is relevant to the task: it travels in every step of it, the tool steps
        // included. Later turns retrieve memories by relevance exactly as with Assistant mode OFF
        // (pinned by the equality above), and the task itself stays in the history verbatim.
        for (step in on.turns[1]) assertTrue(system(step).contains("поїздку до Львова"))
        // The relationship and state evolve the same way whether or not tools were used.
        assertEquals(runBlocking { characters.state("character2-off")!!.relationship }, runBlocking { characters.state("character2-on")!!.relationship })
    }
}
