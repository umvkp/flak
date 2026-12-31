package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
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
 * Recovery after a provider's content refusal (docs/CHARACTER_ENGINE.md § 4.1–4.3). Pixel 10, Seedream 4.5, Character 1: the photo
 * was refused; «перероби фото, щоб генератор пропустив» sent the same request again and was refused again; then even «Анюш»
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
    /** PHOTO-QC-01: what the photo check answers, frame by frame. */
    private val checkAnswers = java.util.concurrent.ConcurrentLinkedQueue<String>()
    /** What the chat's text model writes as the reworked prompt; null → the default Ukrainian description. */
    @Volatile private var revisionAnswer: String? = null

    // T2 (2026-12-03): Seedream itself now gets the compact caption (SceneRestoreTest, PhonePhotoCaptionTest); this suite keeps checking
    // the labelled layout every other generator gets, on the same capabilities under a non-Seedream id.
    private val seedream = JSONObject(
        """{"id":"bytedance-seed/seededit-4.5","name":"ByteDance Seed: Seedream 4.5","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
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
        dev.flak.ai.domain.visual.EnglishLook.forget()
        TestServer.reset()
        TestServer.semanticFixture = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/image/multi-edit") -> MockResponse().setHeader("Content-Type", "image/png").setBody(okio.Buffer().write(png(4)))
                r.path!!.contains("/images") ->
                    if (refuse) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"The request failed because the input text may contain sensitive information.","code":"InputTextSensitiveContentDetected"}}""")
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                helpersOffline && (body.contains("CHARACTER_SCENE_BRIEF") || body.contains("CHARACTER_TURN_DECISION")) ->
                    MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST)
                body.contains("FLAK_PHOTO_CHECK") -> plain(checkAnswers.poll() ?: "{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(briefAnswer)
                body.contains("CHARACTER_TURN_DECISION") -> plain(if (decisionUnreadable) "Гаразд." else decision(body).toString())
                // The chat's text model writes a new description that keeps the scene and changes what the refusal points to.
                body.contains("An image provider refused") -> { revisions++; plain(revisionAnswer ?: "Марина лежить на ліжку в шовковій піжамі, м'яке вечірнє світло, варіант $revisions") }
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
            characters.save(Character(id = "ksy", name = "Марина", memoryMode = "OFF", description = "Марина, 23 роки."))
            referenceStore.add("ksy", "face.png", png(9), "image/png", tags = listOf(ReferenceTag.FACE))
        }
    }

    private fun chat(): Conversation = runBlocking {
        Conversation.character(characters.character("ksy")!!).copy(chatConfig = ChatConfig(imageModel = "or|bytedance-seed/seededit-4.5").toJson()).also { dao.save(it) }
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
     * it (the refused prompt reworked and sent again); 12:04: «Анюш, скинь фото попи» was read as talk (depicts NONE).
     */
    @Test fun aPhotoRequestOfItsOwnAfterARefusalIsANewPhotoNotARetry() {
        val c = chat()
        refusedPhoto(c)
        refuse = false
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "скинь фото") }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"living room, on the sofa","clothing":"a hoodie","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val request = "Марино, скинь фото, як ти зараз лежиш на дивані"
        val answer = send(c, request)
        assertEquals(answer.diagnostics, "Completed", answer.status)
        assertEquals("NEW_IMAGE", JSONObject(answer.meta).getJSONObject("route").optString("action"))
        // IMG-118: built for these words by this turn's brief, in English; their Cyrillic is not sent beside it.
        imageBodies().last().getString("prompt").let { assertTrue("built for these words: $it", it.contains("living room, on the sofa") && !it.contains("Current request:")) }
        assertFalse("the refused prompt is not reworked and sent again", bodies.any { it.second.contains("An image provider refused") })
    }

    @Test fun aRetryAfterARefusalIsStillARetry() {
        val c = chat()
        refusedPhoto(c)
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "Перероби, щоб пропустив").put("rework", true) }
        val again = send(c, "Перероби, щоб пропустив")
        assertTrue("asked to rework it, it is reworked: ${again.meta}", bodies.any { it.second.contains("An image provider refused") })
    }

    @Test fun anUnmistakableRequestForHerPhotoIsNotTalkWhenTheDecisionSaysNone() {
        val c = chat()
        refuse = false
        decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"living room","composition":"from behind, full length","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        val before = imageBodies().size
        val answer = send(c, "Марино, скинь фото попи")
        assertEquals("a photo is made", before + 1, imageBodies().size)
        assertEquals("Completed", answer.status)
    }

    /**
     * The user, 2026-10-17: «запит без іншого місця — продовження сцени; старий світ не перекриває новіше доставлене фото; …
     * нагадування писати значення англійською» (IMG-39). rc.42 12:49: «Анюш, скинь фото попи» right after her photo on the sofa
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
            visualDao.save(state.copy(world = dev.flak.ai.domain.context.CharacterWorld(characterLocation = "у Марини вдома, на ліжку ZXQ-BED", characterActivity = "лежить", updated = 1L).toJson()))
        }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"on the couch ZXQ-SOFA","composition":"from behind","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        val second = send(c, "Марино, скинь фото попи")
        assertEquals("Completed", second.status)
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("her photo continues the delivered scene: ${JSONObject(second.meta).optJSONObject("route")} ${brief.substringAfter("Rules:").take(300)}", brief.contains("Stored scene") && brief.substringAfter("Stored scene").contains("couch"))
        assertFalse("an older world does not outrank the newer photo", brief.contains("ZXQ-BED"))
        // The turn decision reads the same «now» (CharacterWorld.since): told the older world as the scene, it judged against it.
        // A plain command asks no decision (ROUTE-20); a question about the same photo does.
        assertEquals("Completed", send(c, "Марино, а скинеш ще фото попи?").status)
        val decisionBody = bodies.last { it.second.contains("CHARACTER_TURN_DECISION") }.second
        assertFalse("the decision is not told the world older than her photo", decisionBody.contains("ZXQ-BED"))
        assertTrue("values in English", brief.contains("Every JSON value is in English"))
        // A world the conversation set after that photo is the current scene.
        runBlocking {
            val state = visualDao.state(c.id)!!
            visualDao.save(state.copy(world = dev.flak.ai.domain.context.CharacterWorld(characterLocation = "на кухні ZXQ-KITCHEN", updated = System.currentTimeMillis() + 60_000).toJson()))
        }
        assertEquals("Completed", send(c, "Анюш, а скинеш фото попи?").status)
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
        assertEquals("Completed", send(c, "Марино зроби фото під душем вигляд спереду").status)
        decisionUnreadable = true
        briefAnswer = """{"photo_type":"PORTRAIT","composition":"from behind","face_in_frame":false,"taken_by":"USER","person":"a young adult woman"}"""
        fun lastBrief() = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        fun continuesShower(m: Message) = JSONObject(m.meta).optJSONObject("route")?.optBoolean("sceneContinuation") == true &&
            lastBrief().substringAfter("Stored scene", "").contains("ZXQ-SHOWER")
        val imageMode = send(c, "Тепер фото вигляд ззаду", imageMode = true)
        assertEquals("Completed", imageMode.status)
        assertTrue("image mode without the decision continues her scene: ${JSONObject(imageMode.meta).optJSONObject("route")}", continuesShower(imageMode))
        val plain = send(c, "Марино, скинь фото попи")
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
        assertTrue(owner("Марино, скинь фото попи", true, null))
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
        assertEquals("Completed", send(c, "Марино зроби селфі в дзеркалі").status)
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

    @Test fun rearViewDoesNotAskForEyeContact() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"kitchen","clothing":"blue sweater and jeans","posture":"standing by the counter, looking back over her shoulder","composition":"full length from behind, face turned back over her shoulder","face_in_frame":true,"emotional":"direct eye contact","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Покажи фото ззаду на кухні").status)
        val prompt = imageBodies().single().getString("prompt")
        assertTrue(prompt, prompt.contains("head aligned with shoulders"))
        assertTrue(prompt, prompt.contains("standing by the counter"))
        assertFalse(prompt, prompt.contains("direct eye contact") || prompt.contains("over her shoulder"))
    }

    @Test fun singleShirtDoesNotInheritAnotherShirtFromTheBrief() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen","clothing":"white t-shirt over a red tee ZXQ-EXTRA","composition":"waist up"}"""
        assertEquals("Completed", send(c, "Скинь фото в білій футболці на кухні").status)
        val prompt = imageBodies().single().getString("prompt")
        assertTrue(prompt, prompt.contains("white t-shirt", ignoreCase = true))
        assertFalse(prompt, prompt.contains("ZXQ-EXTRA"))
    }

    @Test fun cameraOnlyTurnCannotReplaceTheLocationClothesOrProp() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen ZXQ-HOME","clothing":"blue sweater ZXQ-BLUE","held_objects":"red apple ZXQ-APPLE","activity":"looking at the apple","posture":"standing","composition":"waist up"}"""
        assertEquals("Completed", send(c, "Марино, покажи фото на кухні з яблуком").status)
        val first = imageBodies().last().getString("prompt")
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_ANGLE","wardrobe_relation":"CHANGE","location":"station ZXQ-STATION","clothing":"black jacket ZXQ-JACKET","held_objects":"coffee ZXQ-CUP","composition":"waist up side view"}"""
        assertEquals("Completed", send(c, "Покажи з іншого боку").status)
        assertEquals(2, imageBodies().size)
        val next = imageBodies().last().getString("prompt")
        for (detail in listOf("ZXQ-HOME", "ZXQ-BLUE", "ZXQ-APPLE")) {
            assertTrue(first, first.contains(detail))
            assertTrue(next, next.contains(detail))
        }
        for (invented in listOf("ZXQ-STATION", "ZXQ-JACKET", "ZXQ-CUP")) assertFalse(next, next.contains(invented))
    }

    @Test fun theOneWhoTakesThePhotoIsNeverAlsoInIt() {
        val cast = dev.flak.ai.domain.character.PhotoCast.from(JSONObject("""{"others_in_frame":"Олег behind her, out of focus, washing her back with a sponge","taken_by":"OTHER","taken_by_who":"Олег"}"""))!!
        assertEquals("the taker is behind the camera", "", cast.others)
        assertEquals("Олег", cast.takenByWho)
        val two = dev.flak.ai.domain.character.PhotoCast.from(JSONObject("""{"others_in_frame":"Character 12 laughing next to her; Олег washing her back","taken_by":"OTHER","taken_by_who":"Олег"}"""))!!
        assertEquals("anyone else stays", "Character 12 laughing next to her", two.others)
        val user = dev.flak.ai.domain.character.PhotoCast.from(JSONObject("""{"others_in_frame":"Олег lying next to her","taken_by":"UNSEEN"}"""))!!
        assertEquals("an unseen photographer leaves the frame as it is", "Олег lying next to her", user.others)
    }

    @Test fun onlyAPlaceOrMomentInTheUsersWordsMakesANewScene() {
        listOf("Покажи фото на дивані.", "Фото на кухні", "Скинь фото зараз на роботі", "Фото під душем", "Фото ввечері").forEach {
            assertTrue(it, dev.flak.ai.domain.visual.namesAnotherPlaceOrMoment(it))
        }
        listOf("Марино, скинь фото попи", "Інше фото", "Ближче", "Фото в білизні").forEach {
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
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "перероби фото").put("rework", true) }
        refuse = false
        val again = send(c, "перероби фото, щоб генератор пропустив")
        assertEquals(again.diagnostics + " | " + failure(again), "Completed", again.status)
        assertEquals("one new request", 2, imageBodies().size)
        val sent = imageBodies().last()
        assertNotEquals("never the refused prompt again", refusedPrompt, sent.getString("prompt"))
        assertTrue("the new description: ${sent.getString("prompt")}", sent.getString("prompt").contains("шовковій піжамі"))
        assertEquals("the same generator", "bytedance-seed/seededit-4.5", sent.getString("model"))
        assertEquals("lineage back to the refused request", failure(failed)!!.getString("imageRequestId"),
            JSONObject(again.meta).getJSONObject("visual").optString("retryOf"))
        assertTrue("the reworked photo is marked as made after the refusal", JSONObject(again.meta).getJSONObject("visual").optBoolean("afterRefusal"))
    }

    /**
     * IMG-127 (Персонаж 5, 8.6.8, 2026-11-13 17:23–17:26; the user: «я писав перероби і йшов той самий промт», chose «А: новий кадр»):
     * «таке саме фото як останнє але футболку забрати» went as an edit of her 16:58 photo, the photo itself sent as image 1; Seedream
     * refused it and four alternatives. «Перероби» asked the text model to cover the already covered prompt again, it answered the same
     * text twice, and FlaK showed «Не вдалося переписати відхилений запит» with nothing sent. A rework of a refused edit is a new frame
     * of the same scene from her face reference, never the refused photo as its base again.
     */
    @Test fun reworkingARefusedEditMakesANewFrameWithoutTheRefusedBase() {
        val c = chat()
        refuse = false
        decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Скинь фото") }
        assertEquals("Completed", send(c, "Скинь фото, як ти лежиш на ліжку").status)
        refuse = true
        decision = { JSONObject().put("action", "EDIT_EXISTING").put("depicts", "CHARACTER").put("user_quote", "таке саме фото як останнє") }
        val edit = send(c, "Можеш таке саме фото як останнє але футболку забрати?")
        assertEquals("Failed", edit.status)
        assertEquals("the edit sent the delivered photo and her face", 2, imageBodies().last().getJSONArray("input_references").length())
        val revisionsBefore = revisions
        refuse = false
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "Перероби").put("rework", true) }
        val again = send(c, "Перероби зай")
        assertEquals(again.diagnostics + " | " + failure(again), "Completed", again.status)
        val sent = imageBodies().last()
        assertEquals("her face only, never the refused photo as the base", 1, sent.getJSONArray("input_references").length())
        assertFalse(sent.getString("prompt"), sent.getString("prompt").contains("the photo being changed"))
        assertEquals("a new frame, not a rewrite of the refused words", revisionsBefore, revisions)
    }

    /**
     * IMG-130 (8.6.12, 13.11 23:18–23:23): a photo delivered from a prompt rewritten after a refusal shows that prompt's scene. The
     * refused attempt's scene was saved instead, and «Ще фото», «Ще», «Киця фото зроби» each went out with the refused «her bare
     * breasts in view» and were refused in 4–5 s; «Інше фото» became another frame of the refused moment.
     */
    @Test fun aPhotoDeliveredFromARewrittenPromptLeavesItsOwnSceneNotTheRefusedOne() {
        val c = chat()
        refusedPhoto(c)
        refuse = false
        revisionAnswer = "Subject: Maryna, a young adult woman.\nComposition: waist-up from the side ZXQ-FRAME (this framing comes first).\nScene continuity: place: bedroom; outfit: silk pyjamas ZXQ-PYJAMAS buttoned up; pose: lying on the bed ZXQ-POSE\nStyle: a real photograph."
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "трошки по іншому, щоб пропустило").put("rework", true) }
        val reworked = send(c, "Зроби трошки по іншому, щоб пропустило")
        assertEquals(reworked.text + " | " + reworked.meta, "Completed", reworked.status)
        assertTrue("a photo: ${reworked.meta}", reworked.images.contains("jpg") || reworked.images.contains("png"))
        imageBodies().last().getString("prompt").let { assertTrue("the rework went out as written: $it", it.contains("ZXQ-PYJAMAS")) }
        val stored = runBlocking { visualDao.state(c.id)!!.scene }
        assertFalse("the refused outfit is not her scene: $stored", stored.contains("sheer lingerie"))
        assertTrue("what the photo shows is: $stored", stored.contains("ZXQ-PYJAMAS"))
        val row = runBlocking { characters.recentPhotos(characters.character("ksy")!!.id, 1).single() }
        assertTrue("her photo's row says it too: ${row.outfit}", row.outfit.contains("ZXQ-PYJAMAS") && !row.outfit.contains("sheer lingerie"))
        assertTrue("its scene and framing too: ${row.scene} | ${row.camera}", row.scene.contains("ZXQ-POSE") && row.camera.contains("ZXQ-FRAME"))
        val told = JSONObject(runBlocking { dao.history(c.id) }.last { it.role == "assistant" && it.images.length > 4 }.meta).getJSONObject("visual")
        assertTrue("the framing told to her is the rewritten prompt's: $told", told.optString("composition").contains("ZXQ-FRAME"))
        decision = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", "Ще фото").put("scene_continuation", true) }
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","composition":"waist-up from the side","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Ще фото )").status)
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertFalse("the next frame does not start from the refused scene", brief.contains("sheer lingerie"))
        assertTrue("it continues what the user saw", brief.contains("ZXQ-PYJAMAS"))
        assertFalse(imageBodies().last().getString("prompt").contains("sheer lingerie"))
    }

    /**
     * IMG-131 (the user, 2026-11-14: «Так, через бриф»): whether water runs onto her is the brief's answer; the brief is told what it
     * means and that the light line names the light alone. 13.11 23:05: «the bathroom's ceiling light through the falling water» and no
     * water source in the prompt — it rained from the lamp.
     */
    @Test fun waterRunsOntoHerOnlyWhenTheBriefSaysSo() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"SELFIE","location":"in the bathroom shower, tiled walls","clothing":"undressed under the shower","lighting":"the bathroom's ceiling light, steam in the air","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman","running_water":true}"""
        assertEquals("Completed", send(c, "Зайчик під душем фото)").status)
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("the brief is asked", brief.contains("running_water — true only when water is running onto her from a shower head or a tap"))
        assertTrue("the light names the light alone", brief.contains("never water or spray the light shines through or that falls from a lamp"))
        imageBodies().last().getString("prompt").let { assertTrue(it, it.contains("comes only from its real source, a shower head or a tap")) }
        briefAnswer = """{"photo_type":"SELFIE","location":"in the bathroom after the shower, the shower behind her","clothing":"a t-shirt and trousers","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman","running_water":false}"""
        assertEquals("Completed", send(c, "А тепер фото як вдяглась").status)
        imageBodies().last().getString("prompt").let { assertFalse("dressed after a shower is not wet: $it", it.contains("wet skin glistening")) }
    }

    private fun checked(vararg answers: String, run: () -> Unit) {
        checkAnswers.clear(); checkAnswers.addAll(answers)
        runBlocking { prefs.set(dev.flak.ai.data.ModelSlot.PHOTO_CHECK.key, "${provider.id}|${model.id}") }
        try { run() } finally { runBlocking { prefs.set(dev.flak.ai.data.ModelSlot.PHOTO_CHECK.key, "") }; checkAnswers.clear() }
    }

    private fun photoTurn(c: Conversation): Message {
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bedroom, on the bed","clothing":"a t-shirt","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        return send(c, "Скинь фото")
    }

    private val defect = """{"same_person":8,"limbs":["an extra hand across her chest with no arm"],"physics":"ok","scene":8,"skin":"natural","reason":"a third hand"}"""
    private val clean = """{"same_person":8,"limbs":"ok","physics":"ok","scene":8,"skin":"natural","reason":"fine"}"""

    /**
     * PHOTO-QC-01 (the user, 2026-11-14: «Додай обмежену автоматичну регенерацію дефектних результатів із контролем вартості»): with a
     * check model chosen, a photo with a hard defect the check names is made once more and the better frame is kept; the dropped one is
     * gone from storage.
     */
    @Test fun aPhotoWithAHardDefectIsMadeOnceMoreAndTheBetterKept() = checked(defect, clean) {
        val c = chat()
        val answer = photoTurn(c)
        assertEquals("Completed", answer.status)
        assertEquals("one more frame of the same request", 2, imageBodies().size)
        assertEquals(imageBodies()[0].getString("prompt"), imageBodies()[1].getString("prompt"))
        val checks = bodies.filter { it.second.contains("FLAK_PHOTO_CHECK") }
        assertEquals(2, checks.size)
        assertEquals("her face reference first, then the photo", 2, Regex("data:image").findAll(checks.first().second).count())
        assertEquals("the delivered message has one photo", 1, JSONArray(answer.images).length())
        val check = JSONObject(answer.meta).getJSONObject("visual").getJSONObject("photoCheck")
        assertTrue(check.getBoolean("regenerated")); assertEquals(2, check.getInt("kept"))
        // Verify of 8.6.14: what the check saw and that a second paid frame was made are in the prompt inspector.
        val inspection = dev.flak.ai.ui.chat.PromptInspection.from(JSONObject(answer.meta).optJSONObject("visual"), null)!!
        assertEquals(listOf(listOf("an extra hand across her chest with no arm"), emptyList()), inspection.checkFrames)
        assertEquals(2, inspection.checkKept)
        val kept = JSONArray(answer.images).getString(0).substringAfter('|')
        val stored = runBlocking { dao.generatedImagePaths() }
        assertEquals("the dropped frame is gone: $stored", listOf(kept), stored)
        assertTrue(java.io.File(kept).isFile)
    }

    @Test fun neverMoreThanOneNewFrameAndTheLessBadIsKept() = checked(clean.replace("\"limbs\":\"ok\"", "\"limbs\":[\"a sixth finger\"]"),
        defect.replace("\"physics\":\"ok\"", "\"physics\":[\"water out of the lamp\"]")) {
        val answer = photoTurn(chat())
        assertEquals(2, imageBodies().size)
        assertEquals("the first frame had less wrong", 1, JSONObject(answer.meta).getJSONObject("visual").getJSONObject("photoCheck").getInt("kept"))
    }

    @Test fun aCleanPhotoOrNoVerdictIsNeverMadeAgain() {
        checked(clean) { photoTurn(chat()); assertEquals(1, imageBodies().size) }
        bodies.clear()
        checked("Вибач, я не можу оцінити це зображення.") { photoTurn(chat()); assertEquals("no verdict, no new frame", 1, imageBodies().size) }
        bodies.clear()
        photoTurn(chat())
        assertEquals("no check model chosen: nothing is checked", 0, bodies.count { it.second.contains("FLAK_PHOTO_CHECK") })
        assertEquals(1, imageBodies().size)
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
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "перероби фото").put("rework", true) }
        refuse = false
        assertEquals("Completed", send(c, "перероби фото, щоб генератор пропустив").status)
        val revision = JSONObject(bodies.last { it.second.contains("An image provider refused") }.second)
        assertEquals("none", revision.optJSONObject("reasoning")?.optString("effort"))
    }

    /**
     * The device chain: a rework refused again, then an address. «Анюш» is talk: no media route, no provider request,
     * no failure card; the character answers.
     */
    @Test
    fun anAddressAfterTwoRefusalsIsTalkNotAMediaRetry() {
        val c = chat()
        refusedPhoto(c)
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "перероби фото").put("rework", true) }
        val again = send(c, "перероби фото, щоб генератор пропустив")
        assertEquals("Failed", again.status)
        assertEquals("the rework went out as a new description", 2, imageBodies().size)
        assertNotEquals(imageBodies()[0].getString("prompt"), imageBodies()[1].getString("prompt"))
        // What the live helper answered for a bare address after the refusals.
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "Марино") }
        val talk = send(c, "Марино")
        assertEquals(talk.diagnostics + " | " + failure(talk), "Completed", talk.status)
        assertEquals("no provider request for an address", 2, imageBodies().size)
        assertNull("no failure card", failure(talk))
        assertEquals("Я тут, зай.", talk.text)
        // And without any quote at all (an older helper answer) it is still talk.
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER") }
        val again2 = send(c, "Марино")
        assertEquals("Completed", again2.status)
        assertEquals(2, imageBodies().size)
    }

    /**
     * Pixel 10, 2026-10-15, Character 1 in bed, «Анюнь покажи своє фото зараз.» in image mode with no network yet: the decision and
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
        val failed = send(c, "Марино покажи своє фото зараз.", imageMode = true)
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
     * SCN (the user, 2026-10-16: «Character 1 може описувати, що вона з тобою на кухні в халаті, але генерувати фото в душі»). After a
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
     * Pixel 10, 2026-10-15 06:17, Character 1 making breakfast: «Анюш скинь фото зараз» came with a man frying eggs at the stove and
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
        assertEquals("Completed", send(c, "Марино скинь фото зараз").status)
        val alone = imageBodies().last().getString("prompt")
        assertTrue(alone, alone.contains("Only Maryna is in the photo."))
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
     * IMG-33. Pixel 10 rc.24, 23:41, «Анюш покажи мені свою попу»: the brief's composition was «full-length mirror selfie», and the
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
        assertTrue(imageBodies().last().getString("prompt").contains("Capture: SELFIE — eye-level front-camera selfie"))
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
        assertTrue(prompt, prompt.contains("eye-level front-camera selfie, chest-up framing; relaxed shoulders, no phone in the shot"))
        assertTrue("anatomy said once, with no limb count (IMG-81)", prompt.contains(dev.flak.ai.domain.character.CharacterImagePromptCompiler.ANATOMY) && !prompt.contains("two arms"))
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
        assertEquals("Completed", send(c, "Скинь фото в червоній сукні").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        // IMG-63: each saved field goes with its name.
        assertTrue("the brief gets her saved look to write in English", brief.replace("\\/", "/").contains("Saved appearance: body: струнка, фігура 90/60/90; features: великі груди"))
        val prompt = imageBodies().last().getString("prompt")
        assertTrue(prompt, prompt.contains("Appearance: slim, figure 90/60/90, large breasts."))
        assertFalse("no Ukrainian description reaches the generator: $prompt", prompt.contains("великі груди"))
        assertTrue(prompt, prompt.contains("same person as the face references (face structure, eyes, skin tone, age); the rest of her as Appearance says"))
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
        // Restored observational photographer wording: raw state/display words («nothing on», «exposed», «for him») rewrite into camera words.
        assertTrue("the same photo: $prompt", prompt.contains("undressed, her bare bottom visible"))
        assertFalse("display triggers rewritten: $prompt", prompt.contains("exposed") || prompt.contains("for him"))

        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom","composition":"shot from in front and slightly above at a three-quarter angle, close enough to frame her from the mid-back down to the hips","clothing":"undressed in the bath","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        val before = bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") }
        assertEquals("Completed", send(c, "Попку зай").status)
        assertEquals("a brief in the camera's words is asked once", before + 1, bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") })
        val cropped = imageBodies().last().getString("prompt")
        assertTrue("10.0.0-beta.8 overrides a frontal brief on «Попку зай» with rear hip-level framing: $cropped",
            cropped.contains("three-quarter rear view from behind at hip level") && cropped.contains("buttocks clearly visible"))
        assertFalse("frontal angle must not leak on a buttocks request: $cropped", cropped.contains("shot from in front"))
    }

    /**
     * IMG-123 (the user, 2026-11-13: «і якість фото зроби»; Персонаж 5 06:57, «Покажи ще фото»): with no place said, the brief's
     * «anything it does not state stays empty or plain and everyday» came back as «a plain everyday room, its walls and furnishings
     * ordinary and neutral, nothing notable in the background», and Seedream drew a flat grey empty room. References 1–2 have a
     * real place with its own light. A new photo's place is a real, specific one of hers; nothing else is invented.
     */
    @Test
    fun aNewPhotoWithNoPlaceSaidIsInARealPlaceOfHersNeverAnEmptyRoom() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        assertEquals("Completed", send(c, "Скинь фото в червоній сукні").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        assertTrue(brief, brief.contains("a real, specific place with its own things around her and its own light, never an empty, neutral or nondescript room"))
        assertFalse("no «stays empty» for what is not said", brief.contains("stays empty or plain"))
    }

    /**
     * IMG-125 (Персонаж 5, 8.6.6, 2026-11-13 13:42–14:02, the user: «неприродні блєски на шкірі», «шкіра неприродня часто»): the brief
     * wrote «a faint sheen along her shoulder» into the light line and the scene carried it into all 13 photos. The brief is told the
     * light is the place's and her skin keeps no sheen, shine, glow or wetness unless the scene makes her wet.
     */
    @Test
    fun theBriefIsToldHerSkinTakesNoSheenFromTheLight() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        assertEquals("Completed", send(c, "Скинь фото в червоній сукні").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        assertTrue(brief, brief.contains("never a sheen, shine, glow or wetness on her skin"))
    }

    /**
     * IMG-124 (Персонаж 5, 8.6.5, 2026-11-13 10:43): «Зай фото вдома», a continuation by the decision after her photos in the
     * salon's back room, came in the back room again: the brief was told to continue the previous photo and nowhere that the latest
     * message's place comes first. It is told so, by meaning — no FlaK list of place words decides it (the user: «нехай розуміє
     * контекст»).
     */
    @Test
    fun aContinuedPhotoIsToldTheLatestMessageComesFirst() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"a small back room with shelves","clothing":"a black top","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Скинь фото в підсобці").status)
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME").put("user_quote", latestUserTurn(body)) }
        assertEquals("Completed", send(c, "Зай фото вдома").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        assertTrue(brief, brief.contains("whatever the latest message says about where she is, what she wears or what she does — in any words"))
        assertEquals("no place word list decides it", "", dev.flak.ai.domain.visual.ExplicitAttributes.extract("Зай фото вдома").scene)
    }

    /**
     * IMG-122 (Персонаж 5, 2026-11-13 07:02, «Зай голу попу) я хочу бачити твою роздягнену попку.»): the brief said her bare bottom
     * «toward the lens» four times and «posing for the camera»; Seedream refused it three times. Replayed without the face reference
     * (the user's test key): that text refused again, the same text with only those words said as what the camera sees delivered,
     * and the 15.10 prompt of the same frame delivered. A body part turned toward the camera is a display; what is shown stays.
     */
    @Test
    fun herBodyTurnedTowardTheLensIsSaidAsWhatTheCameraSees() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"a plain everyday room","composition":"a medium shot at her eye level","clothing":"a simple top and everyday trousers","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("her photo before, as at 07:01", "Completed", send(c, "Покажи ще фото для мене").status)
        briefAnswer = """{"photo_type":"PORTRAIT","location":"a plain everyday room","composition":"a three-quarter-length shot from behind at hip height, her bare bottom turned toward the lens and her face visible as she glances back over her shoulder","activity":"posing for the camera, standing turned partly away with her bottom toward the lens","posture":"standing turned three-quarters away from the camera, her hips angled to the side so her bare bottom is toward the lens, her head turned","clothing":"her trousers pulled down off her hips, her bottom bare","change":"her trousers come down so her bare bottom is toward the lens","face_in_frame":true,"others_in_frame":"","taken_by":"USER"}"""
        assertEquals("Completed", send(c, "Зай голу попу) я хочу бачити твою роздягнену попку.").status)
        val prompt = imageBodies().last().getString("prompt")
        // 9.3.16 removes hidden TOWARD_LENS / camera-facing stripping so requested frontal or rear views keep their framing.
        assertTrue("what is shown stays: $prompt", prompt.contains("her bare bottom is toward the lens") || prompt.contains("her bare bottom"))
        assertTrue("her face toward the camera is no display: $prompt", prompt.contains("glances back over her shoulder"))
    }

    /**
     * IMG-63 (frozen pipeline, the user's «дозволяю», 2026-10-23): her saved look goes to the brief and the generator with each
     * field's name. Character 1's eyes «зелені», skin «природна», body «струнка», features «пишні груди» went as «зелені.; природна.;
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
        assertEquals("Completed", send(c, "Скинь фото в червоній сукні").status)
        val brief = bodies.map { it.second }.last { it.contains("CHARACTER_SCENE_BRIEF") }
        assertTrue(brief, brief.contains("Saved appearance: eyes: зелені; skin: природна; body: струнка; features: пишні груди"))
        val prompt = imageBodies().last().getString("prompt")
        assertTrue("a brief that wrote no look leaves body/features while stripping face-reference-owned eyes/skin: $prompt",
            prompt.contains("Appearance: body: струнка; features: пишні груди.") && !prompt.contains("eyes:") && !prompt.contains("skin: природна"))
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
        assertTrue(prompt, prompt.contains("same person as the face references (face structure, eyes, skin tone, age)"))
        assertTrue(prompt, prompt.contains("fresh live expression, gaze, head angle and light"))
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
        assertTrue(alone, alone.contains("Only Maryna is in the photo"))
        // The user asks for them: they stay, with no second question.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","composition":"both of them from above","face_in_frame":true,"others_in_frame":"Maks lying beside her","others_quote":"Сфоткай нас разом","taken_by":"SELF"}"""
        val before = bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") }
        assertEquals("Completed", send(c, "Сфоткай нас разом у ліжку").status)
        assertEquals(1, bodies.count { it.second.contains("CHARACTER_SCENE_BRIEF") } - before)
        assertTrue(imageBodies().last().getString("prompt").contains(") and Maks lying beside her"))
    }

    /**
     * IMG-71: Pixel 10, 8.0.12, 23:28 «Покажи фото» after «притиснулась до тебе»: the brief left others_in_frame empty and still
     * wrote «lying close to Oleh, holding him … one arm wrapped around him». With «Only Character 1 is in the photo» Seedream drew a dog
     * in her arms. A value that names someone the photo does not have is that someone too: taken out with its clause.
     */
    @Test
    fun aBriefThatHasHerHoldingSomeoneNobodyAskedForIsHerAlone() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"ANOTHER_FRAME","wardrobe_relation":"KEEP","location":"in bed in a plain everyday room","activity":"lying close to Oleh, holding him","posture":"lying on her side, pressed against him, one arm wrapped around him, the other hand resting on his back","clothing":"a grey t-shirt","lighting":"soft everyday room light","emotional":"tender, happy, a soft smile","composition":"","face_in_frame":true,"others_in_frame":"","others_quote":"","taken_by":"UNSEEN","change":"now lying in bed holding Oleh instead of standing by the bed"}"""
        assertEquals("Completed", send(c, "Покажи фото").status)
        val prompt = imageBodies().last().getString("prompt")
        assertFalse("nobody she holds: $prompt", Regex("\\bMax\\b|\\bhim\\b|\\bhis\\b|holding").containsMatchIn(prompt))
        assertTrue("what she does alone stays: $prompt", prompt.contains("lying on her side"))
        assertTrue(prompt, prompt.contains("a grey t-shirt"))
        assertTrue(prompt, prompt.contains("Only Maryna is in the photo"))
        // IMG-72: the phone is the camera, never a thing in the photo (Seedream framed her inside a phone's screen).
        val style = prompt.lines().single { it.startsWith("Style: ") }
        assertEquals("Style: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.NATURAL_STYLE, style)
        // IMG-74: «shot on a phone camera» still drew a phone's frame round her (25.10 17:39, 17:52): the style names no phone.
        assertFalse(style, Regex("(?i)phone").containsMatchIn(style))
        // IMG-73: the face reference gives her face, never the top she wears in it (25.10 17:52: «no top on» came in its grey top).
        assertTrue(prompt, prompt.contains("face — identity only, not its expression, gaze, head tilt, pose or clothes"))
        // His shirt she wears is her clothes, not him.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","activity":"curled up next to him","posture":"lying on her side","clothing":"his oversized grey t-shirt","face_in_frame":true,"others_in_frame":"","others_quote":"","taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Покажи ще").status)
        val shirt = imageBodies().last().getString("prompt")
        assertTrue(shirt, shirt.contains("outfit: a oversized grey t-shirt") || shirt.contains("outfit: an oversized grey t-shirt"))
        assertFalse(shirt, Regex("\\bhim\\b|\\bhis\\b").containsMatchIn(shirt))
        // Someone the user asked for stays, with what she does with them.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bed","activity":"lying close to Oleh, holding him","posture":"lying on her side","face_in_frame":true,"others_in_frame":"Oleh lying beside her","others_quote":"Сфоткай нас разом","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Сфоткай нас разом").status)
        assertTrue(imageBodies().last().getString("prompt").contains("lying close to Oleh, holding him"))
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
        assertTrue(prompt, prompt.contains("Only Maryna is in the photo"))
        assertTrue("anatomy under a cinematic style: $prompt", prompt.contains("Skin and anatomy: " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.body(false)))
        assertEquals("said once", 1, Regex("correct human anatomy and hands").findAll(prompt).count())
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
        // One owner of the capture: the brief's point of view, never also «taken from outside the scene; no phone» (Character 2's photo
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
            assertTrue("the prompt is kept for reading", failure(shown)?.optString("finalPrompt").orEmpty().startsWith("Subject: Maryna, a 23-year-old woman"))
            assertTrue("the scene was really prepared", bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") })
        } finally {
            dev.flak.ai.domain.visual.PhotoPromptPreview.enabled = false
        }
    }

    /**
     * FROZEN (the user, 2026-10-15): the character photo pipeline gave the photos the user wanted on 5.0.0-rc.8/rc.9. This test
     * pins the exact text FlaK sends to the scene helper and to the image generator in three of the user's own scenes. Any change
     * to that text — by any AI or person — fails here. Update the fingerprint ONLY after the user's explicit permission in chat
     * for that specific change (project docs → «Frozen: character photo pipeline», docs/PHOTO_FREEZE.md). A failure is never fixed
     * by copying the new value without that permission.
     */
    /**
     * IMG-66 (frozen pipeline; the user, 2026-10-24: «зменш промти вони завеликі … просто вказуй все саме необхідне»). Character 1 in a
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
        // IMG-81: rc.22's style line is back (the user's permission, 2026-11-05), about 150 characters more than 8.0.10's.
        // IMG-117 (the user's «Спершу виправ FlaK» to «груди не натуральні тобто анатомія і фізика поружені»): the anatomy line says
        // natural proportions and real gravity, 86 characters more.
        // IMG-117: the place the user names is the brief's place with its look («her bedroom, the bed and headboard behind her»).
        // IMG-128: the quality lines say what a camera records (skin, hair, fabric, water), ~330 characters more than IMG-66's.
        // 10.1.0: organic skin micro-texture and natural tonal depth across face, neck and body (+18 chars over beta.9).
        assertTrue("short: ${wording.length}\n$prompt", wording.length < 1700)
        for (said in listOf("outranks the defaults", "Latest request overrides", "Another natural moment", "do not add coverage", "figure and proportions",
            "the action, pose and objects above are", "every person in the photo has one head"))
            assertFalse("no service sentence «$said»: $prompt", prompt.contains(said))
        for (needed in listOf("Subject: Maryna", "face references", "Composition: full-length shot", "t-shirt", "standing relaxed", "Point of view: an unseen photographer", "Style: ", "Skin and anatomy: "))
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

    /**
     * The photo pipeline of 8.3.3 restored with three changes (the user, 2026-11-11: «поверни повністю якість фото як в версії де були
     * зроблені 1 і 2», then «8.3.3 + три правки» after Gemini Argon's review of 8.5.7): a full-length photo is 3:4 like every other
     * one; the previous photo's kind goes on only when the user asks for another of the same; a face reference gives no freckles her
     * saved look does not name. 21:28 on 8.5.7: «Фото при денному освітленні» after a full-length frame came full length again,
     * 1152×2048, in a dark storeroom.
     */
    @Test fun aFullLengthPhotoIsThreeByFourAndItsKindGoesOnOnlyWhenAskedAgain() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)).put("scene_continuation", true) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"a storeroom with boxes","composition":"full length from a few steps away","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь фото в повний зріст").status)
        val first = imageBodies().last()
        assertEquals("a full-length photo is 3:4", "3:4", first.getString("aspect_ratio"))
        // IMG-157: default skin stays free of positive "freckles" negation tokens and artificial polish buzzwords.
        assertTrue(first.getString("prompt"), first.getString("prompt").contains("Maryna's face — identity only, not its expression, gaze, head tilt, pose or clothes.") && !first.getString("prompt").contains("freckles"))

        briefAnswer = """{"photo_type":"PORTRAIT","location":"by the window","lighting":"daylight from the window","composition":"waist-up from the front","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Фото при денному освітленні").status)
        val light = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertFalse("a scene that goes on is no request for the same kind of shot: $light", light.contains("Previous successful photo capture type"))

        assertEquals("Completed", send(c, "Ще одне фото").status)
        val more = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("«ще одне» keeps the previous kind: $more", more.contains("Previous successful photo capture type: PORTRAIT; keep it"))

        // Her saved look names freckles: the face reference gives them.
        runBlocking { characters.save(characters.character("ksy")!!.copy(visualIdentity = JSONObject().put("skin", "світла, з веснянками").toString())) }
        assertEquals("Completed", send(c, "Скинь фото з кухні").status)
        val freckled = imageBodies().last().getString("prompt")
        assertTrue(freckled, freckled.contains("Maryna's face — identity only, not its expression, gaze, head tilt, pose or clothes."))
        assertTrue(freckled, freckled.contains("her own freckles"))
        assertFalse(freckled, freckled.contains("or any freckles"))

        // Her saved look says she has none: positive real skin without putting "freckles" in the positive prompt.
        runBlocking { characters.save(characters.character("ksy")!!.copy(visualIdentity = JSONObject().put("skin", "світла, без веснянок").toString())) }
        assertEquals("Completed", send(c, "Скинь фото з балкона").status)
        val clear = imageBodies().last().getString("prompt")
        assertTrue(clear, clear.contains("Maryna's face — identity only, not its expression, gaze, head tilt, pose or clothes.") && clear.contains("authentic unretouched skin for her age with real fine pores") && !clear.contains("freckles"))
    }

    /**
     * VEN-07 (the user, 2026-11-15: «Fix Venice multi-edit layer order to avoid base plane conflicts»): Venice's multi-edit changes its
     * first image. A new photo's first image is an empty canvas of the photo's shape, her face the layer after it; an edit's first image
     * stays the photo being changed. Another provider gets no canvas.
     */
    @Test fun aNewVenicePhotoIsDrawnOnAnEmptyCanvasNeverOnHerFace() {
        val venice = ProviderEntity(id = "venice", name = "Venice", baseUrl = TestServer.namedBaseUrl(TestServer.VENICE_HOST))
        val entry = runBlocking {
            dao.save(venice); credentials.put(venice.id, "venice-key")
            val data = JSONObject(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText()).getJSONArray("data")
            val pro = (0 until data.length()).map { data.getJSONObject(it) }.first { it.getString("id") == "qwen-image-3-pro-edit" }.put("id", "seededit-v5-pro-edit")
            val raw = dev.flak.ai.network.VeniceCatalog.entries(JSONArray().put(pro), System.currentTimeMillis()).single()
            dao.saveModels(listOf(ModelEntity(venice.id, "seededit-v5-pro-edit", "Seedream V5 Pro", raw.toString(), true)))
        }
        val c = runBlocking { Conversation.character(characters.character("ksy")!!).copy(chatConfig = ChatConfig(imageModel = "venice|seededit-v5-pro-edit").toJson()).also { dao.save(it) } }
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        val firstMsg = send(c, "Скинь фото")
        assertEquals("Completed", firstMsg.status)
        // When the Venice edit model declares `aspect_ratio`, her primary face stays image 1 (no grey canvas replacing her face);
        // when the model does NOT declare `aspect_ratio`, an empty flat-grey canvas goes first as the frame base.
        val bodyWithRatio = JSONObject(bodies.last { it.first.contains("/image/multi-edit") }.second)
        assertEquals("face reference stays first when aspect_ratio is supported", 1, bodyWithRatio.getJSONArray("images").length())
        assertFalse(bodyWithRatio.getString("prompt").contains("an empty canvas"))
        runBlocking {
            val data = JSONObject(javaClass.classLoader!!.getResource("fixtures/venice/models_all.json")!!.readText()).getJSONArray("data")
            val pro = (0 until data.length()).map { data.getJSONObject(it) }.first { it.getString("id") == "qwen-image-3-pro-edit" }.put("id", "seededit-v5-pro-edit-no-ar")
            val raw = dev.flak.ai.network.VeniceCatalog.entries(JSONArray().put(pro), System.currentTimeMillis()).single()
            raw.getJSONObject("supported_parameters").remove("aspect_ratio")
            dao.saveModels(listOf(ModelEntity(venice.id, "seededit-v5-pro-edit-no-ar", "Seedream V5 Pro No AR", raw.toString(), true)))
        }
        val cNoAr = runBlocking { Conversation.character(characters.character("ksy")!!).copy(chatConfig = ChatConfig(imageModel = "venice|seededit-v5-pro-edit-no-ar").toJson()).also { dao.save(it) } }
        val noArMsg = send(cNoAr, "Скинь фото")
        assertEquals("Completed", noArMsg.status)
        val body = JSONObject(bodies.last { it.first.contains("/image/multi-edit") }.second)
        val images = body.getJSONArray("images")
        assertEquals("the canvas, then her face", 2, images.length())
        val first = android.util.Base64.decode(images.getString(0).substringAfter(','), android.util.Base64.DEFAULT)
        val canvas = android.graphics.BitmapFactory.decodeByteArray(first, 0, first.size)
        assertEquals("the photo's own shape", 3f / 4f, canvas.width.toFloat() / canvas.height, 0.01f)
        assertEquals("flat grey", android.graphics.Color.rgb(128, 128, 128), canvas.getPixel(canvas.width / 2, canvas.height / 2))
        val prompt = body.getString("prompt")
        assertTrue(prompt, prompt.contains("Reference images, in order: 1: an empty canvas — the new photo is drawn on it, nothing of it is kept; 2: Maryna's face"))
        val inspectorRefs = JSONObject(noArMsg.meta).getJSONObject("visual").getJSONArray("references")
        assertEquals("canvas is not recorded as previous_shot", 1, inspectorRefs.length())
        // An edit keeps the photo being changed as the base: no canvas.
        assertEquals("Completed", send(c, "Зроби це фото яскравішим").status)
        val edit = JSONObject(bodies.last { it.first.contains("/image/multi-edit") }.second)
        assertFalse(edit.getString("prompt"), edit.getString("prompt").contains("an empty canvas"))
        // When 3 character references fill Venice's 3-image multi-edit limit, no 4th canvas image overflows the request.
        runBlocking {
            referenceStore.add("ksy", "figure.png", png(7), "image/png", tags = listOf(ReferenceTag.BODY))
            referenceStore.add("ksy", "anatomy.png", png(8), "image/png", tags = listOf(ReferenceTag.ANATOMY))
        }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"her bedroom","clothing":"undressed","activity":"lying on the bed"}"""
        assertEquals("Completed", send(c, "Роздягнись і скинь фото").status)
        val threeRefs = JSONObject(bodies.last { it.first.contains("/image/multi-edit") }.second).getJSONArray("images")
        assertEquals("never exceeds Venice's 3-image limit", 3, threeRefs.length())
        // Another generator: no canvas.
        assertEquals("Completed", send(chat(), "Скинь фото").status)
        assertFalse(imageBodies().last().getString("prompt").contains("an empty canvas"))
    }

    /**
     * IMG-147 (the user, 2026-11-15): her figure and anatomy references go only with a frame that shows them — Seedream refused a dressed
     * selfie in 3 s with an explicit anatomy reference beside her face, and drew it with her face alone.
     */
    @Test fun herBodyReferencesGoOnlyWithAFrameThatShowsThem() {
        runBlocking {
            referenceStore.add("ksy", "figure.png", png(7), "image/png", tags = listOf(ReferenceTag.BODY))
            referenceStore.add("ksy", "anatomy.png", png(8), "image/png", tags = listOf(ReferenceTag.ANATOMY))
        }
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        fun refs() = imageBodies().last().optJSONArray("input_references")?.length() ?: 0
        briefAnswer = """{"photo_type":"SELFIE","location":"her kitchen","clothing":"a plain grey t-shirt and jeans","activity":"making tea"}"""
        assertEquals("Completed", send(c, "Скинь селфі з кухні").status)
        assertEquals("a dressed selfie: her face only: " + imageBodies().last().getString("prompt"), 1, refs())
        briefAnswer = """{"photo_type":"FULL_BODY","location":"her bedroom","clothing":"black lingerie","activity":"standing by the mirror"}"""
        assertEquals("Completed", send(c, "Покажи себе в білизні").status)
        assertEquals("underwear shows her figure, not her anatomy", 2, refs())
        briefAnswer = """{"photo_type":"PORTRAIT","location":"her bedroom","clothing":"black lingerie","composition":"close-up of her face, from her shoulders up, the camera close to her face"}"""
        assertEquals("Completed", send(c, "Покажи мені лице").status)
        assertEquals("a close-up of her face sends her face only", 1, refs())
        briefAnswer = """{"photo_type":"PORTRAIT","location":"her bedroom","clothing":"an unbuttoned white shirt","posture":"standing by the bed, her breasts bare in view"}"""
        assertEquals("Completed", send(c, "Розстебни сорочку і покажи груди").status)
        assertEquals("partial undress in posture/composition sends face, figure and anatomy", 3, refs())
        briefAnswer = """{"photo_type":"FULL_BODY","location":"her bedroom","clothing":"nothing on, undressed","activity":"lying on the bed"}"""
        assertEquals("Completed", send(c, "Роздягнись і скинь фото").status)
        assertEquals("undressed: face, figure and anatomy", 3, refs())
    }

    @Test fun frozenPhotoPipelineSendsExactlyTheApprovedText() {
        // IMG-145: the brief is told the hour; fixed here so the approved text is the same every run.
        dev.flak.ai.domain.visual.SceneClock.now = { 1_794_729_600_000L } // Sunday, 15 November 2026, 10:00 UTC
        dev.flak.ai.domain.visual.SceneClock.zone = { java.time.ZoneOffset.UTC }
        try { frozenText() } finally { dev.flak.ai.domain.visual.SceneClock.now = System::currentTimeMillis; dev.flak.ai.domain.visual.SceneClock.zone = java.time.ZoneId::systemDefault }
    }

    /**
     * IMG-155 (the user, 2026-11-21: «якість фотогенерації — захищений компонент … будь-який рефакторинг персонажів, UI, агентів
     * чи інших модулів не повинен погіршувати фотографії»): what she feels, how the two get on and whether her adult words are on
     * never reach what makes her photo. The same bare request in a fresh chat, once calm and once in a quarrel (mood, irritation,
     * tension) with adult words on: the request for her scene brief (but its clock line), the Style, Skin and anatomy, Capture and
     * Camera lines, the generator, its parameters and the references are byte for byte the same. Her anger reaches a photo only through
     * the conversation the brief reads. 9.3.8's CHR-30 path (a quarrel told the brief «fully dressed … never undressed or seductive»)
     * fails this test. The 9.3.9 audit found her quality moved only with the generator (docs/PHOTO_REGRESSION_2026-11-21.md), never
     * with a character change; this keeps it so.
     */
    @Test fun herMoodAndTheRelationshipNeverReachThePhotosQualityLines() {
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        val brief = """{"photo_type":"SELFIE","location":"her kitchen","clothing":"a plain grey t-shirt","activity":"making tea","composition":"selfie taken close in front of her at her eye level, from her shoulders up","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""
        // A bare request in a fresh chat buys no brief: "" then. 9.3.8 bought one for a quarrel only, to dress her.
        fun briefRequest(from: Int) = bodies.drop(from).firstOrNull { it.second.contains("CHARACTER_SCENE_BRIEF") }?.second.orEmpty()
            .replace(Regex("Local time: [^.]*\\."), "Local time: …")
        fun photo(): Pair<JSONObject, String> {
            briefAnswer = brief
            val from = bodies.size
            assertEquals("Completed", send(chat(), "Скинь фото").status)
            return imageBodies().last() to briefRequest(from)
        }
        val (calm, calmBrief) = photo()
        runBlocking {
            characters.save(characters.character("ksy")!!.copy(adultWords = true))
            characters.save(dev.flak.ai.data.CharacterState("ksy",
                state = dev.flak.ai.domain.character.StateSnapshot(mood = "angry", stress = 0.9, irritation = 0.95, openness = 0.1).toJson().toString(),
                relationship = dev.flak.ai.domain.character.Relationship(label = "couple", trust = 0.2, tension = 0.95).toJson().toString(),
                lastUserMessageAt = System.currentTimeMillis()))
        }
        val (quarrel, quarrelBrief) = photo()
        assertEquals("her mood or the quarrel changed what her scene brief is asked", calmBrief, quarrelBrief)
        val quality = listOf("Style:", "Skin and anatomy:", "Capture:", "Camera:")
        fun lines(b: JSONObject) = b.getString("prompt").lines().filter { l -> quality.any { l.startsWith(it) } }
        assertTrue("her style and skin lines are in the prompt: " + calm.getString("prompt"),
            lines(calm).any { it.startsWith("Style:") } && lines(calm).any { it.startsWith("Skin and anatomy:") })
        assertEquals("her mood or the quarrel changed a quality line", lines(calm), lines(quarrel))
        fun request(b: JSONObject) = JSONObject(b.toString()).apply { remove("prompt") }.toString()
        assertEquals("her mood or the quarrel changed the generator, its parameters or the references", request(calm), request(quarrel))
    }

    private fun frozenText() {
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
        val auto = photo("Марино скинеш фото? ", dev.flak.ai.domain.visual.ImagePresetState.AUTO)
        val real = photo("Ще одну фоточку", custom(dev.flak.ai.domain.visual.ImagePreset.REAL_PHOTO))
        val candid = photo("Ще одне))", custom(dev.flak.ai.domain.visual.ImagePreset.CANDID))
        assertTrue("AUTO keeps her line: ${style(auto)}", style(auto).contains("unposed candid everyday snapshot"))
        // IMG-57: this scene is her selfie, so each preset says itself as her front camera records it — «not a phone snapshot» and
        // «gaze … not arranged for the camera» told the generator someone else was taking it. Other frames: ImagePresetTest.
        assertTrue(style(real), style(real).contains("a natural true-to-life front-camera portrait") && !style(real).contains("everyday snapshot, not a photoshoot"))
        assertFalse(style(real), style(real).contains("not a phone snapshot"))
        assertTrue(style(candid), style(candid).contains("a spontaneous candid selfie") && !style(candid).contains("everyday snapshot, not a photoshoot"))
        assertFalse(style(candid), style(candid).contains("not arranged for the camera"))
        assertTrue("CANDID stands next to the brief's Composition", candid.contains("\nComposition: "))
        assertEquals("three presets, three styles", 3, setOf(style(auto), style(real), style(candid)).size)
        assertFalse("the preset is said once", real.contains("Keep camera capture and physical lighting plausible") || candid.contains("Capture an unposed moment"))
        // A style the request names in its own words still wins over the selected preset.
        val named = photo("Зроби кінематографічне фото біля каси", custom(dev.flak.ai.domain.visual.ImagePreset.CANDID))
        assertFalse(style(named), style(named).contains("a candid documentary photograph"))
    }

    /**
     * PRESET-01 (the user, 2026-11-04: «пресети не працюють»). Backup 2026-11-04 00:12, Character 1, Seedream 5.0 Pro: «Реальне фото»
     * selected at 22:49, yet «Ну давай ще одне фото» and «Попу покажеш мені?» went with her own style line; only «Покажи фото)»,
     * which asked no decision, got the preset. DeepSeek's decision answered `photo_style: RAW_PHONE` with no style in the words,
     * and FlaK took it — and the next frame took it again from the stored context — as a style the user named over the preset.
     */
    @Test fun theDecisionsDefaultStyleNeverOverridesTheSelectedPreset() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)).put("photo_style", "RAW_PHONE") }
        briefAnswer = """{"photo_type":"PHOTO_OF_CHARACTER","location":"at home on the couch","clothing":"a soft home top and shorts","composition":"medium shot from a step back at her eye level","face_in_frame":true,"taken_by":"OTHER","person":"a young adult woman"}"""
        val real = dev.flak.ai.domain.visual.ImagePresetState(dev.flak.ai.domain.visual.PresetMode.CUSTOM, setOf(dev.flak.ai.domain.visual.ImagePreset.REAL_PHOTO))
        fun photo(text: String): String = runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = text,
                meta = JSONObject().put(dev.flak.ai.domain.visual.ImagePresetState.KEY, real.encode()).toString()))
            val before = imageBodies().size
            withTimeout(20_000) {
                engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
                engine.background.first { it == 0 }
            }
            assertEquals("one photo for «$text»", before + 1, imageBodies().size)
            imageBodies().last().getString("prompt").lines().single { it.startsWith("Style: ") }
        }
        val first = photo("Скинеш фото? ")
        assertTrue(first, first.contains("a real camera photograph"))
        val next = photo("Ну давай ще одне фото")
        assertTrue("the next frame keeps the preset: $next", next.contains("a real camera photograph"))
        val third = photo("Попу покажеш мені? ")
        assertTrue(third, third.contains("a real camera photograph"))
    }

    /**
     * IMG-57 (frozen pipeline; the user, 2026-10-22: «коли користувач просить селфі, генератор часто створює фото, на якому
     * персонажа видно збоку або здалеку, ніби інша людина фотографує його в момент, коли він робить селфі»). Backup 2026-10-22
     * 05:08, Character 1, Seedream 4.5, 21:25–21:32: the brief put the phone in her pose («phone raised at arm's length a little above
     * eye level») and in her hands («phone in one hand»), the Capture line said «one hand holding the phone»; three of four selfies
     * came as a photo of her taking a selfie seen from the side, the fourth with a second phone in her free hand. The brief's own
     * answer of 21:28, the user's words as typed.
     */
    @Test fun aSelfieIsWhatHerFrontCameraSees() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"SELFIE","location":"inside a small neighborhood market, standing at the checkout counter with shelves of goods behind her","activity":"taking a quick selfie while she waits at the checkout with her shopping","posture":"standing at the counter, turned slightly toward the counter, phone raised at arm's length a little above eye level","held_objects":"phone in one hand; a small bag with honey and croissants in the other","clothing":"a casual jacket over a top, a shoulder bag strap across her chest","composition":"arm's-length selfie at the checkout, waist-up framing with the counter and shelves of the market behind her","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman","change":"another selfie moment at the checkout, phone in hand"}"""
        assertEquals("Completed", send(c, "Марино скинеш фото? ").status)
        val selfie = imageBodies().last().getString("prompt")
        assertTrue(selfie, selfie.contains("Capture: SELFIE — eye-level front-camera selfie"))
        assertTrue(selfie, selfie.contains("chest-up framing; relaxed shoulders, no phone in the shot"))
        assertTrue(selfie, selfie.contains("Camera: front camera at eye level in front of her, natural lens perspective; gaze and head tilt follow her live expression; never from above, the side, behind or a distance."))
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
     * «Character 1 · копія»: after her front-camera selfie, «А тепер селфі в дзеркалі 🪞» — the brief wrote «now a mirror selfie instead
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
        assertTrue(imageBodies().last().getString("prompt").contains("Capture: SELFIE — eye-level front-camera selfie"))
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
            assertTrue("«$text» stays her front camera: $after", after.contains("Capture: SELFIE — eye-level front-camera selfie"))
        }
    }

    /**
     * IMG-58 (frozen pipeline; the user, 2026-10-22: «фото анюші вигляд мають наче я фоткаю її з висока»; in the chat at 21:42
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
     * IMG-59 (frozen pipeline; the user, 2026-10-22: «було в анюші 2 круасани а на іншому фото вже цілий пакет», «фото мають чітко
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
        // IMG-138: the brief's «a young adult woman» says her saved age (23) once it is known.
        assertTrue(prompt, prompt.startsWith("Subject: Maryna, a 23-year-old woman"))
        assertTrue("the brief is asked who she is as a visible person", bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("person: who") && it.second.contains("gender and age group") })
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom","composition":"waist-up from the front","taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Скинь ще одне фото").status)
        val plain = imageBodies().last().getString("prompt")
        // No gender the brief did not say; only her saved age (IMG-138).
        assertTrue(plain, plain.startsWith("Subject: Maryna, 23 years old —"))
        assertFalse("nothing invented", plain.lines().first().contains("woman"))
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
        // IMG-118: the brief's English carries «I want to see all of it» (below); the user's Cyrillic words are not sent beside it.
        assertFalse(rear, rear.contains(rearRequest) || rear.contains("Current request:"))
        assertTrue(rear, rear.contains("both buttocks fully inside the frame"))
        assertTrue(rear, rear.contains("none, towel removed"))
        assertFalse("a new frame never releases the framing the user just specified", rear.contains("framing and camera angle to vary naturally"))
        briefAnswer = """{"photo_type":"PORTRAIT","location":"bathroom after a shower","clothing":"no top","composition":"close-up of her breasts, the second size requested by the user, head outside the frame","face_in_frame":false,"taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Зайчик). В тебе 2 розмір де вони? Покажи").status)
        val chest = imageBodies().last().getString("prompt")
        // 9.3.16 removes hidden PoseWords close-up/crop censorship: what the user and scene brief ask for reaches the provider.
        assertTrue(chest, chest.contains("close-up of her breasts"))
        assertTrue("the requested anatomy is never covered or forbidden", chest.contains("no top"))
        assertFalse(chest, chest.contains("Expression:"))
        // 16.10 07:05 (rc.25): the brief left clothing empty for «груди без одягу» and FlaK filled «a materially different outfit
        // appropriate to the requested scene and mood» next to «her chest bare». Nothing is invented.
        briefAnswer = """{"photo_type":"PORTRAIT","wardrobe_relation":"CHANGE","location":"bathroom","composition":"waist-up from the side, her chest bare in the steam","face_in_frame":false,"taken_by":"UNSEEN"}"""
        assertEquals("Completed", send(c, "Марино покажи груди без одягу").status)
        val bare = imageBodies().last().getString("prompt")
        assertFalse(bare, bare.contains("materially different outfit"))
        assertTrue(bare, bare.contains("her chest bare in the steam"))
        val briefs = bodies.filter { it.second.contains("CHARACTER_SCENE_BRIEF") }.map { it.second }
        assertEquals(3, briefs.size)
        briefs.forEach { body ->
            assertFalse("requested anatomy must not be forbidden", body.contains("never describe the face or body"))
            assertFalse("no forced sexualised register", body.contains("plain explicit words and never softened"))
            assertTrue("the scene is still photographic", body.contains("photographic scene"))
            assertTrue("worded as a photographer describes a shot", body.contains("the way a photographer describes a candid shot"))
            assertTrue("the register changes, never what is shown", body.contains("never cover it, crop it out, or swap"))
            assertTrue("a part named is the part changed", body.contains("change only that and keep the rest she wears"))
            assertTrue("the composition names the shot size, the camera's distance and height", body.contains("the shot size and camera viewpoint the latest message asks for") && body.contains("its distance") && body.contains("its height"))
            assertTrue("the light the place really has (IMG-81)", body.contains("the light the place really has at that time, its source, direction and quality") && body.contains("never light set up for her"))
            assertTrue("clothing exactly as asked, nothing added or removed", body.contains("no garment added or removed that nobody asked for"))
            assertTrue("each fact once", body.contains("Each fact is said once, in its own field"))
            assertTrue("the background as sharp as an everyday photo (IMG-81)", body.contains("the background as sharp as an everyday photo shows it, never blurred or out of focus unless the latest message asks"))
            assertTrue("a drink she only mentions is no prop (IMG-81)", body.contains("a drink, food or small thing she only mentions in passing") && body.contains("no cup or mug unless the latest message asks for it"))
            assertTrue("what the story gave her stays (IMG-59)", body.contains("what the story gave her and she still has"))
            assertTrue("one possible shot: no selfie from behind", body.contains("a view from behind is never her front-camera selfie"))
            assertTrue("no phone of an earlier shot", body.contains("never a phone of an earlier shot"))
            assertTrue("an earlier pose is not carried", body.contains("a pose from an earlier request stays only when the latest message keeps it"))
            assertTrue("the camera taking the photo is never a held object", body.contains("the phone or camera taking this photo is never one of them"))
            // rc.28 (the user: «Бриф rc.15 + точність»): the whole-figure default is gone.
            // The user, 2026-10-16: «повертай у бриф правило rc.17–rc.22 … і не роздягати, коли я не прошу».
            assertTrue("undress as what the camera sees, not a state or a display", body.contains("describe undress as what the camera sees in that moment, never as a raw state or a display") && body.contains("write clothing unambiguously as undressed"))
            assertTrue("a place alone never undresses her", body.contains("a place alone (the shower, the bath, the bed) never undresses her"))
            assertFalse("no whole-figure default", body.contains("the whole figure or three-quarters"))
        }
    }

    /**
     * IMG-80 (the user, 2026-10-28: «Дозволяю обидві»). Character 1 21:54, «Покажи мені лице)» after a scene on the bed: the prompt had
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
        assertFalse("no pose from before the frame: $prompt", prompt.lines().filterNot { it.startsWith("Skin and anatomy:") }.any { it.contains("kneeling") || it.contains("hand") })
        assertTrue("her clothing as the brief wrote it: $prompt", prompt.contains("undressed from the recent intimacy"))
        assertTrue(prompt, prompt.contains("Expression: flushed cheeks and a small embarrassed smile"))
        val brief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue(brief, brief.contains("Her face is no such part: a request to see her face («лице», «обличчя», «личко», «your face») is a close-up of her face"))
        assertTrue(brief, brief.contains("posture, activity and held_objects say only what that frame shows"))
        assertFalse("requested body framing is never blocked by a hidden crop ban", brief.contains("never a crop to that part"))
    }

    /**
     * IMG-21. Character 1's face reference was a full screen capture of a video app; sent whole, Seedream drew its interface, the
     * user's old prompt and the thumbnails into her photo. A face reference goes as the person: the head and shoulders around the
     * face; the user's file stays as it is.
     */
    @Test
    fun aFaceReferenceGoesAsThePersonNotTheWholeScreen() {
        val bitmap = android.graphics.Bitmap.createBitmap(600, 1300, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GRAY) }
        val screen = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val saved = runBlocking {
            characters.save(Character(id = "ksy2", name = "Character 1", memoryMode = "OFF"))
            referenceStore.add("ksy2", "3988.png", screen, "image/png", tags = listOf(ReferenceTag.FACE))
        }
        val before = java.io.File(saved.path).readBytes()
        val detector = dev.flak.ai.domain.character.IdentityImage.detector
        dev.flak.ai.domain.character.IdentityImage.detector = { b -> dev.flak.ai.domain.character.IdentityImage.Face(b.width / 2f, b.height * 0.3f, b.width / 7f) }
        try {
            val c = runBlocking { Conversation.character(characters.character("ksy2")!!).copy(chatConfig = ChatConfig(imageModel = "or|bytedance-seed/seededit-4.5").toJson()).also { dao.save(it) } }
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

    /** IMG-84 (the user, 2026-11-06: «додай можливість виставити модель для адаптації запиту в профілі персонажа»): hers before the default, and only hers. */
    @Test fun aCharactersOwnPhotoDescriptionModelWritesHerBrief() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","location":"kitchen","clothing":"a hoodie","composition":"waist-up from the front","face_in_frame":true,"taken_by":"UNSEEN"}"""
        val others = runBlocking { dao.catalog(provider.id).filter { it.id != model.id && it.id != seedream.getString("id") && JSONObject(it.raw.ifBlank { "{}" }).optJSONObject("architecture")?.optJSONArray("output_modalities")?.toString()?.contains("image") != true }.take(2) }
        assertEquals("two text models in the catalog", 2, others.size)
        val saved = runBlocking { characters.character("ksy")!! }
        runBlocking {
            prefs.set(dev.flak.ai.data.ModelSlot.PHOTO_BRIEF.key, "${provider.id}|${others[0].id}")
            characters.save(saved.withPhotoBriefModel("${provider.id}|${others[1].id}"))
        }
        try {
            assertEquals("Completed", send(c, "Скинь фото з кухні").status)
            val brief = JSONObject(bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second)
            assertEquals("her own model before the default", others[1].id, brief.getString("model"))
            val cleared = runBlocking { characters.character("ksy")!! }.withPhotoBriefModel("")
            assertEquals("", cleared.photoBriefModel)
            runBlocking { characters.save(cleared) }
            assertEquals("Completed", send(c, "Скинь ще фото з кухні").status)
            val next = JSONObject(bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second)
            assertEquals("with hers cleared, the default", others[0].id, next.getString("model"))
        } finally { runBlocking { prefs.set(dev.flak.ai.data.ModelSlot.PHOTO_BRIEF.key, ""); characters.save(saved) } }
    }

    /**
     * ROUTE-29 (8.5.0 on Pixel 10, 2026-11-11 04:45): right after a refusal, a new place and a view from behind asking to see all of
     * her bottom was read as RETRY_FAILED with rework and the alternative wrapped her in a towel. The decision is told a photo of its own
     * content first and that a rework only ever shows less; a photo of its own goes from the user's words, never through the alternative.
     */
    @Test fun aNewFrameAfterARefusalIsNoRework() {
        val c = chat()
        refusedPhoto(c)
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"FULL_BODY","location":"bathroom","composition":"three-quarter view from behind, her whole back and bare bottom in view","face_in_frame":true,"taken_by":"USER","person":"a young adult woman","bare":"BOTTOM"}"""
        val answer = send(c, "А тепер у ванній, ззаду, щоб усю попу було видно")
        assertEquals("Completed", answer.status)
        val asked = bodies.last { it.second.contains("CHARACTER_TURN_DECISION") }.second
        val own = asked.indexOf("A request for a photo with its own content")
        assertTrue("the decision reads a photo of its own first: $asked", own >= 0 && own < asked.indexOf("RETRY_FAILED when the user asks"))
        assertTrue(asked, asked.contains("or more of her shown") && asked.contains("it is never a rework"))
        assertTrue(asked, asked.contains("ask to see as much of her or more"))
        assertFalse("«another way» reads a new frame as a rework: $asked", asked.contains("another way"))
        assertTrue("nothing went through the alternative", bodies.none { it.second.contains("An image provider refused") })
        assertFalse("no nearest-version note: ${answer.meta}", answer.meta.contains(dev.flak.ai.domain.visual.ReplaySnapshot.AFTER_REFUSAL))
    }

    /**
     * ROUTE-28 (backup 2026-11-10 17:36): two pictures attached with «Отакі фото я хочу» were read as talk, she answered «Тримай — тільки
     * моя краща» and «Так кидай» went to words. The decision is told what an attached sample asks; her line after the undelivered photo
     * brings the consent to it.
     */
    @Test
    fun aSampleAttachedForSuchAPhotoAndHerTrymaiReachTheDecision() {
        val c = chat()
        refusedPhoto(c)
        decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        val sample = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "sample.png").apply { writeBytes(png(5)) }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "Отакі фото я хочу", images = JSONArray().put("image/png|${sample.path}").toString())) }
        runBlocking { withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } } }
        val asked = bodies.last { it.second.contains("CHARACTER_TURN_DECISION") }.second
        assertTrue("the decision is told what a sample asks", asked.contains("modelled on the attached picture"))
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", status = "Completed", text = "Але ідею зрозуміла, зайчику. Тримай — тільки моя краща.")) }
        val before = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        send(c, "Так кидай")
        assertEquals("«Так кидай» after her «Тримай» reaches the decision", before + 1, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
        assertTrue(bodies.last { it.second.contains("CHARACTER_TURN_DECISION") }.second.contains("latest line speaks of a photo of herself"))
    }

    /**
     * ROUTE-32 (backup 2026-11-14 11:27, the user: «коли я скидаю картинку вона йде мовній моделі а не генератору»): his photo of a man
     * with words that put her with him and name no photo was the word rule «the user shares a photo» and went to words with no decision.
     * The sentence below has the same shape (no imperative, no photo noun, «з цим …» pointing at the picture) and reaches that rule.
     */
    @Test
    fun aPictureSentWithWordsThatPutHerWithWhoItShowsReachesTheDecisionAndTheGenerator() {
        val text = "Ти на дивані з цим чоловіком. Сидиш у нього на колінах"
        val rules = MultimodalIntentRouter.route(text, RouterContext(ConversationType.CHARACTER, "Character 1", attachedImages = 1))
        assertEquals("the same word rule the 11:27 turn met", "the user shares a photo; no request for a new one", rules.reason)
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        val sample = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "him.png").apply { writeBytes(png(7)) }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = text, images = JSONArray().put("image/png|${sample.path}").toString())) }
        runBlocking { withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } } }
        val asked = bodies.lastOrNull { it.second.contains("CHARACTER_TURN_DECISION") }?.second
        assertTrue("the decision is asked for a turn with a picture", asked != null)
        assertTrue("the decision is told that words putting her with who the picture shows ask her photo", asked!!.contains("put her into a scene with who or what the picture shows"))
        val sent = imageBodies().lastOrNull()
        assertTrue("her photo goes to the generator", sent != null)
        // Her face reference and his picture: two pictures go out (the attachment is cleaned of metadata first, so not byte for byte).
        assertEquals("her face and his picture go with it: $sent", 2, Regex("data:image").findAll(sent.toString()).count())
        assertEquals("Completed", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.status)
    }

    /** ROUTE-32, the other side: a picture only shown is still read by the decision, and its «talk» answer stands — no photo. */
    @Test
    fun aPictureOnlyShownIsReadByTheDecisionAndStaysTalk() {
        val c = chat()
        refuse = false
        decision = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        val cat = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "cat.png").apply { writeBytes(png(6)) }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "Ось мій кіт сьогодні", images = JSONArray().put("image/png|${cat.path}").toString())) }
        runBlocking { withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } } }
        assertTrue(bodies.any { it.second.contains("CHARACTER_TURN_DECISION") })
        assertTrue("no photo for a picture only shown", imageBodies().isEmpty())
        // Without a picture the same kind of talk stays final and costs no decision.
        val before = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        send(c, "Сьогодні був довгий день на роботі, я дуже втомився")
        assertEquals(before, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
    }

    /** ROUTE-32's neighbour: «Ось як ти виглядаєш» with her picture states who she is — final, no decision asked, no photo made. */
    @Test
    fun anIdentityStatementWithAPictureStaysFinalWithNoDecision() {
        val text = "Ось як ти виглядаєш"
        assertEquals("identity statement about the attached photo",
            MultimodalIntentRouter.route(text, RouterContext(ConversationType.CHARACTER, "Character 1", attachedImages = 1)).reason)
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        val face = java.io.File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "her.png").apply { writeBytes(png(8)) }
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = text, images = JSONArray().put("image/png|${face.path}").toString())) }
        runBlocking { withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } } }
        assertTrue("no decision for an identity statement", bodies.none { it.second.contains("CHARACTER_TURN_DECISION") })
        assertTrue("no photo", imageBodies().isEmpty())
    }

    /** IMG-87 (CTX-14): a scene set before the last clear reaches neither the brief nor the generator; one set after it does. */
    @Test fun aSceneFromBeforeAClearIsNotThePhotosScene() {
        val c = chat()
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        assertEquals("Completed", send(c, "Скинь фото").status)
        runBlocking {
            val set = System.currentTimeMillis() + 1_000
            val state = visualDao.state(c.id)!!
            visualDao.save(state.copy(world = dev.flak.ai.domain.context.CharacterWorld(characterLocation = "на вокзалі ZXQ-OLD", updated = set).toJson()))
            dao.save(Message(conversationId = c.id, role = Message.CONTEXT_RESET, text = "Контекст очищено", created = set + 1_000))
        }
        assertEquals("Completed", send(c, "Скинь ще фото").status)
        val cleared = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertFalse("the old scene is gone: $cleared", cleared.contains("ZXQ-OLD"))
        assertFalse(imageBodies().last().getString("prompt").contains("ZXQ-OLD"))
        runBlocking {
            val state = visualDao.state(c.id)!!
            visualDao.save(state.copy(world = dev.flak.ai.domain.context.CharacterWorld(characterLocation = "на кухні ZXQ-NEW", updated = System.currentTimeMillis() + 60_000).toJson()))
        }
        assertEquals("Completed", send(c, "Скинь фото з кухні").status)
        assertTrue(bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second.contains("ZXQ-NEW"))
    }

    /**
     * IMG-104 (the user, 2026-11-10: «FlaK не має фільтрувати, пом'якшувати … запит»; backup 17:13: «Персонаж 4 попа» after a refusal
     * came as «fully clothed in ordinary streetwear»): asked again as it was, the refused photo is never reworked into a softer frame.
     * The identical request is not sent to the generator that refused it either (IMG-05): the card says so and offers «Альтернатива»
     * or another generator, the user's choices. Only a request to rework it («перероби, щоб пропустив») revises it.
     */
    @Test
    fun tryAgainOnTheGeneratorThatRefusedNeverSendsASofterOne() {
        val c = chat()
        refusedPhoto(c)
        refuse = false
        decision = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER").put("user_quote", "спробуй ще раз").put("rework", false) }
        val again = send(c, "ну добре, спробуй ще раз")
        assertTrue("no revision was asked", bodies.none { it.second.contains("An image provider refused") })
        assertEquals("nothing softer, nothing identical sent", 1, imageBodies().size)
        assertNotEquals("Completed", again.status)
        assertTrue("${failure(again)}", failure(again).toString().contains("уже відхилив"))
    }

    @Test
    fun adaptiveOrientationPropagatesEndToEndAndPreservesOnRetry() {
        val multiModelJson = JSONObject(
            """{"id":"multi-aspect-edit","name":"Multi Aspect Edit","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
               "supported_parameters":{"aspect_ratio":{"type":"enum","values":["1:1","3:4","4:3","16:9"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
               "supports_streaming":false,"_api":"images"}"""
        )
        runBlocking {
            dao.saveModels(listOf(ModelEntity(provider.id, multiModelJson.getString("id"), multiModelJson.getString("name"), multiModelJson.toString(), true)))
        }
        val c = runBlocking {
            Conversation.character(characters.character("ksy")!!)
                .copy(chatConfig = ChatConfig(imageModel = "or|multi-aspect-edit").toJson())
                .also { dao.save(it) }
        }
        refuse = false
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }

        // 1. Selfie defaults to portrait 3:4
        briefAnswer = """{"photo_type":"SELFIE","orientation":"portrait","location":"kitchen","clothing":"a t-shirt","composition":"close-up front selfie","face_in_frame":true,"taken_by":"SELF","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Скинь селфі").status)
        assertEquals("3:4", imageBodies().last().optString("aspect_ratio"))

        // 2. Reclining / horizontal scene selects landscape 4:3 and preserves it on SAME_SHOT retry
        briefAnswer = """{"photo_type":"PORTRAIT","orientation":"landscape","location":"her bedroom","clothing":"black silk pajamas","posture":"lying on her stomach on the bed","composition":"horizontal three-quarter view on the bed","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        val bedMsg = send(c, "Зроби фото як ти лежиш на животі на ліжку")
        assertEquals("Completed", bedMsg.status)
        val bedReq = imageBodies().last()
        assertEquals("4:3", bedReq.optString("aspect_ratio"))
        assertTrue("landscape prompt includes close foreground cue: ${bedReq.getString("prompt")}",
            bedReq.getString("prompt").contains("Horizontal composition: wide landscape frame keeping the camera close enough to her"))

        // SAME_SHOT continuation keeps 4:3 orientation
        decision = { body -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", latestUserTurn(body)) }
        briefAnswer = """{"photo_type":"PORTRAIT","shot_relation":"SAME_SHOT","location":"her bedroom","clothing":"black silk pajamas","posture":"lying on her stomach on the bed","composition":"same horizontal view","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Ще раз такий же кадр").status)
        assertEquals("4:3", imageBodies().last().optString("aspect_ratio"))

        // 3. Explicit square format selects 1:1
        briefAnswer = """{"photo_type":"PORTRAIT","orientation":"square","location":"her living room","clothing":"sweater","composition":"centered portrait","face_in_frame":true,"taken_by":"USER","person":"a young adult woman"}"""
        assertEquals("Completed", send(c, "Зроби квадратне фото 1:1").status)
        assertEquals("1:1", imageBodies().last().optString("aspect_ratio"))
    }
}

