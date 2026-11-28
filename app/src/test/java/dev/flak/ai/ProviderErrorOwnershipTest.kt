package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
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
 * dev.18 device report: a Character chat visibly selected/succeeding on "Google: Gemini 3.5 Flash
 * Lite" also showed a terminal "OpenRouter не повернув відповіді" error card mid-conversation,
 * suspected stale/misattributed job or turn ownership.
 *
 * Investigation (see docs/TASKS.md "dev.18 — stale provider error"): every [ChatEngine.run] call
 * creates ONE fresh [Message] (`answer`, a new random id) bound to its own `jobId`; the single
 * active-job-per-conversation guard (`jobs[conversation.id]`) stays registered until that job's own
 * `finally` block unregisters it, so a second `generate()` for the same conversation cannot start
 * while an older one is still writing — no two `run()` invocations for one conversation can be
 * concurrently alive. `MessageMeta` (Messages.kt) parses `error`/`imageFailure` strictly from the
 * ONE message row being rendered, never from any shared/global state. No automatic provider
 * substitution exists in [dev.flak.ai.domain.context.ModelResolver] — the provider used for a turn
 * is exactly what `ChatViewModel` passed to `engine.generate(...)` for that turn. `retry()` deletes
 * the failed turn before regenerating, so a failed message that survives in history was never
 * retried — it is a genuine distinct turn.
 *
 * These tests pin that architecture down as regression coverage: an old turn's failure, attributed
 * to the provider that actually ran it, must survive unmodified once a later turn on a DIFFERENT
 * provider succeeds in the same conversation (including after a simulated reload).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ProviderErrorOwnershipTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var openRouter: ProviderEntity
    private lateinit var openRouterModel: ModelEntity
    private lateinit var google: ProviderEntity
    private lateinit var googleModel: ModelEntity
    private val bodies = CopyOnWriteArrayList<String>()
    private val requestCount = AtomicInteger(0)

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        runBlocking {
            openRouter = Fixtures.seedProvider(dao, prefs)
            openRouterModel = dao.catalog(openRouter.id).first { it.id == "anthropic/claude-opus-5.5" }
            // A second, distinct provider entity — same local test server, different identity — the
            // exact shape of "OpenRouter" vs a direct "Google Gemini" provider on a real device.
            google = ProviderEntity(id = "gg", name = "Google Gemini", baseUrl = TestServer.baseUrl())
            dao.save(google)
            googleModel = ModelEntity(google.id, "gemini-3.5-flash-lite", "Gemini 3.5 Flash Lite", "{}")
            dao.saveModels(listOf(googleModel))
            credentials.put(google.id, "sk-google-secret")
            characters.save(Character(id = "character2", name = "Character 2", memoryMode = "OFF"))
        }
    }

    private fun conversation(): Conversation = runBlocking { Conversation.character(characters.character("character2")!!).also { dao.save(it) } }

    /** First request: an empty stream (no text/tool/image) — the real device's OpenRouter turn. Second: a normal answer — the real device's later Gemini turn. */
    private fun serveOldFailureThenNewSuccess() {
        TestServer.handler = { r ->
            bodies += r.body.clone().readUtf8()
            if (requestCount.getAndIncrement() == 0) TestServer.sse(Fixtures.finish(), "[DONE]")
            else TestServer.sse(Fixtures.chunk("Привіт! Усе добре."), Fixtures.finish(), "[DONE]")
        }
    }

    private fun send(c: Conversation, text: String, provider: ProviderEntity, model: ModelEntity): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    @Test
    fun anOldOpenRouterFailureIsNeverOverwrittenOrRelabeledByALaterGoogleSuccess() {
        serveOldFailureThenNewSuccess()
        val c = conversation()

        val failed = send(c, "Привіт", openRouter, openRouterModel)
        assertEquals("the empty OpenRouter turn is a terminal failure", "Failed", failed.status)
        assertEquals("OpenRouter", failed.provider)
        val failedError = JSONObject(failed.meta).getJSONObject("error")
        assertEquals(ErrorKind.EmptyResponse.name, failedError.getString("kind"))
        assertEquals("the failure names the provider that actually produced it", "OpenRouter", failedError.getString("provider"))

        val ok = send(c, "Як справи?", google, googleModel)
        assertEquals("Completed", ok.status)
        assertEquals("Google Gemini", ok.provider)
        assertTrue(ok.text.isNotBlank())
        assertFalse("a successful turn must carry no error", JSONObject(ok.meta).has("error"))
        assertNotEquals("the two turns are distinct messages", failed.id, ok.id)

        // Reload: fetch both rows fresh from Room, as a restart/recreation would.
        val reloaded = runBlocking { dao.history(c.id) }
        val reloadedFailed = reloaded.first { it.id == failed.id }
        val reloadedOk = reloaded.first { it.id == ok.id }
        assertEquals("Failed", reloadedFailed.status)
        assertEquals("OpenRouter", reloadedFailed.provider)
        assertEquals("OpenRouter", JSONObject(reloadedFailed.meta).getJSONObject("error").getString("provider"))
        assertEquals("Completed", reloadedOk.status)
        assertEquals("Google Gemini", reloadedOk.provider)
        assertFalse(JSONObject(reloadedOk.meta).has("error"))
    }

    @Test
    fun modelSwitchMidConversationCannotLeakTheOldProvidersFailureIntoTheNewTurn() {
        serveOldFailureThenNewSuccess()
        val c = conversation()
        send(c, "Привіт", openRouter, openRouterModel)
        val switched = send(c, "Ти тут?", google, googleModel)
        // The new turn's own meta must be self-contained: no trace of the old provider/error.
        assertEquals("Google Gemini", switched.provider)
        assertFalse(JSONObject(switched.meta).has("error"))
        assertFalse("the new turn's own request body must not reference the old provider", bodies.last().contains("OpenRouter"))
    }
}
