package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.domain.character.AdultMoment
import dev.flak.ai.domain.character.AdultWordsSection
import dev.flak.ai.domain.character.Relationship
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.ConversationScope
import dev.flak.ai.domain.visual.EnglishLook
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class Wave3PhotoNonFrozenFixesTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visual: VisualEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()
    private val media by lazy {
        File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media_w3c").apply { mkdirs() }
    }

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun jsonReply(content: String) = MockResponse().setBody(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString(),
    )

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        requests.clear()
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            requests += r.path.orEmpty() to body
            when {
                r.path.orEmpty().contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_TURN_DECISION") -> jsonReply(JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> jsonReply("""{"photo_type":"PORTRAIT","location":"her kitchen by the window","clothing":"undressed","composition":"medium shot by the sunny kitchen window","face_in_frame":true,"taken_by":"UNSEEN","person":"a young adult woman"}""")
                body.contains("RUNTIME_TRUTH_CHECK") -> jsonReply("""{"unsupported_spans":[]}""")
                body.contains("\"stream\":true") -> TestServer.sse(Fixtures.chunk("Гаразд."), Fixtures.finish(), "[DONE]")
                else -> jsonReply("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    @After
    fun tearDown() {
        TestServer.reset()
        EnglishLook.forget()
    }

    private fun seedCharacter(id: String): Pair<Character, Conversation> = runBlocking {
        val c = Character(id = id, name = "Character 2", instructions = "Character 2.", memoryMode = "OFF").also { characters.save(it) }
        characters.save(CharacterReference(id = "ref-$id", characterId = id, path = File(media, "ref-$id.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        val conv = Conversation.character(c).copy(modelOverride = "${provider.id}|${model.id}").also { dao.save(it) }
        c to conv
    }

    /**
     * FREE-01 (the user, 2026-11-20: «флак не має обмежувати нічого це вільний додаток якщо будуть обмеження то це лиш зі сторони
     * провайдера»): replaces CHR-30's conflict lock (O1) and O2's refusal regex. Offended, angry, just said «ні» — her plain «Скинь
     * фото» is a photo; the decision is told nothing of her mood or her refusal; the brief gets no «fully dressed … never undressed».
     */
    @Test
    fun o1_herMoodOrHerRefusalNeverStopsOrDressesAPhotoTheUserAsksFor() = runBlocking {
        val (ch, conv) = seedCharacter("o1-char")
        val now = System.currentTimeMillis()
        characters.save(
            CharacterState(
                characterId = ch.id,
                state = StateSnapshot(mood = "offended", irritation = 0.8, readChat = conv.id, readAt = now).toJson().toString(),
                relationship = Relationship(label = "beloved", tension = 0.6, tensionAt = now).toJson().toString(),
                lastInteractionAt = now,
            ),
        )
        val heated = JSONObject().put("speechMoment", AdultWordsSection.Moment.HEATED.name).toString()
        dao.save(Message(conversationId = conv.id, role = "user", text = "Зніми труси в роздягальні", created = now - 20_000L))
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Ні. Труси я тобі зніму тільки вдома! І взагалі я ображена.",
            status = GenerationState.Completed.name, meta = heated, created = now - 10_000L))
        val ask = Message(conversationId = conv.id, role = "user", text = "Скинь фото", created = now).also { dao.save(it) }
        val scope = ConversationScope.CharacterChat(conv, ch, null, null)
        val (routed, _) = visual.route(scope, ask, false, provider to model)
        assertEquals("a plain command for her photo is a photo, her mood and her «ні» notwithstanding",
            dev.flak.ai.domain.visual.ImageIntent.CHARACTER_PHOTO, routed.intent)
        requests.clear()
        // A request the word rules leave to the decision: it is told nothing that would keep it from a photo.
        val nag = Message(conversationId = conv.id, role = "user", text = "Ну покажи попку швиденько!", created = now + 10L).also { dao.save(it) }
        visual.route(scope, nag, false, provider to model)
        requests.map { it.second }.filter { it.contains("CHARACTER_TURN_DECISION") }.forEach { body ->
            listOf("explicitly refused to take or show that photo", "do NOT blindly", "never undressed or sexual while offended").forEach {
                assertFalse("the decision is told «$it»", body.contains(it))
            }
        }
    }

    @Test
    fun o3_praiseCommentAllowsSceneQualifiedPhotoRequestWhileBlockingBarePraise() {
        val ctx = RouterContext(ConversationType.CHARACTER, characterName = "Character 2", hasActiveImage = true, activeImageIsCharacter = true)
        assertEquals(ImageIntent.TEXT_RESPONSE, MultimodalIntentRouter.route("Красиве фото", ctx).intent)
        assertEquals(ImageIntent.TEXT_RESPONSE, MultimodalIntentRouter.route("Гарне фото!", ctx).intent)
        assertEquals(ImageIntent.TEXT_RESPONSE, MultimodalIntentRouter.route("Я бачив твоє гарне фото з відпустки", ctx).intent)

        val r1 = MultimodalIntentRouter.route("Гарне фото в парку", ctx)
        assertEquals("reason=${r1.reason}", ImageIntent.CHARACTER_PHOTO, r1.intent)
        val r2 = MultimodalIntentRouter.route("Nice photo at the beach", ctx)
        assertEquals("reason=${r2.reason}", ImageIntent.CHARACTER_PHOTO, r2.intent)
    }

    @Test
    fun o4_outfitOnlyUndressedRequestKeepsConversationLocationExchange() = runBlocking {
        val (_, conv) = seedCharacter("o4-char")
        dao.save(Message(conversationId = conv.id, role = "user", text = "Ти зараз готуєш млинці на нашій сонячній кухні?"))
        dao.save(Message(conversationId = conv.id, role = "assistant", text = "Так, стою тут на кухні біля вікна!", status = GenerationState.Completed.name))
        dao.save(Message(conversationId = conv.id, role = "user", text = "Покажи себе без одягу на фото"))
        requests.clear()
        withTimeout(20_000) {
            engine.generate(dao.conversation(conv.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        val briefBodies = requests.filter { it.second.contains("CHARACTER_SCENE_BRIEF") }.map { it.second }
        assertTrue("Expected brief call", briefBodies.isNotEmpty())
        assertTrue(
            "Conversation location exchange must not be dropped on outfit-only request: ${briefBodies.last()}",
            briefBodies.last().contains("кухн", ignoreCase = true),
        )
    }

    @Test
    fun o6_englishLookSupportsUpTo1200CharsAndPreservesBodyAndFeaturesFields() = runBlocking {
        EnglishLook.forget()
        val longBody = "athletic hourglass figure with detailed proportions ".repeat(11).trim()
        val saved = "hair: темно-каштанове; eyes: зелені; body: $longBody; features: маленька родимка біля ключиці"
        val fullTranslation = "hair: dark chestnut; eyes: green; body: $longBody; features: small mole near collarbone"
        assertTrue("Test fixture must exceed old 600 char truncation", fullTranslation.length in 601..1200)

        // Truncated translation dropping features/body must be rejected cleanly.
        assertNull(EnglishLook.of(saved) { "hair: dark chestnut; eyes: green" })

        val resolved = EnglishLook.of(saved) { fullTranslation }
        assertNotNull(resolved)
        assertEquals(fullTranslation.length, resolved!!.length)
        assertTrue(resolved.contains("features: small mole near collarbone"))
    }
}
