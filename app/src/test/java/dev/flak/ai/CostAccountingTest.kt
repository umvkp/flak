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
 * What one character message costs (Pixel 10, 2026-10-09: Ember-1 at $3/M input billed every
 * input token in full; helper requests were not recorded anywhere in the app).
 *
 * Guards: an ordinary text turn makes one reply request plus at most its bounded helpers; every
 * request of a chat carries the same OpenRouter sticky-routing key (so a prompt cache can stay
 * warm) and no content; every request is recorded once, with its purpose and its reply, and the
 * recorded cost equals what the provider reported — nothing charged twice, nothing missing.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CostAccountingTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private val reported = java.util.Collections.synchronizedList(mutableListOf<Double>())

    private fun plain(content: String, cost: Double) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content))))
        .put("usage", JSONObject().put("prompt_tokens", 1000).put("completion_tokens", 50).put("total_tokens", 1050).put("cost", cost)).toString())
        .also { reported += cost }

    private fun kind(body: String) = when {
        body.contains("CHARACTER_TURN_DECISION") -> "decision"
        body.contains("RUNTIME_TRUTH_CHECK") -> "truth"
        body.contains("You maintain long-term memory") -> "extraction"
        body.contains("Update the earlier-conversation summary") -> "summary"
        else -> "main"
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when (kind(body)) {
                "decision" -> plain(Fixtures.characterDecision(body).toString(), 0.004)
                "truth" -> plain("{\"unsupported_runtime_claim\":false,\"unsupported_spans\":[]}", 0.002)
                "extraction" -> plain("{}", 0.03)
                "summary" -> plain("summary", 0.02)
                else -> TestServer.sse(Fixtures.chunk("Звісно, я тут."), Fixtures.finish(),
                    JSONObject(Fixtures.usage(16_000, 100, 0.05)).toString(), "[DONE]").also { reported += 0.05 }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun chat(id: String): Conversation = runBlocking {
        val ch = Character(id = id, name = "Character 2", instructions = "Ти Character 2.", profile = JSONObject().put("personality", "warm").toString())
        characters.save(ch)
        Conversation.character(ch).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String): List<String> = runBlocking {
        val before = TestServer.requests.size
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        TestServer.requests.drop(before).filter { it.path!!.endsWith("/chat/completions") }.map { it.body.clone().readUtf8() }
    }

    private val texts = listOf("Привіт, як ти?", "Що робиш сьогодні?", "Розкажи про свій ранок", "А я пив каву", "Ти любиш каву?", "Що будемо робити ввечері?", "Добре", "Ще одне питання")

    @Test
    fun anOrdinaryTextTurnMakesOneReplyRequestAndOnlyBoundedHelpers() {
        val c = chat("cost-a")
        texts.forEach { t ->
            val sent = send(c, t).map(::kind)
            assertEquals("exactly one reply request per text message: $sent", 1, sent.count { it == "main" })
            assertTrue("no helper runs twice in one turn: $sent", sent.groupBy { it }.values.all { it.size == 1 })
            assertTrue("at most the reply, an action decision and the memory extraction: $sent", sent.size <= 3)
            assertFalse("no summary while the chat is short: $sent", "summary" in sent)
        }
    }

    @Test
    fun noRoutingKeyIsInventedAndOpenRoutersOwnKeyStaysTheSameInAChat() {
        val a = chat("cost-b1")
        val bodies = (send(a, texts[0]) + send(a, texts[1]) + send(a, texts[2])).map(::JSONObject)
        assertTrue(bodies.isNotEmpty())
        // rc.13: the session_id sent from rc.8 coincided with no cache reads on Ember-1 at all.
        bodies.forEach { assertFalse("no session_id / user of FlaK's own", it.has("session_id") || it.has("user")) }
        // OpenRouter's default sticky key: the first system message and the first other message.
        fun key(o: JSONObject) = o.getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }
            .let { m -> m.firstOrNull { it.optString("role") == "system" }?.toString() + "|" + m.firstOrNull { it.optString("role") != "system" }?.toString() }
        val replies = bodies.filter { kind(it.toString()) == "main" }
        assertEquals("one default routing key for every reply of a chat", 1, replies.map(::key).toSet().size)
    }

    @Test
    fun everyRequestIsRecordedOnceWithItsPurposeAndReply() = runBlocking {
        val c = chat("cost-c")
        var requests = 0
        texts.forEach { requests += send(c, it).size }
        val rows = dao.usage().first().filter { it.conversationId == c.id }
        val raws = rows.map { JSONObject(it.raw) }
        assertEquals("every request is recorded exactly once", requests, raws.sumOf { UsageMath.requests(it) })
        assertEquals("the recorded cost is exactly what the provider reported", reported.sum(), raws.sumOf { it.optDouble("cost", 0.0) }, 1e-9)
        assertEquals("one summed row per reply", texts.size, rows.count { it.kind == "chat" })
        assertTrue("helper requests are recorded with their purpose", rows.any { it.kind == CallCost.EXTRACTION })
        val replies = dao.messages(c.id).first().filter { it.role == "assistant" }.map { it.id }.toSet()
        rows.forEach { assertTrue("${it.kind} belongs to a reply of this chat", JSONObject(it.raw).optString(UsageMath.TURN) in replies) }
        val last = dao.messages(c.id).first().last { it.role == "assistant" }
        val ofTurn = dao.usageOfTurn(c.id, "\"${UsageMath.TURN}\":\"${last.id}\"")
        assertTrue("the reply's own row is found by its id", ofTurn.any { it.kind == "chat" })
    }

    @Test
    fun aTurnSumsEveryRequestItMade() {
        val total = JSONObject()
        UsageMath.add(total, JSONObject().put("prompt_tokens", 16_000).put("completion_tokens", 300).put("cost", 0.05)
            .put("prompt_tokens_details", JSONObject().put("cached_tokens", 0)))
        UsageMath.add(total, JSONObject().put("prompt_tokens", 17_000).put("completion_tokens", 100).put("cost", 0.04)
            .put("prompt_tokens_details", JSONObject().put("cached_tokens", 12_000))
            .put("completion_tokens_details", JSONObject().put("reasoning_tokens", 60)))
        assertEquals(33_000, total.getLong("prompt_tokens"))
        assertEquals(400, total.getLong("completion_tokens"))
        assertEquals(0.09, total.getDouble("cost"), 1e-9)
        assertEquals(12_000, UsageMath.cached(total))
        assertEquals(60, total.getJSONObject("completion_tokens_details").getLong("reasoning_tokens"))
        assertEquals(2, UsageMath.requests(total))
        // A row written before this change stands for one request.
        assertEquals(1, UsageMath.requests(JSONObject().put("prompt_tokens", 5)))
    }
}
