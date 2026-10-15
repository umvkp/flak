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
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()

    /** The helper model's reading of each user line, as a live model gave it. */
    @Volatile private var decision: (String) -> JSONObject = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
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
                body.contains("CHARACTER_TURN_DECISION") -> plain(decision(body).toString())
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
        helpersOffline = false
        assertNull(runBlocking { engine.retryImage(failed.id) })
        val sent = imageBodies().single()
        assertTrue("the retried photo has the scene of the conversation: ${sent.getString("prompt")}", sent.getString("prompt").contains("bedroom"))
        assertTrue(bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("лежу в ліжку") })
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
        assertTrue(alone, alone.contains("are Ксюша's own; no one else is in the frame"))
        assertTrue(alone, alone.contains("the user takes this photo of Ксюша; the user is behind the camera, not in the frame"))
        // Another person the scene places there is in the photo, with what they do: no fixed rule on how many people.
        briefAnswer = """{"photo_type":"PORTRAIT","location":"home kitchen","activity":"hugging him from behind","clothing":"a t-shirt","others_in_frame":"the user, a young man in a grey t-shirt, frying eggs at the stove","taken_by":"SELF"}"""
        assertEquals("Completed", send(c, "Скинь фото, як ти мене обіймаєш на кухні").status)
        val together = imageBodies().last().getString("prompt")
        assertTrue(together, together.contains("also in the frame: the user, a young man in a grey t-shirt, frying eggs at the stove"))
        assertTrue("she took it herself: a selfie", together.contains("Capture: SELFIE"))
        // Her next lines know the photo the user sees.
        val shown = JSONObject(runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.meta).getJSONObject("visual")
        val note = dev.flak.ai.domain.context.photoShows(shown).orEmpty()
        assertTrue(note, note.contains("also in the frame: the user") && note.contains("taken by the Character herself"))
        assertTrue("the brief is asked who is in the photo and whose eyes it is from",
            bodies.any { it.second.contains("CHARACTER_SCENE_BRIEF") && it.second.contains("others_in_frame") && it.second.contains("never how this photo is taken") })
    }
}
