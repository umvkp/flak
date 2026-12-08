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
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A provider that stalls: the request reached it and nothing (or nothing more) comes back. The turn
 * ends in a clear Failed/Timeout state within [ChatEngine.streamIdleTimeout], keeps what had already
 * arrived, sends exactly one POST (no automatic paid re-POST), and an agent's fallback model is not
 * run for a request that may already be generating on the provider. The headers-then-silence case
 * is in NetworkFailureTest; the fallback before/after the first token on a 5xx in AgentFallbackTest.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class StalledProviderTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var jobs: GenerationJobDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val models = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        engine.networkRetryDelays = listOf(0L, 0L)
        engine.streamIdleTimeout = kotlin.time.Duration.parse("500ms")
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl())
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun serve(primary: () -> MockResponse) {
        TestServer.handler = { r ->
            if (!r.path!!.endsWith("/chat/completions")) MockResponse().setResponseCode(404)
            else {
                val id = JSONObject(r.body.clone().readUtf8()).optString("model")
                models += id
                if (id == FALLBACK) TestServer.sse(Fixtures.chunk("FROM_FALLBACK"), Fixtures.finish(), "[DONE]") else primary()
            }
        }
    }

    private fun agentChat(): Conversation = runBlocking {
        val agent = Agent(id = "stall-agent", name = "Агент", instruction = "Ти агент.", fallbackModel = "or|$FALLBACK")
        dao.save(agent)
        Conversation.agent(agent).also { dao.save(it) }
    }

    /** Sends one turn and returns the reply and how long the turn took. */
    private fun send(c: Conversation, text: String): Pair<Message, Long> = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val started = System.nanoTime()
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" } to TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
    }

    private fun posts() = TestServer.requests.count { it.path!!.endsWith("/chat/completions") }

    private fun assertTimedOut(reply: Message, tookMs: Long, c: Conversation) {
        assertEquals("a stalled provider ends the turn, never a silent loader", "Failed", reply.status)
        assertEquals("Timeout", JSONObject(reply.meta).getJSONObject("error").getString("kind"))
        assertTrue("ended within the idle timeout plus overhead, took $tookMs ms", tookMs < 10_000)
        assertEquals("FAILED", runBlocking { jobs.forMessage(reply.id) }?.state)
        assertTrue(c.id !in engine.active.value)
    }

    @Test
    fun aProviderThatNeverAnswersEndsFailedWithinTheTimeoutAfterOnePostAndNoFallback() {
        serve { MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) }
        val c = agentChat()
        val (reply, took) = send(c, "Привіт")
        assertTimedOut(reply, took, c)
        assertEquals("exactly one POST: the request may be generating (and billed) on the provider", 1, posts())
        assertFalse("no fallback for a request that already reached the provider", FALLBACK in models)
    }

    private fun stallAfterTheFirstToken() {
        val first = "data: ${Fixtures.chunk("ПОЧАТОК відповіді")}\n\n"
        serve {
            TestServer.sse(Fixtures.chunk("ПОЧАТОК відповіді"), Fixtures.chunk(" КІНЕЦЬ"), Fixtures.finish(), "[DONE]")
                // The first event, then silence far longer than the idle timeout.
                .throttleBody(first.toByteArray().size.toLong(), 60, TimeUnit.SECONDS)
        }
    }

    @Test
    fun aStreamThatStallsAfterTheFirstTokenKeepsTheShownTextAndIsNeverResent() {
        stallAfterTheFirstToken()
        // Without tools the prose streams straight into the reply the user is reading.
        val c = Conversation(chatConfig = ChatConfig(tools = false).toJson()).also { runBlocking { dao.save(it) } }
        val (reply, took) = send(c, "Розкажи")
        assertTimedOut(reply, took, c)
        assertTrue("what arrived stays: '${reply.text}'", reply.text.contains("ПОЧАТОК відповіді"))
        assertFalse(reply.text.contains("КІНЕЦЬ"))
        assertEquals(1, posts())
    }

    @Test
    fun anAgentStreamThatStallsAfterTheFirstTokenIsNeverPatchedByTheFallback() {
        stallAfterTheFirstToken()
        val c = agentChat()
        val (reply, took) = send(c, "Розкажи")
        assertTimedOut(reply, took, c)
        assertFalse("no fallback after the first token", FALLBACK in models)
        assertFalse(reply.text.contains("FROM_FALLBACK"))
        assertFalse(reply.text.contains("КІНЕЦЬ"))
        assertEquals(1, posts())
    }

    @Test
    fun aPlainChatStallIsOnePostAndTheNextTurnStartsNormally() {
        var stall = true
        serve { if (stall) MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE) else TestServer.sse(Fixtures.chunk("Гаразд"), Fixtures.finish(), "[DONE]") }
        val c = Conversation().also { runBlocking { dao.save(it) } }
        val (failed, took) = send(c, "Привіт")
        assertTimedOut(failed, took, c)
        assertEquals(1, posts())
        stall = false
        val (ok, _) = send(c, "Ти тут?")
        assertEquals("Completed", ok.status)
        assertEquals("Гаразд", ok.text)
        assertEquals("the failed turn stays as it was", "Failed", runBlocking { dao.message(failed.id)!! }.status)
        assertEquals(2, posts())
    }

    private companion object { const val FALLBACK = "deepseek/deepseek-v4.1-flash" }

    /** ENG-05 (audit 9.5.0): without streaming nothing arrives until the whole reply does, and every long one was ended as «stalled». */
    @Test
    fun aReplyWithoutStreamingMayTakeLongerThanTheSilenceOfAStream() = runBlocking {
        serve {
            MockResponse().setHeader("Content-Type", "application/json").setBodyDelay(1_500, TimeUnit.MILLISECONDS)
                .setBody(JSONObject().put("choices", org.json.JSONArray().put(JSONObject().put("index", 0).put("finish_reason", "stop")
                    .put("message", JSONObject().put("role", "assistant").put("content", "Довга відповідь")))).toString())
        }
        val c = Conversation.main().also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Подумай"))
        withTimeout(20_000) { engine.generate(c, provider, model, ChatSettings(stream = false))!!.join() }
        val reply = dao.history(c.id).last { it.role == "assistant" }
        assertEquals("Completed", reply.status)
        assertEquals("Довга відповідь", reply.text)
    }

    /** NET-06: the reply is whole at [DONE]; a connection the server leaves open after it made it a failed one. */
    @Test
    fun aFinishedReplyIsFinishedThoughTheConnectionStaysOpen() {
        serve {
            val whole = listOf(Fixtures.chunk("Уся відповідь"), Fixtures.finish(), "[DONE]").joinToString("") { "data: $it\n\n" }
            // After the end of the reply the server holds the connection with a tail it sends a minute later.
            MockResponse().setHeader("Content-Type", "text/event-stream").setBody(whole + ": bye\n\n").throttleBody(whole.toByteArray().size.toLong(), 60, TimeUnit.SECONDS)
        }
        val (reply, _) = send(Conversation.main().also { runBlocking { dao.save(it) } }, "Привіт")
        assertEquals("Completed", reply.status)
        assertEquals("Уся відповідь", reply.text)
        assertEquals(1, posts())
    }
}
