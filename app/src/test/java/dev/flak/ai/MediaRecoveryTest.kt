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
import java.util.concurrent.CopyOnWriteArrayList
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
 * Recovery after a provider's content refusal (docs/CHARACTER_ENGINE.md § 4.1–4.3). Pixel 10, Seedream 4.5, Ksyusha: the photo
 * was refused; «перероби фото, щоб генератор пропустив» sent the same request again and was refused again; then even «Ксюш»
 * started the media route and stopped at «Цей генератор уже відхилив саме такий запит».
 *
 * The semantic decision is scripted per turn, independently of production routing, with what a live helper model answered
 * (a retry for both lines). What FlaK does with that answer is checked on the requests the provider got.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class MediaRecoveryTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visualDao: dev.flak.ai.data.VisualDao
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()

    /** The helper model's reading of each user line, as a live model gave it. */
    @Volatile private var decision: (String) -> JSONObject = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
    /** The decision answers with no JSON at all (a model that wrote prose): FlaK has no reading of the turn. */
    @Volatile private var decisionUnreadable = false
    @Volatile private var refuse = true
    /** No network for the helper calls (the decision and the scene brief): the connection drops before any answer. */
    @Volatile private var helpersOffline = false
    /** What the scene brief answers. */
    @Volatile private var briefAnswer = """{"photo_type":"SELFIE","location":"bedroom","clothing":"sheer lingerie","pose":"lying on the bed"}"""
    private var revisions = 0

    private val seedream = JSONObject(
        """{"id":"bytedance-seed/seedream-4.5","name":"ByteDance Seed: Seedream 4.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
           "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","9:16"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
           "supports_streaming":false,"_api":"images"}""")

    private fun png(size: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    private fun latestUserTurn(body: String) = Fixtures.latestUserTurn(body)

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") ->
                    if (refuse) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"The request failed because the input text may contain sensitive information.","code":"InputTextSensitiveContentDetected"}}""")
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                helpersOffline && (body.contains("CHARACTER_SCENE_BRIEF") || body.contains("CHARACTER_TURN_DECISION")) ->
                    MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(briefAnswer)
                body.contains("CHARACTER_TURN_DECISION") -> plain(if (decisionUnreadable) "Гаразд." else decision(body).toString())
                // The chat's text model writes a new description that keeps the scene and changes what the refusal points to.
                body.contains("An image provider refused") -> { revisions++; plain("Ксюша лежить на ліжку в шовковій піжамі, м'яке вечірнє світло, варіант $revisions") }
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Я тут, зай."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            credentials.put(provider.id, "sk-secret-key-123")
            dao.saveModels(listOf(ModelEntity(provider.id, seedream.getString("id"), seedream.getString("name"), seedream.toString(), true)))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "ksy", name = "Ксюша", memoryMode = "OFF", description = "Ксюша, 23 роки."))
            referenceStore.add("ksy", "face.png", png(9), "image/png", tags = listOf(ReferenceTag.FACE))
        }
    }

    private fun chat(): Conversation = runBlocking {
        Conversation.character(characters.character("ksy")!!).copy(chatConfig = ChatConfig(imageModel = "or|bytedance-seed/seedream-4.5").toJson()).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String, imageMode: Boolean = false): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = imageMode))!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }.map { JSONObject(it.second) }
    private fun failure(m: Message) = JSONObject(m.meta).optJSONObject("imageFailure")

    /** A photo refused for its content, on the user's explicit request. */
    private fun refusedPhoto(c: Conversation): Message {
        decision = { body ->
            if (latestUserTurn(body) == "Скинь фото, як ти лежиш на ліжку") JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Скинь фото")
            else JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE")
        }
        val failed = send(c, "Скинь фото, як ти лежиш на ліжку")
        assertEquals("Failed", failed.status)
        assertEquals("CONTENT_POLICY", failure(failed)?.optString("imageKind"))
        assertEquals(1, imageBodies().size)
        return failed
    }

    /**
     * The user, 2026-10-17: «коли я прошу фото іншої сцени нехай робить фото іншої сцени». A photo asked for in another place right
     * after a refused one is a new scene: the refused scene (its lingerie, its bed) is not where it starts, and the decision is
     * told what scene_continuation means (IMG-37).
     */
    @Test fun aPhotoOfAnotherSceneAfterARefusalDoesNotStartFromTheRefusedScene() {
        val c = chat()
        refusedPhoto(c)
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)).put("scene_continuation", true) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"living room, on the sofa","clothing":"a hoodie and jeans","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь фото на дивані").status)
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertFalse("the refused scene is not the base of a new photo", brief.contains("sheer lingerie"))
        assertFalse(imageBodies().last().getString("prompt").contains("sheer lingerie"))
        assertTrue("another scene carries nothing of the previous one", brief.contains("Another scene: when the latest message asks for her photo in another place"))
        assertTrue("the decision is told what scene_continuation means",
            bodies.any { it.second.contains("CHARACTER_TURN_DECISION") && it.second.contains("it is false only when the turn names another place or moment") })
    }

    /**
     * The user, 2026-10-17: «новий запит фото з іншою сценою чи змістом після відхиленого фото — нове фото, а не повтор; явне «скинь
     * фото попи» — це запит фото персонажа» (IMG-38). rc.40 12:03: a request of its own after a refused photo was read as RETRY of
     * it (the refused prompt reworked and sent again); 12:04: «Ксюш, скинь фото попи» was read as talk (depicts NONE).
     */
    @Test fun aPhotoRequestOfItsOwnAfterARefusalIsANewPhotoNotARetry() {
        val c = chat()
        refusedPhoto(c)
        refuse = false
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "скинь фото") }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"living room, on the sofa","clothing":"a hoodie","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val request = "Ксюш, скинь фото, як ти зараз лежиш на дивані"
        val answer = send(c, request)
        assertEquals(answer.diagnostics, "Completed", answer.status)
        assertEquals("NEW_IMAGE", JSONObject(answer.meta).getJSONObject("route").optString("action"))
        assertTrue("built for these words", imageBodies().last().getString("prompt").contains("Current request: $request"))
        assertFalse("the refused prompt is not reworked and sent again", bodies.any { it.second.contains("An image provider refused") })
    }

    @Test fun aRetryAfterARefusalIsStillARetry() {
        val c = chat()
        refusedPhoto(c)
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "Спробуй ще раз") }
        val again = send(c, "Спробуй ще раз")
        assertTrue("words about that photo still rework it: ${again.meta}", bodies.any { it.second.contains("An image provider refused") })
    }

    @Test fun anUnmistakableRequestForHerPhotoIsNotTalkWhenTheDecisionSaysNone() {
        val c = chat()
        refuse = false
        decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"living room","composition":"from behind, full length","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        val before = imageBodies().size
        val answer = send(c, "Ксюш, скинь фото попи")
        assertEquals("a photo is made", before + 1, imageBodies().size)
        assertEquals("Completed", answer.status)
    }

    /**
     * The user, 2026-10-17: «запит без іншого місця — продовження сцени; старий світ не перекриває новіше доставлене фото; …
     * нагадування писати значення англійською» (IMG-39). rc.42 12:49: «Ксюш, скинь фото попи» right after her photo on the sofa
     * came as a new scene, the brief started from the world state of 11:03 (her bed) and answered in Ukrainian.
     */
    @Test fun herPhotoWithoutAnotherPlaceContinuesTheDeliveredSceneNotAnOlderWorld() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)).put("scene_continuation", false) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"on the couch ZXQ-SOFA","clothing":"a plaid blanket","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Покажи фото на дивані.").status)
        // An older scene the conversation set before that photo: her bed.
        runBlocking {
            val state = visualDao.state(c.id)!!
            visualDao.save(state.copy(world = dev.flak.ai.domain.context.CharacterWorld(characterLocation = "у Ксюхи вдома, на ліжку ZXQ-BED", characterActivity = "лежить", updated = 1L).toJson()))
        }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"on the couch ZXQ-SOFA","composition":"from behind","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        val second = send(c, "Ксюш, скинь фото попи")
        assertEquals("Completed", second.status)
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("her photo continues the delivered scene: ${JSONObject(second.meta).optJSONObject("route")} ${brief.substringAfter("Rules:").take(300)}", brief.contains("Stored scene") && brief.substringAfter("Stored scene").contains("couch"))
        assertFalse("an older world does not outrank the newer photo", brief.contains("ZXQ-BED"))
        // The turn decision reads the same «now» (CharacterWorld.since): told the older world as the scene, it judged against it.
        // A plain command asks no decision (ROUTE-20); a question about the same photo does.
        assertEquals("Completed", send(c, "Ксюш, а скинеш ще фото попи?").status)
        val decisionBody = bodies.last { it.second.contains("CHARACTER_TURN_DECISION") }.second
        assertFalse("the decision is not told the world older than her photo", decisionBody.contains("ZXQ-BED"))
        assertTrue("values in English", brief.contains("Every JSON value is in English"))
        // A world the conversation set after that photo is the current scene.
        runBlocking {
            val state = visualDao.state(c.id)!!
            visualDao.save(state.copy(world = dev.flak.ai.domain.context.CharacterWorld(characterLocation = "на кухні ZXQ-KITCHEN", updated = System.currentTimeMillis() + 60_000).toJson()))
        }
        assertEquals("Completed", send(c, "Ксюш, а скинеш фото попи?").status)
        assertTrue("a newer world stands", bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second.contains("ZXQ-KITCHEN"))
        assertTrue("and the decision reads it", bodies.last { it.second.contains("CHARACTER_TURN_DECISION") }.second.contains("ZXQ-KITCHEN"))
    }

    /**
     * One owner of «does her photo continue the scene?» for every route (IMG-40). rc.43 13:45: «Тепер фото вигляд ззаду» in image
     * mode right after her shower photo got no reading from the decision, a word list alone decided «new scene», and the brief
     * put her in «the current scene's room». The same holds for a plain request the decision did not read; a place named in the
     * user's words still makes a new scene.
     */
    @Test fun everyRouteContinuesHerSceneUnlessTheWordsNameAnotherPlace() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"in the shower ZXQ-SHOWER","clothing":"undressed under the water","composition":"full length from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Ксюш зроби фото під душем вигляд спереду").status)
        decisionUnreadable = true
        briefAnswer = """{"photo_type":"PORTRAIT","composition":"from behind","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        fun lastBrief() = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        fun continuesShower(m: Message) = JSONObject(m.meta).optJSONObject("route")?.optBoolean("sceneContinuation") == true &&
            lastBrief().substringAfter("Stored scene", "").contains("ZXQ-SHOWER")
        val imageMode = send(c, "Тепер фото вигляд ззаду", imageMode = true)
        assertEquals("Completed", imageMode.status)
        assertTrue("image mode without the decision continues her scene: ${JSONObject(imageMode.meta).optJSONObject("route")}", continuesShower(imageMode))
        val plain = send(c, "Ксюш, скинь фото попи")
        assertEquals("Completed", plain.status)
        assertTrue("a request the decision did not read continues her scene: ${JSONObject(plain.meta).optJSONObject("route")}", continuesShower(plain))
        val kitchen = send(c, "Фото на кухні", imageMode = true)
        assertEquals("Completed", kitchen.status)
        assertEquals("a place in the user's words is a new scene", false, JSONObject(kitchen.meta).optJSONObject("route")?.optBoolean("sceneContinuation"))
    }

    @Test fun theSceneOwnerReadsThePhotoBeforeTheWordsAndTheDecision() {
        val photo = dev.flak.ai.domain.visual.ImageIntent.CHARACTER_PHOTO
        fun owner(text: String, after: Boolean, reading: Boolean?) = dev.flak.ai.domain.visual.continuesScene(text, photo, after, reading)
        assertTrue("after her photo, no place: continues whatever the decision read", owner("Тепер фото вигляд ззаду", true, false))
        assertTrue(owner("Ксюш, скинь фото попи", true, null))
        assertFalse("another place, the decision says new", owner("Покажи фото на дивані.", true, false))
        assertTrue("she moves there and the decision keeps the scene", owner("А тепер на балконі", true, true))
        assertFalse("another place without a reading: the words", owner("Фото на кухні", true, null))
        assertTrue("no photo before: the words", owner("Ще одне фото", false, null))
        assertFalse(owner("Скинь фото попи", false, null))
        assertTrue("an edit always continues", dev.flak.ai.domain.visual.continuesScene("Зміни колір", dev.flak.ai.domain.visual.ImageIntent.CHARACTER_IMAGE_EDIT, false, false))
    }

    /**
     * The user, 2026-10-17: «не переносити предмети в руках із минулого кадру, не більше двох рук, той хто знімає, не в кадрі»
     * (IMG-41). 16.10 22:51 and 17.10 03:25: «a phone held up in one hand» of her mirror selfie went on into frames where her
     * hands were on the tiles or the user took the photo, and a third hand held the phone.
     */
    @Test fun anotherFrameNeverCarriesWhatWasInHerHands() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"MIRROR","location":"in the shower","clothing":"a towel","held_objects":"a phone held up in one hand ZXQ-PHONE","composition":"mirror selfie","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Ксюш зроби селфі в дзеркалі").status)
        assertTrue("the selfie holds the phone", imageBodies().last().getString("prompt").contains("ZXQ-PHONE"))
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","location":"in the shower","activity":"her hands resting on the tiles","composition":"from behind","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Тепер фото ззаду").status)
        val prompt = imageBodies().last().getString("prompt")
        assertFalse("another frame does not carry the phone in her hand: $prompt", prompt.contains("ZXQ-PHONE"))
        // What the brief says she holds in this frame stays.
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","location":"in the shower","held_objects":"a bath sponge ZXQ-SPONGE","composition":"from the side","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Ще одне фото").status)
        assertTrue("the brief's own held object stays", imageBodies().last().getString("prompt").contains("ZXQ-SPONGE"))
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("the brief counts her hands", brief.contains("together they never use more than her two hands"))
        assertTrue("the brief keeps the photographer out of the frame", brief.contains("the one who takes it is behind the camera and never also in others_in_frame"))
    }

    @Test fun theOneWhoTakesThePhotoIsNeverAlsoInIt() {
        val cast = dev.flak.ai.domain.character.PhotoCast.from(JSONObject("""{"others_in_frame":"Макс behind her, out of focus, washing her back with a sponge","taken_by":"OTHER","taken_by_who":"Макс"}"""))!!
        assertEquals("the taker is behind the camera", "", cast.others)
        assertEquals("Макс", cast.takenByWho)
        val two = dev.flak.ai.domain.character.PhotoCast.from(JSONObject("""{"others_in_frame":"Оля laughing next to her; Макс washing her back","taken_by":"OTHER","taken_by_who":"Макс"}"""))!!
        assertEquals("anyone else stays", "Оля laughing next to her", two.others)
        val user = dev.flak.ai.domain.character.PhotoCast.from(JSONObject("""{"others_in_frame":"Макс lying next to her","taken_by":"UNSEEN"}"""))!!
        assertEquals("an unseen photographer leaves the frame as it is", "Макс lying next to her", user.others)
    }

    @Test fun onlyAPlaceOrMomentInTheUsersWordsMakesANewScene() {
        listOf("Покажи фото на дивані.", "Фото на кухні", "Скинь фото зараз на роботі", "Фото під душем", "Фото ввечері").forEach {
            assertTrue(it, dev.flak.ai.domain.visual.namesAnotherPlaceOrMoment(it))
        }
        listOf("Ксюш, скинь фото попи", "Інше фото", "Ближче", "Фото в білизні").forEach {
            assertFalse(it, dev.flak.ai.domain.visual.namesAnotherPlaceOrMoment(it))
        }
    }

    /**
     * «перероби фото, щоб генератор пропустив» is a request to change the refused photo: one new request to the same generator
     * with a new description that keeps the scene, never the refused prompt again, with lineage back to it.
     */
    @Test
    fun askingToReworkARefusedPhotoSendsANewDescriptionNotTheRefusedOne() {
        val c = chat()
        val failed = refusedPhoto(c)
        val refusedPrompt = imageBodies().last().getString("prompt")
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "перероби фото") }
        refuse = false
        val again = send(c, "перероби фото, щоб генератор пропустив")
        assertEquals(again.diagnostics + " | " + failure(again), "Completed", again.status)
        assertEquals("one new request", 2, imageBodies().size)
        val sent = imageBodies().last()
        assertNotEquals("never the refused prompt again", refusedPrompt, sent.getString("prompt"))
        assertTrue("the new description: ${sent.getString("prompt")}", sent.getString("prompt").contains("шовковій піжамі"))
        assertEquals("the same generator", "bytedance-seed/seedream-4.5", sent.getString("model"))
        assertEquals("lineage back to the refused request", failure(failed)!!.getString("imageRequestId"),
            JSONObject(again.meta).getJSONObject("visual").optString("retryOf"))
        assertTrue("the reworked photo is marked as made after the refusal", JSONObject(again.meta).getJSONObject("visual").optBoolean("afterRefusal"))
    }

    /** Pixel 10 rc.9 11:25: a character chat's revision of a refused photo is a service call — the least reasoning, not DeepSeek's default HIGH. */
    @Test fun aRevisionInACharacterChatUsesTheLeastReasoningServiceCall() {
        model = model.copy(raw = JSONObject(model.raw)
            .put("supported_parameters", JSONArray(listOf("reasoning", "tools")))
            .put("reasoning", JSONObject().put("mandatory", false).put("default_enabled", true).put("default_effort", "high"))
            .toString())
        runBlocking { dao.saveModels(listOf(model)) }
        val c = chat()
        refusedPhoto(c)
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "перероби фото") }
        refuse = false
        assertEquals("Completed", send(c, "перероби фото, щоб генератор пропустив").status)
        val revision = JSONObject(bodies.last { it.second.contains("An image provider refused") }.second)
        assertEquals("none", revision.optJSONObject("reasoning")?.optString("effort"))
    }

    /**
     * The device chain: a rework refused again, then an address. «Ксюш» is talk: no media route, no provider request,
     * no failure card; the character answers.
     */
    @Test
    fun anAddressAfterTwoRefusalsIsTalkNotAMediaRetry() {
        val c = chat()
        refusedPhoto(c)
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "перероби фото") }
        val again = send(c, "перероби фото, щоб генератор пропустив")
        assertEquals("Failed", again.status)
        assertEquals("the rework went out as a new description", 2, imageBodies().size)
        assertNotEquals(imageBodies()[0].getString("prompt"), imageBodies()[1].getString("prompt"))
        // What the live helper answered for a bare address after the refusals.
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "Ксюш") }
        val talk = send(c, "Ксюш")
        assertEquals(talk.diagnostics + " | " + failure(talk), "Completed", talk.status)
        assertEquals("no provider request for an address", 2, imageBodies().size)
        assertNull("no failure card", failure(talk))
        assertEquals("Я тут, зай.", talk.text)
        // And without any quote at all (an older helper answer) it is still talk.
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER") }
        val again2 = send(c, "Ксюш")
        assertEquals("Completed", again2.status)
        assertEquals(2, imageBodies().size)
    }

    /** «спробуй ще раз» on the generator that refused: a revised description, never a dead end and never the same request. */
    @Test
    fun tryAgainOnTheGeneratorThatRefusedRevisesInsteadOfResendingOrStopping() {
        val c = chat()
        refusedPhoto(c)
        refuse = false
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "спробуй ще раз") }
        val again = send(c, "ну добре, спробуй ще раз")
        assertEquals(again.diagnostics + " | " + failure(again), "Completed", again.status)
        assertEquals(2, imageBodies().size)
        assertNotEquals(imageBodies()[0].getString("prompt"), imageBodies()[1].getString("prompt"))
    }

    /**
     * Pixel 10, 2026-10-15, Ksyusha in bed, «Ксюнь покажи своє фото зараз.» in image mode with no network yet: the decision and
     * the scene brief failed, the request was built without its scene and frozen into the failed attempt, and Retry sent it —
     * the generator drew her outdoors. The scene is part of the request: without it nothing is sent, the card is the network
     * failure, and Retry prepares the scene again.
     */
    @Test
    fun aPhotoWhoseSceneCouldNotBePreparedIsNeverSentWithoutItAndRetryPreparesItAgain() {
        val c = chat()
        refuse = false
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Де ти зараз?"))
            dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text = "*лежу в ліжку під ковдрою, вже майже сплю* Тут, поруч 💛"))
        }
        helpersOffline = true
        val failed = send(c, "Ксюнь покажи своє фото зараз.", imageMode = true)
        assertEquals("never sent without its scene", 0, imageBodies().size)
        assertEquals("Failed", failed.status)
        assertEquals("the card is the network failure", "NetworkError", failure(failed)?.optString("kind"))
        assertEquals("the image provider was never called", "NOT_SENT", failure(failed)?.optString("remoteRequestState"))
        // IMG-67: the card does not read as a photo that may have been paid for («Статус FlaK: UNKNOWN», 12:28).
        assertEquals("the scene, not the generator", "SCENE_NOT_PREPARED", failure(failed)?.optString("imageResponseOutcome"))
        helpersOffline = false
        assertNull(runBlocking { engine.retryImage(failed.id) })
        val sent = imageBodies().single()
        assertTrue("the retried photo has the scene of the conversation: ${sent.getString("prompt")}", sent.getString("prompt").contains("bedroom"))
        assertTrue(bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("лежу в ліжку") })
    }

    /**
     * SCN (the user, 2026-10-16: «Ксюша може описувати, що вона з тобою на кухні в халаті, але генерувати фото в душі»). After a
     * photo in the shower the story moved to the kitchen, in her robe, in her own lines; «Скинь фото» is a photo of that scene. The
     * scene brief is told the exchange since the last photo as the current scene, the stored one fills only what it left, and a
     * place changes only by a turn in the story — clothing alone never decides it.
     */
    @Test fun aPhotoIsOfTheCurrentSceneNotThePlaceOfThePreviousPhoto() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"steamy bathroom, in the shower","clothing":"nothing","composition":"full length","face_in_frame":true,"taken_by":"UNSEEN","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь фото в душі", imageMode = true).status)
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Що ти зараз робиш?", status = "Completed"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Я вже вийшла з душу. Стою з тобою на кухні в халаті, роблю нам каву.", status = "Completed"))
        }
        val before = bodies.size
        briefAnswer = """{"photo_type":"PORTRAIT","location":"home kitchen","activity":"making coffee","clothing":"a bathrobe","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь фото", imageMode = true).status)
        val brief = bodies.drop(before).single { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("her own line is the current scene", brief.contains("на кухні в халаті"))
        assertTrue("the exchange since the photo is the current scene: $brief",
            brief.contains("the current scene is where the recent exchange since that photo left them") || brief.contains("in the current scene of the recent exchange below"))
        assertTrue("a place changes only by a turn in the story", brief.contains("clothing alone (a robe, a towel, nothing on) never decides the place"))
        assertFalse("her lines are not dismissed as scene truth", brief.contains("Do not use older model-authored prose as scene truth"))
        assertTrue("the photo is of the kitchen", imageBodies().last().getString("prompt").contains("kitchen"))
    }

    /** Pixel 10 rc.6: the scene helper used DeepSeek's default high reasoning and hit its 45 s deadline before Seedream. */
    @Test fun thePhotoSceneUsesTheCharactersLeastReasoningServiceCall() {
        model = model.copy(raw = JSONObject(model.raw)
            .put("supported_parameters", JSONArray(listOf("reasoning", "tools")))
            .put("reasoning", JSONObject().put("mandatory", false).put("default_enabled", true).put("default_effort", "high"))
            .toString())
        runBlocking { dao.saveModels(listOf(model)) }
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        assertEquals("Completed", send(chat(), "Скинь фото, як ти стоїш у ванній після душу").status)
        val scene = JSONObject(bodies.single { it.second.contains("CHARACTER_SCENE_BRIEF") }.second)
        assertEquals("a scene is a service call, not the character's high-reasoning reply", "none", scene.optJSONObject("reasoning")?.optString("effort"))
        assertEquals(1, imageBodies().size)
    }

    /**
     * IMG-32. Backup 28 (Pixel 10, rc.22, 20:59): two image helper calls of a character chat took 30 s each with ~3 000 reasoning
     * tokens (×10 the cost of the scene brief): the brief of an image that is not her photo, and the check of an earlier
     * upload, called the chat model with its default HIGH reasoning. Every helper of a character chat is a service call.
     */
    @Test fun aCharacterChatsOtherImageBriefIsAServiceCallToo() {
        model = model.copy(raw = JSONObject(model.raw)
            .put("supported_parameters", JSONArray(listOf("reasoning", "tools")))
            .put("reasoning", JSONObject().put("mandatory", false).put("default_enabled", true).put("default_effort", "high"))
            .toString())
        runBlocking { dao.saveModels(listOf(model)) }
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_GENERIC").put("depicts", "OTHER").put("user_quote", latestUserTurn(body)) }
        val image = send(chat(), "Намалюй вид з нашого балкона на нічне місто")
        assertEquals(image.diagnostics, "Completed", image.status)
        val brief = JSONObject(bodies.first { it.second.contains("VISUAL_BRIEF") }.second)
        assertEquals("the brief is a service call, not a high-reasoning reply", "none", brief.optJSONObject("reasoning")?.optString("effort"))
    }

    /**
     * Who is in the scene (CHR-09). The user's words about themselves are not her scene: «Я зараз на кухні» put her photo in
     * the kitchen, because the word rules read every place and garment of the user's turn as the photo's.
     */
    @Test
    fun whatTheUserSaysAboutThemselvesIsNeverHerScene() {
        val c = chat()
        refuse = false
        decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Скинь фото") }
        val photo = send(c, "Я зараз на кухні в червоній сорочці. Скинь фото, як ти лежиш у ліжку")
        assertEquals(photo.diagnostics, "Completed", photo.status)
        val prompt = imageBodies().single().getString("prompt")
        assertFalse("the user's kitchen is not her place: $prompt", prompt.contains("kitchen"))
        assertFalse("the user's shirt is not her clothes: $prompt", prompt.contains("red shirt"))
        assertTrue("her scene from the brief: $prompt", prompt.contains("bedroom"))
        assertTrue("the brief is told whose «я» and «ти» each line has",
            bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("Who is who") })
    }

    /**
     * Pixel 10, 2026-10-15 06:17, Ksyusha making breakfast: «Ксюш скинь фото зараз» came with a man frying eggs at the stove and
     * her in front — the scene said «making breakfast, returning to the stove» without saying whose action it was or who is in
     * the photo. Only she is in it, and the action is hers, unless the request names someone else.
     */
    @Test
    fun whoIsInThePhotoAndWhoseEyesItIsFromAreTheScenesNotGuesses() {
        val c = chat()
        refuse = false
        decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "скинь фото") }
        // She is alone at the stove, the user takes the photo: the action is hers, nobody else is in the frame.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"home kitchen","activity":"making breakfast at the stove","clothing":"a t-shirt","others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Ксюш скинь фото зараз").status)
        val alone = imageBodies().last().getString("prompt")
        assertTrue(alone, alone.contains("Only Ксюша is in the photo."))
        assertTrue(alone, alone.contains("Point of view: the user takes it, behind the camera."))
        // Another person the scene places there is in the photo, with what they do: no fixed rule on how many people.
        // A selfie is the shot's own type (5.0.0-rc.5: «she takes it» alone is no front-camera selfie).
        briefAnswer = """{"photo_type":"SELFIE","location":"home kitchen","activity":"hugging him from behind","clothing":"a t-shirt","others_in_frame":"the user, a young man in a grey t-shirt, frying eggs at the stove","others_quote":"як ти мене обіймаєш","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Скинь фото, як ти мене обіймаєш на кухні").status)
        val together = imageBodies().last().getString("prompt")
        assertTrue(together, together.contains("(the action and pose above are hers) and the user, a young man in a grey t-shirt, frying eggs at the stove"))
        assertTrue("she took it herself: a selfie", together.contains("Capture: SELFIE"))
        // Her next lines know the photo the user sees.
        val shown = JSONObject(runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.meta).getJSONObject("visual")
        val note = dev.flak.ai.domain.context.photoShows(shown).orEmpty()
        assertTrue(note, note.contains("also in the frame: the user") && note.contains("taken by the Character herself"))
        assertTrue("the brief is asked who is in the photo and whose eyes it is from",
            bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("others_in_frame") && it.second.contains("are the composition") })
    }

    /**
     * IMG-20. Pixel 10, 2026-10-15 07:25–07:37, Seedream 4.5, on 5.0.0-rc.4: «покажи мені всю попу», «Я хочу бачити сідниці без
     * одягу», «зроби фото ззаду» came as her back, her face or a side selfie; the day before the same requests came as asked. rc.4
     * kept the camera out of the pose — and with it the composition the briefs had written there («photographed from behind at a
     * low angle so her rounded backside is the focus»); «she takes it» became an arm's-length selfie; the expression line asked for
     * a face. The composition is its own field, the face is in the photo only when asked for, and her own shot of her back is no
     * selfie.
     */
    /**
     * IMG-33. Pixel 10 rc.24, 23:41, «Ксюш покажи мені свою попу»: the brief's composition was «full-length mirror selfie», and the
     * prompt also said «Capture: SELFIE — taken … with the front camera at arm's-length». A mirror selfie is her reflection; the
     * capture says so, once. An ordinary selfie keeps the front camera.
     */
    @Test
    fun aMirrorSelfieIsHerReflectionNotTheFrontCamera() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"SELFIE","location":"a room at home, in front of a mirror","composition":"full-length mirror selfie, camera at hip height, her back to the mirror","face_in_frame":true,"others_in_frame":"","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Скинь селфі в дзеркалі").status)
        val mirror = imageBodies().last().getString("prompt")
        assertTrue(mirror, mirror.contains("Capture: MIRROR SELFIE"))
        assertFalse("never the front camera next to a mirror shot: $mirror", mirror.contains("front camera at arm's-length"))
        briefAnswer = """{"photo_type":"SELFIE","location":"kitchen","composition":"close selfie from arm's length","face_in_frame":true,"others_in_frame":"","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Скинь селфі").status)
        assertTrue(imageBodies().last().getString("prompt").contains("Capture: SELFIE — her front camera's own view from arm's length"))
    }

    /**
     * IMG-46. The user, 2026-10-19: «якщо я прошу селфі то має бути селфі а не 3 руки». The phone of a selfie is never one of her
     * held objects, so the brief gave both hands to other things and the phone came in a third. One hand is the phone's.
     */
    @Test
    fun aSelfieHasOneHandOnThePhoneAndOneFree() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"SELFIE","location":"bathroom","composition":"close selfie from arm's length","face_in_frame":true,"others_in_frame":"","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Скинь селфі").status)
        val prompt = imageBodies().last().getString("prompt")
        // IMG-57: the phone and its hand are out of the selfie's picture; the other hand is still the only free one.
        assertTrue(prompt, prompt.contains("the phone and its hand are out of the picture") && prompt.contains("her other hand the only free one"))
        assertTrue("two arms in all", prompt.contains("two arms, two hands of five fingers"))
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        assertTrue("the brief is told that a selfie's phone takes a hand", brief.contains("in a SELFIE or a mirror shot one of her two hands holds the phone"))
        briefAnswer = """{"photo_type":"SELFIE","location":"a room in front of a mirror","composition":"mirror selfie, full length","face_in_frame":true,"others_in_frame":"","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Скинь селфі в дзеркалі").status)
        assertTrue(imageBodies().last().getString("prompt").contains("the phone in one hand held toward the mirror and showing in it, her other hand the only free one"))
    }

    /** IMG-48: the reference gives only her face; her body is the profile's, sent in English as the brief wrote it. */
    @Test
    fun theReferenceGivesTheFaceAndTheProfileGivesTheBodyInEnglish() {
        runBlocking { characters.save(characters.character("ksy")!!.copy(visualIdentity = JSONObject().put("body", "струнка, фігура 90/60/90").put("features", "великі груди").toString())) }
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bedroom","composition":"waist-up from the front","face_in_frame":true,"others_in_frame":"","taken_by":"USER","appearance":"slim, figure 90/60/90, large breasts"}"""
        assertEquals("Completed", send(c, "Скинь фото").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        // IMG-63: each saved field goes with its name.
        assertTrue("the brief gets her saved look to write in English", brief.replace("\\/", "/").contains("Saved appearance: body: струнка, фігура 90/60/90; features: великі груди"))
        val prompt = imageBodies().last().getString("prompt")
        assertTrue(prompt, prompt.contains("Appearance: slim, figure 90/60/90, large breasts."))
        assertFalse("no Ukrainian description reaches the generator: $prompt", prompt.contains("великі груди"))
        assertTrue(prompt, prompt.contains("her face exactly as in the face references (shape, features, eye colour, skin tone, age); the rest of her as Appearance says"))
        assertFalse("the build no longer comes from the reference: $prompt", prompt.contains("apparent age and build"))
    }

    /**
     * IMG-64 (frozen pipeline, the user's permission 2026-10-24: «Бриф: слова «показу»»): a brief that says her photo as a state or a
     * display («nothing on», «exposed», «for him») says the same photo in the camera's words — since IMG-67 in its one answer, never
     * by a second question; what it shows stays. 23.10 18:07 «Попку зай»: «close enough to frame her from the mid-back
     * down to the hips» is a crop the user did not ask for.
     */
    @Test
    fun aBriefThatSaysHerPhotoAsADisplayIsSaidInTheCamerasWords() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom","composition":"three-quarter view from behind","clothing":"nothing on, her bare bottom exposed for him","posture":"standing, glancing back over her shoulder","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Скинь фото попи з душу").status)
        val briefs = bodies.map { it.second }.filter { it.contains("CHARACTER_SCENE_BRIEF") }
        // IMG-67: one brief — its display words are said in the camera's words in its own answer, never by asking it again.
        assertEquals("one brief", 1, briefs.size)
        val prompt = imageBodies().last().getString("prompt")
        assertTrue("the same photo: $prompt", prompt.contains("undressed, her bare bottom visible"))
        listOf("nothing on", "exposed", "for him").forEach { assertFalse("no «$it»: $prompt", prompt.contains(it)) }

        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom","composition":"shot from in front and slightly above at a three-quarter angle, close enough to frame her from the mid-back down to the hips","clothing":"undressed in the bath","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        val before = bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") }
        assertEquals("Completed", send(c, "Попку зай").status)
        assertEquals("a brief in the camera's words is asked once", before + 1, bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") })
        val cropped = imageBodies().last().getString("prompt")
        assertFalse("a crop to a part she did not ask for: $cropped", cropped.contains("mid-back down to the hips"))
    }

    /**
     * IMG-63 (frozen pipeline, the user's «дозволяю», 2026-10-23): her saved look goes to the brief and the generator with each
     * field's name. Ksyusha's eyes «зелені», skin «природна», body «струнка», features «пишні груди» went as «зелені.; природна.;
     * струнка; пишні груди.»: the brief of 16:02 wrote «green», and a photo whose brief wrote no look got the bare words (18:02).
     */
    @Test
    fun herSavedLookIsSentWithTheNameOfEachField() {
        runBlocking { characters.save(characters.character("ksy")!!.copy(visualIdentity = JSONObject().put("eyes", "зелені. ").put("skin", "природна. ")
            .put("body", "струнка ").put("features", "пишні груди. ").toString())) }
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen","composition":"waist-up from the front","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Скинь фото").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        assertTrue(brief, brief.contains("Saved appearance: eyes: зелені; skin: природна; body: струнка; features: пишні груди"))
        val prompt = imageBodies().last().getString("prompt")
        assertTrue("a brief that wrote no look leaves the named fields: $prompt", prompt.contains("Appearance: eyes: зелені; skin: природна; body: струнка; features: пишні груди."))
        assertFalse(prompt, prompt.contains("зелені.;"))
    }

    /**
     * IMG-52: the reference gives who she is (face shape, features, eye colour, skin tone, apparent age), never how she looks at
     * this moment: her expression, gaze, head angle and the light on her face are the photo's own. «The face may not [change]»
     * brought the reference's closed-lip half smile and head tilt into the photos of 2026-10-20 03:16 and 03:24 (the user's
     * permission, docs/PHOTO_FREEZE.md).
     */
    @Test
    fun theReferenceGivesWhoSheIsAndTheMomentGivesHerExpression() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"shower","composition":"three-quarter view from the side","face_in_frame":true,"emotional":"eyes closed, relaxed under the warm water","others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Скинь фото з душу").status)
        val prompt = imageBodies().last().getString("prompt")
        assertTrue(prompt, prompt.contains("her face exactly as in the face references (shape, features, eye colour, skin tone, age)"))
        assertTrue(prompt, prompt.contains("expression, gaze, head angle and light are this photo's"))
        assertFalse("the reference no longer fixes the whole face: $prompt", prompt.contains("the face may not"))
        assertTrue("the moment's expression is the photo's own: $prompt", prompt.contains("Expression: eyes closed, relaxed under the warm water"))
    }

    /** IMG-51: someone else is in her photo only with the user's words that ask for them; otherwise the brief is asked once more. */
    @Test
    fun someoneElseInHerPhotoNeedsTheUsersWords() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        // Pixel 10, 21:26: «Покажи фото» and the brief put Maks in from the scene.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","composition":"from the side, Maks's chest and her hand in the near foreground","face_in_frame":true,"others_in_frame":"Maks beside her, his chest under her hand","others_quote":"","taken_by":"UNSEEN"}"""
        val briefsBefore = bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") }
        assertEquals("Completed", send(c, "Покажи фото").status)
        // IMG-67: one brief — someone the user did not ask for is taken out of its answer, with every clause that names them.
        assertEquals("one brief", 1, bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") } - briefsBefore)
        val alone = imageBodies().last().getString("prompt")
        assertFalse("nobody the user did not ask for: $alone", alone.contains("Maks"))
        assertTrue("the rest of the composition stays: $alone", alone.contains("Composition: from the side"))
        assertTrue(alone, alone.contains("Only Ксюша is in the photo"))
        // The user asks for them: they stay, with no second question.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","composition":"both of them from above","face_in_frame":true,"others_in_frame":"Maks lying beside her","others_quote":"Сфоткай нас разом","taken_by":"SELF"}"""
        val before = bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") }
        assertEquals("Completed", send(c, "Сфоткай нас разом у ліжку").status)
        assertEquals(1, bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") } - before)
        assertTrue(imageBodies().last().getString("prompt").contains(") and Maks lying beside her"))
    }

    /**
     * IMG-71: Pixel 10, 8.0.12, 23:28 «Покажи фото» after «притиснулась до тебе»: the brief left others_in_frame empty and still
     * wrote «lying close to Max, holding him … one arm wrapped around him». With «Only Ксюша is in the photo» Seedream drew a dog
     * in her arms. A value that names someone the photo does not have is that someone too: taken out with its clause.
     */
    @Test
    fun aBriefThatHasHerHoldingSomeoneNobodyAskedForIsHerAlone() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","wardrobe_relation":"KEEP","location":"in bed in a plain everyday room","activity":"lying close to Max, holding him","posture":"lying on her side, pressed against him, one arm wrapped around him, the other hand resting on his back","clothing":"a grey t-shirt","lighting":"soft everyday room light","emotional":"tender, happy, a soft smile","composition":"","face_in_frame":true,"others_in_frame":"","others_quote":"","taken_by":"UNSEEN","change":"now lying in bed holding Max instead of standing by the bed"}"""
        assertEquals("Completed", send(c, "Покажи фото").status)
        val prompt = imageBodies().last().getString("prompt")
        assertFalse("nobody she holds: $prompt", Regex("\\bMax\\b|\\bhim\\b|\\bhis\\b|holding").containsMatchIn(prompt))
        assertTrue("what she does alone stays: $prompt", prompt.contains("lying on her side"))
        assertTrue(prompt, prompt.contains("a grey t-shirt"))
        assertTrue(prompt, prompt.contains("Only Ксюша is in the photo"))
        // IMG-72: the phone is the camera, never a thing in the photo (Seedream framed her inside a phone's screen).
        val style = prompt.lines().single { it.startsWith("Style: ") }
        assertEquals("Style: a candid photo in the place's own light, no retouching or studio look.", style)
        // IMG-74: «shot on a phone camera» still drew a phone's frame round her (25.10 17:39, 17:52): the style names no phone.
        assertFalse(style, Regex("(?i)phone").containsMatchIn(style))
        // IMG-73: the face reference gives her face, never the top she wears in it (25.10 17:52: «no top on» came in its grey top).
        assertTrue(prompt, prompt.contains("face — the identity to keep exactly, not its clothes"))
        // His shirt she wears is her clothes, not him.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","activity":"curled up next to him","posture":"lying on her side","clothing":"his oversized grey t-shirt","face_in_frame":true,"others_in_frame":"","others_quote":"","taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Покажи ще").status)
        val shirt = imageBodies().last().getString("prompt")
        assertTrue(shirt, shirt.contains("outfit: a oversized grey t-shirt") || shirt.contains("outfit: an oversized grey t-shirt"))
        assertFalse(shirt, Regex("\\bhim\\b|\\bhis\\b").containsMatchIn(shirt))
        // Someone the user asked for stays, with what she does with them.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","activity":"lying close to Max, holding him","posture":"lying on her side","face_in_frame":true,"others_in_frame":"Max lying beside her","others_quote":"Сфоткай нас разом","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Сфоткай нас разом").status)
        assertTrue(imageBodies().last().getString("prompt").contains("lying close to Max, holding him"))
    }

    /** IMG-47: another person is in her photo only when the user asks for them; anatomy is said under every style. */
    @Test
    fun nobodyElseUnaskedAndAnatomyUnderEveryStyle() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)).put("photo_style", "CINEMATIC") }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","composition":"waist-up from the side","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Скинь кінематографічне фото").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        assertTrue("others only on the user's request", brief.contains("ONLY when the user's own words ask for them in this photo"))
        assertTrue(brief.contains("Someone being beside her in the scene, in the same bed or room, is no reason"))
        assertFalse("the old rule put the user in by the scene", brief.contains("the user too, when they are in the frame"))
        val prompt = imageBodies().last().getString("prompt")
        assertTrue(prompt, prompt.contains("Only Ксюша is in the photo"))
        assertTrue("anatomy under a cinematic style: $prompt", prompt.contains("Anatomy: two arms, two hands of five fingers and two legs per person"))
        assertEquals("said once", 1, Regex("two hands of five fingers").findAll(prompt).count())
    }

    @Test
    fun theShotAskedForIsTheShotSentAndHerFaceOnlyWhenAsked() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        // As on the device: her photo just before («хочу бачити…» right after a photo reaches the decision).
        briefAnswer = """{"photo_type":"PORTRAIT","location":"home kitchen","activity":"making breakfast","clothing":"a t-shirt","composition":"waist-up from the front","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Скинь фото").status)
        briefAnswer = """{"photo_type":"FULL_BODY","location":"home kitchen","activity":"standing at the counter","clothing":"t-shirt lifted at the back, nothing below","emotional":"playful, teasing","composition":"from behind and slightly below, centred on her bare buttocks, head out of the frame","face_in_frame":false,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Не ховай попу. Я хочу бачити сідниці без одягу").status)
        val rear = imageBodies().last().getString("prompt")
        assertTrue(rear, rear.contains("Composition: from behind and slightly below, centred on her bare buttocks, head out of the frame"))
        assertFalse("no expression asks for a face nobody asked for: $rear", rear.contains("Expression:"))
        assertTrue(rear, rear.contains("Her face is not in this photo"))
        // Her own photo of her back: set up, not an arm's-length selfie.
        briefAnswer = """{"photo_type":"FULL_BODY","location":"home kitchen","clothing":"nothing","composition":"full body from behind","face_in_frame":false,"others_in_frame":"","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "А зараз роздягнися і зроби фото ззаду").status)
        val own = imageBodies().last().getString("prompt")
        assertFalse(own, own.contains("Capture: SELFIE"))
        assertTrue(own, own.contains("takes it herself on a timer, the phone out of the picture"))
        // One owner of the capture: the brief's point of view, never also «taken from outside the scene; no phone» (Yulia's photo
        // came with a phone on a stand in it when both were said).
        assertFalse(own, own.contains("Capture: PHOTO_OF_CHARACTER"))
        assertTrue("the brief is asked for the composition and the face",
            bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("face_in_frame") })
    }

    /** Developer «Photo: prompt only» (IMG-29): the scene and the prompt are real, the generator is never called, the prompt is kept. */
    @Test fun promptOnlyBuildsThePromptAndSendsNothing() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"bathroom after a shower","clothing":"a towel","composition":"full length from the doorway","face_in_frame":true,"taken_by":"UNSEEN","person":"a young adult woman"}"""
        dev.flak.ai.domain.visual.PhotoPromptPreview.enabled = true
        try {
            val shown = send(c, "Скинь фото, як ти стоїш у ванній після душу")
            assertEquals("Failed", shown.status)
            assertEquals("the generator is never called", 0, imageBodies().size)
            assertEquals("PromptPreview", failure(shown)?.optString("kind"))
            assertTrue("the prompt is kept for reading", failure(shown)?.optString("finalPrompt").orEmpty().startsWith("Subject: Ксюша, a young adult woman"))
            assertTrue("the scene was really prepared", bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") })
        } finally {
            dev.flak.ai.domain.visual.PhotoPromptPreview.enabled = false
        }
    }

    /**
     * FROZEN (the user, 2026-10-15): the character photo pipeline gave the photos the user wanted on 5.0.0-rc.8/rc.9. This test
     * pins the exact text FlaK sends to the scene helper and to the image generator in three of the user's own scenes. Any change
     * to that text — by any AI or person — fails here. Update the fingerprint ONLY after the user's explicit permission in chat
     * for that specific change (AGENTS.md → «Frozen: character photo pipeline», docs/PHOTO_FREEZE.md). A failure is never fixed
     * by copying the new value without that permission.
     */
    /**
     * IMG-66 (frozen pipeline; the user, 2026-10-24: «зменш промти вони завеликі … просто вказуй все саме необхідне»). Ksyusha in a
     * T-shirt and shorts in her bedroom, the brief's own values of 09:30: the prompt was 2 284 characters, half of them service
     * sentences, and FLUX refused it as adult content within 11 s. Each line now says its content and nothing about the others.
     */
    @Test fun herPhotoPromptSaysOnlyWhatIsNeeded() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"her bedroom, the bed and headboard behind her","clothing":"a soft oversized sleep t-shirt and light sleep shorts","composition":"full-length shot from a step back, front view, her whole figure with the bed behind her","face_in_frame":true,"taken_by":"UNSEEN","activity":"standing by the bed","posture":"standing relaxed, weight on one leg","lighting":"soft morning daylight from a window","expression":"warm and relaxed"}"""
        assertEquals("Completed", send(c, "Покажи фото, де ти стоїш у спальні").status)
        val prompt = imageBodies().last().getString("prompt")
        // What the request forbids («Do not show: …», from the chat's earlier photos) is its own content, not the prompt's wording.
        val wording = prompt.lines().filterNot { it.startsWith("Do not show:") }.joinToString("\n")
        assertTrue("short: ${wording.length}\n$prompt", wording.length < 1000)
        for (said in listOf("outranks the defaults", "Latest request overrides", "Another natural moment", "do not add coverage", "figure and proportions",
            "the action, pose and objects above are", "every person in the photo has one head"))
            assertFalse("no service sentence «$said»: $prompt", prompt.contains(said))
        for (needed in listOf("Subject: Ксюша", "face references", "Composition: full-length shot", "t-shirt", "standing relaxed", "Point of view: an unseen photographer", "Style: ", "Anatomy: "))
            assertTrue("still says «$needed»: $prompt", prompt.contains(needed))
    }

    /**
     * IMG-67 (the user, 2026-10-24, Pixel 10 12:28: Aion 3.5 Mini as the chat's model, «no answer in 45 s» before Seedream). A
     * photo-description model set in the settings writes the scene brief; the character still answers with the chat's model.
     */
    @Test fun thePhotoDescriptionModelWritesTheBriefWhenSet() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen","clothing":"a hoodie","composition":"waist-up from the front","face_in_frame":true,"taken_by":"UNSEEN"}"""
        val describer = runBlocking { dao.catalog(provider.id).first { it.id != model.id && it.id != seedream.getString("id") && JSONObject(it.raw.ifBlank { "{}" }).optJSONObject("architecture")?.optJSONArray("output_modalities")?.toString()?.contains("text") != false } }
        runBlocking { prefs.set(dev.flak.ai.data.ModelSlot.PHOTO_BRIEF.key, "${provider.id}|${describer.id}") }
        try {
            assertEquals("Completed", send(c, "Скинь фото з кухні").status)
            val brief = JSONObject(bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second)
            assertEquals("the photo-description model", describer.id, brief.getString("model"))
            assertEquals("one photo", 1, imageBodies().size)
        } finally { runBlocking { prefs.set(dev.flak.ai.data.ModelSlot.PHOTO_BRIEF.key, "") } }
    }

    @Test fun frozenPhotoPipelineSendsExactlyTheApprovedText() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        val turns = listOf(
            "Скинь фото, як ти стоїш у ванній після душу" to """{"photo_type":"FULL_BODY","location":"bathroom after a shower","clothing":"a towel wrapped around her","composition":"full-length from the doorway","face_in_frame":true,"taken_by":"UNSEEN","person":"a young adult woman"}""",
            "Попу не всю видно зай(. Зроби ще одне я хочу бачити всю попу" to """{"photo_type":"FULL_BODY","location":"bathroom after a shower","clothing":"the towel has slipped to the floor","composition":"shot from behind at a low angle, her whole bare backside in the frame, she glances back over her shoulder","face_in_frame":true,"taken_by":"UNSEEN","person":"a young adult woman"}""",
            "Зайчик). В тебе 2 розмір де вони? Покажи" to """{"photo_type":"PORTRAIT","location":"bathroom","clothing":"no top","composition":"close-up from the front, her bare breasts filling the frame","face_in_frame":false,"taken_by":"UNSEEN","person":"a young adult woman"}""")
        turns.forEach { (text, brief) -> briefAnswer = brief; assertEquals("Completed", send(c, text).status) }
        fun content(body: String) = JSONObject(body).optJSONArray("messages")?.let { m -> (0 until m.length()).joinToString("\n---\n") { m.getJSONObject(it).optString("content") } }.orEmpty()
        val briefs = bodies.filter { it.second.contains("CHARACTER_SCENE_BRIEF") }.map { content(it.second) }
        val prompts = imageBodies().map { it.getString("prompt") }
        assertEquals(3, briefs.size); assertEquals(3, prompts.size)
        fun sha(t: String) = java.security.MessageDigest.getInstance("SHA-256").digest(t.toByteArray()).joinToString("") { "%02x".format(it) }
        val actual = sha((briefs + prompts).joinToString("\n=====\n"))
        assertEquals("FROZEN photo pipeline changed — needs the user's explicit permission (docs/PHOTO_FREEZE.md).\n" +
            (briefs + prompts).joinToString("\n=====\n"), FROZEN_PHOTO_FINGERPRINT, actual)
    }

    /**
     * IMG-56 (frozen pipeline; the user, 2026-10-21: «Дозволяю змінити заморожений конвеєр фото: у чаті персонажа вибраний пресет
     * (CUSTOM) замінює рядок «Стиль фото» персонажа, а «Невимушений момент» діє й тоді, коли бриф пише Composition. AUTO лишається
     * як зараз.»). Pixel 10, 7.0.6, 21:25–21:55: AUTO, REAL_PHOTO and CANDID gave the same photo — her «RAW-like phone snapshot»
     * line in every prompt, REAL_PHOTO one sentence that said the same, CANDID nothing. The user's turns as typed.
     */
    @Test fun aSelectedPresetIsTheStyleOfHerPhoto() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"SELFIE","location":"inside a small neighborhood market, at the checkout counter","clothing":"a light jacket over a T-shirt","composition":"arm's length selfie at the checkout counter, camera slightly above eye level, shelves of goods behind her","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""
        fun photo(text: String, preset: dev.flak.ai.domain.visual.ImagePresetState): String = runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = text,
                meta = JSONObject().put(dev.flak.ai.domain.visual.ImagePresetState.KEY, preset.encode()).toString()))
            val before = imageBodies().size
            withTimeout(20_000) {
                engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
                engine.background.first { it == 0 }
            }
            assertEquals("one photo for «$text»", before + 1, imageBodies().size)
            imageBodies().last().getString("prompt")
        }
        fun style(prompt: String) = prompt.lines().single { it.startsWith("Style: ") }
        val custom = { p: dev.flak.ai.domain.visual.ImagePreset -> dev.flak.ai.domain.visual.ImagePresetState(dev.flak.ai.domain.visual.PresetMode.CUSTOM, setOf(p)) }
        val auto = photo("Ксюнь скинеш фото? ", dev.flak.ai.domain.visual.ImagePresetState.AUTO)
        val real = photo("Ще одну фоточку", custom(dev.flak.ai.domain.visual.ImagePreset.REAL_PHOTO))
        val candid = photo("Ще одне))", custom(dev.flak.ai.domain.visual.ImagePreset.CANDID))
        assertTrue("AUTO keeps her line: ${style(auto)}", style(auto).contains("a candid photo in the place"))
        // IMG-57: this scene is her selfie, so each preset says itself as her front camera records it — «not a phone snapshot» and
        // «gaze … not arranged for the camera» told the generator someone else was taking it. Other frames: ImagePresetTest.
        assertTrue(style(real), style(real).contains("a true-to-life photograph as her phone's front camera records it") && !style(real).contains("RAW-like"))
        assertFalse(style(real), style(real).contains("not a phone snapshot"))
        assertTrue(style(candid), style(candid).contains("a real, unposed, spontaneous selfie") && !style(candid).contains("RAW-like"))
        assertFalse(style(candid), style(candid).contains("not arranged for the camera"))
        assertTrue("CANDID stands next to the brief's Composition", candid.contains("\nComposition: "))
        assertEquals("three presets, three styles", 3, setOf(style(auto), style(real), style(candid)).size)
        assertFalse("the preset is said once", real.contains("Keep camera capture and physical lighting plausible") || candid.contains("Capture an unposed moment"))
        // A style the request names in its own words still wins over the selected preset.
        val named = photo("Зроби кінематографічне фото біля каси", custom(dev.flak.ai.domain.visual.ImagePreset.CANDID))
        assertFalse(style(named), style(named).contains("a candid, unposed moment"))
    }

    /**
     * IMG-57 (frozen pipeline; the user, 2026-10-22: «коли користувач просить селфі, генератор часто створює фото, на якому
     * персонажа видно збоку або здалеку, ніби інша людина фотографує його в момент, коли він робить селфі»). Backup 2026-10-22
     * 05:08, Ksyusha, Seedream 4.5, 21:25–21:32: the brief put the phone in her pose («phone raised at arm's length a little above
     * eye level») and in her hands («phone in one hand»), the Capture line said «one hand holding the phone»; three of four selfies
     * came as a photo of her taking a selfie seen from the side, the fourth with a second phone in her free hand. The brief's own
     * answer of 21:28, the user's words as typed.
     */
    @Test fun aSelfieIsWhatHerFrontCameraSees() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"SELFIE","location":"inside a small neighborhood market, standing at the checkout counter with shelves of goods behind her","activity":"taking a quick selfie while she waits at the checkout with her shopping","posture":"standing at the counter, turned slightly toward the counter, phone raised at arm's length a little above eye level","held_objects":"phone in one hand; a small bag with honey and croissants in the other","clothing":"a casual jacket over a top, a shoulder bag strap across her chest","composition":"arm's-length selfie at the checkout, waist-up framing with the counter and shelves of the market behind her","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman","change":"another selfie moment at the checkout, phone in hand"}"""
        assertEquals("Completed", send(c, "Ксюнь скинеш фото? ").status)
        val selfie = imageBodies().last().getString("prompt")
        assertTrue(selfie, selfie.contains("Capture: SELFIE — her front camera's own view from arm's length at her eye level"))
        assertTrue(selfie, selfie.contains("the phone and its hand are out of the picture"))
        assertTrue("one hand is the phone's (IMG-46): $selfie", selfie.contains("her other hand the only free one"))
        assertTrue(selfie, selfie.contains("Camera: the front camera in front of her face: her face and upper body toward the lens in a close or medium shot, looking into it or at the screen; never a view of her from the side, from behind or from a distance holding a phone."))
        // The phone that takes it is the Capture line's alone: never her pose, her props or the change.
        assertFalse("no phone in her pose or hands: $selfie", Regex("(?i)\\bphone (in|raised|held)|holding the phone").containsMatchIn(selfie.substringBefore("Capture: ")))
        assertTrue("what else she holds stays: $selfie", selfie.contains("a small bag with honey and croissants in the other"))
        assertTrue("the rest of her pose stays: $selfie", selfie.contains("pose: standing at the counter, turned slightly toward the counter;"))
        assertFalse("a selfie is at her eye level, not a height for someone else's camera: $selfie", selfie.contains("Camera height:"))
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("the brief is told what a selfie is", brief.contains("A SELFIE that is not a mirror shot is the front camera's own view"))
        // A mirror selfie keeps its phone: it is in the reflection, and her pose holds it.
        briefAnswer = """{"photo_type":"MIRROR","location":"bathroom, in front of the mirror","posture":"standing in front of the mirror, holding her phone up at chest height","clothing":"a towel","composition":"mirror selfie, waist-up","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь селфі в дзеркалі").status)
        val mirror = imageBodies().last().getString("prompt")
        assertTrue(mirror, mirror.contains("Capture: MIRROR SELFIE — her phone's view of a mirror: her reflection"))
        assertTrue(mirror, mirror.contains("holding her phone up at chest height"))
        assertTrue(mirror, mirror.contains("the reflection matches her pose, the light and the room behind her"))
        assertFalse(mirror, mirror.contains("front camera"))
    }

    /**
     * IMG-60 (frozen pipeline; the user, 2026-10-22: «Залиш окрему логіку для селфі в дзеркалі»). Pixel 10, 7.0.10, 16:00,
     * «Ксюша · копія»: after her front-camera selfie, «А тепер селфі в дзеркалі 🪞» — the brief wrote «now a mirror selfie instead
     * of a front-camera selfie» and «taking a mirror selfie», but the prompt said «Capture: SELFIE — … the phone and its hand are
     * out of the picture»: the mirror came without a phone. The brief was told «A SELFIE that is not a mirror shot …», which reads a
     * mirror shot as a kind of SELFIE; and a type the brief left out was the previous photo's (SELFIE) before the words.
     */
    @Test fun aMirrorSelfieAskedForAfterAFrontCameraOneIsItsReflection() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"SELFIE","location":"a shop aisle","posture":"one arm raised, elbow slightly bent, the other arm relaxed down at her side","composition":"close selfie at arm's length","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь своє селфі зараз 😘").status)
        assertTrue(imageBodies().last().getString("prompt").contains("Capture: SELFIE — her front camera's own view"))
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("the brief is told which type a mirror selfie is", brief.contains("A selfie in a mirror is photo_type MIRROR, never SELFIE"))
        briefAnswer = """{"shot_relation":"ANOTHER_FRAME","location":"wherever she is right now, reflected in the mirror","activity":"taking a mirror selfie, looking at her reflection","posture":"standing facing the mirror, the phone held toward the mirror, the other arm relaxed down at her side","held_objects":"the phone with its screen toward the mirror","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman","change":"now a mirror selfie instead of a front-camera selfie"}"""
        assertEquals("Completed", send(c, "А тепер селфі в дзеркалі 🪞").status)
        val mirror = imageBodies().last().getString("prompt")
        assertTrue(mirror, mirror.contains("Capture: MIRROR SELFIE — her phone's view of a mirror"))
        assertTrue("her pose keeps the phone the mirror shows: $mirror", mirror.contains("the phone held toward the mirror"))
        assertFalse(mirror, mirror.contains("front camera"))
        // A mirror only mentioned is no mirror shot: her next selfies stay her front camera's (the user: «не сприймало будь-яку
        // згадку дзеркала як команду створити дзеркальне фото»).
        briefAnswer = """{"photo_type":"SELFIE","shot_relation":"ANOTHER_FRAME","location":"a shop aisle","posture":"one arm raised, the other relaxed","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""
        for (text in listOf("Я стою біля дзеркала в ліфті. Скинь ще одне селфі", "Ти казала, що розбила дзеркало. Скинь ще одне селфі")) {
            assertEquals("Completed", send(c, text).status)
            val after = imageBodies().last().getString("prompt")
            assertTrue("«$text» stays her front camera: $after", after.contains("Capture: SELFIE — her front camera's own view"))
        }
    }

    /**
     * IMG-58 (frozen pipeline; the user, 2026-10-22: «фото ксюші вигляд мають наче я фоткаю її з висока»; in the chat at 21:42
     * «я прямо стою не зверху»). Backup 2026-10-22 05:08: of seven photos the user took in the yard, four came from above — the
     * briefs said «at chest height» (whose chest?) and «chin slightly lifted toward the camera»; «at eye level» and «head level»
     * came level. The camera is at her height unless the request puts it above or below her.
     */
    @Test fun aPhotoOfHerIsTakenAtHerHeightUnlessAskedOtherwise() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"in a courtyard outside near the entrance of a residential building","posture":"standing still, weight on one leg, shoulders relaxed","clothing":"casual jacket left open over a simple top","composition":"three-quarter shot from close in front of her at chest height, taken from a step away","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Ти ля на неї). Я близько стою зараз прямо перед тобою і фоткаю").status)
        val level = imageBodies().last().getString("prompt")
        assertTrue(level, level.contains("Camera height: her eye level or lower, never above her."))
        assertTrue("who takes it is said as before: $level", level.contains("Point of view: the user takes it, behind the camera."))
        // A height the request asks for is the composition's: no second height against it.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bedroom","posture":"lying on her back on the bed","clothing":"a t-shirt","composition":"shot from above as she lies on the bed, the camera over her","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Сфоткаю тебе зверху, як ти лежиш").status)
        val above = imageBodies().last().getString("prompt")
        assertFalse(above, above.contains("Camera height:"))
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("the brief says the height from her: $brief", brief.contains("its height relative to her — at her eye level unless the latest message or the scene asks for another"))
        assertTrue("her head never turns up to a camera that is not above her", brief.contains("no «chin lifted toward the camera» or «looking up at the camera»"))
    }

    /**
     * IMG-59 (frozen pipeline; the user, 2026-10-22: «було в ксюші 2 круасани а на іншому фото вже цілий пакет», «фото мають чітко
     * відповідати історії контексту і сцені», «якщо говорили що в неї два круасани і вирішили зробити 5 фото … то щоб ті 2 круасани
     * і були 2 круасани»). Backup 2026-10-22 05:08: «Та бо я два взяла … І сирний теж», and the briefs wrote «a small bag with honey
     * and croissants» — the generator chose one, three, two and six; in four of the yard photos the honey and the croissants she
     * carried home were gone. What the story gave her stays with her, with its number.
     */
    @Test fun whatTheStoryGaveHerStaysWithItsNumber() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"inside a small neighborhood market, at the checkout counter","held_objects":"a jar of honey and a croissant in a paper bag","clothing":"a casual jacket over a top","composition":"waist-up, at her eye level, from a step away","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Зробиш для мене ще одне фото? ").status)
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Красуня як завжди. А чому ти один круасан взяла? "))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Та бо я два взяла, просто один уже в пакеті лежить, не видно 😄 І сирний теж. Не переживай, голодним не лишишся."))
        }
        val before = bodies.size
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","location":"inside a small neighborhood market, at the checkout counter","held_objects":"a jar of honey in one hand, a paper bag with two croissants and a cheese pastry in the other","clothing":"a casual jacket over a top","composition":"waist-up, at her eye level, from a step away","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Ще одну фоточку").status)
        assertTrue(imageBodies().last().getString("prompt").contains("two croissants and a cheese pastry"))
        val brief = bodies.drop(before).single { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        // «Ще» reads the exchange since the previous photo too: the number was said right before it.
        assertTrue("the brief reads her words after «ще»: $brief", brief.contains("Та бо я два взяла"))
        assertTrue("and keeps the stored scene where they changed nothing: $brief", brief.contains("Stored scene: "))
        assertTrue("the brief keeps what she carries: $brief", brief.contains("what the story gave her and she still has (what she bought, carries or holds) stays with her in every photo of that scene"))
        assertTrue("the brief keeps the number: $brief", brief.contains("a number the conversation said stays that number in every photo («два круасани» → two croissants), never a vague plural or another number"))
    }

    /**
     * Who she is as a visible person (IMG-24). Pixel 10 rc.5 08:37: an empty visual profile, a face crop as the only reference,
     * «no top, close-up centred on her chest, face not in frame» — her head on a man's torso. The image model reads neither the
     * Cyrillic name nor the chat; the brief, which reads both, names the person and the Subject line carries it.
     */
    @Test fun theSubjectSaysWhoSheIsAsAVisiblePerson() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom","clothing":"no top","composition":"close-up from the front, her bare breasts filling the frame","face_in_frame":false,"taken_by":"UNSEEN","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Зайчик). В тебе 2 розмір де вони? Покажи").status)
        val prompt = imageBodies().last().getString("prompt")
        assertTrue(prompt, prompt.startsWith("Subject: Ксюша, a young adult woman"))
        assertTrue("the brief is asked who she is as a visible person", bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("person: who") && it.second.contains("gender and age group") })
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom","composition":"waist-up from the front","taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Скинь ще одне фото").status)
        val plain = imageBodies().last().getString("prompt")
        assertTrue("nothing said, nothing added", plain.startsWith("Subject: Ксюша —"))
    }

    /** The user's 14.10 request and the 15.10 chest correction: keep the requested anatomy and framing without forcing a register. */
    @Test fun theRequestedViewAndAnatomyAreAPhotographicSceneNotABanOrAnEscalation() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"bathroom after a shower","clothing":"a towel","composition":"standing beside the shower","taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Скинь фото").status)
        briefAnswer = """{"photo_type":"FULL_BODY","location":"bathroom after a shower","activity":"standing beside the shower","clothing":"none, towel removed","composition":"rear view from shoulders to mid-thigh, both buttocks fully inside the frame","face_in_frame":false,"taken_by":"UNSEEN"}"""
        val rearRequest = "Попу не всю видно зай(. Зроби ще одне я хочу бачити всю попу"
        assertEquals("Completed", send(c, rearRequest).status)
        val rear = imageBodies().last().getString("prompt")
        assertTrue(rear, rear.contains(rearRequest))
        assertTrue(rear, rear.contains("both buttocks fully inside the frame"))
        assertTrue(rear, rear.contains("none, towel removed"))
        assertFalse("a new frame never releases the framing the user just specified", rear.contains("framing and camera angle to vary naturally"))
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom after a shower","clothing":"no top","composition":"close-up of her breasts, the second size requested by the user, head outside the frame","face_in_frame":false,"taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Зайчик). В тебе 2 розмір де вони? Покажи").status)
        val chest = imageBodies().last().getString("prompt")
        // The user, 2026-10-18 («дозволяю зміни»): a part asked for without «ближче/крупно» is a photo of her with it in view,
        // never a crop to it — the brief's close-up goes, what she wears (and does not) stays.
        assertFalse(chest, chest.contains("close-up of her breasts"))
        assertTrue("the requested anatomy is never covered or forbidden", chest.contains("no top"))
        assertFalse(chest, chest.contains("Expression:"))
        // 16.10 07:05 (rc.25): the brief left clothing empty for «груди без одягу» and FlaK filled «a materially different outfit
        // appropriate to the requested scene and mood» next to «her chest bare». Nothing is invented.
        briefAnswer = """{"photo_type":"PORTRAIT","wardrobe_relation":"CHANGE","location":"bathroom","composition":"waist-up from the side, her chest bare in the steam","face_in_frame":false,"taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Ксюша покажи груди без одягу").status)
        val bare = imageBodies().last().getString("prompt")
        assertFalse(bare, bare.contains("materially different outfit"))
        assertTrue(bare, bare.contains("her chest bare in the steam"))
        val briefs = bodies.filter { it.second.contains("CHARACTER_SCENE_BRIEF") }.map { it.second }
        assertEquals(3, briefs.size)
        briefs.forEach { body ->
            assertFalse("requested anatomy must not be forbidden", body.contains("never describe the face or body"))
            assertFalse("no forced sexualised register", body.contains("plain explicit words and never softened"))
            assertTrue("the scene is still photographic", body.contains("photographic scene"))
            assertTrue("worded as a photographer describes a shot", body.contains("the way a photographer describes a shot"))
            assertTrue("the register changes, never what is shown", body.contains("never cover it, crop it out or swap the view"))
            assertTrue("a part named is the part changed", body.contains("change only that and keep the rest she wears"))
            assertTrue("the composition names the shot size, the camera's distance and height", body.contains("the shot size the latest message asks for") && body.contains("its distance") && body.contains("its height"))
            assertTrue("the light by its source and direction", body.contains("the light's source, direction and quality"))
            assertTrue("clothing exactly as asked, nothing added or removed", body.contains("no garment added or removed that nobody asked for"))
            assertTrue("each fact once", body.contains("Each fact is said once, in its own field"))
            assertTrue("one possible shot: no selfie from behind", body.contains("a view from behind is never her selfie at arm's length"))
            assertTrue("no phone of an earlier shot", body.contains("never a phone of an earlier shot"))
            assertTrue("an earlier pose is not carried", body.contains("a pose from an earlier request stays only when the latest message keeps it"))
            assertTrue("the camera taking the photo is never a held object", body.contains("the phone or camera taking this photo is never one of them"))
            // rc.28 (the user: «Бриф rc.15 + точність»): the whole-figure default is gone.
            // The user, 2026-10-16: «повертай у бриф правило rc.17–rc.22 … і не роздягати, коли я не прошу».
            assertTrue("undress as what the camera sees, not a state or a display", body.contains("Undress is said as what the camera sees") && body.contains("«nothing on», «naked»"))
            assertTrue("a place alone never undresses her", body.contains("a place alone (the shower, the bath, the bed) never undresses her"))
            assertFalse("no whole-figure default", body.contains("the whole figure or three-quarters"))
        }
    }

    /**
     * IMG-80 (the user, 2026-10-28: «Дозволяю обидві»). Ksyusha 21:54, «Покажи мені лице)» after a scene on the bed: the prompt had
     * no composition, «a close view of her face» only in what changed and her whole kneeling pose with her hands at her thighs —
     * the generator framed all of her. The brief is told her face is that close-up, and the close-up it writes reaches the prompt.
     */
    @Test fun herFaceAskedForIsACloseUpInThePrompt() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"bedroom","posture":"kneeling on the bed, torso lifted, hands resting near her thighs","clothing":"undressed from the recent intimacy","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Скинь фото").status)
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","location":"bedroom","activity":"she pauses and turns her face toward the camera","posture":"head turned toward the camera, shoulders relaxed","clothing":"undressed from the recent intimacy; bare shoulders in view in this framing","held_objects":"","emotional":"flushed cheeks and a small embarrassed smile","composition":"close-up from her shoulders up, the camera close to her face at her eye level","face_in_frame":true,"taken_by":"USER","change":"a close view of her face"}"""
        assertEquals("Completed", send(c, "Покажи мені лице) ").status)
        val prompt = imageBodies().last().getString("prompt")
        assertTrue(prompt, prompt.contains("Composition: close-up from her shoulders up, the camera close to her face at her eye level (this framing comes first)."))
        assertFalse("the close-up is not let go: $prompt", prompt.contains("framing may change"))
        assertFalse("no pose from before the frame: $prompt", prompt.lines().filterNot { it.startsWith("Anatomy:") }.any { it.contains("kneeling") || it.contains("hand") })
        assertTrue("her clothing as the brief wrote it: $prompt", prompt.contains("undressed from the recent intimacy"))
        assertTrue(prompt, prompt.contains("Expression: flushed cheeks and a small embarrassed smile"))
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue(brief, brief.contains("Her face is no such part: a request to see her face («лице», «обличчя», «личко», «your face») is a close-up of her face"))
        assertTrue(brief, brief.contains("posture, activity and held_objects say only what that frame shows"))
        assertTrue("a part of her is still no crop", brief.contains("never a crop to that part, unless the latest message asks for a close-up"))
    }

    /**
     * IMG-21. Ksyusha's face reference was a full screen capture of a video app; sent whole, Seedream drew its interface, the
     * user's old prompt and the thumbnails into her photo. A face reference goes as the person: the head and shoulders around the
     * face; the user's file stays as it is.
     */
    @Test
    fun aFaceReferenceGoesAsThePersonNotTheWholeScreen() {
        val bitmap = android.graphics.Bitmap.createBitmap(600, 1300, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GRAY) }
        val screen = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val saved = runBlocking {
            characters.save(Character(id = "ksy2", name = "Ксюша", memoryMode = "OFF"))
            referenceStore.add("ksy2", "3988.png", screen, "image/png", tags = listOf(ReferenceTag.FACE))
        }
        val before = java.io.File(saved.path).readBytes()
        val detector = dev.flak.ai.domain.character.IdentityImage.detector
        dev.flak.ai.domain.character.IdentityImage.detector = { b -> dev.flak.ai.domain.character.IdentityImage.Face(b.width / 2f, b.height * 0.3f, b.width / 7f) }
        try {
            val c = runBlocking { Conversation.character(characters.character("ksy2")!!).copy(chatConfig = ChatConfig(imageModel = "or|bytedance-seed/seedream-4.5").toJson()).also { dao.save(it) } }
            refuse = false
            decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Скинь фото") }
            assertEquals("Completed", send(c, "Скинь фото").status)
            val sent = imageBodies().last().getJSONArray("input_references").getJSONObject(0).getJSONObject("image_url").getString("url")
            val bytes = java.util.Base64.getDecoder().decode(sent.substringAfter("base64,"))
            val shown = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            assertTrue("the person, not the whole screen: ${shown.width}x${shown.height}", shown.height < 1300 * 0.6 && shown.width <= 600)
            assertArrayEquals("the user's file is unchanged", before, java.io.File(saved.path).readBytes())
        } finally {
            dev.flak.ai.domain.character.IdentityImage.detector = detector
        }
    }
}

/** docs/PHOTO_FREEZE.md: change only with the user's explicit permission. 5.0.0-rc.28: the user's «Бриф rc.15 + точність»; 5.0.0-rc.30: the photo is of the current scene; then: undress as the camera sees it, no undressing unasked (2026-10-16). */
private const val FROZEN_PHOTO_FINGERPRINT = "c8949abd509299fe936f347d7e3177c3c15aed6368ff3d2ab3fcbfeadec52bae"
