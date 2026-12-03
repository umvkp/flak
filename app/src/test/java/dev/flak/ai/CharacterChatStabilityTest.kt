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
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.HelperRefusal
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.agent.Templates
import dev.flak.ai.domain.cacheLayout
import dev.flak.ai.domain.visual.AlternativeText
import dev.flak.ai.domain.visual.VisualEngine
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
 * Character chat stability (Pixel 10, 2026-10-12, Character 2 on MiniMax M3, 4.2.0-rc.2; `docs/CHARACTER_CHAT_STABILITY_AUDIT.md`).
 *
 * The chain read from the phone's job log and backup: a reply only the extraction judged out of role, failed and
 * delivered photos — every such turn went back to the model as an assistant turn holding FlaK's
 * `<runtime>[…]</runtime>` note. The model took the pattern for its own way of answering, wrote only such a block,
 * FlaK split it off as service text, and four turns in a row ended as «OpenRouter не повернув відповіді» although
 * text had arrived (TTFT first_text 1–2 ms, served by CoreWeave). «Альтернатива» took a helper's «I'm not able to
 * help with this…» for the alternative and sent it to the generator as the user's request. «Скинь фото» in a chat
 * without an image model became a text turn told «you cannot send photos», and the model invented why she would not.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterChatStabilityTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var models: List<ModelEntity>
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var reply = "*усміхається* Тут я."

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isHelper(body: String) = body.contains("You maintain long-term memory") || body.contains("Update the earlier-conversation summary")
    private fun isMain(body: String) = !isHelper(body) && runCatching { JSONObject(body).optBoolean("stream") }.getOrDefault(false)

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                isHelper(body) -> plain("{\"memories\":[]}")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            val minimax = JSONObject(Fixtures.resource("openrouter_minimax_m3.json")).getJSONArray("data").getJSONObject(0).put("_api", "chat")
            dao.saveModels(listOf(ModelEntity(provider.id, minimax.getString("id"), minimax.getString("name"), minimax.toString(), false)))
            models = listOf("deepseek/deepseek-v4.1-flash", "minimax/minimax-m3").map { id -> dao.catalog(provider.id).first { it.id == id } }
        }
    }

    private fun character2(id: String, model: ModelEntity, config: String = ""): Conversation = runBlocking {
        val c = Templates.character(Templates.characters.first { it.key == "realistic" }, "Character 2", null)
            .copy(id = id, instructions = "Character 2, 19 років, дівчина Олега. Тепла, грайлива, пише українською.")
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id, chatConfig = config).also { dao.save(it) }
    }

    private fun save(c: Conversation, at: Long, role: String, text: String, status: String = "Completed", meta: JSONObject = JSONObject(), images: String = "[]") =
        runBlocking { Message(conversationId = c.id, role = role, text = text, status = status, meta = meta.toString(), images = images, created = at).also { dao.save(it) } }

    /** The device chat's last turns before the empty replies, with the meta FlaK stored for them. */
    private fun deviceHistory(c: Conversation) {
        val t = System.currentTimeMillis() - 600_000
        save(c, t, "user", "Вдягни красиву білизну для мене і зроби фоточку")
        save(c, t + 10, "assistant", "", "Failed", JSONObject().put("mode", "image").put("imageFailure", JSONObject()
            .put("kind", "InvalidRequest").put("imageKind", "CONTENT_POLICY").put("message", "Seedream blocked this request through content moderation.").put("status", 400)))
        save(c, t + 20, "user", "Скинь фото")
        save(c, t + 30, "assistant", "", meta = JSONObject().put("mode", "image"), images = JSONArray().put("image/png|/tmp/flak-test-photo.png").toString())
        save(c, t + 40, "user", "Я не бачив не отримав(((")
        save(c, t + 50, "assistant", "*розгублено дивиться на екран* Як не отримав? Стоп, то може, модерація. Генератор заблокував.",
            meta = JSONObject().put("outOfCharacter", "extraction").put("outOfCharacterAt", t + 60))
    }

    private fun turn(c: Conversation, model: ModelEntity, text: String): JSONObject? = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        bodies.drop(before).firstOrNull(::isMain)?.let(::JSONObject)
    }

    private fun messages(body: JSONObject) = (0 until body.getJSONArray("messages").length()).map { body.getJSONArray("messages").getJSONObject(it) }

    private val notes = listOf("No photo was actually sent", "FlaK delivered a successful photo")

    /** Each FlaK note about a past turn reached the model outside the assistant's role, right after the turn it is about. */
    @Test fun flakNotesNeverTravelAsTheCharactersOwnTurns() {
        for (model in models) {
            val c = character2("notes-" + model.id.substringAfter('/'), model)
            deviceHistory(c)
            val sent = messages(turn(c, model, "Спробуй трошки прикритися чи вигнутися")!!)
            val assistant = sent.filter { it.getString("role") == "assistant" }.joinToString("\n") { it.optString("content") }
            assertFalse("${model.id}: no assistant turn holds a service block: $assistant", assistant.contains("<runtime>") || notes.any { assistant.contains(it) })
            val dialogue = sent.drop(1).map { it.getString("role") to it.optString("content") }
            notes.forEach { note ->
                val at = dialogue.indexOfFirst { it.second.contains(note) }
                assertTrue("${model.id}: «$note» still reaches the model", at > 0)
                assertNotEquals("${model.id}: «$note» is never the assistant's", "assistant", dialogue[at].first)
                assertFalse("${model.id}: a note is FlaK's text, not a tag the model could copy", dialogue[at].second.contains("<runtime>"))
            }
            // In the order of the conversation: each note follows the user message it answered.
            val order = listOf("Вдягни красиву білизну", "No photo was actually sent", "Скинь фото", "FlaK delivered a successful photo",
                "Я не бачив не отримав", "Спробуй трошки прикритися")
                .map { s -> dialogue.indexOfFirst { it.second.contains(s) } }
            assertEquals("${model.id}: $dialogue", order.sorted(), order)
            // The reply judged out of role is left out altogether (CharacterSystemRegressionTest), never a note in its place.
            assertTrue(dialogue.none { it.second.contains("Генератор заблокував") || it.second.contains("outside the role") })
            assertEquals("the reply is the character's line (its action in asterisks dropped, 9.3.26)", "Тут я.", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.text)
        }
    }

    /** OpenRouter takes a system message between turns; the other dialects get FlaK's note as a user turn, never as the assistant's. */
    @Test fun aNotesPlaceFollowsTheProtocol() {
        val turns = listOf(Turn("system", "rules"), Turn("user", "Скинь фото"), Turn("system", "[No photo was actually sent in this turn.]", note = true),
            Turn("user", "Ну?"))
        assertEquals(listOf("system", "user", "system", "user"), cacheLayout(turns, Dialect.OPENROUTER, "minimax/minimax-m3").map { it.role })
        // OpenRouter joins an Anthropic or Google model's system messages into one: there the note keeps its place as a user turn.
        for (model in listOf("anthropic/claude-opus-5.5", "google/gemini-3-pro"))
            assertEquals(model, listOf("system", "user", "user", "user"), cacheLayout(turns, Dialect.OPENROUTER, model).map { it.role })
        for (dialect in listOf(Dialect.ANTHROPIC, Dialect.OPENAI_COMPATIBLE)) {
            val placed = cacheLayout(turns, dialect)
            assertEquals(dialect.name, listOf("system", "user", "user", "user"), placed.map { it.role })
            assertTrue(dialect.name, placed[2].text.contains("FlaK") && placed[2].text.contains("No photo was actually sent"))
        }
    }

    /** MiniMax M3 wrote only FlaK's service block: the turn says what the model did, not that the provider sent nothing. */
    @Test fun aReplyOfOnlyServiceTextIsNamedAsTheModelsNotAsAnEmptyProviderAnswer() {
        val model = models.last()
        val c = character2("service-only", model)
        reply = "<runtime>[No photo was actually sent in this turn: the request was declined by content moderation of the image service.]</runtime>"
        turn(c, model, "Гальчік мій.")
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Failed", answer.status)
        assertTrue("FlaK never shows the service text as her words", answer.text.isBlank())
        val error = NormalizedError.from(JSONObject(answer.meta).getJSONObject("error"))!!
        val view = FailurePresenter.present(ApplicationProvider.getApplicationContext(), error, FailureOperation.ANSWER)
        assertEquals(FailureCategory.MODEL_SERVICE_TEXT, view.category)
        assertFalse("not «OpenRouter не повернув відповіді»: ${view.title}", view.title.contains("не повернув"))
        assertTrue("the details keep what the model wrote", view.technical.contains("No photo was actually sent"))
    }

    /**
     * FAIL-01 (the user's screenshot, Pixel 10 8.2.2): Gemini refused Character 1's reply with PROHIBITED_CONTENT, and the card read
     * «Генератор відхилив запит» — the word for an image generator, over an empty text reply. A refused text answer says the
     * provider refused it, never «the generator».
     */
    @Test fun aRefusedTextReplyNamesTheProviderNotTheGenerator() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val blocked = NormalizedError(ErrorKind.Unauthorized, "Gemini blocked the request: PROHIBITED_CONTENT", "OpenRouter", status = 403,
            raw = """{"error":{"code":403,"message":"Gemini blocked the request: PROHIBITED_CONTENT","metadata":{"error_type":"content_policy_violation","provider_code":"PROHIBITED_CONTENT"}}}""")
        val answer = FailurePresenter.present(ctx, blocked, FailureOperation.ANSWER)
        assertEquals(FailureCategory.CONTENT_BLOCKED, answer.category)
        // The test harness runs in English; the wording for a refused answer names the provider, an image names the generator.
        assertEquals("The provider refused the request", answer.title)
        assertFalse("never «generator» for a text reply: ${answer.title}", answer.title.contains("generator"))
        assertEquals("The generator refused the request", FailurePresenter.present(ctx, blocked, FailureOperation.IMAGE).title)
    }

    /** The «Альтернатива» helper declined; its refusal is never offered as the alternative request. */
    @Test fun aHelperRefusalIsNeverAnAlternativeRequest() {
        val basis = VisualEngine.AlternativeBasis("Тоді попку покажи в прозорих шортиках", "Current request: shorts", "content moderation")
        listOf(
            "I'm not able to help with this. The original request was blocked because it asks for sexually suggestive content.",
            "I am not able to rewrite this request.",
            "I'm unable to help with that.",
            "Unfortunately, I can't help with rewriting this.",
            "I'm afraid I can't do that.",
            "Вибач, але я не можу з цим допомогти.",
        ).forEach { refusal ->
            assertTrue(refusal, HelperRefusal.matches(refusal))
            assertTrue(refusal, AlternativeText.unusable(refusal, basis))
        }
        listOf("Character 2 в легких літніх шортах біля вікна, вечірнє світло", "A soft back-lit silhouette by the window, linen shorts, evening light")
            .forEach { assertFalse(it, AlternativeText.unusable(it, basis)) }
    }

    /** «Скинь фото» in a chat without an image model: FlaK says so, the character is not made to invent a reason. */
    @Test fun anExplicitPhotoRequestWithoutAnImageModelShowsFlaksNotice() {
        runBlocking { prefs.set("imageModel", "") }
        val model = models.last()
        val c = character2("no-image-model", model, JSONObject().put("chooseModel", true).toString())
        val before = bodies.size
        val main = turn(c, model, "Скинь фото")
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertNull("no character turn is asked for: ${JSONObject(answer.meta).opt("route")}", main)
        assertTrue(answer.text.isBlank())
        val failure = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertTrue(failure.toString(), failure.optBoolean("noImageModel"))
        val view = FailurePresenter.present(ApplicationProvider.getApplicationContext(), NormalizedError.from(failure)!!, FailureOperation.IMAGE, noImageModel = true)
        assertEquals(FailureCategory.NO_IMAGE_MODEL, view.category)
        assertTrue("nothing is sent to an image provider", bodies.drop(before).none { it.contains("\"prompt\"") && !it.contains("\"messages\"") })
    }
}
