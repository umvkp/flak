package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.ContinuityEngine
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.Stance
import dev.flak.ai.domain.character.StanceKind
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.character.snapshot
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
 * The user, 2026-10-18: «зроби можливість редагувати стан персонажа в профілі … в пунктах стосунки додай вибір партнер чи
 * кохання». The state the user sets is told from the next reply; who the character is to the user is told in plain words,
 * also when the dimensions are not tracked, and the memory extraction reads it as the saved character's.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterStateEditTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val extractions = java.util.concurrent.CopyOnWriteArrayList<String>()

    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                body.contains("You maintain long-term memory") -> { extractions += body; plain("{}") }
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Я тут."), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun character(label: String, tracked: Boolean) = runBlocking {
        characters.save(Character(id = CH, name = "Character 1", instructions = "Ти Character 1.", memoryMode = "AUTOMATIC", relationshipEnabled = tracked,
            profile = JSONObject().put("relationshipLabel", label).toString()))
        Conversation.character(characters.character(CH)!!).also { dao.save(it) }
    }

    private fun systemText(body: JSONObject): String = body.getJSONArray("messages").let { m ->
        (0 until m.length()).map { m.getJSONObject(it) }.filter { it.optString("role") == "system" }.joinToString("\n") { it.optString("content") } }

    private fun send(chat: Conversation, text: String): String = runBlocking {
        dao.save(Message(conversationId = chat.id, role = "user", text = text))
        withTimeout(20_000) { engine.generate(dao.conversation(chat.id)!!, provider, model, ChatSettings())!!.join() }
        withTimeout(20_000) { engine.background.first { it == 0 } }
        systemText(JSONObject(TestServer.requests.last { it.body.clone().readUtf8().contains("\"stream\":true") }.body.clone().readUtf8()))
    }

    @Test fun aLovingRelationshipIsToldInPlainWordsEvenWhenNotTracked() {
        val chat = character("beloved", tracked = false)
        val text = send(chat, "Привіт, кохана")
        assertTrue(text, text.contains("relationship: in love with each other"))
        assertFalse(text, text.contains("trust:"))
    }

    @Test fun aPartnerIsToldAsACouple() {
        val text = send(character("partner", tracked = true), "Привіт")
        assertTrue(text, text.contains("relationship: partners (a couple)"))
    }

    @Test fun aLabelOfTheUsersOwnGoesAsWritten() {
        val text = send(character("my wife from the neighbouring flat", tracked = true), "Привіт")
        assertTrue(text, text.contains("relationship: my wife from the neighbouring flat"))
    }

    @Test fun theExtractionReadsTheRelationshipAsTheSavedCharacters() {
        val chat = character("beloved", tracked = true)
        repeat(4) { send(chat, "Сумую за тобою $it") }
        runBlocking { withTimeout(20_000) { while (extractions.isEmpty()) kotlinx.coroutines.delay(20) } }
        assertTrue(extractions.last().contains("Relationship to the user: in love with each other"))
    }

    @Test fun theStateTheUserSetIsToldFromTheNextReply() {
        val chat = character("beloved", tracked = true)
        runBlocking {
            val now = System.currentTimeMillis()
            dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт", created = now - 5_000))
            dao.save(Message(conversationId = chat.id, role = "assistant", text = "Привіт.", status = "Completed", created = now - 4_000))
            // The conversation's own reading of this chat's turns: not told next to them.
            characters.save(CharacterState(CH, state = StateSnapshot(mood = "anxious", readChat = chat.id, readAt = now,
                stances = listOf(Stance(StanceKind.OPINION, "кава", "кава зранку обов'язкова"), Stance(StanceKind.DESIRE, "море", "хоче на море"))).toJson().toString()))
        }
        assertFalse(send(chat, "Як ти?").contains("mood: anxious"))
        runBlocking {
            continuity.editState(CH, "tender", mapOf("energy" to 0.9), mapOf("trust" to 0.9, "closeness" to 0.9))
            continuity.removeStance(CH, "кава", "кава зранку обов'язкова")
        }
        val state = runBlocking { characters.state(CH)!! }
        val snapshot = state.snapshot()
        assertEquals("tender", snapshot.mood)
        assertEquals(0.9, snapshot.energy, 1e-9)
        assertEquals("untouched values stay", 0.3, snapshot.stress, 1e-9)
        assertEquals(listOf("море"), snapshot.stances.map { it.topic })
        val rel = Relationship.parse(state.relationship)
        assertEquals(0.9, rel.trust, 1e-9)
        assertEquals(0.9, rel.closeness, 1e-9)
        val text = send(chat, "А зараз?")
        assertTrue(text, text.contains("mood: tender"))
        assertTrue(text, text.contains("trust: very high"))
        assertTrue(text, text.contains("closeness: very high"))
        assertFalse(text.contains("кава зранку"))
    }

    /** SCR-22 (audit 9.5.0): a value the user did not touch stays as the screen showed it, eased by the time since — not the old anger. */
    @Test fun editingOneValueDoesNotBringBackFadedAnger() {
        character("beloved", tracked = true)
        runBlocking {
            characters.save(CharacterState(CH, state = StateSnapshot(mood = "angry", irritation = 0.8).toJson().toString(),
                lastInteractionAt = System.currentTimeMillis() - 48L * 3_600_000L))
            continuity.editState(CH, "angry", emptyMap(), mapOf("trust" to 0.7))
        }
        val irritation = runBlocking { characters.state(CH)!! }.snapshot().irritation
        assertTrue("two days eased it (about 0.1), was $irritation", irritation < 0.2)
    }

    private companion object { const val CH = "edit-ks" }
}
