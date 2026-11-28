package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.visual.CharacterIntentDecisionPolicy
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.VisualEngine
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
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A Character chat is a conversation between two people: the Character never asks "photo or text?",
 * never names models/providers/modules, and a short follow-up ("так", "давай", "ок", "зай",
 * "скидай") starts media only when the user's own previous turn explicitly asked for it and it is
 * still awaiting confirmation. A disabled Photo module stops every media path before any model or
 * provider is resolved. Assertions read what actually reached the mock provider.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterInRoleRoutingTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visual: VisualEngine
    @Inject lateinit var visualDao: VisualDao

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val character = Character(id = "role-lia", name = "Character 11", memoryMode = "OFF")

    private val technical = listOf("Уточни", "створити нове фото", "відповісти текстом", "Модуль Фото", "провайдер", "модель", "Оберіть", "генерац")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Мм, розкажи ще."), Fixtures.finish(), "[DONE]")
            else MockResponse().setResponseCode(500)
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(character)
        }
    }

    /** Preferences persist across test classes in this JVM: never leave the Photo module off. */
    @After
    fun tearDown() = runBlocking { prefs.set(MediaModule.PHOTO.key, "true") }

    private fun chat(vararg turns: Pair<String, String>): Conversation = runBlocking {
        Conversation.character(character).also { c ->
            dao.save(c)
            turns.forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = c.id, role = role, text = text, status = "Completed", created = 1_000L + i)) }
        }
    }

    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun mediaRequests() = TestServer.requests.count { r -> r.path!!.contains("/images") || r.path!!.contains("/videos") }
    private fun decisions() = TestServer.requests.count { it.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION") }

    private fun assertInRole(answer: Message) {
        assertEquals("Completed", answer.status)
        assertEquals("Мм, розкажи ще.", answer.text)
        technical.forEach { assertFalse("technical text «$it» in «${answer.text}»", answer.text.contains(it, ignoreCase = true)) }
    }

    @Test
    fun bareFollowUpsAfterCharacterProseContinueTheConversation() {
        listOf("Давай", "так", "Ок", "зай", "Добре", "скидай").forEach { reply ->
            val c = chat("user" to "Привіт, що робиш?", "assistant" to "Сумую за тобою… Ти готовий?")
            val before = TestServer.requests.size
            val answer = send(c, reply)
            assertInRole(answer)
            assertEquals("«$reply» starts no media", 0, TestServer.requests.drop(before).count { it.path!!.contains("/images") || it.path!!.contains("/videos") })
            assertEquals("«$reply» needs no media decision", "TEXT_RESPONSE", JSONObject(answer.meta).optJSONObject("route")?.optString("intent"))
        }
    }

    @Test
    fun aBareFollowUpMayConfirmOnlyTheUsersOwnPendingMediaRequest() = runBlocking {
        // The user explicitly asked for a photo and it was not delivered: "давай" may confirm it.
        val asked = chat("user" to "Скинь своє фото",
            "assistant" to "")
        val failed = dao.history(asked.id).last { it.role == "assistant" }
        dao.save(failed.copy(status = "Failed", meta = JSONObject().put("route", JSONObject().put("intent", "CHARACTER_PHOTO"))
            .put("imageFailure", JSONObject().put("intent", "CHARACTER_PHOTO").put("kind", "ProviderError")).toString()))
        val user = Message(conversationId = asked.id, role = "user", text = "давай", created = 5_000)
        dao.save(user)
        val (routed, _) = visual.route(dev.flak.ai.domain.context.ConversationScope.CharacterChat(asked, character, null, null), user)
        assertNotEquals("bare follow-up continues the conversation", routed.reason)

        // Only the Character proposed it: "давай" stays conversation.
        val offered = chat("user" to "Мені сумно", "assistant" to "Хочеш, я надішлю тобі своє фото?")
        val reply = Message(conversationId = offered.id, role = "user", text = "давай", created = 5_000)
        dao.save(reply)
        val (text, _) = visual.route(dev.flak.ai.domain.context.ConversationScope.CharacterChat(offered, character, null, null), reply)
        assertEquals(ImageIntent.TEXT_RESPONSE, text.intent)
        assertFalse(text.clarify)
    }

    @Test
    fun aStoredCharacterOfferIsNeverAPendingMediaIntent() = runBlocking {
        val c = chat("user" to "Привіт", "assistant" to "Можу показати, як я виглядаю зараз.")
        visualDao.save(VisualState(conversationId = c.id, characterId = character.id,
            pendingProposal = JSONObject().put("kind", "PHOTO_OFFER").put("photoType", "SELFIE").put("scene", "вдома").toString()))
        val before = mediaRequests()
        val answer = send(c, "так")
        assertInRole(answer)
        assertEquals(before, mediaRequests())
        assertFalse("the stale offer is dropped", visualDao.state(c.id)?.pendingProposal.orEmpty().contains("PHOTO_OFFER"))
    }

    @Test
    fun aDisabledPhotoModuleBlocksEveryMediaPathBeforeAnyModelOrProviderIsResolved() {
        runBlocking { prefs.set(MediaModule.PHOTO.key, "false") }
        listOf("Скинь своє фото", "Надішли селфі", "давай").forEach { text ->
            val c = chat("user" to "Привіт", "assistant" to "Привіт, коханий. Ти готовий?")
            val media = mediaRequests()
            val semantic = decisions()
            val answer = send(c, text)
            assertInRole(answer)
            assertEquals("«$text» sends no media request", media, mediaRequests())
            assertEquals("«$text» resolves no media decision", semantic, decisions())
            val sent = TestServer.requests.last { it.path!!.endsWith("/chat/completions") }.body.clone().readUtf8()
            // PHOTO-OFF-01 (the user, 2026-10-27): photos turned off are the chat's way, never a fault she explains — told «you cannot
            // send photos», a character asked for one invented a broken camera.
            assertTrue("only the chat's way reaches the model", sent.contains(dev.flak.ai.domain.context.PHOTOS_OFF_LINE) && !sent.contains("module") && !sent.contains("provider"))
            assertFalse("no «cannot» for photos the user turned off", sent.contains("Right now you cannot send photos"))
        }
    }

    @Test
    fun anAmbiguousTurnIsAnsweredInRoleNotWithATechnicalClarification() {
        // No text model to take the semantic decision: before, the Character answered
        // "Уточни, будь ласка: створити нове фото чи відповісти текстом?".
        val c = chat("user" to "Привіт", "assistant" to "Я щойно з душу.")
        val answer = send(c, "покажи як ти зараз виглядаєш")
        technical.take(3).forEach { assertFalse(answer.text.contains(it)) }
    }

    @Test
    fun bareFollowUpDetection() {
        listOf("так", "Давай", "ок", "зай", "добре", "скидай", "ага, давай").forEach { assertTrue(it, CharacterIntentDecisionPolicy.isBareFollowUp(it)) }
        listOf("скинь фото", "давай відео", "давай у червоній сукні", "розкажи мені довгу історію про своє дитинство будь ласка").forEach { assertFalse(it, CharacterIntentDecisionPolicy.isBareFollowUp(it)) }
    }
}
