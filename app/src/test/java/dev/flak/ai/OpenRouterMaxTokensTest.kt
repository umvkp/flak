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
 * Reported: an OpenRouter request failed with «max_tokens=65536». FlaK never sends an output limit
 * of its own (AGENTS: no token limit for reply length): a chat request to OpenRouter carries
 * max_tokens only when the user set one, and then exactly that value. Checked on the real engine
 * path with models whose catalog maximum output is large (128 000 and 943 718).
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class OpenRouterMaxTokensTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private val chat = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (r.path!!.endsWith("/chat/completions") && !body.contains("You maintain long-term memory")) chat += JSONObject(body)
            TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]")
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs) }
    }

    @After
    fun tearDown() { runBlocking { prefs.set("generation", "{}"); prefs.set("rawParams", "{}") } }

    private fun send(modelId: String): JSONObject = runBlocking {
        val c = Conversation().also { dao.save(it) }
        val model = dao.catalog(provider.id).first { it.id == modelId }
        dao.save(Message(conversationId = c.id, role = "user", text = "привіт"))
        withTimeout(30_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings.resolve(prefs.values.first(), c.config, canWeb = false))!!.join()
            engine.background.first { it == 0 }
        }
        chat.last()
    }

    @Test
    fun noOutputLimitIsSentUnlessTheUserSetsOne() {
        for (id in listOf("anthropic/claude-opus-5.5", "deepseek/deepseek-v4.1-flash")) {
            val body = send(id)
            assertFalse("$id: FlaK adds no max_tokens of its own: $body", body.has("max_tokens"))
            assertFalse("$id: nor max_completion_tokens", body.has("max_completion_tokens"))
        }
    }

    @Test
    fun aUserSetLimitIsSentExactly() {
        runBlocking { prefs.set("generation", """{"max_tokens":2048}""") }
        assertEquals(2048, send("deepseek/deepseek-v4.1-flash").getInt("max_tokens"))
    }
}
