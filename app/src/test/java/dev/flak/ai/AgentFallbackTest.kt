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
import kotlinx.coroutines.flow.first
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
 * An agent's fallback model takes over only while nothing of the first model's answer has
 * arrived. Streamed prose was held in a provisional buffer with tools offered (a Character's still is);
 * the fallback check looked only at the reply, so after a mid-stream 5xx the fallback model's
 * whole answer was appended to the first model's half answer (and to its reasoning blocks).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentFallbackTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private val models = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var primary: () -> MockResponse = { TestServer.sse(Fixtures.chunk("HALF_FROM_PRIMARY "), """{"error":{"code":502,"message":"upstream overloaded"}}""") }
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (!r.path!!.endsWith("/chat/completions")) MockResponse().setResponseCode(404)
            else {
                val id = JSONObject(body).optString("model")
                models += id
                if (id == FALLBACK) TestServer.sse(Fixtures.chunk("FULL_FROM_FALLBACK"), Fixtures.finish(), "[DONE]") else primary()
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun send(): Message = runBlocking {
        val agent = Agent(id = "fallback", name = "Агент", instruction = "Ти агент.", tools = "calculator", fallbackModel = "or|$FALLBACK")
        dao.save(agent)
        val c = Conversation.agent(agent).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Порахуй 2+2 і поясни"))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        dao.history(c.id).last { it.role == "assistant" }
    }

    @Test
    fun aFailureAfterTheFirstModelStartedAnsweringIsNotPatchedWithTheFallbacksAnswer() {
        val answer = send()
        assertFalse("no second paid request once the first model has answered: $models «${answer.text}» ${answer.status} ${answer.diagnostics}", FALLBACK in models)
        assertFalse(answer.text, answer.text.contains("HALF_FROM_PRIMARY") && answer.text.contains("FULL_FROM_FALLBACK"))
        assertFalse(answer.text.contains("FULL_FROM_FALLBACK"))
    }

    @Test
    fun aFailureBeforeAnythingArrivedStillUsesTheFallback() {
        primary = { MockResponse().setResponseCode(502).setBody("""{"error":{"code":502,"message":"upstream overloaded"}}""") }
        val answer = send()
        assertTrue(FALLBACK in models)
        assertEquals("FULL_FROM_FALLBACK", answer.text)
    }

    private companion object { const val FALLBACK = "deepseek/deepseek-v4.1-flash" }
}
