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
 * Who does what in a scene (the user, 2026-10-14: a character sometimes took the user's action for its own, read «я», «ти»,
 * short commands and actions without a pronoun the other way round). In the character's own request every line goes as it
 * was written under its speaker's role; nothing FlaK writes there names who acted. What FlaK derives from the scene —
 * memories, positions, focus, topics, the summary — is written by a helper that read «я» and «ти» without knowing whose
 * line it was: «увімкни в мене камеру» became «Character 2 вмикає свою камеру» (semantic audit, 2026-10-12), and such a reading came
 * back to the character as a fact. The helpers are told whose «я» and «ти» each line has.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ActorAttributionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())
    private fun isExtraction(body: String) = body.contains("You maintain long-term memory")
    private fun isSummary(body: String) = body.contains("Update the earlier-conversation summary")

    /** A scene in every person: the user's own actions with and without «я», orders to her, her in the third person. */
    private val scene = listOf(
        "user" to "Я притискаю тебе до стіни",
        "assistant" to "Ой… я аж видихнула. Тримаю тебе за плечі.",
        "user" to "Тягну за волосся",
        "assistant" to "Ммм, так… тягни.",
        "user" to "Ляж на ліжко",
        "assistant" to "Лягаю. Дивлюсь на тебе знизу.",
        "user" to "Ти розстібаєш мені сорочку",
        "assistant" to "Розстібаю ґудзик за ґудзиком, повільно.",
        "user" to "Character 1 сміється і кусає мене за плече",
        "assistant" to "Сміюсь і кусаю тебе за плече — легенько.",
    )

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                isExtraction(body) -> plain("{\"memories\":[]}")
                isSummary(body) -> plain("Коротко.")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Ммм 😏"), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "deepseek/deepseek-v4.1-flash" }
        }
    }

    private fun character1(id: String, lines: List<Pair<String, String>>): Conversation = runBlocking {
        val c = Character(id = id, name = "Character 1", instructions = "Сусідка, 22 роки. Кохає Олега.")
        characters.save(c)
        Conversation.character(c).copy(modelOverride = "or|" + model.id).also { conv ->
            dao.save(conv)
            val t = System.currentTimeMillis() - 600_000
            lines.forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = conv.id, role = role, text = text, status = "Completed", created = t + i * 10)) }
        }
    }

    private fun turn(c: Conversation, text: String) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
    }

    @Test fun everyLineReachesTheCharacterAsWrittenUnderItsSpeaker() {
        val c = character1("actors-chat", scene)
        turn(c, "Кусаю тебе у відповідь")
        val messages = JSONObject(bodies.first { !isExtraction(it) && !isSummary(it) && it.contains("\"stream\":true") }).getJSONArray("messages")
        val said = (0 until messages.length()).map { messages.getJSONObject(it) }.filter { it.optString("role") in setOf("user", "assistant") }
            .map { it.getString("role") to it.get("content").toString() }
        assertEquals("every line, its own speaker, its own words", scene + ("user" to "Кусаю тебе у відповідь"), said.takeLast(scene.size + 1))
    }

    @Test fun theExtractionKnowsWhoseIAndYouEachLineHas() {
        val c = character1("actors-extraction", scene)
        turn(c, "Кусаю тебе у відповідь")
        val body = bodies.first(::isExtraction)
        assertTrue("whose «я» and «ти»: ${body.take(400)}", body.contains("in a User line «я», «мене», «мій» are the user and «ти», «тебе» are Character 1"))
        assertTrue(body.contains("a line without a pronoun («Тягну за волосся», «Ляж») is its speaker's own action or an order to the other one"))
        assertTrue("the lines keep their speakers", body.contains("User: Тягну за волосся") && body.contains("Character 1 [R"))
    }

    @Test fun theSummaryKnowsWhoseIAndYouEachLineHas() {
        val long = (1..14).flatMap { scene }
        val c = character1("actors-summary", long)
        turn(c, "Кусаю тебе у відповідь")
        val body = bodies.firstOrNull(::isSummary)
        assertNotNull("a summary was asked for", body)
        assertTrue(body!!.take(1200), body.contains("in a User line «я», «мене», «мій» are the user and «ти», «тебе» are Character 1"))
    }
}
