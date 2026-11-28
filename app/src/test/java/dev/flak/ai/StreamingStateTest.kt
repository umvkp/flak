package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.RequestTrace
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The "20 s «Підключення…» → instant full answer" bug. The request, the transport stages and the
 * first tokens are observed through the real engine, OkHttp and SSE parser against a local HTTPS
 * server that reproduces provider timing (thinking before the first token, headers only with the
 * first token, keep-alive comments, a chunk followed by a pause).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class StreamingStateTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun sse(vararg texts: String) = texts.joinToString("") { "data: ${Fixtures.chunk(it)}\n\n" } + "data: ${Fixtures.finish()}\n\ndata: [DONE]\n\n"

    private fun respond(body: String, configure: MockResponse.() -> MockResponse = { this }) {
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body).configure()
            else MockResponse().setResponseCode(404)
        }
    }

    private data class Observed(val answer: Message, val statuses: List<String>, val lengths: List<Int>)

    /** Sends like the chat does and samples what the UI would see (the stored message) every 15 ms. */
    private fun send(c: Conversation, text: String = "Привіт"): Observed = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        Thread.sleep(2)
        val seen = CopyOnWriteArrayList<String>()
        val lengths = CopyOnWriteArrayList<Int>()
        val job = engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!
        val sampler =
            launch(Dispatchers.IO) {
                while (isActive) {
                    dao.history(c.id).lastOrNull { it.role == "assistant" }?.let { m ->
                        if (seen.lastOrNull() != m.status) seen += m.status
                        lengths += m.text.length
                    }
                    delay(15)
                }
            }
        withTimeout(30_000) {
            job.join()
            engine.background.first { it == 0 }
        }
        sampler.cancel()
        Observed(dao.history(c.id).last { it.role == "assistant" }, seen, lengths)
    }

    private fun timings(m: Message) = JSONObject(m.meta).getJSONObject("timings")

    private fun states(m: Message) = JSONObject(m.meta).getJSONArray("states").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("state") } }

    private val expected = listOf("Preparing", "Connecting", "Thinking", "Streaming", "Completed")

    @Test
    fun whileTheModelThinksTheStatusIsThinkingNotConnecting() {
        // Headers at once (as OpenRouter does), first token only after 1.5 s of "thinking".
        respond(sse("Перший ", "фрагмент ", "відповіді.")) { setBodyDelay(1500, TimeUnit.MILLISECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val o = send(c)
        assertEquals(expected, states(o.answer))
        assertTrue("the UI saw Thinking, got ${o.statuses}", "Thinking" in o.statuses)
        val t = timings(o.answer)
        assertTrue(t.getLong(RequestTrace.CONNECTED) < 1000)
        assertTrue(t.getLong(RequestTrace.HEADERS) < 1000)
        assertTrue("first token after the thinking pause", t.getLong(RequestTrace.FIRST_TEXT) >= 1400)
        // "Connecting" lasted only until the connection was up, not until the first token.
        val connectingMs = JSONObject(o.answer.meta).getJSONArray("states").let { a -> a.getJSONObject(2).getLong("ms") - a.getJSONObject(1).getLong("ms") }
        assertTrue("connecting took $connectingMs ms", connectingMs < 1000)
        assertEquals("Перший фрагмент відповіді.", o.answer.text)
    }

    @Test
    fun headersThatArriveOnlyWithTheFirstTokenAreStillThinking() {
        // Some endpoints send nothing, not even headers, until the model has its first token.
        respond(sse("Відповідь.")) { setHeadersDelay(1500, TimeUnit.MILLISECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val o = send(c)
        assertEquals(expected, states(o.answer))
        val t = timings(o.answer)
        assertTrue(t.getLong(RequestTrace.SENT) < 1000)
        assertTrue(t.getLong(RequestTrace.HEADERS) >= 1400)
        assertTrue("Thinking" in o.statuses)
    }

    @Test
    fun keepAliveCommentsAreActivityButNotText() {
        val rest = sse("Готово.")
        // One keep-alive comment in the first packet, the answer 1.2 s later (comment padded so the
        // rest fits into the next throttle slice).
        val comment = ": OPENROUTER PROCESSING" + " ".repeat(rest.toByteArray().size) + "\n\n"
        val body = comment + rest
        respond(body) { throttleBody(comment.toByteArray().size.toLong(), 1200, TimeUnit.MILLISECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val o = send(c)
        val t = timings(o.answer)
        assertTrue(t.getLong(RequestTrace.FIRST_CHUNK) < t.getLong(RequestTrace.FIRST_TEXT))
        assertTrue(t.getLong(RequestTrace.FIRST_TEXT) - t.getLong(RequestTrace.FIRST_CHUNK) >= 1000)
        assertEquals(expected, states(o.answer))
        assertEquals("Готово.", o.answer.text)
    }

    @Test
    fun aChunkFollowedByAPauseIsShownWithoutWaitingForTheNextChunk() {
        // Two chunks in one network packet, then the provider pauses for 2 s.
        val head = "data: ${Fixtures.chunk("Перша частина. ")}\n\ndata: ${Fixtures.chunk("ДРУГА ЧАСТИНА. ")}\n\n"
        val body = head + "data: ${Fixtures.chunk("Третя.")}\n\ndata: ${Fixtures.finish()}\n\ndata: [DONE]\n\n"
        respond(body) { throttleBody(head.toByteArray().size.toLong(), 2000, TimeUnit.MILLISECONDS) }
        val c = Conversation(chatConfig = ChatConfig(tools = false).toJson()).also { runBlocking { dao.save(it) } }
        var visibleDuringPause = false
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Привіт"))
            val job = engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!
            withTimeout(10_000) {
                while (dao.history(c.id).lastOrNull { it.role == "assistant" }?.text?.contains("Перша") != true) delay(10)
            }
            // Well inside the 2 s pause: the second chunk must already be on screen.
            delay(400)
            val m = dao.history(c.id).last { it.role == "assistant" }
            visibleDuringPause = m.text.contains("ДРУГА ЧАСТИНА") && !m.text.contains("Третя")
            withTimeout(15_000) { job.join() }
        }
        assertTrue("second chunk held back until the next one arrived", visibleDuringPause)
        assertEquals("Перша частина. ДРУГА ЧАСТИНА. Третя.", runBlocking { dao.history(c.id).last { it.role == "assistant" } }.text)
    }

    @Test
    fun tenIdenticalRequestsFollowTheSameSequenceAndStreamProgressively() {
        val words = (1..24).map { "слово$it " }.toTypedArray()
        val body = sse(*words)
        respond(body) { setBodyDelay(300, TimeUnit.MILLISECONDS).throttleBody(160, 40, TimeUnit.MILLISECONDS) }
        val c = Conversation(chatConfig = ChatConfig(tools = false).toJson()).also { runBlocking { dao.save(it) } }
        repeat(10) { run ->
            val o = send(c, "Однаковий запит")
            assertEquals("run ${run + 1}", expected, states(o.answer))
            val t = timings(o.answer)
            val order = listOf(RequestTrace.CREATED, RequestTrace.STARTED, RequestTrace.CONNECTED, RequestTrace.SENT, RequestTrace.HEADERS, RequestTrace.FIRST_CHUNK, RequestTrace.FIRST_TEXT, RequestTrace.FINISHED).map { t.getLong(it) }
            assertEquals("run ${run + 1}: stages in order $order", order.sorted(), order)
            assertTrue("run ${run + 1}: text arrived over time, not at once", t.getLong(RequestTrace.FINISHED) - t.getLong(RequestTrace.FIRST_TEXT) >= 150)
            val final = o.answer.text.length
            assertTrue("run ${run + 1}: partial text was visible before completion: ${o.lengths.distinct()}", o.lengths.any { it in 1 until final })
        }
    }

    @Test
    fun characterChatUsesTheSameStateMachine() {
        runBlocking { characters.save(Character(id = "mira", name = "Character 7", memoryMode = "OFF")) }
        respond(sse("Привіт, ", "я Character 7.")) { setBodyDelay(800, TimeUnit.MILLISECONDS) }
        val c = Conversation.character(runBlocking { characters.character("mira")!! }).also { runBlocking { dao.save(it) } }
        val o = send(c, "Як справи?")
        assertEquals("a reply of one sentence shows when it is whole: only whole sentences show early (LAT-01)", listOf("Preparing", "Connecting", "Thinking", "Completed"), states(o.answer))
        assertEquals("Привіт, я Character 7.", o.answer.text)
    }

    /**
     * LAT-01: a character's reply shows its sentences as they arrive; a sentence the truth check may cut waits for the step's
     * end, and what the check cut was never on screen. Before, the whole reply waited for its last word (Character 1, 2026-10-20
     * 03:24: the first word at 5.7 s, the reply on screen at 13.3 s).
     */
    @Test
    fun aCharacterReplyShowsItsSentencesAsTheyArriveAndAClaimWaitsForTheCheck() {
        runBlocking { characters.save(Character(id = "mira", name = "Character 7", memoryMode = "OFF")) }
        val claim = "Я тобі скинула фото."
        TestServer.unsupportedRuntimeSpans = { listOf(claim) }
        val parts = listOf("data: ${Fixtures.chunk("Іди-іди, я вже чекаю 😌\n")}\n\n", "data: ${Fixtures.chunk("$claim ")}\n\n",
            "data: ${Fixtures.chunk("Ти де?")}\n\ndata: ${Fixtures.finish()}\n\ndata: [DONE]\n\n")
        // Each part is padded with an SSE comment to one throttle slice, so the three arrive 1.2 s apart.
        val slice = parts.maxOf { it.toByteArray().size } + 8
        val body = parts.joinToString("") { p -> p + ": " + " ".repeat(slice - p.toByteArray().size - 4) + "\n\n" }
        respond(body) { throttleBody(slice.toLong(), 1200, TimeUnit.MILLISECONDS) }
        val c = Conversation.character(runBlocking { characters.character("mira")!! }).also { runBlocking { dao.save(it) } }
        lateinit var firstLine: Message
        lateinit var withClaim: Message
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Я вже йду до тебе"))
            val job = engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!
            withTimeout(10_000) {
                while (dao.history(c.id).lastOrNull { it.role == "assistant" }?.text?.contains("Іди-іди") != true) delay(10)
            }
            firstLine = dao.history(c.id).last { it.role == "assistant" }
            // The claim arrived 1.2 s after the first line; the last part comes 1.2 s after it.
            delay(1_600)
            withClaim = dao.history(c.id).last { it.role == "assistant" }
            withTimeout(15_000) { job.join(); engine.background.first { it == 0 } }
        }
        assertEquals("Streaming", firstLine.status)
        assertTrue(firstLine.text, firstLine.text.startsWith("Іди-іди, я вже чекаю 😌"))
        assertEquals("the claim waits for the step's end and its check", "Streaming", withClaim.status)
        assertFalse(withClaim.text, withClaim.text.contains("скинула"))
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Completed", answer.status)
        assertTrue(answer.text, answer.text.startsWith("Іди-іди, я вже чекаю 😌") && answer.text.endsWith("Ти де?"))
        assertFalse("the check cut the claim, which was never on screen", answer.text.contains("скинула"))
        assertTrue(JSONObject(answer.meta).optBoolean("suppressedUnsupportedProse"))
        val t = timings(answer)
        assertTrue("on screen before the last word: $t", t.getLong(RequestTrace.FIRST_SHOWN) + 2_000 < t.getLong(RequestTrace.STREAM_END))
        assertTrue(t.getLong(RequestTrace.STREAM_END) <= t.getLong(RequestTrace.FINISHED))
    }

    /**
     * The main chat as it is by default (tools on, a tool-capable model) streams its reply. From `31c49d5`
     * any offered tool held the whole reply back until it was complete; every streaming test here turned
     * tools off and missed it.
     */
    @Test
    fun theMainChatStreamsWithToolsOffered() {
        val words = (1..24).map { "слово$it " }.toTypedArray()
        respond(sse(*words)) { setBodyDelay(300, TimeUnit.MILLISECONDS).throttleBody(160, 40, TimeUnit.MILLISECONDS) }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val o = send(c)
        val sent = JSONObject(TestServer.requests.first { it.path!!.endsWith("/chat/completions") }.body.clone().readUtf8())
        assertTrue("tools were offered", (sent.optJSONArray("tools")?.length() ?: 0) > 0)
        assertEquals(expected, states(o.answer))
        assertTrue("partial text was visible before completion: ${o.lengths.distinct()}", o.lengths.any { it in 1 until o.answer.text.length })
    }

    /** What the model wrote before a tool call stays in the reply (it was already shown) and in its own turn. */
    @Test
    fun proseBeforeAToolCallStaysInTheReplyAndInTheModelsTurn() {
        val bodies = CopyOnWriteArrayList<JSONObject>()
        TestServer.handler = { r ->
            if (!r.path!!.endsWith("/chat/completions")) MockResponse().setResponseCode(404)
            else {
                val body = JSONObject(r.body.clone().readUtf8()).also { bodies += it }
                if (bodies.size == 1) TestServer.sse(Fixtures.chunk("Зараз порахую. "),
                    JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", org.json.JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "calculator").put("arguments", "{\"expression\":\"2+2\"}"))))))).toString(),
                    Fixtures.finish("tool_calls"), "[DONE]")
                else TestServer.sse(Fixtures.chunk("Виходить 4."), Fixtures.finish(), "[DONE]")
            }
        }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val o = send(c, "Скільки буде 2+2?")
        assertEquals("Completed", o.answer.status)
        assertEquals("Зараз порахую.\n\nВиходить 4.", o.answer.text)
        val turn = bodies[1].getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }.first { it.optString("role") == "assistant" && it.has("tool_calls") }
        assertEquals("Зараз порахую. ", turn.optString("content"))
    }
}
