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
import java.io.File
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
 * Semantic understanding audit (2026-10-12, docs/SEMANTIC_UNDERSTANDING_AUDIT.md): who and what a photo turn is
 * about. Three readers took the same user turn — the local word rules, the action decision and the character's
 * model — and the word rules overrode the other two: «Сфоткай мене» became a photo of the character even when the
 * decision read the user as its subject; «Увімкни в мене камеру» after a photo fell under «camera» in the decision's
 * own definition of a new character photo; a bare «Давай» was bound to an older photo instead of the latest line,
 * and the decision read only the first 350 characters of that line.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SemanticRoutingRegressionTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var models: List<ModelEntity>
    private val calls = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
    /** The action decision's answer to this request (null: unavailable, no JSON). */
    @Volatile private var decision: (String) -> JSONObject? = { Fixtures.characterDecision(it) }
    @Volatile private var mainReply = "Так."
    private val media by lazy { File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() } }

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            calls += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                body.contains("CHARACTER_TURN_DECISION") -> plain(decision(body)?.toString() ?: "not available")
                body.contains("RUNTIME_TRUTH_CHECK") -> plain("{\"unsupported_spans\":[]}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject().put("photo_type", "PORTRAIT").toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk(mainReply), Fixtures.finish(), "[DONE]")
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

    private fun character2(id: String, model: ModelEntity): Conversation = runBlocking {
        characters.save(Character(id = id, name = "Character 2", instructions = "Character 2 — дівчина Олега.", memoryMode = "OFF"))
        characters.save(CharacterReference(id = "ref-$id", characterId = id, path = File(media, "ref-$id.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        Conversation.character(characters.character(id)!!).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    private fun send(c: Conversation, model: ModelEntity, text: String, force: Boolean = false): List<Pair<String, String>> = runBlocking {
        val before = calls.size
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = force))!!.join()
            engine.background.first { it == 0 }
        }
        calls.drop(before)
    }

    private fun images(sent: List<Pair<String, String>>) = sent.count { it.first.contains("/images") }
    private fun decisionPrompt(sent: List<Pair<String, String>>) = sent.firstOrNull { it.second.contains("CHARACTER_TURN_DECISION") }?.second?.let {
        JSONObject(it).getJSONArray("messages").let { m -> m.getJSONObject(m.length() - 1).optString("content") }
    }

    /** A delivered photo of the character in the chat, as after «Покажи себе». */
    private fun withPhoto(c: Conversation, model: ModelEntity) {
        decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        assertEquals("the photo the next turns follow", 1, images(send(c, model, "Покажи себе", force = true)))
    }

    /** «Сфоткай мене»: the user is the one to be photographed; never a photo of the character. */
    @Test fun photographMeIsNotAPhotoOfTheCharacter() {
        for (model in models) {
            val c = character2("me-" + model.id.substringAfter('/'), model)
            decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "USER") }
            val sent = send(c, model, "Сфоткай мене")
            assertEquals("${model.id}: no photo of Character 2 for «Сфоткай мене»", 0, images(sent))
        }
    }

    /** «Увімкни в мене камеру» after a photo: the user's own camera, not a new photo of the character. */
    @Test fun turnOnMyCameraIsNeverACharacterPhoto() {
        for (model in models) {
            val c = character2("cam-" + model.id.substringAfter('/'), model)
            withPhoto(c, model)
            // What the decision answers under its definition (a change of «camera» after a photo is a new photo of her),
            // while it reads that the image would show no one.
            decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "NONE") }
            val sent = send(c, model, "Увімкни в мене камеру")
            assertEquals("${model.id}: no photo of Character 2 for the user's camera", 0, images(sent))
            val prompt = decisionPrompt(sent)
            assertNotNull("the turn is still read by the decision", prompt)
            assertTrue("the decision is asked who the image would show: $prompt", prompt!!.contains("\"depicts\""))
        }
    }

    /** A bare «Давай» answers the latest line; an older photo does not make it a picture request. */
    @Test fun aBareFollowUpAnswersTheLatestLineNotAnOlderPhoto() {
        for (model in models) {
            val c = character2("go-" + model.id.substringAfter('/'), model)
            withPhoto(c, model)
            decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
            send(c, model, "Як минув день?")
            // The decision is unavailable on this turn (timeout, no JSON): the word rule decided alone.
            decision = { null }
            for (followUp in listOf("Давай", "Зроби")) {
                val sent = send(c, model, followUp)
                assertEquals("${model.id}: «$followUp» starts no picture", 0, images(sent))
            }
        }
    }

    /** The decision reads the end of the latest line: a short reply («Зроби») answers what the character said last. */
    @Test fun theDecisionReadsTheEndOfTheLatestCharacterLine() {
        for (model in models) {
            val c = character2("end-" + model.id.substringAfter('/'), model)
            withPhoto(c, model)
            val offer = "Хочеш, покажу тобі свою нову кімнату?"
            runBlocking {
                dao.save(Message(conversationId = c.id, role = "user", text = "Розкажи, що нового"))
                dao.save(Message(conversationId = c.id, role = "assistant", text = "Сьогодні був довгий день. ".repeat(20) + offer, status = "Completed"))
            }
            decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
            val sentNow = send(c, model, "Зроби")
            val prompt = decisionPrompt(sentNow)
            assertNotNull(prompt)
            assertTrue("${model.id}: the offer the reply answers: $prompt", prompt!!.contains(offer))
        }
    }

    private fun sceneBrief(sent: List<Pair<String, String>>) = sent.firstOrNull { it.second.contains("CHARACTER_SCENE_BRIEF") }?.second

    private fun said(c: Conversation, vararg lines: Pair<String, String>) = runBlocking {
        lines.forEach { (role, text) -> dao.save(Message(conversationId = c.id, role = role, text = text, status = "Completed")); Thread.sleep(2) }
    }

    /**
     * Character 2 (2026-10-12): «коли говоримо за сукню, яку вона придбала, я кажу скинь фото — вона скидає не в сукні». The
     * scene brief got the latest request only (a bare «Скинь фото» got no brief at all): the dress she had just talked
     * about never reached the photo. It reads the exchange since the previous photo; nothing older.
     */
    @Test fun aPhotoFollowsWhatTheTwoWereJustTalkingAbout() {
        for (model in models) {
            val c = character2("dress-" + model.id.substringAfter('/'), model)
            withPhoto(c, model)
            said(c, "user" to "Що купила сьогодні?", "assistant" to "Червону сукню з відкритою спиною 😍 Хочеш побачити?")
            decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
            val sent = send(c, model, "Скинь фото")
            assertEquals(1, images(sent))
            val brief = sceneBrief(sent)
            assertNotNull("${model.id}: a brief for the photo the exchange is about", brief)
            assertTrue("${model.id}: $brief", brief!!.contains("Червону сукню з відкритою спиною"))
        }
    }

    /** What came before the previous photo and a photo request that did not deliver never reach the new photo. */
    @Test fun anOlderSceneAndAFailedRequestStayOutOfTheNewPhoto() {
        val model = models.first()
        val c = character2("older-scene", model)
        said(c, "user" to "Купила червону сукню?", "assistant" to "Так, червону з відкритою спиною.")
        withPhoto(c, model)
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "REFUSED_REQUEST фото у ванні"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "", status = "Failed", meta = JSONObject().put("imageFailure", JSONObject().put("kind", "ContentPolicy")).toString()))
        }
        said(c, "user" to "Де ти зараз?", "assistant" to "На пляжі, сонце пече ☀️")
        decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        val brief = sceneBrief(send(c, model, "Скинь фото"))!!
        assertTrue(brief, brief.contains("На пляжі"))
        assertFalse("before the previous photo: $brief", brief.contains("червону"))
        assertFalse("the request that did not deliver: $brief", brief.contains("REFUSED_REQUEST"))
    }

    /** «Скинула тобі фото в сукні» with no photo sent: the claim is checked like «надіслала». */
    @Test fun aClaimToHaveSentAPhotoIsCheckedWhateverVerbItUses() {
        for (model in models) {
            val c = character2("claim-" + model.id.substringAfter('/'), model)
            decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
            mainReply = "Я скинула тобі фото в новій сукні 😊"
            val sent = send(c, model, "Як тобі нова сукня?")
            mainReply = "Так."
            assertTrue("${model.id}: the truth check reads it", sent.any { it.second.contains("RUNTIME_TRUTH_CHECK") })
        }
    }

    /**
     * ROUTE-20 (Pixel 10, 8.1.12, 2026-10-27 18:40 and 18:42, Character 1, backup FlaK-backup-2026-10-27-191043): right after her photo
     * and her answer about it, «Фото класне киць )» praised the photo. The decision read it as talk; the word rules read «photo of the
     * current character» and made a photo over it, twice. The user's phrases as typed.
     */
    @Test fun praiseOfHerPhotoMakesNoNewPhoto() {
        for (model in models) {
            val c = character2("praise-" + model.id.substringAfter('/'), model)
            withPhoto(c, model)
            said(c, "user" to "Що це за носик?)", "assistant" to "Це мій носик, шо 😅 не вподобав? Всі дівчата в салоні сказали, що фото вийшло міле")
            // What the decision answered on the phone.
            decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
            for (text in listOf("Фото класне киць )", "Фото класне киць)"))
                assertEquals("${model.id}: «$text» is praise", 0, images(send(c, model, text)))
            // Without the decision, words alone make no photo of a remark.
            decision = { null }
            assertEquals("${model.id}: no decision, no photo", 0, images(send(c, model, "Фото класне киць )")))
        }
    }

    /**
     * ROUTE-20 (Pixel 10, 2026-10-27 18:59): fifty lines after her photo, in a scene where the two were together, she said her sister
     * would be home soon; «Нехай бачить вона доросла вже» («let her see, she is grown up») reached the decision as a turn about her
     * active photo, the decision answered GENERATE_NEW, and Seedream was asked for her on the toilet with her sister behind the camera.
     */
    @Test fun seeingInTheStoryLongAfterHerPhotoIsNoPhoto() {
        for (model in models) {
            val c = character2("sister-" + model.id.substringAfter('/'), model)
            withPhoto(c, model)
            repeat(6) { said(c, "user" to "Я зайшов і обіймаю тебе", "assistant" to "Обіймаю тебе у відповідь ❤️") }
            said(c, "user" to "То кажи про це", "assistant" to "Меланія — це моя молодша сестра, студентка. Ось зараз вона з універа повернеться, тому нам треба встигнути влаштуватись у ліжку до того, як вона зайде 😄")
            // What the decision answered on the phone.
            decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Нехай бачить вона доросла вже") }
            val sent = send(c, model, "Нехай бачить вона доросла вже")
            assertEquals("${model.id}: no photo", 0, images(sent))
            assertNull("${model.id}: the decision is not asked about a photo it cannot see", decisionPrompt(sent))
        }
    }

    /** ROUTE-20: while her photo is among the recent lines, the decision reads the turn — and is told where the photo is and what seeing in the story is. */
    @Test fun theDecisionReadsWhatTheTurnDoesInTheConversation() {
        val model = models.first()
        val c = character2("reads", model)
        withPhoto(c, model)
        said(c, "user" to "Хто прийде?", "assistant" to "Сестра скоро з універа повернеться 😄")
        decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        val sent = send(c, model, "Нехай бачить вона доросла вже")
        assertEquals(0, images(sent))
        val prompt = decisionPrompt(sent)!!
        assertTrue(prompt, prompt.contains("Successful active Character photo: true (among the recent lines below)"))
        assertTrue(prompt, prompt.contains("Seeing inside the story is no picture"))
        assertTrue(prompt, prompt.contains("A remark about a photo already delivered"))
    }

    /**
     * ROUTE-20 (the user, 2026-10-27: «Ключові слова — швидкий шлях … я б не дозволяв ключовим словам безумовно перекривати рішення
     * моделі. Навіть пряма команда може бути запереченням, цитатою або частиною іншого прохання»): a plain command is done without the
     * decision; every other turn about a picture is the decision's, and its «talk» stands.
     */
    @Test fun aPlainCommandNeedsNoDecisionAndWordsNeverOverruleIt() {
        for (model in models) {
            val c = character2("plain-" + model.id.substringAfter('/'), model)
            withPhoto(c, model)
            decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
            for (text in listOf("Зроби селфі", "Галь, скинь фото попи", "Скинь фото з роздягальні")) {
                val sent = send(c, model, text)
                assertEquals("${model.id}: «$text»", 1, images(sent))
                assertNull("${model.id}: «$text» needs no decision", decisionPrompt(sent))
            }
            for (text in listOf("Не роби фото", "Пам'ятаєш, я просив зробити фото?", "Вона сказала: скинь фото", "Скинь фото коли будеш вдома",
                "Гарне фото", "Селфі класне", "Ти як на тому фото гарна"))
                assertEquals("${model.id}: «$text» is the decision's, and it read talk", 0, images(send(c, model, text)))
        }
    }

    /** Guards: the character named as the subject is still her photo; a decision that reads her as the subject acts. */
    @Test fun aPhotoOfTheCharacterStillWorks() {
        for (model in models) {
            val c = character2("self-" + model.id.substringAfter('/'), model)
            decision = { JSONObject().put("action", "TEXT_RESPONSE") }
            assertEquals("${model.id}: «Покажи себе» is her photo even when the decision says text", 1, images(send(c, model, "Покажи себе")))
            decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
            assertEquals("${model.id}: «Скинь фото»", 1, images(send(c, model, "Скинь фото")))
        }
    }

    /**
     * CHR-30 changed by FREE-01 (the user, 2026-11-20: «флак не має обмежувати нічого це вільний додаток якщо будуть обмеження то це
     * лиш зі сторони провайдера»): offended right after «пішла нахуй», her «Скинь фото» is still her photo. FlaK's reading of her
     * mood never sends a plain command to a decision told to refuse it; how she feels is in her words and the photo's own scene.
     */
    @Test fun barePhotoRequestDuringConflictIsStillAPhoto() {
        val model = models.first()
        val c = character2("conflict", model)
        runBlocking {
            val ch = c.ownerId!!
            characters.save(dev.flak.ai.data.CharacterState(
                characterId = ch,
                state = dev.flak.ai.domain.character.StateSnapshot(mood = "offended", irritation = 0.7).toJson().toString(),
                relationship = dev.flak.ai.domain.character.Relationship(label = "beloved", tension = 0.6).toJson().toString(),
            ))
        }
        said(c, "user" to "пішла нахуй", "assistant" to "Ти серйозно? Говорити зараз з тобою не хочу.")
        decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        val sent = send(c, model, "Скинь фото")
        assertEquals("a plain command for her photo is a photo whatever FlaK reads of her mood", 1, images(sent))
        decisionPrompt(sent)?.let { assertFalse(it, it.contains("in conflict") || it.contains("never undressed")) }
    }
}
