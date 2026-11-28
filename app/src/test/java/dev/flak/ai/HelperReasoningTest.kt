package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.Dialect
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.character.HelperReasoning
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
 * A Character's service calls ask for the least reasoning the model allows (Pixel 10, 4.2.0-rc.12: GLM Flash Latest spent
 * 2 961 and 11 730 reasoning tokens on two extractions of Character 2's chat, 27 s and 73 s, more than her eight replies cost).
 * Her replies keep the reasoning the user chose; other chats' service calls are unchanged.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class HelperReasoningTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var rejectReasoning = false
    @Volatile private var servedAnswer = false

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")

    private fun info(reasoning: JSONObject?, params: List<String>) = ModelInfo.parse(JSONObject().put("id", "m/x").put("name", "X")
        .put("supported_parameters", JSONArray(params)).apply { reasoning?.let { put("reasoning", it) } }.toString())

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                rejectReasoning && body.contains("\"reasoning_effort\"") -> MockResponse().setResponseCode(400).setBody("""{"error":{"message":"reasoning is not supported","code":400}}""")
                isExtraction(body) -> if (!servedAnswer) plain("""{"memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"declined_replies":[]}""")
                    // As OpenRouter answers: the upstream that served the call and what it spent, reasoning included.
                    else MockResponse().setBody(JSONObject().put("provider", "Morph").put("choices", JSONArray().put(JSONObject().put("message", JSONObject()
                        .put("role", "assistant").put("content", """{"memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"declined_replies":[]}"""))))
                        .put("usage", JSONObject().put("prompt_tokens", 1600).put("completion_tokens", 1678)
                            .put("completion_tokens_details", JSONObject().put("reasoning_tokens", 1592))).toString())
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Привіт)"), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            // A model that reasons unless told otherwise. The test server speaks the OpenAI-compatible dialect: the lowest
            // listed effort goes as reasoning_effort (OpenRouter's «none» is checked on the request body below).
            val base = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
            model = base.copy(raw = JSONObject(base.raw).put("supported_parameters", JSONArray(listOf("reasoning_effort", "tools", "temperature")))
                .put("reasoning", JSONObject().put("supported_efforts", JSONArray(listOf("minimal", "low", "high")))).toString())
            dao.saveModels(listOf(model))
        }
    }

    @Test fun theLeastReasoningEachProviderAllows() {
        val optional = info(null, listOf("reasoning"))
        val mandatory = info(JSONObject().put("mandatory", true).put("supported_efforts", JSONArray(listOf("low", "medium", "high"))), listOf("reasoning"))
        val minimal = info(JSONObject().put("supported_efforts", JSONArray(listOf("minimal", "low", "high"))), listOf("reasoning_effort"))
        val none = info(null, listOf("temperature"))
        assertEquals("none", HelperReasoning.effort(Dialect.OPENROUTER, optional))
        assertEquals("low", HelperReasoning.effort(Dialect.OPENROUTER, mandatory))
        assertNull(HelperReasoning.effort(Dialect.OPENROUTER, none))
        assertEquals("minimal", HelperReasoning.effort(Dialect.OPENAI_COMPATIBLE, minimal))
        // A server that does not take reasoning_effort gets nothing it would reject.
        assertNull(HelperReasoning.effort(Dialect.OPENAI_COMPATIBLE, info(JSONObject().put("supported_efforts", JSONArray(listOf("low"))), listOf("temperature"))))
        assertNull(HelperReasoning.effort(Dialect.ANTHROPIC, optional))
        assertNull(HelperReasoning.effort(Dialect.OPENROUTER, null))
    }

    private fun characterChat(id: String): Conversation = runBlocking {
        val c = Templates.character(Templates.characters.first { it.key == "blank" }, "Character 2", null).copy(id = id, instructions = "Ти — Character 2.")
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    private fun turn(c: Conversation, text: String) = runBlocking {
        val t = System.currentTimeMillis() - 600_000
        listOf("user" to "Привіт", "assistant" to "Привіт, Мась)", "user" to "Як ти?", "assistant" to "Скучила)", "user" to "Я теж", "assistant" to "Ммм)").forEachIndexed { i, (role, line) ->
            dao.save(Message(conversationId = c.id, role = role, text = line, status = "Completed", created = t + i * 10))
        }
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
    }

    @Test fun aCharactersExtractionAsksForNoReasoningAndHerReplyIsUnchanged() {
        turn(characterChat("quiet"), "Розкажи, що робиш")
        val extraction = JSONObject(bodies.first(::isExtraction))
        assertEquals("minimal", extraction.getString("reasoning_effort"))
        val reply = JSONObject(bodies.first { !isExtraction(it) && it.contains("\"stream\":true") && it.contains("Розкажи, що робиш") })
        assertFalse("the reply keeps the user's reasoning choice: $reply", reply.has("reasoning_effort") || reply.has("reasoning"))
        // On OpenRouter the same call asks for no reasoning at all.
        val body = dev.flak.ai.domain.buildChatBody(Dialect.OPENROUTER, dev.flak.ai.domain.ChatRequest("z-ai/glm", JSONArray(), stream = false,
            options = dev.flak.ai.domain.GenerationOptions(reasoningEffort = HelperReasoning.effort(Dialect.OPENROUTER, info(null, listOf("reasoning")))),
            info = info(null, listOf("reasoning"))))
        assertEquals("none", body.getJSONObject("reasoning").getString("effort"))
    }

    /**
     * DIAG-02 (Character System audit, 2026-10-20): a decision asked for no reasoning came back with 1 592 reasoning tokens in 9 s,
     * and which upstream had ignored the setting could not be told. A helper's Usage row now keeps who answered and what FlaK asked.
     */
    @Test fun aHelpersUsageRowSaysWhoAnsweredAndWhatReasoningWasAsked() {
        servedAnswer = true
        turn(characterChat("served"), "Розкажи, що робиш")
        val row = runBlocking {
            withTimeout(5_000) {
                var found: Usage? = null
                while (found == null) {
                    found = dao.usageSince(0).firstOrNull { it.raw.contains(dev.flak.ai.network.SERVED_BY) }
                    if (found == null) kotlinx.coroutines.delay(20)
                }
                found
            }
        }
        val raw = JSONObject(row.raw)
        assertEquals("Morph", raw.getString(dev.flak.ai.network.SERVED_BY))
        assertEquals("minimal", raw.getString(dev.flak.ai.network.REASONING_ASKED))
        assertEquals(1592, raw.getJSONObject("completion_tokens_details").getInt("reasoning_tokens"))
    }

    @Test fun aProviderThatRejectsTheSettingGetsTheCallWithoutIt() {
        rejectReasoning = true
        turn(characterChat("fallback"), "Розкажи, що робиш")
        val extractions = bodies.filter(::isExtraction)
        assertEquals("one try with the setting, one without: $extractions", 2, extractions.size)
        assertTrue(JSONObject(extractions[0]).has("reasoning_effort"))
        assertFalse(JSONObject(extractions[1]).has("reasoning_effort"))
    }
}
