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
import dev.flak.ai.domain.StreamEvent
import dev.flak.ai.domain.StreamParser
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
 * A4: OpenRouter reasoning models such as Arcee "Trinity Large Thinking" ended with
 * finish_reason=stop and FlaK reported "Empty response". Every response shape that carries an
 * answer — string content, content-part arrays, a final `message` next to an empty `delta`, and an
 * answer misfiled into `reasoning` after the model's own `</think>` — must reach the stored answer;
 * reasoning itself is never shown, and a genuinely reasoning-only turn still fails honestly.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ReasoningModelResponseTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var characters: CharacterDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private val trinityId = "arcee-ai/trinity-large-thinking"
    private val secret = "PRIVATE_CHAIN_OF_THOUGHT"

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        engine.networkRetryDelays = emptyList()
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl())
            val raw = JSONObject()
                .put("id", trinityId).put("name", "Arcee AI: Trinity Large Thinking").put("context_length", 131072)
                .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text")))
                .put("supported_parameters", JSONArray(listOf("reasoning", "include_reasoning", "max_tokens", "temperature", "tools", "tool_choice")))
                .put("_api", "chat")
            model = ModelEntity(provider.id, trinityId, "Arcee AI: Trinity Large Thinking", raw.toString(), false)
            dao.saveModels(listOf(model))
        }
    }

    // ------------------------------------------------------------------ wire shapes

    private fun choice(vararg pairs: Pair<String, Any?>) =
        JSONObject().put("choices", JSONArray().put(Fixtures.json("index" to 0, *pairs))).toString()

    private fun delta(vararg pairs: Pair<String, Any?>) = choice("delta" to Fixtures.json(*pairs))

    private fun parts(vararg texts: String, type: String = "text") =
        JSONArray(texts.map { JSONObject().put("type", type).put("text", it) })

    private fun stop() = Fixtures.finish("stop")

    private fun completion(message: JSONObject, finish: String = "stop") =
        MockResponse().setHeader("Content-Type", "application/json").setBody(
            JSONObject().put("id", "gen-1").put("model", trinityId)
                .put("choices", JSONArray().put(JSONObject().put("index", 0).put("message", message.put("role", "assistant")).put("finish_reason", finish)))
                .put("usage", JSONObject().put("prompt_tokens", 10).put("completion_tokens", 20).put("total_tokens", 30))
                .toString()
        )

    private fun send(text: String, c: Conversation = Conversation().also { runBlocking { dao.save(it) } }): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun assertAnswer(expected: String, m: Message) {
        assertEquals("diagnostics=${m.diagnostics} meta=${m.meta}", "Completed", m.status)
        assertEquals(expected, m.text)
        assertFalse("reasoning is never the visible answer", m.text.contains(secret))
        assertFalse(JSONObject(m.meta).has("error"))
    }

    // ------------------------------------------------------------------ engine: streaming

    @Test
    fun streamingPlainAnswer() {
        TestServer.handler = { TestServer.sse(Fixtures.chunk("Привіт! "), Fixtures.chunk("Чим допомогти?"), stop(), "[DONE]") }
        val answer = send("Привіт")
        assertAnswer("Привіт! Чим допомогти?", answer)
        assertFalse("no reasoning, no «міркування N с»", JSONObject(answer.meta).has("thoughtMs"))
    }

    @Test
    fun streamingReasoningThenAnswerShowsOnlyTheAnswer() {
        TestServer.handler = {
            TestServer.sse(
                delta("role" to "assistant", "content" to "", "reasoning" to "$secret step one. "),
                delta("content" to null, "reasoning" to "step two.",
                    "reasoning_details" to JSONArray().put(JSONObject().put("type", "reasoning.text").put("text", "step two.").put("index", 0))),
                delta("content" to "Відповідь: 4.", "reasoning" to null),
                stop(), "[DONE]",
            )
        }
        val answer = send("Скільки буде 2+2?")
        assertAnswer("Відповідь: 4.", answer)
        assertTrue(JSONObject(answer.meta).optBoolean("reasoning"))
        // From the first reasoning to the first text: the label on the model's line.
        assertTrue(answer.meta, JSONObject(answer.meta).optLong("thoughtMs", -1) >= 0)
    }

    @Test
    fun streamingFinishStopWithContentOnlyInPartsIsNotEmpty() {
        TestServer.handler = {
            TestServer.sse(
                delta("reasoning" to secret),
                delta("content" to parts("Частина ", "перша.")),
                delta("content" to parts(" Друга.", type = "output_text")),
                stop(), "[DONE]",
            )
        }
        assertAnswer("Частина перша. Друга.", send("Розкажи"))
    }

    @Test
    fun streamingFinalMessageNextToEmptyDeltaIsTheAnswer() {
        TestServer.handler = {
            TestServer.sse(
                delta("reasoning" to secret),
                choice("delta" to JSONObject(), "message" to JSONObject().put("role", "assistant").put("content", "Готово."), "finish_reason" to "stop"),
                "[DONE]",
            )
        }
        assertAnswer("Готово.", send("Зроби"))
    }

    /** The provider's reasoning parser swallowed the model's `</think>` and the answer after it. */
    @Test
    fun answerMisfiledIntoReasoningAfterThinkCloseIsRecoveredWithoutTheReasoning() {
        TestServer.handler = {
            TestServer.sse(
                delta("role" to "assistant", "content" to "", "reasoning" to "$secret: the user greets me.\n</th"),
                delta("content" to "", "reasoning" to "ink>\n\nДобрий день! Як справи?"),
                stop(), "[DONE]",
            )
        }
        assertAnswer("Добрий день! Як справи?", send("Добрий день"))
    }

    /** Reasoning with no answer anywhere is still an honest EmptyResponse — never reasoning shown as the answer. */
    @Test
    fun reasoningOnlyTurnStillFailsAsEmptyResponse() {
        TestServer.handler = { TestServer.sse(delta("content" to "", "reasoning" to "$secret without any answer"), stop(), "[DONE]") }
        val answer = send("Привіт")
        assertEquals("Failed", answer.status)
        assertTrue(answer.text.isBlank())
        assertEquals("EmptyResponse", JSONObject(answer.meta).getJSONObject("error").getString("kind"))
        assertTrue(JSONObject(answer.meta).getJSONObject("error").optString("raw").contains("reasoning=true"))
    }

    /** A reasoning-only finish=stop reply retries once with reasoning disabled so transient empty turns recover. */
    @Test
    fun reasoningOnlyEmptyTurnRetriesOnceWithDisabledThinkingAndSucceeds() = runBlocking {
        val venice = ProviderEntity(id = "venice-test", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
        dao.save(venice)
        credentials.put(venice.id, "venice-key")
        val raw = JSONObject()
            .put("id", "deepseek-v4-1-flash-uncensored").put("name", "DeepSeek V4.1 Flash Uncensored").put("context_length", 131072)
            .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("text")))
            .put("supported_parameters", JSONArray(listOf("reasoning", "include_reasoning", "reasoning_effort", "max_tokens", "temperature", "tools")))
            .put("reasoning", JSONObject().put("supported_efforts", JSONArray(listOf("low", "high", "max"))).put("default_effort", "high").put("mandatory", false))
            .put("_api", "chat")
        val veniceModel = ModelEntity(venice.id, "deepseek-v4-1-flash-uncensored", "DeepSeek V4.1 Flash Uncensored", raw.toString(), false)
        dao.saveModels(listOf(veniceModel))

        val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
        TestServer.handler = { req ->
            bodies += req.body.clone().readUtf8()
            if (bodies.size == 1) {
                TestServer.sse(delta("content" to "", "reasoning" to "$secret thinking only"), stop(), "[DONE]")
            } else {
                TestServer.sse(delta("content" to "Привіт, все добре!"), stop(), "[DONE]")
            }
        }
        val c = Conversation().also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Привіт"))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, venice, veniceModel, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        val answer = dao.history(c.id).last { it.role == "assistant" }
        assertEquals(2, bodies.size)
        assertAnswer("Привіт, все добре!", answer)
        val retryBody = JSONObject(bodies[1])
        assertTrue(
            "retry request must disable thinking on Venice: ${bodies[1]}",
            retryBody.optJSONObject("venice_parameters")?.optBoolean("disable_thinking") == true,
        )
    }

    // ------------------------------------------------------------------ engine: non-streaming

    @Test
    fun nonStreamingPlainAnswer() {
        TestServer.handler = { completion(JSONObject().put("content", "Просто відповідь.")) }
        assertAnswer("Просто відповідь.", send("Питання"))
    }

    @Test
    fun nonStreamingReasoningAndAnswer() {
        TestServer.handler = {
            completion(JSONObject().put("content", "Столиця — London.").put("reasoning", secret)
                .put("reasoning_details", JSONArray().put(JSONObject().put("type", "reasoning.text").put("text", secret))))
        }
        assertAnswer("Столиця — London.", send("Столиця України?"))
    }

    @Test
    fun nonStreamingFinishStopWithContentOnlyInParts() {
        TestServer.handler = { completion(JSONObject().put("content", parts("Рядок один.", "\nРядок два.")).put("reasoning", secret)) }
        assertAnswer("Рядок один.\nРядок два.", send("Два рядки"))
    }

    // ------------------------------------------------------------------ character chat

    @Test
    fun characterChatKeepsAReasoningModelAnswerDeliveredAsParts() {
        TestServer.semanticFixture = true
        TestServer.handler = {
            TestServer.sse(delta("reasoning" to secret), delta("content" to parts("*усміхається* Привіт, радий тебе бачити!")), stop(), "[DONE]")
        }
        val c = runBlocking {
            characters.save(Character(id = "trinity1", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("trinity1")!!).also { dao.save(it) }
        }
        // The finished reply keeps her spoken words only: the action in asterisks goes (StageDirections, 9.3.26).
        assertAnswer("Привіт, радий тебе бачити!", send("Привіт, як ти?", c))
    }

    // ------------------------------------------------------------------ parser

    private fun parse(vararg events: String): Pair<String, List<StreamEvent>> {
        val parser = StreamParser(Dialect.OPENROUTER)
        val all = events.flatMap { parser.accept(it) } + parser.finish()
        return all.filterIsInstance<StreamEvent.Text>().joinToString("") { it.value } to all
    }

    @Test
    fun parserNormalizesEveryContentShapeAndNeverEmitsReasoning() {
        assertEquals("a", parse(delta("content" to "a"), stop()).first)
        assertEquals("ab", parse(delta("content" to parts("a", "b")), stop()).first)
        assertEquals("ab", parse(delta("content" to parts("a", "b", type = "output_text")), stop()).first)
        assertEquals("v", parse(delta("content" to JSONArray().put(JSONObject().put("type", "text").put("text", JSONObject().put("value", "v")))), stop()).first)
        assertEquals("", parse(delta("content" to JSONArray().put(JSONObject().put("type", "image_url").put("image_url", JSONObject().put("url", "x")))), stop()).first)
        assertEquals("", parse(delta("content" to null, "reasoning" to secret), stop()).first)
        // Both an answer in content and a think-wrapped tail in reasoning: content wins, nothing duplicated.
        assertEquals("real", parse(delta("reasoning" to "x</think>misfiled"), delta("content" to "real"), stop()).first)
        // A delta answer is never repeated by a trailing full message.
        assertEquals("once", parse(delta("content" to "once"),
            choice("delta" to JSONObject(), "message" to JSONObject().put("content", "once"), "finish_reason" to "stop")).first)
        // Answer recovered from reasoning_details when there is no plain reasoning string.
        assertEquals("ok", parse(delta("reasoning_details" to JSONArray().put(JSONObject().put("type", "reasoning.text").put("text", "$secret</think>ok")))).first)
    }
}