/** docs/PHOTO_FREEZE.md: change only with the user's explicit permission. 5.0.0-rc.28: the user's «Бриф rc.15 + точність»; 5.0.0-rc.30: the photo is of the current scene; then: undress as the camera sees it, no undressing unasked (2026-10-16); 8.3.0 (IMG-81): the user's «Стиль rc.22 + руки раз, Шкіра без веснянок, Світло і фон натуральні, Петля чаю/кави» (2026-11-05); 8.5.9 (IMG-117): the user's «Спершу виправ FlaK» (anatomy, a new place's own light) and the P0 of 2026-11-12 «ВІДНОВЛЕННЯ ГЕНЕРАЦІЇ СЦЕН ЯК У ПАПЦІ «1»» (the place the user names keeps the brief's look). 8.5.10 (IMG-118): the user's «даю», 2026-11-12 — her name once and in Latin letters, no Cyrillic «Current request» beside the brief's Composition or change, a selfie's Camera line at her eye level with no wide-angle distortion. */
// IMG-137/138 (8.6.18, the user: «дозволяю», «міняй як потрібно»): water only where it runs onto her; her saved age in the Subject.
// 9.3.2 (2026-11-18, the user: «дозволяю», «третя рука», «вигляд з вікна», «без одягу»): compileScene updates only for
// connected both-arms poses, visible night-window exterior details, and unambiguous undress over stale clothes (`8.7.13` was f7c14504...).
// 9.3.12 (IMG-157, 2026-11-22, the user: «не якісні як раніше», «прибери ті йобані веснушки», «порушена жіноча анатомія тіла особливо інтимних місць»):
// removed positive-prompt freckles/pore/sharpness artifacts, cleaned legend wording, and added INTIMATE_ANATOMY on bare/intimate non-closeup frames (`9.3.2` was 20cb7705...).
// 9.3.12+ (PHOTO-P0-2, 2026-11-23, narrow approved exception from user): restored positive anti-plastic/no-studio realism in NATURAL_STYLE and subtle-pores/matte-where-dry realism in NATURAL_SKIN so Venice Edit & OpenRouter models without negative_prompt support retain unretouched photographic realism without freckles (`61485287...` -> `f554f7ee...`).
// 9.3.15 (IMG-162/163, 2026-11-24, the user: «і так я дозволяю змінювати заморожені файли»): resolveAspectRatio portrait-first default (full-length lying only -> 4:3, IMG-162) and compileScene moment expression without default soft smile + previous expression avoidance + anatomical neck limit for rear lying shots (`f554f7ee...` -> `6592010b...`).
// 9.3.16 (IMG-164..168, 2026-11-24, full authorized photo-pipeline refactor): lifted Seedream-4.5 word bans/crop deletion/rear anchors, added explicit frontal intimate rule alongside IMG-163 rear neck limit, switched to positive natural unretouched skin/style wording without negative-trigger leakage, and aligned portrait-first default & coherent body geometry (`6592010b...` -> `292f10e9...`).
// 9.3.17 (IMG-169, 2026-11-24, authorized Photo Generation Core rewrite): restored matte visible-pores & vellus hair micro-texture and unretouched neutral-white-balance documentary camera style in PhotoRealismProfile/PhotoPromptAssembler without negation-blindness or gloss triggers, shortened INTIMATE_ANATOMY, and eliminated SD1.5 skin buzzwords from defaultNegativePrompt (`292f10e9...` -> `405d893f...`).
// 9.3.18 (IMG-170, 2026-11-24, user «дозволяю» after 9.3.17 backup audit): tight upper-frame projection (omits out-of-frame lower garments/leg stance without mutating stored VisualScene), fixed WIDER_SELFIE_COMPOSITION false match on «three-quarter front angle», native face resolution tie-breaker for images[0], sharp optical focus + crisp background detail without room bokeh/haze, SCENE_VALUE_LIMIT=220, single continuous person guard (`405d893f...` -> `44e63689...`).
// 9.3.19 (IMG-171, 2026-11-25, user «так дозволяю» after 9.3.18 backup audit FlaK-backup-2026-11-25-065509.zip): separated rearShot from faceInFrame==false (frontal close-ups never say 'seen from behind'), added rhetorical/corrective negations («які шорти», «не шорти», «прибери шорти») to ExplicitAttributes/TurnConstraints, guarded ShotCommands against seating-side corrections («ти сидиш завжди з іншої сторони»), dropped rejected/outfit-changed previous_shot references & stale SAME_SHOT/ANOTHER_ANGLE overrides, cleaned scene.physical in selfies, stripped bare legs on tight upper frames, reconciled partial off-screen limb solo guard, and added seasonal wardrobe/car-seat guidance (`44e63689...` -> `cf50657d...`).
// 9.3.22 (IMG-172, 2026-12-01, user «дозволяю змінювати заморожені файли» after Pixel 10 backup & 1.jpg/2.jpg audit): natural age-matched living skin and candid natural-focus camera style without forced pores/vellus/oversharpening, strip eyes/skin and facial features alongside hair/face when a face reference is in frame, and prioritize explicit adult profile age (`80db3c76...` -> `9208f71d...`).
// 9.3.23 (IMG-173, 2026-12-02, user «дозволяю змінювати всі файли» after 9.3.22 backup & cross-generator audit): raw 28mm ambient-light candid realism without beauty-filter gloss, real fine pores + ambient nose/cheek sheen + subtle under-eye creases, early Expression slot with anti-clone fallback, face-ref legend decoupling expression/gaze/tilt/pose, 0.70 face_strength lock, and clean FLUX negation stripping (`9208f71d...` -> `74234a77...`).
// 9.3.24 (IMG-174, 2026-12-02, user «так давай роби але врахуй щоб міміка була не однаковою» / «персонажу більше 18 років»): cross-scene recentPhotoExpressions memory (up to 3 distinct prior expressions across new scenes, cleared on /clear), positive non-smile candid fallback eliminating negation blindness, eye-level adult camera framing, and grounded-hand guidance (`74234a77...` -> `7cf6fc93...`).
// 9.3.27 (2026-12-04, user «Це необхідно зробити» + «жива людина не може постійно бути на дивані і в одному одязі» + night time-of-day & selfie physics): restored observational photographer Language/Undress wording and PoseWords.inCameraWords rewrite (avoiding shower trigger refusals), relaxed tight chest-up default to full-body/3-4/candid framing variety, added unposed/tousled everyday realism, grounded two-arm placement, time-gap stale-scene reset, seasonal sunrise/sunset lighting guidance with user time-of-day override, and waist/stomach-up selfie physics (`7cf6fc93...` -> `3f5ccc72...` -> `ab1d3b3a...`).
// 9.4.0 (2026-12-06, user «усі!!! це критичні баги які порушують всю концепцію системи персонажів! ВИПРАВИ ВСЕ І ПОТІМ ПЕРЕВІР НЕЗАЛЕЖНИМ АГЕНТОМ!»): scoped winter sweater rule strictly outdoors with indoor everyday variety, stopped brief self-escalation on sweater removal («без светра») / underwear sets / lower-body framing, kept unlocated lingerie frames private and cafe customers in front of counters, fixed pre-dawn early morning light, and truncated `exchangeSinceLastPhoto` across 3+ hour gaps (`4846760f...` -> `1a4060bb...`).
// 9.5.0 (2026-12-06, user explicit authorization «я даю добро але зроби бекап цього файлу бо тут фото якісні. і контролюй щоб не зіпсувати якість.»): 9.4.0 files backed up, PhotoPromptAssembler Seedream/FLUX realism preserved while trimming filler/hanging words and widening scene caps (`place` 14, `around` 10, `posture` 24, `expression` 20), CHARACTER_SCENE_BRIEF updated with rear-view fitted everyday outfit guard + intent context + non-duplicate expression/shot guidance (`1a4060bb...` -> `5339abfa...`).
// 10.1.0 (2026-12-31, user explicit request for real candid smartphone photos, natural poses, skin, expressions, clothing and missing-arm QC): organic skin variation without gloss, casual off-center handheld optics, live expression in reference binding & subject clause, lived-in fabric folds at bends, 30+ grounded PoseEngine variants with functional hand anchors, living human naturalness brief line, indoor profile wardrobe priority, missing-arm & quality QC retry (`bb9d3520...` -> `33fe8a75...`).
private const val FROZEN_PHOTO_FINGERPRINT = "33fe8a7546e1272f533c07dc2d9eee140dd2bd8b747e7228e700f92f72f18bb8"
