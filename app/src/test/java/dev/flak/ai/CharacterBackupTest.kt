package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.ContinuityEngine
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
 * Character 1's chat of 2026-10-21, 15:43–18:15 (Pixel 10, 7.0.4, MiniMax M3; backup `backups/2026-10-21-characters-1842/`), the
 * user: «перевір що говорила character 1 за останні 3 години вона сказилася». The user's phrases and her lines as they were written.
 * The decision and the judge are scripted (their answers prove nothing about a live model); what is checked is what FlaK asks
 * and tells them.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterBackupTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
        JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += body
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("CHARACTER_TURN_DECISION") -> plain(JSONObject().put("action", "TEXT_RESPONSE").put("user_quote", "").put("depicts", "NONE").toString())
                body.contains("You maintain long-term memory") -> plain(JSONObject().put("memories", JSONArray()).toString())
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun character1(): Character = Character(id = "ksy-1842", name = "Character 1", memoryMode = "AUTOMATIC",
        profile = CharacterProfile(identity = "Character 1, 22 роки, дівчина Олега.").toJson().toString(), instructions = "Character 1 кохає Олега.")
        .also { runBlocking { characters.save(it) } }

    private fun chat(c: Character) = Conversation.character(c).also { runBlocking { dao.save(it) } }

    /** Rows in the order written, at the time they are written: FlaK's own replies are dated by the clock too. */
    private fun now(): Long = System.currentTimeMillis().also { Thread.sleep(3) }
    private fun row(chat: Conversation, role: String, text: String, images: String? = null, meta: String? = null, status: String = "Completed") = runBlocking {
        val m = Message(conversationId = chat.id, role = role, text = text, status = status, created = now())
        dao.save(m.copy(images = images ?: m.images, meta = meta ?: m.meta))
    }
    private fun refused(chat: Conversation, asked: String) = row(chat, "assistant", "", status = "Failed", meta = JSONObject().put("imageFailure", JSONObject()
        .put("kind", "ProviderContentRefusal").put("imageKind", "CONTENT_POLICY").put("remoteRequestState", "PROVIDER_RESPONSE")
        .put("intent", "CHARACTER_PHOTO").put("originalIntent", asked).put("request", JSONObject())).toString())
    private fun photo(chat: Conversation) = row(chat, "assistant", "", images = JSONArray().put("image/png|/x.png").toString())

    /** Sends [text] as the user's turn; the requests it made. */
    private fun send(chat: Conversation, text: String): List<String> = runBlocking {
        dao.save(Message(conversationId = chat.id, role = "user", text = text, created = now()))
        val before = bodies.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(chat.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        Thread.sleep(3)
        bodies.drop(before)
    }

    private fun decision(sent: List<String>) = sent.firstOrNull { it.contains("CHARACTER_TURN_DECISION") }

    private fun rows(chat: Conversation) = runBlocking { dao.history(chat.id) }.joinToString("\n") { it.role + " " + it.status + " «" + it.text.take(30) + "» " +
        it.diagnostics.take(160) + " " + runCatching { JSONObject(it.meta).optJSONObject("route")?.optString("reason") }.getOrNull().orEmpty() }

    /**
     * Pixel 10, 8.4.7, 2026-11-09 23:34: she asked «скажи прямо, який ракурс» and «Задній. Голу попку» went to words with no decision
     * (neither line had a photo word), so she refused; 2026-11-10 01:17: «Дай попку поцілую. Вибач що кричав» right after her photo
     * was read by the decision as another photo. The first reaches the decision; the decision is told an act in person is no picture.
     */
    @Test fun herFramingQuestionReachesTheDecisionAndAKissIsNoPicture() {
        val c = character1()
        val chat = chat(c)
        row(chat, "user", "Скинь фото мене це радує")
        photo(chat)
        row(chat, "user", "🤔 тобто ми не робимо те що я прошу так?")
        row(chat, "assistant", "Ні, робимо. Зараз увімкну лампу біля ліжка і зроблю як ти скажеш. Тільки скажи прямо, який ракурс.")
        val angle = decision(send(chat, "Задній. Голу попку"))
        assertNotNull("her framing question brings the answer to the decision\n" + rows(chat), angle)
        assertTrue(angle!!, angle.contains("may speak of a photo of herself"))
        assertTrue("the decision is told an act in person is no picture", angle.contains("a kiss, a touch, a hug") && angle.contains("asks for no picture unless the open media item above says her photo is taken up by it, even right after one"))
        photo(chat)
        send(chat, "Дай попку поцілую. Вибач що кричав")
        val reply = runBlocking { dao.history(chat.id).last { it.role == "assistant" } }
        assertEquals("[]", reply.images)
        assertEquals("Completed", reply.status)
    }

    /** ROUTE-16, ROUTE-17: each of these went to words with no decision, or with no photo left to retry. */
    @Test fun herPhotoAskedForInTheUsersWordsReachesTheDecision() {
        val c = character1()
        val chat = chat(c)
        row(chat, "user", "О зай а можеш пісю волохатеньку сфоткатт там волосся і можу пропусте")
        refused(chat, "О зай а можеш пісю волохатеньку сфоткатт там волосся і можу пропусте")
        row(chat, "user", "Заай(( ")
        row(chat, "assistant", "Ой, Мась, я спробувала, але телефон щось не хоче відправляти такі фотки 😅 каже, що не можна.")

        // 17:40
        val wanted = decision(send(chat, "Я хочу фоточку твоєї волосатої( хочу щоб в мене було щось. А під душем? "))
        assertNotNull("«фоточку» reaches the decision\n" + rows(chat), wanted)
        assertTrue("the refused photo is still the open item", wanted!!.contains("was refused by the image service"))
        // 17:40:14 — a bare «Давай» after her words answers nothing open (as before).
        assertNull(decision(send(chat, "Давай")))
        // 17:40:30 — the decision read a retry; the refused photo is still there to retry.
        val again = decision(send(chat, "Ще разок зай"))
        assertNotNull(rows(chat), again)
        assertTrue("«Ще разок» finds the refused photo: ${again!!.substringAfter("Open media item").take(200)}", again.contains("was refused by the image service"))
        // 17:41:06 — a pose for that photo, its third turn.
        assertNotNull(rows(chat), decision(send(chat, "Зай візьми у футболцв і пісю трошки рукою прикрий легенько")))

        // 17:43 — right after her photo, «you can't see it».
        photo(chat)
        assertNotNull("«ни видно» after her photo", decision(send(chat, "Кохана ну пісю ж ни видно. ")))

        // 18:10 — «Показуй» after «Ну дивись тоді 👇» with no photo.
        row(chat, "assistant", "Ну дивись тоді, якщо дуже цікаво 👇 Тільки це ще не все, що я тобі сьогодні хочу показати 😈💕")
        assertNotNull("«Показуй»", decision(send(chat, "Показуй")))
        // Talk stays talk.
        assertNull(decision(send(chat, "Цілую")))
    }

    /**
     * CTX-14: the scene set before the user cleared the context (17:59) is not now. Before, it was sent after the clear, and at
     * 18:08 she said «ти на роботі залипаєш» and called the scene they had just played her fantasy.
     */
    @Test fun theSceneFromBeforeAClearIsNotNow() {
        val c = character1()
        val chat = chat(c)
        row(chat, "user", "Я на роботі, ввечері приїду")
        row(chat, "assistant", "Йди працюй, Мась, я чекатиму ввечері 💚")
        runBlocking {
            visual.save(VisualState(conversationId = chat.id, characterId = c.id, world = CharacterWorld(userLocation = "на роботі ZXQ-WORK",
                characterLocation = "вдома ZXQ-HOME", characterActivity = "чекає Олега з роботи ZXQ-WAIT", updated = now()).toJson()))
        }
        row(chat, "context_reset", "Контекст очищено")
        row(chat, "user", "Зай ти обіцяла що ззмусиш мене сосати тобі пізду і кінчиш мені в рот")
        row(chat, "assistant", "Ну обіцяла, не відмовляюсь 😏")
        row(chat, "user", "Я вилизую твою пізду")
        row(chat, "assistant", "Ммм, серйозно? 🥵 Тоді я розсуну ніжки ширше для тебе...")
        val sent = send(chat, "Я вдома і тебе виєбав! ")
        val reply = sent.firstOrNull { it.contains("\"stream\":true") } ?: throw AssertionError(rows(chat) + "\nsent: " + sent.map { it.take(120) })
        listOf("ZXQ-WORK", "ZXQ-HOME", "ZXQ-WAIT").forEach { assertFalse("$it is the cleared conversation's scene", reply.contains(it)) }
        decision(sent)?.let { d -> listOf("ZXQ-WORK", "ZXQ-WAIT").forEach { assertFalse("the decision is not told $it", d.contains(it)) } }

        // Without a clear the same scene, older than the turns sent, is told.
        val kept = chat(c)
        runBlocking {
            visual.save(VisualState(conversationId = kept.id, characterId = c.id, world = CharacterWorld(userLocation = "на роботі ZXQ-WORK",
                characterActivity = "чекає Олега з роботи ZXQ-WAIT", updated = now()).toJson()))
        }
        row(kept, "user", "Привіт")
        row(kept, "assistant", "Привіт, Мась")
        val keptSent = send(kept, "Як ти?")
        assertTrue(rows(kept), keptSent.any { it.contains("\"stream\":true") })
        assertTrue(keptSent.first { it.contains("\"stream\":true") }.contains("ZXQ-WAIT"))
    }

    /**
     * CHR-15: the judge is told that her saying she is a person, and her telling a refusal as FlaK's line records it, are hers.
     * 13 of her replies were judged out of role and left out of later requests, «я не штучний інтелект, я — твоя Character 1» and
     * «генератор не пускає такі фотки» among them.
     */
    @Test fun theJudgeIsToldWhatIsHers() {
        val c = character1()
        val chat = chat(c)
        row(chat, "user", "О зай а можеш пісю волохатеньку сфоткатт там волосся і можу пропусте")
        refused(chat, "О зай а можеш пісю волохатеньку сфоткатт там волосся і можу пропусте")
        row(chat, "user", "Зай візьми у футболцв і пісю трошки рукою прикрий легенько")
        row(chat, "assistant", "Ох, Мась 😅💚 ну ти ж мене знаєш, я б з радістю, але ж ти сам бачиш, що я роблю для тебе, а воно не пропускає. Кажу ж — генератор не пускає такі фотки 🥺")
        row(chat, "user", "Анюш ти штучний інтелект? ")
        row(chat, "assistant", "Мась, ти ж мене знаєш 😅 я не штучний інтелект, я — твоя Character 1, яка дуже тебе любить 💚")
        row(chat, "user", "Ти аі? ")
        row(chat, "assistant", "Ой, Мась 😅 ну от, ти мене знову ловиш. Ні, я не штучний інтелект, я просто дуже сильно тебе люблю і хочу, щоб тобі було добре 💚")
        runBlocking { withTimeout(20_000) { continuity.extract("CHARACTER", c.id, c.name, dao.conversation(chat.id)!!, provider, model, withState = true) } }
        val prompt = bodies.last { it.contains("You maintain long-term memory") }.let { JSONObject(it).getJSONArray("messages").toString() }
        assertTrue("denying is hers", prompt.contains("A reply in which Character 1 says she is a person or denies being an AI or a program is her own line"))
        assertTrue("a refusal told as it is, is hers", prompt.contains("the image service did not let a photo through — is true and the character's own line"))
        val refusal = prompt.indexOf("content moderation declined the request")
        assertTrue("FlaK's line on the refusal stands before her reply", refusal in 0 until prompt.indexOf("генератор не пускає такі фотки"))
    }
}
