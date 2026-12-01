package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.CharacterTemplateText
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
 * Prevents realistic characters from confirming or embellishing unestablished shared past events
 * when asked leading questions after a scheduled plan or long pause.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class FalseSharedPastGroundingTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun answer(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(
            JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)),
        )).toString(),
    )

    private fun isService(body: String) =
        body.contains("You maintain long-term memory") ||
            body.contains("CHARACTER_GOAL") ||
            body.contains("CHARACTER_TURN_DECISION") ||
            body.contains("RUNTIME_TRUTH_CHECK") ||
            body.contains("Update the earlier-conversation summary")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("You maintain long-term memory") -> answer("""{"memories":[],"out_of_character":false,"out_of_character_replies":[],"model_additions":[],"declined_replies":[]}""")
                body.contains("CHARACTER_GOAL") -> answer("{}")
                body.contains("Update the earlier-conversation summary") -> TestServer.sse(Fixtures.chunk("SUMMARY"), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(Fixtures.chunk("Та якої ночі, ми ж учора так і не бачились."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun send(c: Conversation, text: String): List<String> = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        bodies.drop(before)
    }

    private fun JSONObject.contentText(): String = when (val c = opt("content")) {
        is JSONArray -> (0 until c.length()).joinToString("") { c.getJSONObject(it).optString("text") }
        else -> c?.toString().orEmpty()
    }

    @Test
    fun realisticCharacterAndExtractorGuardAgainstUnestablishedSharedPastEvents() {
        val feeling = CharacterTemplateText.FEELING
        assertTrue("FEELING <= 800 chars, was ${feeling.length}", feeling.length <= 800)
        assertFalse(
            Regex("(?i)(\\blove|romant|tender|affection|moral|ethic|boundar|consent|jealous|will of|decide|order|never|must|\\btone\\b)")
                .containsMatchIn(feeling),
        )
        assertTrue(feeling.contains("Shared past events are remembered only when they actually happened"))

        val realistic = Character(
            id = "fsp-real",
            name = "Character 1",
            fictionMode = "realistic",
            memoryMode = "AUTOMATIC",
            instructions = "Ти Character 1, працюєш в аптеці.",
        )
        val story = Character(
            id = "fsp-story",
            name = "Character 3",
            fictionMode = "story",
            memoryMode = "AUTOMATIC",
            instructions = "Ти Character 3 у вигаданому сюжеті.",
        )
        runBlocking {
            characters.save(realistic)
            characters.save(story)
        }
        val realChat = runBlocking { Conversation.character(realistic).also { dao.save(it) } }
        val storyChat = runBlocking { Conversation.character(story).also { dao.save(it) } }

        runBlocking {
            val past = System.currentTimeMillis() - 12L * 3_600_000L
            dao.save(Message(conversationId = realChat.id, role = "user", text = "Домовились побачитись увечері", status = "Completed", created = past))
            dao.save(Message(conversationId = realChat.id, role = "assistant", text = "Добре, чекатиму ввечері.", status = "Completed", created = past + 1000L))
        }

        val realRequests = send(realChat, "Як тобі наша вчорашня ніч?")
        val realMain = JSONObject(realRequests.first { it.contains("\"stream\":true") && !isService(it) })
        val realMsgs = realMain.getJSONArray("messages").let { arr -> (0 until arr.length()).map { arr.getJSONObject(it) } }
        val stable = realMsgs.first().contentText()
        val perTurn = realMsgs[realMsgs.size - 2].contentText()

        val knowsLine = stable.lines().single { it.startsWith("How you know things: ") }
        assertTrue(
            "Expected off-screen plan/gap shared-past guard on single line: $knowsLine",
            knowsLine.contains("An earlier plan or a gap in time does not mean a meeting or shared event actually happened off-screen") &&
                knowsLine.contains("do not play along or confirm it happened"),
        )
        assertTrue(
            "Expected FEELING shared-past anchor in per-turn CHARACTER_STATE: $perTurn",
            perTurn.contains("Shared past events are remembered only when they actually happened in their history, memories or instructions"),
        )

        val extractionReq = realRequests.firstOrNull { it.contains("You maintain long-term memory") }
        assertNotNull("Expected background memory extraction request", extractionReq)
        assertTrue(
            "Expected extractor to classify confirming unestablished shared past after hint/plan/gap as model_additions",
            extractionReq!!.contains("Confirming or embellishing an unestablished shared past event") &&
                extractionReq.contains("after an earlier plan or time gap") &&
                extractionReq.contains("\"model_additions\""),
        )

        val storyRequests = send(storyChat, "Як тобі наша вчорашня ніч?")
        val storyMain = JSONObject(storyRequests.first { it.contains("\"stream\":true") && !isService(it) })
        val storyStable = storyMain.getJSONArray("messages").getJSONObject(0).contentText()
        assertFalse("Story mode keeps its own fictional rules without How you know things", storyStable.contains("How you know things:"))
    }
}
