package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.CallCost
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.UsageMath
import dev.flak.ai.domain.UsageReport
import dev.flak.ai.domain.agent.AgentDelegation
import dev.flak.ai.domain.context.ContextReport
import dev.flak.ai.domain.context.InputBreakdown
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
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
 * Section 6 of the Character System brief: what one message costs, all of it.
 *
 * Every provider request made for a reply — the reply's own steps, the action decision, the memory
 * and state extraction, the conversation summary and the agent runs it delegated — is recorded once
 * and stamped with that reply, so «Деталі відповіді» can sum the message. The reply also carries the
 * estimated split of its input by context part, which adds up to what the assembler fitted.
 * Mock provider only (no paid calls).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class TurnCostAttributionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var retriever: dev.flak.ai.domain.Retriever
    @Inject lateinit var repository: ModelRepository
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content))))
        .put("usage", JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 50).put("total_tokens", 1050).put("cost", 0.001)).toString())

    private fun kind(body: String) = when {
        body.contains("CHARACTER_TURN_DECISION") -> "decision"
        body.contains("RUNTIME_TRUTH_CHECK") -> "truth"
        body.contains("You maintain long-term memory") -> "extraction"
        body.contains("Update the earlier-conversation summary") -> "summary"
        body.contains("WEB_LEARNING") -> "web_learning"
        else -> "main"
    }

    private val characterHandler: (RecordedRequest) -> MockResponse = { r ->
        val body = r.body.clone().readUtf8()
        when (kind(body)) {
            "decision" -> plain(Fixtures.characterDecision(body).toString())
            "truth" -> plain("{\"unsupported_runtime_claim\":false,\"unsupported_spans\":[]}")
            "extraction" -> plain("{\"memories\":[]}")
            // The summary request streams (ChatRequest default), so it is answered as a stream.
            "summary" -> TestServer.sse(Fixtures.chunk("Коротко: Character 2 й користувач говорили про ранок, каву й плани."), Fixtures.finish(), Fixtures.usage(3_000, 120, 0.01), "[DONE]")
            else -> TestServer.sse(Fixtures.chunk("Я тут, сонце. Малювала Бублика."), Fixtures.finish(), Fixtures.usage(16_000, 150, 0.05), "[DONE]")
        }
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = characterHandler
        runBlocking {
            prefs.removeWithPrefix(AgentDelegation.CHAT_KEY)
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    @After fun tearDown(): Unit = runBlocking {
        TestServer.reset()
        prefs.removeWithPrefix(AgentDelegation.CHAT_KEY)
    }

    private fun paragraph(i: Int) = "Розділ $i. Character 2 говорить живо й тепло, помічає дрібниці, пам'ятає, що їй розповідали, " +
        "і відповідає так, як відповіла б жива людина у своєму настрої. ($i)\n"

    /** A Character 2-shaped character: long instructions, a profile, canon, memories and 40 earlier messages. */
    private fun character2(id: String): Conversation = runBlocking {
        val profile = JSONObject()
            .put("identity", "Character 2, 27 років, ілюстраторка з London. " + "Любить ранкове світло, книжки й довгі прогулянки. ".repeat(6))
            .put("personality", "Тепла, уважна, іронічна. " + "Іноді вперта, але швидко відтає. ".repeat(10))
            .put("communicationStyle", "Короткі живі репліки, без канцеляриту. ".repeat(10))
            .put("likes", "кава з корицею, дощ, старі фільми, малювання олівцем. ".repeat(6))
        val ch = Character(id = id, name = "Character 2", instructions = (1..60).joinToString("") { paragraph(it) },
            profile = profile.toString(), canon = "Character 2 живе сама з котом Бубликом. Працює вдома.", photoAutonomy = "NATURAL")
        characters.save(ch)
        val c = Conversation.character(ch)
        dao.save(c)
        var at = System.currentTimeMillis() - 3_600_000L
        repeat(20) { i ->
            dao.save(Message(conversationId = c.id, role = "user", text = "Повідомлення $i: як минув твій день, що малювала?", created = at++))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", created = at++,
                text = "Відповідь $i. Сьогодні я довго сиділа біля вікна з кавою, малювала Бублика й думала про тебе. А в тебе як?"))
        }
        listOf("Користувач любить каву з молоком", "Користувач працює програмістом", "Користувач боїться висоти",
            "Користувач хоче поїхати в Карпати", "У користувача є сестра Character 12")
            .forEachIndexed { i, fact -> memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = ch.id, content = fact, importance = 3, updated = at - 100_000L + i)) }
        c
    }

    private class Sent(val reply: Message, val kinds: List<String>)

    private fun send(c: Conversation, text: String, settings: ChatSettings): Sent = runBlocking {
        val before = TestServer.requests.size
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, settings, false)!!.join(); engine.background.first { it == 0 } }
        val kinds = TestServer.requests.drop(before).filter { it.path!!.endsWith("/chat/completions") }.map { kind(it.body.clone().readUtf8()) }
        Sent(dao.history(c.id).last { it.role == "assistant" }, kinds)
    }

    /** The helper rows are written by the meter on its own IO scope: wait until [count] requests are recorded. */
    private suspend fun rowsOf(reply: Message, count: Int): List<Usage> {
        var rows = emptyList<Usage>()
        kotlinx.coroutines.withTimeoutOrNull(5_000) {
            while (true) {
                rows = dao.usageOfTurnTree(reply.conversationId, UsageMath.turnMarker(reply.id), UsageMath.rootMarker(reply.id))
                if (rows.sumOf { UsageMath.requests(JSONObject(it.raw)) } >= count) break
                delay(20)
            }
        }
        return rows
    }

    @Test
    fun everyRequestOfACharacterTurnIncludingBackgroundWorkIsCountedForThatReply() = runBlocking {
        val c = character2("attr-character2")
        // A short recent window over 40 earlier messages: the first turn also pays for a summary.
        val settings = ChatSettings(limit = 6)
        val turns = listOf("Привіт, як ти?", "Я люблю тебе, запам'ятай: я завтра їду в Карпати", "Що будемо робити ввечері?", "Розкажи про свій ранок")
            .map { send(c, it, settings) }
        assertTrue("the summary ran on some turn: ${turns.map { it.kinds }}", turns.any { "summary" in it.kinds })
        assertTrue("the extraction ran on some turn: ${turns.map { it.kinds }}", turns.any { "extraction" in it.kinds })
        turns.forEach { t ->
            val rows = rowsOf(t.reply, t.kinds.size)
            assertEquals("every request of this turn is recorded once for its reply: ${t.kinds} vs ${rows.map { it.kind }}",
                t.kinds.size, rows.sumOf { UsageMath.requests(JSONObject(it.raw)) })
            assertEquals("one summed row for the reply's own steps", 1, rows.count { it.kind == "chat" })
            if ("summary" in t.kinds) assertTrue(rows.any { it.kind == CallCost.SUMMARY })
            if ("extraction" in t.kinds) assertTrue(rows.any { it.kind == CallCost.EXTRACTION })
            if ("decision" in t.kinds) assertTrue(rows.any { it.kind == CallCost.DECISION })
            rows.forEach { assertEquals("${it.kind} names its reply", t.reply.id, JSONObject(it.raw).getString(UsageMath.TURN)) }
        }
        // Nothing of this chat is left unattributed, and the per-message view counts the four replies.
        val all = dao.usage().first().filter { it.conversationId == c.id }
        assertTrue(all.all { UsageReport.messageOf(it) in turns.map { t -> t.reply.id } })
        val perMessage = UsageReport.perMessage(all) { null }
        assertEquals(4, perMessage.messages)
        assertEquals(turns.sumOf { it.kinds.size }, perMessage.total.requests)
    }

    @Test
    fun theInputBreakdownAddsUpToTheFittedContextAndNamesEveryCharacterPart() = runBlocking {
        val c = character2("split-character2")
        val t = send(c, "Привіт, як ти? Що малювала сьогодні?", ChatSettings(limit = 6))
        val meta = JSONObject(t.reply.meta)
        val report = ContextReport.from(meta.getJSONObject("context"))!!
        val input = report.input
        listOf(InputBreakdown.INSTRUCTIONS, InputBreakdown.CANON, InputBreakdown.PROFILE, InputBreakdown.STATE,
            InputBreakdown.HISTORY, InputBreakdown.CURRENT).forEach {
            assertTrue("$it is measured: $input", (input[it] ?: 0) > 0)
        }
        val context = input.filterKeys { it != InputBreakdown.TOOLS && it != InputBreakdown.NOTES }.values.sum()
        assertEquals("the context categories add up to what the budget fitted", report.approxTokens, context)
        // The user's own instructions are the largest part of this character's request, as on the device.
        assertEquals(InputBreakdown.INSTRUCTIONS, input.maxByOrNull { it.value }!!.key)
        val shares = InputBreakdown.shares(input)
        assertTrue("shares are percentages of the whole: $shares", shares.values.sum() in 97..103)
        // The table for docs/COST_OPTIMIZATION.md (estimate, chars/3).
        val total = input.values.sum()
        println("INPUT_BREAKDOWN total=$total billed_prompt_tokens=${meta.getJSONObject("usage").optInt("prompt_tokens")}")
        input.forEach { (k, v) -> println("INPUT_BREAKDOWN %-14s %6d %3d%%".format(k, v, shares[k])) }
    }

    @Test
    fun aTurnsQueryEmbeddingIsRecordedForThatTurn() = runBlocking {
        val embedder = ModelEntity(provider.id, "openai/text-embedding-3-small", "Embedding", JSONObject().put("id", "openai/text-embedding-3-small").toString())
        dao.saveModels(listOf(embedder))
        repository.select(ModelSlot.EMBEDDING, embedder)
        try {
            val doc = Document(projectId = "p-embed", name = "notes", text = "Маршрут у Карпати: Ворохта, Говерла.", source = "notes")
            dao.saveDocument(doc)
            dao.saveEmbedding(doc.id, dev.flak.ai.domain.encodeVector(floatArrayOf(1f, 0f)), embedder.id)
            TestServer.handler = { r ->
                if (r.path!!.endsWith("/embeddings")) MockResponse().setBody(JSONObject()
                    .put("data", JSONArray().put(JSONObject().put("index", 0).put("embedding", JSONArray().put(1.0).put(0.0))))
                    .put("usage", JSONObject().put("prompt_tokens", 7).put("total_tokens", 7)).toString())
                else characterHandler(r)
            }
            val found = kotlinx.coroutines.withContext(CallCost("chat-embed", "reply-embed")) { retriever.retrieve("маршрут у Карпати", "p-embed") }
            assertTrue(found.any { it.id == doc.id })
            val rows = kotlinx.coroutines.withTimeout(5_000) {
                var r = emptyList<Usage>()
                while (r.isEmpty()) { r = dao.usage().first().filter { it.conversationId == "chat-embed" }; delay(20) }
                r
            }
            assertEquals(CallCost.EMBEDDING, rows.single().kind)
            assertEquals("reply-embed", JSONObject(rows.single().raw).getString(UsageMath.TURN))
            assertEquals(7, JSONObject(rows.single().raw).getInt("prompt_tokens"))
        } finally {
            repository.clear(ModelSlot.EMBEDDING)
        }
    }

    @Test
    fun aDelegatedAgentRunIsCountedForTheReplyThatDelegatedIt() = runBlocking {
        val billed = java.util.Collections.synchronizedList(mutableListOf<Double>())
        TestServer.handler = { r ->
            val body = JSONObject(r.body.clone().readUtf8())
            val system = body.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) }.filter { it.optString("role") == "system" }.joinToString { it.optString("content") } }
            val who = Regex("You are agent-(\\w+)\\.").find(system)?.groupValues?.get(1).orEmpty()
            val hasToolResult = body.toString().contains("\"role\":\"tool\"")
            val delegateTo = mapOf("lead" to "Middle", "middle" to "Helper")[who]
            if (delegateTo != null && !hasToolResult) {
                val function = JSONObject().put("name", AgentDelegation.TOOL).put("arguments", """{"agent":"$delegateTo","task":"Compute 6*7 for $who."}""")
                val call = JSONObject().put("index", 0).put("id", "call_$who").put("function", function)
                val delta = JSONObject().put("tool_calls", JSONArray().put(call))
                val chunk = JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", delta)))
                TestServer.sse(chunk.toString(), Fixtures.finish("tool_calls"), Fixtures.usage(500, 20, 0.002), "[DONE]").also { billed += 0.002 }
            }
            else TestServer.sse(Fixtures.chunk("Done by $who: 42"), Fixtures.finish(), Fixtures.usage(400, 10, 0.001), "[DONE]").also { billed += 0.001 }
        }
        val lead = Agent(id = "lead", name = "Lead", instruction = "You are agent-lead.", tools = AgentDelegation.TOOL).also { dao.save(it) }
        dao.save(Agent(id = "middle", name = "Middle", instruction = "You are agent-middle.", tools = AgentDelegation.TOOL))
        dao.save(Agent(id = "helper", name = "Helper", instruction = "You are agent-helper.", tools = "calculator"))
        val c = Conversation.agent(lead).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Попроси порахувати"))
        withTimeout(60_000) { engine.generate(c, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        val reply = dao.history(c.id).last { it.role == "assistant" }
        val requests = TestServer.requests.count { it.path!!.endsWith("/chat/completions") }
        // lead: 2 steps; middle: 2 steps; helper: 1 step (plus any background request of those chats).
        assertTrue(requests >= 5)
        val rows = rowsOf(reply, requests)
        assertEquals("the reply's own steps and both delegated runs (two levels deep)", requests, rows.sumOf { UsageMath.requests(JSONObject(it.raw)) })
        val delegated = rows.filter { it.conversationId != c.id }
        assertEquals("one row per delegated run, in the agents' own chats", 2, delegated.size)
        delegated.forEach { assertEquals(reply.id, JSONObject(it.raw).getString(UsageMath.ROOT_TURN)) }
        assertEquals("the message costs exactly what was billed for it", billed.sum(), rows.sumOf { JSONObject(it.raw).optDouble("cost", 0.0) }, 1e-9)
        // The per-message view counts the delegated work for the one message the user saw.
        assertEquals(1, UsageReport.perMessage(rows) { null }.messages)
    }
}
