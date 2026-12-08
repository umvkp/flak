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
import dev.flak.ai.domain.agent.AgentDelegation
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
 * Е4 `delegate_to_agent`: the named agent runs the task as its own ordinary run and its final text is
 * the caller's tool result; no self-delegation, no loops, at most two levels. Mock provider only.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentDelegationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var database: LumaDatabase
    @Inject lateinit var incognito: dev.flak.ai.domain.IncognitoChats
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var runs: RunDao

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    /** Per agent (by its instruction marker): what its first step answers; later steps answer with text. */
    private val firstStep = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun toolCall(name: String, arguments: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", "call_${bodies.size}").put("function", JSONObject().put("name", name).put("arguments", arguments))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    private fun JSONObject.system() = getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) }.filter { it.optString("role") == "system" }.joinToString { it.optString("content") } }
    private fun JSONObject.hasToolResult() = toString().contains("\"role\":\"tool\"")
    private fun JSONObject.offers(tool: String) = optJSONArray("tools")?.toString()?.contains("\"$tool\"") == true

    @Before fun setUp(): Unit = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8())
            bodies += body
            val who = Regex("You are agent-(\\w+)\\.").find(body.system())?.groupValues?.get(1).orEmpty()
            val call = firstStep[who]
            if (call != null && !body.hasToolResult()) toolCall(AgentDelegation.TOOL, call)
            else TestServer.sse(Fixtures.chunk(if (body.hasToolResult()) "Final of $who." else "Result of $who: 42"), Fixtures.finish(), "[DONE]")
        }
        prefs.removeWithPrefix(AgentDelegation.CHAT_KEY)
        Fixtures.seedProvider(dao, prefs)
    }

    @After fun tearDown(): Unit = runBlocking {
        TestServer.reset()
        prefs.removeWithPrefix(AgentDelegation.CHAT_KEY)
    }

    private suspend fun agent(key: String, tools: String = "calculator") =
        Agent(id = key, name = key.replaceFirstChar { it.uppercase() }, instruction = "You are agent-$key.", tools = tools).also { dao.save(it) }

    private suspend fun run(agent: Agent, text: String): Conversation {
        val c = Conversation.agent(agent).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val provider = dao.providers().first().first()
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        withTimeout(60_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
        return c
    }

    private suspend fun toolResult(c: Conversation) = JSONObject(dao.history(c.id).single { it.role == "tool" }.text)

    @Test fun theDelegatedAgentRunsTheTaskAndItsAnswerIsTheToolResult(): Unit = runBlocking {
        val lead = agent("lead", tools = AgentDelegation.TOOL)
        agent("helper")
        firstStep["lead"] = """{"agent":"Helper","task":"Compute 6*7 and report."}"""
        val c = run(lead, "Попроси помічника порахувати")
        assertEquals("Final of lead.", dao.history(c.id).last { it.role == "assistant" }.text)
        val record = toolResult(c)
        assertEquals("done", record.getString("status"))
        assertTrue(record.getString("result"), record.getString("result").contains("Result of helper: 42"))
        // The helper ran as itself, in its own delegation chat, with the task as the user's message.
        val helperBody = bodies.single { it.system().contains("You are agent-helper.") }
        assertTrue(helperBody.toString().contains("Compute 6*7 and report."))
        assertFalse("helper did not enable delegation", helperBody.offers(AgentDelegation.TOOL))
        assertTrue(bodies.first().offers(AgentDelegation.TOOL))
        val helperChat = dao.conversation(prefs.values.first()[AgentDelegation.CHAT_KEY + "helper"]!!)!!
        assertEquals("helper", helperChat.agentId)
        assertEquals("COMPLETED", runs.latest(helperChat.id)!!.status)
        assertEquals("helper", runs.latest(helperChat.id)!!.agentId)
        // The caller's run records the delegation as a step.
        val leadRun = runs.latest(c.id)!!
        assertEquals(AgentDelegation.STEP_TYPE, runs.steps(leadRun.id).single { it.name == AgentDelegation.TOOL }.type)
        assertEquals("DONE", runs.steps(leadRun.id).single { it.name == AgentDelegation.TOOL }.status)
        // No notification of its own for the delegated reply.
        assertTrue(dao.history(helperChat.id).any { it.role == "assistant" && it.status == GenerationState.Completed.name })
    }

    /**
     * AGT-11: tasks handed to two different agents in one step work at the same time, each in its own delegation chat, and
     * both answers come back to the caller in the order it asked. Before, the second helper started only when the first ended.
     */
    @Test fun tasksForDifferentAgentsInOneStepRunAtTheSameTime(): Unit = runBlocking {
        val lead = agent("boss", tools = AgentDelegation.TOOL)
        agent("north")
        agent("south")
        val started = java.util.concurrent.ConcurrentHashMap<String, Long>()
        fun call(index: Int, agent: String) = JSONObject().put("index", index).put("id", "call_$agent")
            .put("function", JSONObject().put("name", AgentDelegation.TOOL).put("arguments", JSONObject().put("agent", agent).put("task", "Count the $agent.").toString()))
        val bothCalls = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0)
            .put("delta", JSONObject().put("tool_calls", JSONArray().put(call(0, "North")).put(call(1, "South")))))).toString()
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8())
            bodies += body
            val who = Regex("You are agent-(\\w+)\\.").find(body.system())?.groupValues?.get(1).orEmpty()
            when {
                who == "boss" && !body.hasToolResult() -> TestServer.sse(bothCalls, Fixtures.finish("tool_calls"), "[DONE]")
                who == "boss" -> TestServer.sse(Fixtures.chunk("Both are in."), Fixtures.finish(), "[DONE]")
                else -> {
                    started.putIfAbsent(who, System.currentTimeMillis())
                    TestServer.sse(Fixtures.chunk("Result of $who."), Fixtures.finish(), "[DONE]").setHeadersDelay(1_500, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            }
        }
        val c = run(lead, "Порахуй північ і південь")
        assertEquals("Both are in.", dao.history(c.id).last { it.role == "assistant" }.text)
        // What each delegation answered comes first: a helper that never asked its model says why in its tool result.
        val results = dao.history(c.id).filter { it.role == "tool" }.map { JSONObject(it.text) }
        assertEquals(results.toString(), 2, results.size)
        assertTrue(results.toString(), results.all { it.getString("status") == "done" })
        val north = started["north"] ?: throw AssertionError("north never asked its model: $results")
        val south = started["south"] ?: throw AssertionError("south never asked its model: $results")
        assertTrue("both helpers started together: ${kotlin.math.abs(north - south)} ms apart", kotlin.math.abs(north - south) < 1_000)
        // The caller's next step got both answers, the north's first, as it asked.
        val next = bodies.last { it.system().contains("You are agent-boss.") && it.hasToolResult() }.toString()
        assertTrue(next, next.indexOf("Result of north.") in 0 until next.indexOf("Result of south."))
        assertEquals(2, JSONObject(dao.history(c.id).last { it.role == "assistant" }.meta).getJSONArray("delegations").length())
    }

    /** Concurrency audit №10: two delegations to the same agent at once each found no chat and made one. */
    @Test fun twoDelegationsAtOnceShareTheHelpersOneChat(): Unit = runBlocking {
        val first = agent("leadone", tools = AgentDelegation.TOOL)
        val second = agent("leadtwo", tools = AgentDelegation.TOOL)
        agent("shared")
        firstStep["leadone"] = """{"agent":"Shared","task":"Task one."}"""
        firstStep["leadtwo"] = """{"agent":"Shared","task":"Task two."}"""
        listOf(async(Dispatchers.IO) { run(first, "Перше") }, async(Dispatchers.IO) { run(second, "Друге") }).awaitAll()
        val helperChats = dao.conversations().first().filter { it.agentId == "shared" }
        assertEquals("one delegation chat for the helper: ${helperChats.map { it.title }}", 1, helperChats.size)
        assertEquals("both tasks ran in it", 2, dao.history(helperChats.single().id).count { it.role == "user" })
    }

    @Test fun anAgentCannotDelegateToItself(): Unit = runBlocking {
        val lead = agent("solo", tools = AgentDelegation.TOOL)
        agent("other")
        firstStep["solo"] = """{"agent":"Solo","task":"Do it."}"""
        val c = run(lead, "Делегуй собі")
        val record = toolResult(c)
        assertEquals("failed", record.getString("status"))
        assertTrue(record.getString("result").contains("cannot delegate to itself"))
        assertEquals("no run of another agent", 2, bodies.size)
        assertNull(prefs.values.first()[AgentDelegation.CHAT_KEY + "solo"])
    }

    @Test fun delegationStopsAtTwoLevelsAndNeverLoopsBack(): Unit = runBlocking {
        // a → b → c: c is two levels down and is not offered delegation, though it enabled it.
        val a = agent("a", tools = AgentDelegation.TOOL)
        agent("b", tools = AgentDelegation.TOOL)
        agent("c", tools = AgentDelegation.TOOL)
        firstStep["a"] = """{"agent":"B","task":"Ask C."}"""
        firstStep["b"] = """{"agent":"C","task":"Answer."}"""
        run(a, "Почни ланцюжок")
        val cBody = bodies.single { it.system().contains("You are agent-c.") }
        assertFalse(cBody.offers(AgentDelegation.TOOL))
        // b may not delegate back to a (a is in its chain): a is not offered to b.
        val bFirst = bodies.first { it.system().contains("You are agent-b.") }
        val names = bFirst.getJSONArray("tools").toString()
        assertFalse(names, names.contains("\"A\""))
        assertTrue(names, names.contains("\"C\""))
        // The guard itself, whatever the model sends.
        val target = dao.agent("a")!!
        assertNotNull(AgentDelegation.refusal("b", target, 1, listOf("a")))
        assertNotNull(AgentDelegation.refusal("x", dao.agent("c")!!, AgentDelegation.MAX_DEPTH, emptyList()))
        assertNull(AgentDelegation.refusal("a", dao.agent("b")!!, 0, emptyList()))
    }

    /** ENG-02 (audit 9.5.0): a task delegated from a temporary chat stayed in an ordinary one after the temporary chat was closed. */
    @Test fun aTaskDelegatedFromATemporaryChatIsDeletedWithIt(): Unit = runBlocking {
        val lead = agent("lead", tools = AgentDelegation.TOOL)
        agent("helper")
        firstStep["lead"] = """{"agent":"Helper","task":"SECRET-TASK count."}"""
        val c = Conversation.agent(lead).copy(incognito = true).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Попроси помічника"))
        val provider = dao.providers().first().first()
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        withTimeout(60_000) { engine.generate(c, provider, model, ChatSettings())!!.join() }
        assertTrue("the helper did the task", toolResult(c).getString("result").contains("Result of helper: 42"))
        fun stored() = database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM Message WHERE text LIKE '%SECRET-TASK%' OR text LIKE '%Result of helper%'").use { it.moveToFirst(); it.getInt(0) }
        assertTrue(stored() > 0)
        val ordinary = database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM Conversation WHERE incognito = 0").use { it.moveToFirst(); it.getInt(0) }
        assertEquals("no ordinary chat was made for it", 0, ordinary)
        incognito.purge(c.id)
        assertEquals(0, stored())
        assertNull("an ordinary delegation never continues in it", prefs.values.first()[AgentDelegation.CHAT_KEY + "helper"])
    }
}
