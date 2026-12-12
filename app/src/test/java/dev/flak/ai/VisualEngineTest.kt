package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.normalized
import dev.flak.ai.domain.visual.ImageReferentMissing
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.RoutedIntent
import dev.flak.ai.domain.visual.ShotRelation
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.domain.visual.VisualContext
import dev.flak.ai.domain.visual.VisualReferenceHistory
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ContextAssembler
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
 * Context-aware multimodal chat through the real engine and HTTP: automatic image intent,
 * character identity lock, per-chat scene continuity, contextual briefs, follow-ups and isolation.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class VisualEngineTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var referenceHistory: VisualReferenceHistory
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var conversationResolver: ConversationResolver
    @Inject lateinit var visualEngine: VisualEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile private var sceneBrief = JSONObject()
    @Volatile private var visualBrief = JSONObject()
    @Volatile private var continuationDecision: JSONObject? = null
    @Volatile private var worldDecision: JSONObject? = null
    @Volatile private var characterReply = "Добре."
    @Volatile private var runtimeClaim = false
    @Volatile private var failImages = false
    @Volatile private var uploadDecision = JSONObject().put("kind", "NONE")
    /** A scripted upload decision that reads its request; null answers [uploadDecision]. */
    @Volatile private var uploadDecider: ((String) -> JSONObject)? = null
    @Volatile private var referenceBrief = JSONObject()

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        AppLanguageSettings.set(ApplicationProvider.getApplicationContext(), AppLanguage.UKRAINIAN)
        TestServer.reset()
        continuationDecision = null
        worldDecision = null
        characterReply = "Добре."
        runtimeClaim = false
        failImages = false
        uploadDecision = JSONObject().put("kind", "NONE")
        uploadDecider = null
        referenceBrief = JSONObject()
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> if (failImages) MockResponse().setResponseCode(400).setBody("{\"error\":{\"message\":\"provider rejected request\"}}") else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).put("usage", JSONObject().put("cost", 0.04)).toString())
                body.contains("\"modalities\"") && body.contains("\"image\"") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("images", JSONArray().put(JSONObject().put("image_url", JSONObject().put("url", "data:image/png;base64,$b64"))))))).put("usage", JSONObject().put("cost", 0.04)).toString())
                body.contains("CHARACTER_TURN_DECISION") -> {
                    val default = Fixtures.characterDecision(body)
                    plain(Fixtures.withSubject(JSONObject((worldDecision ?: if (body.contains("Successful active Character photo: true")) continuationDecision ?: default else default).toString()), body).toString())
                }
                body.contains("CONVERSATIONAL_USER_PHOTO_REFERENCE_DECISION") -> plain((uploadDecider?.invoke(body) ?: uploadDecision).toString())
                body.contains("REFERENCE_BRIEF") -> plain(referenceBrief.toString())
                body.contains("RUNTIME_TRUTH_CHECK") -> plain(JSONObject().put("unsupported_runtime_claim", runtimeClaim).toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(sceneBrief.toString())
                body.contains("VISUAL_BRIEF") -> plain(visualBrief.toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                else -> TestServer.sse(Fixtures.chunk(characterReply), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            val dir = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() }
            characters.save(Character(id = "A", name = "Ann", memoryMode = "OFF"))
            characters.save(Character(id = "B", name = "Bea", memoryMode = "OFF"))
            characters.save(CharacterReference(id = "ra", characterId = "A", path = File(dir, "refA.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
            characters.save(CharacterReference(id = "rb", characterId = "B", path = File(dir, "refB.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        }
    }

    private fun chat(c: Conversation): Conversation = runBlocking { dao.save(c); c }

    private fun seed(c: Conversation, role: String, text: String) = runBlocking { dao.save(Message(conversationId = c.id, role = role, text = text, created = System.currentTimeMillis())); Thread.sleep(2) }

    /** Sends like the chat screen does and returns the assistant message of this turn. */
    private fun send(c: Conversation, text: String, force: Boolean = false, attachments: List<String> = emptyList()): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text, images = JSONArray(attachments).toString()))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = force))!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun meta(m: Message) = JSONObject(m.meta)

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }.map { it.second }

    private fun pendingPhotoOffer(c: Conversation, scene: String = "walking by the river") = runBlocking {
        val trigger = Message(conversationId = c.id, role = "user", text = "Як справи?")
        dao.save(trigger)
        // An offer stored by a build before the rows became its one record (MediaLedger, docs/CHARACTER_ENGINE.md § 4.1):
        // such data must never make a photo and is dropped at the next turn.
        visual.save(dev.flak.ai.data.VisualState(conversationId = c.id, pendingProposal = JSONObject().put("kind", "PHOTO_OFFER").put("afterUserMessageId", trigger.id)
            .put("photoType", "PORTRAIT").put("scene", scene).put("outfit", "blue jacket").put("location", "riverside").toString()))
        assertEquals("PHOTO_OFFER", JSONObject(visual.state(c.id)!!.pendingProposal).getString("kind"))
    }

    @Test
    fun characterToolHeldBySpontaneousPolicyStoresNoPendingOfferAndMakesNoImageCall() = runBlocking {
        val c = chat(Conversation.character(characters.character("A")!!))
        val user = Message(conversationId = c.id, role = "user", text = "Як справи?")
        dao.save(user)
        val answer = Message(conversationId = c.id, role = "assistant", status = "ToolCall")
        dao.save(answer)
        val before = imageBodies().size
        val outcome = visualEngine.execute(conversationResolver.resolve(c.id),
            RoutedIntent(ImageIntent.CHARACTER_PHOTO, 0.95, "character tool offer"), user, answer.id,
            provider to model, toolArgs = JSONObject().put("photo_type", "PORTRAIT")
                .put("scene_intent", "walking by the river").put("outfit", "blue jacket")
                .put("location", "riverside").put("purpose", "character offered a photo"), userAction = false)
        assertTrue(outcome.images.isEmpty())
        assertEquals(before, imageBodies().size)
        // The Character's own offer is never stored as a pending media intent.
        assertFalse(visual.state(c.id)?.pendingProposal.orEmpty().contains("PHOTO_OFFER"))
    }

    /** The Character's own offer never creates a pending media intent: a confirmation stays conversation. */
    @Test
    fun aCharacterPhotoOfferIsNeverExecutedByAConfirmation() {
        for (confirmation in listOf("Давай", "Так", "Скидай", "Ок", "Добре")) {
            val c = chat(Conversation.character(runBlocking { characters.character("A")!! }))
            pendingPhotoOffer(c)
            val before = imageBodies().size
            val answer = send(c, confirmation)
            assertEquals("$confirmation stays text", 0, JSONArray(answer.images).length())
            assertEquals("$confirmation makes no image request", before, imageBodies().size)
            assertFalse(runBlocking { visual.state(c.id)!!.pendingProposal }.contains("PHOTO_OFFER"))
        }
    }

    @Test
    fun aReplyToACharacterPhotoOfferIsNotAMediaRequestByItself() {
        val c = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        pendingPhotoOffer(c)
        val before = imageBodies().size
        val answer = send(c, "Давай, але в червоній куртці")
        assertEquals(0, JSONArray(answer.images).length())
        assertEquals(before, imageBodies().size)
        assertFalse(runBlocking { visual.state(c.id)!!.pendingProposal }.contains("PHOTO_OFFER"))
    }

    @Test
    fun pendingCharacterPhotoOfferRejectAndUnrelatedTurnExpireWithoutProviderCall() {
        for (reply in listOf("Не треба", "Як пройшов день?")) {
            val c = chat(Conversation.character(runBlocking { characters.character("A")!! }))
            pendingPhotoOffer(c)
            val before = imageBodies().size
            val answer = send(c, reply)
            assertEquals("$reply must stay text-only", 0, JSONArray(answer.images).length())
            assertEquals(before, imageBodies().size)
            assertEquals("{}", runBlocking { visual.state(c.id)!!.pendingProposal })
        }
    }

    @Test
    fun freshDirectPhotoRequestDoesNotInheritPendingCharacterOffer() {
        val c = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        pendingPhotoOffer(c, "walking by the river")
        val answer = send(c, "Зроби фото в горах")
        assertEquals(1, JSONArray(answer.images).length())
        val prompt = runBlocking { visual.snapshotFor(answer.id)!!.prompt }
        assertTrue(prompt, prompt.contains("горах") || prompt.contains("mountain"))
        assertFalse(prompt, prompt.contains("walking by the river"))
        assertEquals("{}", runBlocking { visual.state(c.id)!!.pendingProposal })
    }

    /** The same short reply with NO pending offer must never start image generation. */
    @Test
    fun shortConfirmationWithoutPendingOfferStaysTextOnly() {
        for (reply in listOf("Так", "Давай", "Скидай", "Ще раз")) {
            val c = chat(Conversation.character(runBlocking { characters.character("A")!! }))
            val before = imageBodies().size
            val answer = send(c, reply)
            assertEquals("$reply without a pending offer must stay text-only", 0, JSONArray(answer.images).length())
            assertEquals("$reply without a pending offer must not call the image provider", before, imageBodies().size)
            assertEquals("{}", runBlocking { visual.state(c.id)?.pendingProposal ?: "{}" })
        }
    }

    /** A failed attempt must not poison the next valid photo request: no TEXT_RESPONSE forcing,
     * no dropped generator, no reused request id, no leftover attempt state before HTTP. */
    @Test
    fun failedPhotoAttemptDoesNotPoisonTheNextValidPhotoRequest() = runBlocking {
        val c = chat(Conversation.character(characters.character("A")!!))
        failImages = true
        val failed = send(c, "Зроби фото біля річки")
        assertEquals("Failed", failed.status)
        val failedRequestId = JSONObject(failed.meta).getJSONObject("imageFailure").optString("imageRequestId")
        assertTrue("the failed attempt keeps its own request id", failedRequestId.isNotBlank())
        failImages = false
        val ok = send(c, "Зроби фото в горах")
        assertEquals("Completed", ok.status)
        assertEquals(1, JSONArray(ok.images).length())
        val prompt = visual.snapshotFor(ok.id)!!.prompt
        assertTrue(prompt, prompt.contains("горах") || prompt.contains("mountain"))
        val okRequestId = JSONObject(ok.meta).getJSONObject("visual").optString("imageRequestId")
        assertTrue("the next attempt must use a new request id", okRequestId.isNotBlank() && okRequestId != failedRequestId)
    }

    @Test
    fun textOnlyPrimaryUsesSeparateImageGeneratorWhileTextSelectionStaysPut() = runBlocking {
        prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.PRIMARY_MODEL.name)
        val chat = chat(Conversation.character(characters.character("A")!!))
        val generated = send(chat, "Зроби портрет")
        assertEquals("Completed", generated.status)
        assertEquals(1, JSONArray(generated.images).length())
        assertEquals(1, imageBodies().size)
        assertEquals("anthropic/claude-opus-5.5", dao.conversation(chat.id)?.modelOverride.orEmpty().ifBlank { model.id })
        assertEquals("Completed", send(chat, "Привіт").status)
    }

    @Test
    fun slowOptionalCharacterImageDecisionFallsBackToNormalTextTurn() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Зроби портрет").status)
        bodies.clear()
        val normalHandler = TestServer.handler
        val decisionStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        visualEngine.semanticDecisionTimeoutMs = 100
        TestServer.handler = { request ->
            if (request.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION")) {
                decisionStarted.set(true)
                plain("{\"action\":\"TEXT_RESPONSE\"}").setHeadersDelay(1, java.util.concurrent.TimeUnit.SECONDS)
            } else normalHandler(request)
        }
        try {
            val reply = send(chat, "Плечі навскіс, більше простору")
            assertEquals("Completed", reply.status)
            assertEquals("Добре.", reply.text)
            assertTrue(imageBodies().isEmpty())
            assertTrue(decisionStarted.get())
            assertFalse(JSONObject(reply.meta).has("contextFailureStage"))
        } finally {
            visualEngine.semanticDecisionTimeoutMs = 10_000
            TestServer.handler = normalHandler
        }
    }

    /**
     * Pixel 10, rc.12, 12:21 (Character 1): «Ще на службі(. Хочу відчути твої дотики(» hours after her last photo — the decision did not
     * answer, and the word rule «another photo continuing the character's scene» («ще») started Seedream alone. Without the
     * decision only a request that names the picture acts (degraded mode); everything else is words (IMG-26).
     */
    @Test
    fun withoutTheDecisionOnlyARequestThatNamesThePictureStartsAPhoto() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Зроби портрет").status)
        bodies.clear()
        val normalHandler = TestServer.handler
        visualEngine.semanticDecisionTimeoutMs = 100
        TestServer.handler = { request ->
            if (request.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION"))
                plain("{\"action\":\"GENERATE_NEW\",\"depicts\":\"CHARACTER\"}").setHeadersDelay(1, java.util.concurrent.TimeUnit.SECONDS)
            else normalHandler(request)
        }
        try {
            val talk = send(chat, "Ще на службі(. Хочу відчути твої дотики(")
            assertEquals("Completed", talk.status)
            assertTrue("a feeling with «ще» is no photo request: " + JSONObject(talk.meta).optJSONObject("route"), imageBodies().isEmpty())
            val asked = send(chat, "Скинь фото")
            assertEquals("Completed", asked.status)
            assertEquals("a request that names the photo still acts without the decision", 1, imageBodies().size)
            // With the decision answering «talk», «твої» in a feeling never stands against it as «her as the picture».
            visualEngine.semanticDecisionTimeoutMs = 10_000
            TestServer.handler = { request ->
                if (request.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION")) plain("{\"action\":\"TEXT_RESPONSE\",\"depicts\":\"NONE\"}")
                else normalHandler(request)
            }
            assertEquals("Completed", send(chat, "Ще на службі(. Хочу відчути твої дотики(").status)
            assertEquals("the decision's «talk» stands", 1, imageBodies().size)
        } finally {
            visualEngine.semanticDecisionTimeoutMs = 10_000
            TestServer.handler = normalHandler
        }
    }

    /**
     * 2026-10-18 12:01:50, Character 2: the decision hung for its whole 10 s, «Пізду покажи» became words and the model answered «не
     * покажу» (171 decisions that day: 1.4 s median, 5.4 s max). A decision that does not answer in time is asked once more.
     */
    @Test
    fun aDecisionThatHangsIsAskedOnceMore() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Зроби портрет").status)
        bodies.clear()
        val normalHandler = TestServer.handler
        val asked = java.util.concurrent.atomic.AtomicInteger(0)
        visualEngine.semanticDecisionTimeoutMs = 300
        TestServer.handler = { request ->
            if (request.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION")) {
                val answer = plain("{\"action\":\"GENERATE_NEW\",\"depicts\":\"CHARACTER\",\"user_quote\":\"Покажи попу\"}")
                if (asked.incrementAndGet() == 1) answer.setHeadersDelay(2, java.util.concurrent.TimeUnit.SECONDS) else answer
            } else normalHandler(request)
        }
        try {
            val reply = send(chat, "Покажи попу")
            assertEquals("Completed", reply.status)
            assertEquals("asked twice", 2, asked.get())
            assertEquals("the second answer made the photo: " + JSONObject(reply.meta).optJSONObject("route"), 1, imageBodies().size)
        } finally {
            visualEngine.semanticDecisionTimeoutMs = 10_000
            TestServer.handler = normalHandler
        }
    }

    /**
     * ROUTE-31 (Pixel 10, 8.6.2, 2026-11-13 05:54, backup 05:58): «зай фото скинь будь ласка» after five quiet minutes — the decision
     * had no answer within 0.1 s (no Usage row, a fresh DNS lookup for the reply right after: its connection was gone), so the turn was
     * words and she answered «дай мені вмитися»; it took two more lines to get the photo. A decision that gets no answer at all is asked
     * once more, as one that hangs is; an answer that is no JSON still is not.
     */
    @Test
    fun aDecisionWhoseConnectionDropsIsAskedOnceMore() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Зроби портрет").status)
        bodies.clear()
        val normalHandler = TestServer.handler
        val asked = java.util.concurrent.atomic.AtomicInteger(0)
        TestServer.handler = { request ->
            if (request.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION")) {
                if (asked.incrementAndGet() == 1) MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AT_START)
                else plain("{\"action\":\"GENERATE_NEW\",\"depicts\":\"CHARACTER\",\"user_quote\":\"фото скинь\"}")
            } else normalHandler(request)
        }
        try {
            val reply = send(chat, "зай фото скинь будь ласка")
            assertEquals("Completed", reply.status)
            assertEquals("asked twice", 2, asked.get())
            assertEquals("the second answer made the photo: " + JSONObject(reply.meta).optJSONObject("route"), 1, imageBodies().size)
        } finally {
            TestServer.handler = normalHandler
        }
    }

    /** ROUTE-31's neighbour: an answer that is no JSON is the model's, and is not asked again. */
    @Test
    fun aDecisionThatAnswersWithoutJsonIsNotAskedAgain() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Зроби портрет").status)
        bodies.clear()
        val normalHandler = TestServer.handler
        val asked = java.util.concurrent.atomic.AtomicInteger(0)
        TestServer.handler = { request ->
            if (request.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION")) { asked.incrementAndGet(); plain("не знаю") }
            else normalHandler(request)
        }
        try {
            assertEquals("Completed", send(chat, "зай фото скинь будь ласка").status)
            assertEquals(1, asked.get())
        } finally {
            TestServer.handler = normalHandler
        }
    }

    @Test
    fun ordinaryCharacterTextSkipsPaidImageIntentDecision() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        val reply = send(chat, "Привіт, як минув день?")
        assertEquals("Completed", reply.status)
        assertEquals("Добре.", reply.text)
        assertTrue("ordinary prose needs only the actual reply call", bodies.none { it.second.contains("CHARACTER_TURN_DECISION") })
    }

    @Test
    fun disabledImageModeKeepsTextButNeverCallsAnImageProvider() = runBlocking {
        prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.NONE.name)
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Привіт").status)
        val unavailable = send(chat, "Зроби портрет")
        assertEquals("Completed", unavailable.status)
        assertFalse(unavailable.text.contains("вимкнено"))
        assertFalse(JSONObject(unavailable.meta).has("imageFailure"))
        assertTrue(imageBodies().isEmpty())
    }

    @Test
    fun photoModuleOffBlocksBeforeSemanticAndImageProviderCalls() = runBlocking {
        prefs.set(MediaModule.PHOTO.key, "false")
        try {
            val chat = chat(Conversation.character(characters.character("A")!!))
            val result = send(chat, "Зроби портрет")
            assertEquals("Completed", result.status)
            assertEquals("the Character answers in role, never with a module message", "Добре.", result.text)
            assertTrue(imageBodies().isEmpty())
            assertTrue("disabled photo must not buy semantic routing", bodies.none { it.second.contains("CHARACTER_TURN_DECISION") })
        } finally { prefs.set(MediaModule.PHOTO.key, "true") }
    }

    /**
     * The main chat's model is told how to lay out a longer reply (the user, 2026-10-30: «навалено все в кучу»); a character is not:
     * a person writes there.
     */
    @Test
    fun theMainChatIsToldTheLayoutACharacterIsNot() = runBlocking {
        send(chat(Conversation()), "Поясни, як працює DNS")
        assertTrue("the main chat's request carries the layout", bodies.any { it.second.contains(dev.flak.ai.domain.context.REPLY_LAYOUT.take(60)) })
        bodies.clear()
        send(chat(Conversation.character(characters.character("A")!!)), "Привіт")
        assertTrue("a character's request has no layout line", bodies.isNotEmpty() && bodies.none { it.second.contains(dev.flak.ai.domain.context.REPLY_LAYOUT.take(60)) })
    }

    /**
     * PHOTO-OFF-01 (the user, 2026-10-27: «якщо фото модуль вимкнено то модель чи персонаж не має показувати помилку якщо по контексту
     * є запит на фото»): in the main chat, too, the model answers in words, told that images are off; no FlaK notice in its place,
     * no image request that fails.
     */
    @Test
    fun photoModuleOffInTheMainChatIsAnsweredInWords() = runBlocking {
        prefs.set(MediaModule.PHOTO.key, "false")
        try {
            val chat = chat(Conversation())
            val result = send(chat, "Намалюй кота")
            assertEquals(result.diagnostics, "Completed", result.status)
            assertEquals("the model's own words", "Добре.", result.text)
            assertFalse(JSONObject(result.meta).has("imageFailure"))
            assertTrue(imageBodies().isEmpty())
            assertTrue("the model is told images are off", bodies.any { it.second.contains(dev.flak.ai.domain.context.IMAGES_OFF_LINE) })
        } finally { prefs.set(MediaModule.PHOTO.key, "true") }
    }

    @Test
    fun unsupportedCharacterRuntimeClaimAfterPhotoIsNeverShownOrCarriedForward() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Зроби портрет").status)
        continuationDecision = JSONObject().put("action", "TEXT_RESPONSE")
        characterReply = "Фото зараз не проходить, скільки б я не пробувала."
        runtimeClaim = true
        val blocked = send(chat, "Гарний кадр")
        // The unsupported claim is cut; with nothing left FlaK writes no line for the character
        // (docs/CONTENT_POLICY.md): the turn ends as a technical state outside the bubble.
        assertEquals("Failed", blocked.status)
        assertFalse("no FlaK status line in the Character's mouth", blocked.text.contains("не підтверджено"))
        assertFalse("no FlaK fallback in the Character's mouth", blocked.text.contains("Я тут"))
        assertTrue(blocked.diagnostics, blocked.diagnostics.contains("технічний стан FlaK"))
        assertFalse(blocked.text.contains("скільки б"))
        assertFalse(assembler.assemble(chat.id, ContextAssembler.Options(model = model.id)).turns.toString().contains("скільки б"))
        characterReply = "Дякую."
        runtimeClaim = false
        val next = send(chat, "Що думаєш?")
        assertEquals("Completed", next.status)
        assertEquals("Дякую.", next.text)
    }

    /** Refactor stage 3.1 (RFC 5.4.2): a truth check that does not answer in time no longer holds her reply for up to 45 s. */
    @Test
    fun aLateTruthCheckLetsTheReplyStandInsteadOfHoldingIt() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        assertEquals("Completed", send(chat, "Зроби портрет").status)
        continuationDecision = JSONObject().put("action", "TEXT_RESPONSE")
        characterReply = "Фото зараз не проходить, скільки б я не пробувала."
        runtimeClaim = true
        visualEngine.truthCheckTimeoutMs = 200
        val normal = TestServer.handler
        val checked = java.util.concurrent.atomic.AtomicBoolean(false)
        TestServer.handler = { request ->
            if (request.body.clone().readUtf8().contains("RUNTIME_TRUTH_CHECK")) {
                checked.set(true)
                plain(JSONObject().put("unsupported_runtime_claim", true).toString()).setHeadersDelay(5, java.util.concurrent.TimeUnit.SECONDS)
            } else normal(request)
        }
        try {
            val started = System.currentTimeMillis()
            val reply = send(chat, "Гарний кадр")
            assertTrue("the check was asked", checked.get())
            assertEquals("Completed", reply.status)
            assertEquals(characterReply, reply.text)
            assertTrue("the late check did not hold the reply", System.currentTimeMillis() - started < 4_000)
        } finally {
            TestServer.handler = normal
            visualEngine.truthCheckTimeoutMs = 8_000
        }
    }

    @Test
    fun primaryMultimodalCharacterImagesUseTheActualSelectedChatProviderModelAfterSwitch() = runBlocking {
        fun raw(id: String) = JSONObject().put("id", id).put("_api", "chat")
            .put("architecture", JSONObject().put("input_modalities", JSONArray(listOf("text", "image"))).put("output_modalities", JSONArray(listOf("text", "image"))))
            .put("supported_parameters", JSONObject().put("input_references", JSONObject().put("type", "range").put("min", 0).put("max", 4)))
        dao.saveModels(listOf(
            ModelEntity(provider.id, "multimodal-a", "Multimodal A", raw("multimodal-a").toString(), true),
            ModelEntity(provider.id, "multimodal-b", "Multimodal B", raw("multimodal-b").toString(), true),
        ))
        prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.PRIMARY_MODEL.name)
        prefs.set("imageModel", "or|openai/gpt-image-2.5-flare") // inactive separate selection
        val chat = chat(Conversation.character(characters.character("A")!!))
        model = dao.catalog(provider.id).first { it.id == "multimodal-a" }
        val first = send(chat, "Зроби портрет")
        assertEquals("${first.diagnostics} ${first.meta}", "Completed", first.status)
        assertEquals(1, JSONArray(first.images).length())
        assertEquals("multimodal-a", JSONObject(bodies.last { it.second.contains("\"modalities\"") }.second).getString("model"))
        assertTrue(imageBodies().isEmpty())
        dao.modelOverride(chat.id, "or|multimodal-b")
        model = dao.catalog(provider.id).first { it.id == "multimodal-b" }
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("shot_relation", "ANOTHER_FRAME")
        val second = send(chat, "Інший момент")
        assertEquals("Completed", second.status)
        assertEquals(1, JSONArray(second.images).length())
        assertEquals("multimodal-b", JSONObject(bodies.last { it.second.contains("\"modalities\"") }.second).getString("model"))
        assertTrue(imageBodies().isEmpty())
    }

    @Test
    fun explicitUserWorldSupersedesStaleLocationAcrossTextImageAndModelSwitch() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        worldDecision = JSONObject().put("action", "TEXT_RESPONSE").put("world_update", JSONObject().put("subject", "USER").put("location", "outside apartment").put("source_quote", "Я біля дверей"))
        send(chat, "Я біля дверей")
        worldDecision = JSONObject().put("action", "TEXT_RESPONSE").put("world_update", JSONObject().put("subject", "USER").put("location", "inside apartment").put("source_quote", "Я в хаті вже"))
        send(chat, "Я в хаті вже")
        val world = CharacterWorld.parse(visual.state(chat.id)?.world)
        assertEquals("inside apartment", world.userLocation)
        assertFalse(world.toJson().contains("outside apartment"))
        dao.modelOverride(chat.id, "or|anthropic/claude-opus-5.5")
        val assembled = assembler.assemble(chat.id, ContextAssembler.Options(model = model.id, vision = false))
        // The text model reads the user's own lines, newest last; the decision's reading of them is not sent again while
        // they are in the history (semantic audit, 2026-10-12). The image path keeps the newest place (below).
        assertFalse(assembled.system.contains("outside apartment"))
        assertFalse(assembled.system.contains("inside apartment"))
        assertTrue(assembled.turns.last { it.role == "user" && it.text.startsWith("Я") }.text.contains("Я в хаті вже"))
        worldDecision = null
        sceneBrief = JSONObject().put("location", "apartment").put("activity", "casual moment")
        send(chat, "зроби фото")
        val sceneRequest = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue(sceneRequest.contains("inside apartment"))
        assertFalse(sceneRequest.contains("outside apartment"))
    }

    @Test
    fun oneUserActionMakesOnlyOnePaidImageRequestEvenForSeveralVariants() {
        val c = chat(Conversation())
        send(c, "зроби три варіанти логотипу")
        assertEquals(1, imageBodies().size)
    }

    @Test
    fun globalInheritanceAndChatOverrideReachTheActualImagePrompt() = runBlocking {
        val inherited = chat(Conversation(chatConfig = ChatConfig(adaptation = "INHERIT_GLOBAL").toJson()))
        prefs.set("promptAdaptation", "SAFE")
        val safe = send(inherited, "зроби фото дорослої жінки на кухні, сексуально", force = true)
        assertEquals("SAFE", meta(safe).getJSONObject("visual").getJSONObject("adaptation").getString("mode"))
        assertTrue(imageBodies().last().contains("сексуально"))

        prefs.set("promptAdaptation", "OFF")
        val off = send(inherited, "зроби фото дорослої жінки на кухні, сексуально", force = true)
        assertEquals("OFF", meta(off).getJSONObject("visual").getJSONObject("adaptation").getString("mode"))
        assertTrue(imageBodies().last().contains("сексуально"))

        val character = chat(Conversation.character(characters.character("A")!!).copy(chatConfig = ChatConfig(adaptation = "ENHANCED").toJson()))
        val enhanced = send(character, "зроби сексуальне селфі дорослої жінки на кухні", force = true)
        assertEquals("ENHANCED", meta(enhanced).getJSONObject("visual").getJSONObject("adaptation").getString("mode"))
        assertTrue(imageBodies().last().contains("сексуальне"))
        assertEquals("ENHANCED", dao.conversation(character.id)!!.config.adaptation)
    }

    private fun historyImage(c: Conversation, label: String, index: Int, status: String = "Completed"): String = runBlocking {
        val file = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/${c.id}-$index.png").apply {
            parentFile?.mkdirs(); writeBytes(png())
        }
        val image = GeneratedImage(path = file.absolutePath, prompt = label, model = model.id, metadata = "{}", created = index.toLong())
        dao.save(image)
        val ask = Message(conversationId = c.id, role = "user", text = label, created = index.toLong() * 10)
        val answer = Message(conversationId = c.id, role = "assistant", images = JSONArray().put("image/png|${file.absolutePath}").toString(), status = status, created = index.toLong() * 10 + 1,
            meta = JSONObject().put("visual", JSONObject().put("characterId", c.characterId ?: "")).toString())
        dao.save(ask); dao.save(answer)
        visual.save(VisualSnapshot(conversationId = c.id, messageId = answer.id, requestMessageId = ask.id, intent = "GENERATE_IMAGE", characterId = c.characterId,
            subject = label, context = JSONObject().put("subject", label).toString(), images = JSONArray().put(image.id).toString(), created = index.toLong()))
        "image/png|${file.absolutePath}"
    }

    @Test
    fun selectingOlderImageSwitchesItsSnapshotAndSceneWithoutCrossChatPaths() = runBlocking {
        val c = chat(Conversation.character(characters.character("A")!!))
        val first = historyImage(c, "garden in daylight", 1)
        val second = historyImage(c, "bedroom at night", 2)
        val snapshots = visual.allSnapshots(c.id)
        visual.save(VisualState(conversationId = c.id, characterId = "A", activeImage = second,
            activeSnapshotId = snapshots.last().id, scene = snapshots.last().context))
        repeat(45) { n -> dao.save(Message(conversationId = c.id, role = "user", text = "later turn $n")) }

        visualEngine.selectReferent(c.id, first)
        val selected = visual.state(c.id)!!
        assertEquals(first, selected.activeImage)
        assertEquals(snapshots.first().id, selected.activeSnapshotId)
        assertEquals(snapshots.first().context, selected.scene)
        assertTrue(selected.activeImageId.isNotBlank())
        assertThrows(ImageReferentMissing::class.java) {
            runBlocking { visualEngine.selectReferent(c.id, "image/png|/other-chat/photo.png") }
        }
        Unit
    }

    @Test
    fun staleActiveSnapshotBeforeContextResetCannotReenterVisualHistory() { runBlocking {
        val c = chat(Conversation())
        val image = historyImage(c, "old garden", 1)
        val delivered = dao.latestDeliveredImage(c.id)!!
        val snapshot = visual.snapshotFor(delivered.id)!!
        visual.save(dev.flak.ai.data.VisualState(conversationId = c.id, activeImage = image, activeSnapshotId = snapshot.id))
        dao.save(Message(conversationId = c.id, role = Message.CONTEXT_RESET, text = "Контекст очищено"))
        assertNull(referenceHistory.resolve(c, "").primary)
        assertThrows(ImageReferentMissing::class.java) { runBlocking { referenceHistory.resolve(c, "останнє фото") } }
    } }

    @Test
    fun successfulImageHistorySupportsOlderSemanticAndMultipleSourcesWithoutScopeLeakage() { runBlocking {
        val ordinary = chat(Conversation())
        val labels = listOf("kitchen photo blue dress", "selfie from bed", "portrait in robe with phone", "beach sunset", "latest selfie outdoors")
        val images = labels.mapIndexed { i, label -> historyImage(ordinary, label, i + 1) }
        historyImage(ordinary, "failed studio photo", 6, "Failed")
        val state = VisualState(conversationId = ordinary.id, activeImage = images.last())
        visual.save(state)
        suspend fun selected(text: String) = referenceHistory.resolve(ordinary, text)
        assertEquals(images[3], selected("передостаннє").primary?.image)
        assertEquals(images[2], selected("два фото тому").primary?.image)
        assertEquals(images[1], selected("фото 2").primary?.image)
        assertEquals(images[2], selected("фото 3").primary?.image)
        assertEquals(images[4], selected("фото 5").primary?.image)
        assertEquals(images[0], selected("the kitchen photo").primary?.image)
        assertEquals(images[1], selected("selfie from bed").primary?.image)
        assertEquals(images[4], selected("останнє селфі").primary?.image)
        assertEquals(images[4], selected("це саме фото, зміни тільки ракурс").primary?.image)
        assertEquals("DEICTIC_DELIVERED", selected("це саме фото, зміни тільки ракурс").source)
        assertEquals(images[4], selected("this same photo, change only the angle").primary?.image)
        assertEquals("DEICTIC_DELIVERED", selected("this same photo, change only the angle").source)
        // Device fail (RC9): "це саме фото але погляд в камеру" — the trailing qualifier "в камеру"
        // diverted an intensified deictic into semantic token matching that could never match and
        // hard-failed the turn. An intensified or contrast-followed demonstrative is a pointer at
        // the delivered artifact; the remainder is the requested change.
        assertEquals(images[4], selected("зроби це саме фото але погляд в камеру").primary?.image)
        assertEquals("DEICTIC_DELIVERED", selected("зроби це саме фото але погляд в камеру").source)
        assertEquals(images[4], selected("this exact photo but looking at the camera").primary?.image)
        // A plain qualifier without intensifier/conjunction still searches history…
        assertEquals(images[3], selected("this photo at the beach").primary?.image)
        // …and still fails explicitly when nothing matches.
        assertThrows(ImageReferentMissing::class.java) { runBlocking { selected("це фото в студії") } }
        assertEquals(images[2], selected("візьми фото 3 як базу, фон з фото 5").primary?.image)
        assertEquals(images[4], selected("візьми фото 3 як базу, фон з фото 5").sources.single().candidate.image)
        assertEquals(5, selected("останнє фото").history.size)
        assertThrows(ImageReferentMissing::class.java) { runBlocking { selected("фото 6") } }
        val other = chat(Conversation())
        historyImage(other, "secret kitchen photo", 1)
        assertThrows(ImageReferentMissing::class.java) { runBlocking { referenceHistory.resolve(other, "фото 2") } }
        val charA = chat(Conversation.character(characters.character("A")!!))
        val charB = chat(Conversation.character(characters.character("B")!!))
        val aFirst = historyImage(charA, "selfie from bed", 1)
        val aSecond = historyImage(charA, "portrait in robe", 2)
        historyImage(charB, "secret kitchen photo", 1)
        assertEquals(aFirst, referenceHistory.resolve(charA, "перше селфі", characterOnly = true).primary?.image)
        assertEquals(aSecond, referenceHistory.resolve(charA, "фото 2", characterOnly = true).primary?.image)
        assertThrows(ImageReferentMissing::class.java) { runBlocking { referenceHistory.resolve(charA, "the kitchen photo", characterOnly = true) } }
        assertThrows(ImageReferentMissing::class.java) { runBlocking { referenceHistory.resolve(charB, "фото 2", characterOnly = true) } }
    } }

    @Test
    fun attachedPhotoBeingEditedIsThePrimaryBaseEvenWithEarlierDeliveredHistory() {
        val c = chat(Conversation())
        historyImage(c, "older delivered room", 1)
        val attached = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "attached-base.png").apply { writeBytes(png()) }
        val result = send(c, "зміни тільки фон цього фото на синій", attachments = listOf("image/png|${attached.absolutePath}"))
        assertEquals(meta(result).optJSONObject("imageFailure")?.toString().orEmpty(), "Completed", result.status)
        val snapshot = runBlocking { visual.snapshotFor(result.id)!! }
        assertEquals("PRIMARY_BASE", JSONArray(snapshot.references).getString(0))
        val trace = meta(result).getJSONObject("visual").getJSONObject("trace")
        assertEquals("USER_ATTACHMENT", trace.getString("referentResolutionSource"))
        assertEquals(1, trace.getInt("providerReferenceCount"))
        assertEquals(1, imageBodies().size)
    }

    @Test
    fun priorUserUploadBecomesNativeIdentityReferenceForContextualNewScene() = runBlocking {
        val c = chat(Conversation())
        val photo = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "partner-source.png").apply { writeBytes(png()) }
        val source = "image/png|${photo.absolutePath}"
        val discussion = send(c, "Це моя кохана. Що бачиш на фото?", attachments = listOf(source))
        assertEquals("Completed", discussion.status)
        assertTrue(imageBodies().isEmpty())
        uploadDecision = JSONObject().put("kind", "IDENTITY").put("index", 1)
        val generated = send(c, "Зобрази її на узбережжі на світанку", force = true)
        assertEquals("Completed", generated.status)
        val snapshot = visual.snapshotFor(generated.id)!!
        assertEquals("USER_REFERENCE", JSONArray(snapshot.references).getString(0))
        assertTrue(snapshot.prompt.contains("identity only"))
        val trace = meta(generated).getJSONObject("visual").getJSONObject("trace")
        assertEquals("CONVERSATIONAL_IDENTITY", trace.getString("referentResolutionSource"))
        assertEquals(1, trace.getInt("providerReferenceCount"))
        assertEquals(1, imageBodies().size)
        assertTrue(imageBodies().single().contains("name=\"image\"; filename=\"reference-0.png\""))
        assertFalse(snapshot.prompt.contains("Що бачиш на фото"))
    }

    @Test
    fun priorUserUploadCannotLeakAcrossChatsOrContextReset() = runBlocking {
        val first = chat(Conversation())
        val second = chat(Conversation())
        val photo = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "chat-only.png").apply { writeBytes(png()) }
        send(first, "Це людина, яку я знаю", attachments = listOf("image/png|${photo.absolutePath}"))
        uploadDecision = JSONObject().put("kind", "IDENTITY").put("index", 1)
        val independent = send(second, "Зобрази людину на причалі", force = true)
        assertEquals("Completed", independent.status)
        assertFalse(imageBodies().last().contains("input_references"))
        dao.save(Message(conversationId = first.id, role = Message.CONTEXT_RESET, text = "Контекст очищено"))
        val afterReset = send(first, "Зобрази людину на причалі", force = true)
        assertEquals("Completed", afterReset.status)
        assertFalse(imageBodies().last().contains("input_references"))
    }

    @Test
    fun previouslyUploadedPhotoCanBeChosenAsEditBaseWithoutBecomingCharacterCanon() = runBlocking {
        val c = chat(Conversation())
        val photo = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "edit-original.png").apply { writeBytes(png()) }
        send(c, "Ось знімок", attachments = listOf("image/png|${photo.absolutePath}"))
        uploadDecision = JSONObject().put("kind", "EDIT_BASE").put("index", 1)
        val edited = send(c, "Зроби нову версію цього знімка без віньєтки", force = true)
        assertEquals("Completed", edited.status)
        val snapshot = visual.snapshotFor(edited.id) ?: error("Image result missing: ${edited.text}; ${edited.meta}")
        assertEquals("PRIMARY_BASE", JSONArray(snapshot.references).getString(0))
        assertTrue(snapshot.prompt.contains("exact photo to edit"))
        assertEquals("CONVERSATIONAL_EDIT_BASE", meta(edited).getJSONObject("visual").getJSONObject("trace").getString("referentResolutionSource"))
        assertTrue(imageBodies().last().contains("name=\"image\"; filename=\"reference-0.png\""))
    }

    /**
     * EDIT-01 (backup 2026-10-26, main chat 20:10–20:13): an upload, then a picture generated from it, then «Зроби фото
     * чітким» — the helper chose the upload as the edit base and the user got their own photo back («Навіщо ти повторив моє
     * фото. Я хотів шоб ти останнє змінив»). The edit is of the newest delivered picture unless the words name the upload.
     */
    @Test
    fun anEditAfterAGeneratedPictureChangesThatPictureNotAnOlderUpload() = runBlocking {
        val c = chat(Conversation())
        val photo = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "edit-upload.png").apply { writeBytes(png()) }
        send(c, "Згенеруй її стоячи в кімнаті прямо.", attachments = listOf("image/png|${photo.absolutePath}"))
        val generated = send(c, "Вона має стояти прямо.", force = true)
        assertEquals("Completed", generated.status)
        assertTrue(JSONArray(generated.images).length() > 0)
        uploadDecision = JSONObject().put("kind", "EDIT_BASE").put("index", 1)
        val sharper = send(c, "Зроби фото чітким")
        assertEquals("Completed", sharper.status)
        assertNotEquals("CONVERSATIONAL_EDIT_BASE", meta(sharper).getJSONObject("visual").getJSONObject("trace").getString("referentResolutionSource"))
        // Words that name the upload keep it the base.
        val own = send(c, "Зроби моє фото чітким")
        assertEquals("CONVERSATIONAL_EDIT_BASE", meta(own).getJSONObject("visual").getJSONObject("trace").getString("referentResolutionSource"))
    }

    /** The main chat's photo with the model's own description, as `executeToolImage` routes `generate_image`. */
    private fun toolPhoto(c: Conversation, user: Message, args: JSONObject) = runBlocking {
        val answer = Message(conversationId = c.id, role = "assistant", status = "ToolCall")
        dao.save(answer)
        visualEngine.execute(conversationResolver.resolve(c.id), RoutedIntent(ImageIntent.GENERATE_IMAGE, 1.0, "model called generate_image"),
            user, answer.id, provider to model, toolArgs = args, userAction = false)
    }

    private fun upload(c: Conversation, text: String, name: String): String {
        val photo = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, name).apply { writeBytes(png()) }
        seed(c, "user", "")
        runBlocking { dao.save(dao.history(c.id).last().copy(text = text, images = JSONArray(listOf("image/png|${photo.absolutePath}")).toString())) }
        return photo.absolutePath
    }

    /**
     * IMG-76 (backup 2026-10-26, main chat 20:19): two uploads, the user's long request to turn «the attached photo» into four
     * profile pictures, the assistant's question, «Так». The model made four `generate_image` calls, each describing «the
     * exact same young woman from the attached source photo». FlaK asked whether the turn meant an upload four times, showing
     * the helper only «Так»: two pictures went without her photo, one with it, the fourth failed «Уточніть зображення». One
     * turn has one answer, and the helper reads the description being drawn and the message «Так» agrees to.
     */
    @Test
    fun everyPictureOfOneTurnUsesTheSameUploadChosenFromWhatIsDrawn() {
        val c = chat(Conversation())
        upload(c, "Згенеруй її стоячи в кімнаті прямо.", "first-upload.png")
        val latest = upload(c, "", "latest-upload.png")
        seed(c, "user", "Transform the attached casual photo into a standout profile picture covering ALL FOUR vibes: warm candid, adventurous outdoor, city evening, cozy indoors.")
        seed(c, "assistant", "Запускаю всі чотири віби?")
        seed(c, "user", "Так")
        val user = runBlocking { dao.history(c.id).last() }
        var bare = 0
        uploadDecider = { body ->
            if (body.contains("the exact same young woman from the attached source photo") && body.contains("ALL FOUR vibes"))
                JSONObject().put("kind", "IDENTITY").put("index", 2)
            else JSONObject().put("kind", if (bare++ % 2 == 0) "NONE" else "AMBIGUOUS")
        }
        val subject = "the exact same young woman from the attached source photo: long dark-brown wavy hair of the same length, texture and parting, brown eyes, " +
            "identical face geometry, nose, lips, jawline, skin tone with her real freckles and moles, same apparent age; standing upright, wearing the same white lace-trimmed camisole"
        val scenes = listOf("warm candid: a small neighbourhood cafe by a big window", "adventurous outdoor: a grassy coastal overlook",
            "city evening: an outdoor terrace at blue hour", "cozy indoors: a snug lived-in room at home")
        val before = imageBodies().size
        val outcomes = scenes.map { scene ->
            toolPhoto(c, user, JSONObject().put("intent", "new").put("subject", subject).put("scene", scene)
                .put("style", "photorealistic candid snapshot taken by a friend on a phone, portrait orientation, natural light only"))
        }
        assertTrue(outcomes.all { it.images.isNotEmpty() })
        assertEquals(4, imageBodies().size - before)
        val decisions = bodies.filter { it.second.contains("CONVERSATIONAL_USER_PHOTO_REFERENCE_DECISION") }
        assertEquals("one decision for the turn", 1, decisions.size)
        val snapshots = runBlocking { visual.allSnapshots(c.id) }.takeLast(4)
        snapshots.forEachIndexed { i, snapshot ->
            assertEquals("USER_REFERENCE", JSONArray(snapshot.references).getString(0))
            // The model's description reaches the generator whole, not the user's «Так».
            assertTrue(snapshot.prompt, snapshot.prompt.contains(subject))
            assertTrue(snapshot.prompt, snapshot.prompt.contains(scenes[i]))
            assertFalse(snapshot.prompt, snapshot.prompt.startsWith("Так"))
            assertTrue(snapshot.prompt.contains("identity only"))
        }
        assertTrue(imageBodies().takeLast(4).all { it.contains("filename=\"reference-0.png\"") })
        assertTrue(latest.isNotBlank())
    }

    /**
     * IMG-77 (backup 2026-10-26, main chat 20:11): «Setting: a room» and «Do not show: a room» in one prompt. The lock took
     * this request's own description for the chat's old scene and named it as replaced by the attached photo's bedroom.
     */
    @Test
    fun aPromptNeverForbidsWhatItAsksToShow() {
        val c = chat(Conversation())
        val photo = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "room-source.png").apply { writeBytes(png()) }
        dao.let { runBlocking { it.save(Message(conversationId = c.id, role = "user", text = "Згенеруй її стоячи в кімнаті прямо.", images = JSONArray(listOf("image/png|${photo.absolutePath}")).toString())) } }
        val user = runBlocking { dao.history(c.id).last() }
        referenceBrief = JSONObject().put("subject", "a young woman").put("outfit", "black long-sleeved ribbed knit top")
            .put("scene", "bedroom with white bed, photo collage wall, desk with white tulips").put("lighting", "soft warm indoor light")
        toolPhoto(c, user, JSONObject().put("intent", "new").put("subject", "her").put("scene", "a room").put("action", "standing upright"))
        val prompt = runBlocking { visual.allSnapshots(c.id) }.last().prompt
        assertTrue(prompt, prompt.contains("a room"))
        val forbidden = prompt.substringAfter("Do not show:", "").substringBefore(".")
        assertFalse(prompt, forbidden.contains("a room"))
    }

    @Test
    fun localReferentAndTransportFailuresHaveSpecificKinds() {
        val ambiguity = assertThrows(ImageReferentMissing::class.java) {
            dev.flak.ai.domain.visual.ImageReferentResolver.select("the kitchen photo", null, emptyList(), listOf(
                dev.flak.ai.domain.visual.VisualCandidate("image/png|/one", "one", "", "kitchen photo"),
                dev.flak.ai.domain.visual.VisualCandidate("image/png|/two", "two", "", "kitchen photo"),
            ))
        }
        assertEquals(listOf("one", "two"), ambiguity.candidateIds)
        assertEquals(dev.flak.ai.domain.ErrorKind.AmbiguousReferent,
            ambiguity.normalized().kind)
        assertEquals(dev.flak.ai.domain.ErrorKind.ReferentNotFound,
            ImageReferentMissing("missing").normalized().kind)
        assertEquals(dev.flak.ai.domain.ErrorKind.ReferenceTransportFailed,
            dev.flak.ai.domain.visual.ReferenceTransportFailed("missing file").normalized().kind)
        val internal = IllegalStateException("database invariant failed").normalized()
        assertEquals(dev.flak.ai.domain.ErrorKind.InternalError, internal.kind)
        assertEquals(dev.flak.ai.domain.FailureCategory.INTERNAL_ERROR,
            dev.flak.ai.domain.FailurePresenter.category(internal))
    }

    @Test
    fun deliveredCharacterLineageSurvivesProviderAndModelChangesFailureAndRestart() = runBlocking {
        val c = chat(Conversation.character(characters.character("A")!!))
        val first = historyImage(c, "selfie at home", 1)
        val firstSnapshot = visual.allSnapshots(c.id).single()
        visual.save(firstSnapshot.copy(provider = "provider-A", model = "image-A"))
        visual.save(VisualState(conversationId = c.id, characterId = "A", activeImage = first, activeSnapshotId = firstSnapshot.id))
        // A model picker changes this conversation's config; it does not own delivered artifacts.
        dao.save(c.copy(modelOverride = "provider-B|text-B"))
        assertEquals(first, referenceHistory.resolve(c, "останнє фото", characterOnly = true).primary?.image)
        dao.save(c.copy(chatConfig = ChatConfig(imageModel = "provider-B|image-B").toJson()))
        assertEquals(first, referenceHistory.resolve(c, "останнє фото", characterOnly = true).primary?.image)
        historyImage(c, "provider-B rejected", 2, "Failed")
        assertEquals(first, referenceHistory.resolve(c, "останнє фото", characterOnly = true).primary?.image)
        val second = historyImage(c, "new angle", 3)
        visual.allSnapshots(c.id).last().let { visual.save(it.copy(provider = "provider-B", model = "image-B")) }
        assertEquals(second, referenceHistory.resolve(c, "останнє фото", characterOnly = true).primary?.image)
        assertEquals(first, referenceHistory.resolve(c, "перше фото", characterOnly = true).primary?.image)
        // Re-reading the persisted rows after a simulated process boundary reconstructs lineage.
        assertEquals(second, VisualReferenceHistory(dao, visual).resolve(c, "останнє фото", characterOnly = true).primary?.image)
        repeat(45) { i -> dao.save(Message(conversationId = c.id, role = "user", text = "text turn $i")) }
        assertTrue(visualEngine.routerContext(conversationResolver.resolve(c.id), null, false).hasActiveImage)
        // Legacy delivery can lack a snapshot: the completed artifact row still owns the photo.
        val lastSnapshot = visual.allSnapshots(c.id).last()
        visual.deleteSnapshotsFor(lastSnapshot.messageId)
        assertEquals(second, VisualReferenceHistory(dao, visual).resolve(c, "останнє фото", characterOnly = true).primary?.image)
    }

    @Test
    fun descriptiveNewPhotoRequestReachesTheProviderInsteadOfDyingAtTheResolver() = runBlocking {
        val c = chat(Conversation.character(characters.character("A")!!))
        val first = send(c, "Зроби селфі вдома біля вікна", force = true)
        assertEquals("Completed", first.status)
        // Device fail: this exact phrasing died with ReferentNotFound before any provider call —
        // the descriptive cue ("фото в білизні") matched no delivered image and the resolver
        // treated it as a failed pointer into history. A wanted-new-photo description must
        // compile and generate on the non-explicit latest base instead.
        val second = send(c, "Тепер романтичне фото в білизні", force = true)
        assertEquals("Completed", second.status)
        visual.snapshotFor(second.id) ?: error("Image result missing: ${second.text}; ${second.meta}")
        assertEquals(2, imageBodies().size)
    }

    @Test
    fun compiledCharacterPromptStaysExecutionMetadataAndNeverBecomesConversationSpeech() = runBlocking {
        val c = chat(Conversation.character(characters.character("A")!!))
        sceneBrief = JSONObject().put("photo_type", "SELFIE").put("location", "cafe")
        val answer = send(c, "Зроби селфі в кафе")
        val snapshot = visual.snapshotFor(answer.id)!!
        assertTrue(snapshot.prompt.contains("Capture: SELFIE"))
        val turns = dao.history(c.id)
        assertEquals(listOf("Зроби селфі в кафе"), turns.filter { it.role == "user" }.map { it.text })
        assertFalse(turns.any { it.text.contains("Capture: SELFIE") || it.text.contains("Latest user request:") })
        val inspection = dev.flak.ai.ui.chat.PromptInspection.from(JSONObject(answer.meta).optJSONObject("visual"), null)!!
        assertTrue(inspection.final.contains("Capture: SELFIE"))
        assertEquals("Зроби селфі в кафе", inspection.original)
        assertEquals(turns, dao.history(c.id)) // Inspect/copy consume metadata; neither inserts a turn.
        val assembled = assembler.assemble(c.id, ContextAssembler.Options())
        assertFalse(assembled.turns.any { it.text.contains("Capture: SELFIE") })
        val visionText = assembler.assemble(c.id, ContextAssembler.Options(vision = true))
        assertTrue("canonical identity refs are image-execution inputs, not a new user attachment", visionText.turns.last().images.isEmpty())
    }

    @Test
    fun lookupReturnsOnlyTheSelectedSuccessfulArtifactWithoutCallingImageProvider() = runBlocking {
        val c = chat(Conversation())
        historyImage(c, "kitchen", 1)
        val second = historyImage(c, "bedroom", 2)
        historyImage(c, "failed", 3, "Failed")
        val answer = send(c, "покажи фото 2")
        assertEquals("Completed", answer.status)
        assertEquals(second, JSONArray(answer.images).getString(0))
        assertEquals(second, visual.state(c.id)!!.activeImage)
        assertNull("a lookup is not a generated image", visual.snapshotFor(answer.id))
        assertTrue("no paid image request", imageBodies().isEmpty())
        assertEquals(0, JSONArray(send(c, "покажи фото 3").images).length())
        assertTrue(imageBodies().isEmpty())
    }

    @Test
    fun cancellingAPendingCharacterPhotoBlocksEvenAModelToolCallAndClearsTheProposal() = runBlocking {
        val c = chat(Conversation.character(characters.character("A")!!))
        dao.save(Message(conversationId = c.id, role = "user", text = "зроби фото"))
        dao.save(Message(conversationId = c.id, role = "assistant", status = "Failed", meta = JSONObject().put("route", JSONObject().put("intent", "CHARACTER_PHOTO")).toString()))
        visual.save(VisualState(conversationId = c.id, pendingProposal = JSONObject().put("failedMessageId", "old").toString()))
        TestServer.handler = { request ->
            val body = request.body.clone().readUtf8()
            bodies += request.path!! to body
            when {
                request.path!!.contains("/images") -> MockResponse().setResponseCode(500)
                body.contains("\"role\":\"tool\"") -> TestServer.sse(Fixtures.chunk("Зрозуміло."), Fixtures.finish(), "[DONE]")
                else -> TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_character_image").put("arguments", "{}"))))))).toString(),
                    Fixtures.finish("tool_calls"), "[DONE]")
            }
        }
        val answer = send(c, "Забудь про фото")
        assertEquals("[]", answer.images)
        assertTrue(imageBodies().isEmpty())
        assertEquals("{}", visual.state(c.id)!!.pendingProposal)
        assertFalse("a declined action must not be recorded as a successful photo", visual.snapshots(c.id, 10).any { it.messageId == answer.id })
    }

    @Test
    fun explicitOlderBaseAndSupportingPhotoReachBothImagePipelinesInOrder() {
        val ordinary = chat(Conversation())
        repeat(5) { i -> historyImage(ordinary, "scene ${i + 1}", i + 1) }
        val ordinaryResult = send(ordinary, "візьми фото 3 як базу, фон з фото 5")
        val ordinarySnapshot = runBlocking { visual.snapshotFor(ordinaryResult.id)!! }
        assertEquals(listOf("PRIMARY_BASE", "SUPPORT_BACKGROUND"), JSONArray(ordinarySnapshot.references).let { array -> (0 until array.length()).map { array.getString(it) } })
        assertTrue(ordinarySnapshot.prompt.contains("Reference image 1 is the primary edit base"))
        assertTrue(ordinarySnapshot.prompt.contains("background only from reference image 2"))
        assertTrue("the older primary image, not latest, seeds the text brief", ordinarySnapshot.context.contains("scene 3"))
        assertFalse("latest image's context must not become the edit base", ordinarySnapshot.context.contains("scene 5"))

        val character = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        repeat(5) { i -> historyImage(character, "Ann scene ${i + 1}", i + 1) }
        val characterResult = send(character, "візьми фото 3 як базу, фон з фото 5")
        val characterSnapshot = runBlocking { visual.snapshotFor(characterResult.id)!! }
        assertEquals(listOf("previous_shot", "ra", "user_reference"), JSONArray(characterSnapshot.references).let { array -> (0 until array.length()).map { array.getString(it) } })
        assertTrue(characterSnapshot.prompt.contains("Image 1 is the primary edit base"))
        assertTrue(characterSnapshot.prompt.contains("BACKGROUND only from reference image 3"))
    }

    @Test
    fun ordinaryObjectEditsKeepTheSuccessfulBaseAndInheritOnlyTheMoveParameters() {
        val c = chat(Conversation())
        val original = historyImage(c, "keys, car fob and purple bunny keychain", 1)
        runBlocking { visual.save(VisualState(conversationId = c.id, activeImage = original, context = VisualContext(objects = "keys, car fob, purple bunny keychain").toJson().toString())) }
        visualBrief = JSONObject().put("edit_target", "keys").put("edit_operation", "move").put("edit_destination", "centre")
        val movedKeys = send(c, "перемісти ключі на центр")
        val keysSnapshot = runBlocking { visual.snapshotFor(movedKeys.id)!! }
        assertTrue(keysSnapshot.prompt.contains("Target object only: keys"))
        assertEquals(listOf("previous"), JSONArray(keysSnapshot.references).let { a -> (0 until a.length()).map(a::getString) })

        visualBrief = JSONObject().put("edit_target", "purple bunny keychain")
        val movedBunny = send(c, "брелок від ключів так само перемісти")
        val bunnySnapshot = runBlocking { visual.snapshotFor(movedBunny.id)!! }
        assertTrue(bunnySnapshot.prompt.contains("Target object only: purple bunny keychain"))
        assertTrue(bunnySnapshot.prompt.contains("Operation: move"))
        assertTrue(bunnySnapshot.prompt.contains("Destination: centre"))
        assertFalse("old target is no longer the edit target", bunnySnapshot.prompt.contains("Target object only: keys"))
        assertEquals(listOf("previous"), JSONArray(bunnySnapshot.references).let { a -> (0 until a.length()).map(a::getString) })
        assertEquals(JSONArray(movedBunny.images).getString(0), runBlocking { visual.state(c.id)!!.activeImage })
    }

    @Test
    fun rawPhotoIsTheCurrentCharacterWithOnlyItsOwnReferences() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        val answer = send(a, "зроби RAW фото")
        assertEquals(1, JSONArray(answer.images).length())
        val v = meta(answer).getJSONObject("visual")
        assertEquals("CHARACTER_PHOTO", v.getString("intent"))
        assertEquals("A", v.getString("characterId"))
        assertEquals("Ann", v.getString("resolvedSubject"))
        assertEquals("RAW_PHONE", v.getString("photoStyle"))
        val prompt = imageBodies().single()
        assertTrue("identity first", prompt.contains("Subject: Ann"))
        assertTrue("reference identity lock", prompt.contains("same person as the face references"))
        // Natural Photo Mode defaults ON (Character.naturalPhoto = true) since task #37 — a plain
        // test character (naturalPhoto not overridden) now gets the natural-mode phrasing, not the
        // pre-Natural-Photo-Mode "Ordinary smartphone photo, minimal processing" text this assertion
        // checked before that default changed. The RAW/ordinary-capture intent is still verified;
        // only the exact wording moved with the real, current default.
        assertTrue("RAW is an ordinary, unposed capture style",
            prompt.contains("unposed candid everyday snapshot") && prompt.contains("raw existing ambient light"))
        val snapshot = runBlocking { visual.snapshotFor(answer.id)!! }
        assertEquals(listOf("ra"), JSONArray(snapshot.references).let { r -> (0 until r.length()).map { r.getString(it) } })
        // No text model answer pretending to send a photo.
        assertEquals("", answer.text)

        bodies.clear()
        val b = chat(Conversation.character(runBlocking { characters.character("B")!! }))
        val second = send(b, "зроби RAW фото")
        val snapshotB = runBlocking { visual.snapshotFor(second.id)!! }
        assertEquals("[\"rb\"]", snapshotB.references)
        assertFalse("A must not leak into B", imageBodies().single().contains("Ann"))
        assertTrue(imageBodies().single().contains("Subject: Bea"))
    }

    @Test
    fun aNewSelfieGetsOnlyTheRequestAndAContinuationKeepsTheStoredScene() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        seed(a, "user", "Що робиш?")
        seed(a, "assistant", "Сиджу в кафе біля вікна, п'ю капучино. На мені чорний светр.")
        sceneBrief = JSONObject().put("photo_type", "SELFIE").put("location", "cafe by the window").put("activity", "drinking cappuccino").put("clothing", "black sweater").put("held_objects", "cappuccino cup").put("hair", "loose")
        val selfie = send(a, "скинь селфі у кафе біля вікна з капучино, в чорному светрі")
        val v = meta(selfie).getJSONObject("visual")
        assertEquals("CHARACTER_PHOTO", v.getString("intent"))
        assertFalse("a new scene", v.getBoolean("sceneContinuation"))
        // The latest request is authoritative; the immediately preceding scene line may be soft context.
        val firstBrief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue(firstBrief.contains("капучино"))
        assertFalse(firstBrief.contains("Сиджу в кафе"))
        assertFalse(firstBrief.contains("Stored scene"))
        val prompt = imageBodies().last()
        assertTrue(prompt, (prompt.contains("cafe by the window") || prompt.contains("кафе")) && (prompt.contains("black sweater") || prompt.contains("чорному светрі")) && prompt.contains("cappuccino cup"))
        assertTrue(runBlocking { visual.state(a.id)!! }.scene.contains("cafe"))

        // Scene change in words only: no photo is generated for it.
        val imagesBefore = imageBodies().size
        val statement = send(a, "тепер ти вже вдома на дивані")
        assertEquals(imagesBefore, imageBodies().size)
        assertEquals("[]", statement.images)

        // An explicit continuation: the stored scene is the starting point, the request the change.
        sceneBrief = JSONObject().put("photo_type", "SELFIE").put("location", "home, on the sofa").put("activity", "relaxing on the sofa")
        val home = send(a, "ще одне селфі, тепер вдома на дивані")
        val hv = meta(home).getJSONObject("visual")
        assertTrue(hv.getBoolean("sceneContinuation"))
        // The explicit words win ("на дивані" → "on the couch"), never the old cafe.
        assertTrue(hv.toString(), hv.getString("location").let { it.contains("sofa") || it.contains("couch") })
        assertFalse(hv.toString(), hv.getString("location").contains("cafe"))
        assertEquals("A", hv.getString("characterId"))
        val continuedBrief = bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        assertTrue("brief saw the stored scene and the change", continuedBrief.contains("Stored scene:") && continuedBrief.contains("cafe") && continuedBrief.contains("вдома на дивані"))
        // Clothing not changed by the request is preserved in a continuation.
        assertTrue(imageBodies().last().let { it.contains("black sweater") || it.contains("чорному светрі") })
    }

    /** Refactor stage 3.2, RR-05: the brief gives the same pose every time; her photos in a row do not repeat it. */
    @Test
    fun aPoseTheBriefRepeatsIsVariedInCode() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "her living room").put("activity", "relaxing at home").put("posture", "standing by the window")
        val postures = (1..3).map {
            val reply = send(a, "скинь фото, як ти вдома відпочиваєш")
            JSONObject(runBlocking { visual.snapshotFor(reply.id)!! }.context).optString("posture")
        }
        assertEquals("the first keeps the brief's pose", "standing by the window", postures[0])
        val families = postures.map { dev.flak.ai.domain.photo.PoseEngine.familyOf(it) }
        assertEquals("no pose repeats: $postures", families.size, families.toSet().size)
        // The user's own pose words are never overridden.
        val asked = send(a, "скинь фото, як ти вдома відпочиваєш, стоячи")
        assertEquals("standing by the window", JSONObject(runBlocking { visual.snapshotFor(asked.id)!! }.context).optString("posture"))
    }

    @Test
    fun anotherPhotoKeepsSceneWithoutSendingPreviousShotAsPixelReference() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "park").put("activity", "walking")
        send(a, "покажи себе")
        val next = send(a, "ще одне")
        val snapshot = runBlocking { visual.snapshotFor(next.id)!! }
        assertEquals("CHARACTER_PHOTO", snapshot.intent)
        val refs = JSONArray(snapshot.references).let { r -> (0 until r.length()).map { r.getString(it) } }
        assertEquals(listOf("ra"), refs)
        assertTrue(snapshot.prompt.contains("Same place, a new moment"))
        assertFalse(snapshot.prompt.contains("Same moment and place as the previous photo"))
    }

    /**
     * DEVICE FAIL (dev.17): with Natural Photo / neutral skin tone requested, a sequence of "ще одне"
     * continuations drifted warm/over-polished — disabling the drifted photos made the next one
     * neutral again, pointing at the previous-shot reference image itself carrying the drift forward
     * (a full photo, not just its stated scene). Root cause: the previous-shot's legend disclaimed
     * being an identity source but never a colour/skin-tone source, unlike every other non-identity
     * reference (which already says "never take the face from it"). Fixed by giving it the same kind
     * of negative constraint for tone, so the prompt's own Natural Photo instructions are what the
     * model is told to follow for skin/light — not the previous photo's own rendering.
     */
    @Test
    fun continuedShotsMustNotInheritSkinToneOrColourFromThePreviousPhoto() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "park").put("activity", "walking")
        send(a, "покажи себе")
        val next = send(a, "ще одне")
        val snapshot = runBlocking { visual.snapshotFor(next.id)!! }
        assertFalse(JSONArray(snapshot.references).toString().contains("previous_shot"))
    }

    /** RTE-05 (audit 9.5.0): a question first, then «Покажи» — the decision reads it; before, the question made it words, final. */
    @Test
    fun aQuestionWithAShowRequestReachesTheDecision() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        for (turn in listOf("Що на тобі зараз? Покажи", "what are you wearing? show me")) {
            val asked = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
            send(a, turn)
            assertEquals("the decision is asked: $turn", asked + 1, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
        }
        val asked = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        send(a, "Як минув день?")
        assertEquals("ordinary talk buys no decision", asked, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
    }

    @Test
    fun semanticCharacterContinuationsExecuteImagesInsteadOfFictionalProse() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
        send(a, "зроби селфі в кафе")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        // «Іще зроби» and «Ще» name no shot relation: the decision reads them from the conversation. «Повтори зйомку» is a shot
        // command right after her photo — the ROUTE-23 fast path repeats it with no decision at all.
        for (turn in listOf("Іще зроби", "Ще")) {
            val before = imageBodies().size
            val asked = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
            val answer = send(a, turn)
            assertEquals(turn, before + 1, imageBodies().size)
            assertEquals("", answer.text)
            assertEquals("Completed", answer.status)
            assertEquals("CHARACTER_PHOTO", meta(answer).getJSONObject("route").getString("intent"))
            assertEquals("the non-keyword continuation uses the semantic decision: $turn", asked + 1, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
        }
        val before = imageBodies().size
        val asked = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        val answer = send(a, "Повтори зйомку")
        assertEquals("Повтори зйомку", before + 1, imageBodies().size)
        assertEquals("", answer.text)
        assertEquals("CHARACTER_PHOTO", meta(answer).getJSONObject("route").getString("intent"))
        assertEquals("a shot command right after her photo is the fast path, no decision (ROUTE-23)", asked, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
    }

    @Test
    fun contextualVisualDeltasRouteByMeaningThroughTheProductionImagePath() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        assertEquals(
            "RC4 heuristic decision point",
            ImageIntent.TEXT_RESPONSE,
            MultimodalIntentRouter.route("З попою", RouterContext(ConversationType.CHARACTER, "Ann", hasActiveImage = true, lastTurnWasImage = true, activeImageIsCharacter = true, visualTopic = true)).intent,
        )
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
        send(a, "зроби селфі в кафе")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        val deltas = listOf(
            "З попою",                         // visible subject emphasis, RC4 device repro
            "Нижче й трохи збоку",             // camera/viewpoint
            "Плечі навскіс, більше простору",   // pose/composition
            "У світлій сорочці надворі",       // clothing/location
            "Замріяний вираз",                 // expression
            "From overhead, tighter crop",    // English camera/composition paraphrase
        )
        for (delta in deltas) {
            val before = imageBodies().size
            val answer = send(a, delta)
            assertEquals("new provider image for $delta", before + 1, imageBodies().size)
            assertEquals("Completed", answer.status)
            assertEquals("", answer.text)
            assertEquals("CHARACTER_PHOTO", meta(answer).getJSONObject("route").getString("intent"))
            assertTrue("semantic decision inspected $delta", bodies.any { it.second.contains("CHARACTER_TURN_DECISION") && it.second.contains(delta) })
            val snapshot = runBlocking { visual.snapshotFor(answer.id)!! }
            assertEquals("new shot uses canonical identity, not previous pixels", "[\"ra\"]", JSONArray(snapshot.references).toString())
        }
    }

    @Test
    fun uncertainCharacterFollowUpIsAnsweredInRoleWithoutATechnicalClarification() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        send(a, "зроби селфі")
        continuationDecision = JSONObject().put("action", "CLARIFY")
        val beforeImages = imageBodies().size
        val answer = send(a, "Інакше")
        assertEquals(beforeImages, imageBodies().size)
        assertEquals("Completed", answer.status)
        assertFalse("the Character never asks «photo or text?»", answer.text.contains("Уточни"))
        assertFalse(answer.text.contains("не проходить"))
        assertEquals("the text model answers in role", "Добре.", answer.text)
    }

    @Test
    fun ordinaryConversationAfterCharacterPhotoStillUsesText() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        send(a, "зроби селфі")
        val before = imageBodies().size
        val answer = send(a, "Як минув твій ранок?")
        assertEquals(before, imageBodies().size)
        assertEquals("Добре.", answer.text)
        assertEquals("Completed", answer.status)
    }

    @Test
    fun imageReferentDoesNotImplyAnImageAction() {
        val chat = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        assertEquals("Completed", send(chat, "Зроби фото").status)
        val generated = imageBodies().size
        continuationDecision = JSONObject().put("action", "TEXT_RESPONSE")
        for (comment in listOf("Я обожнюю це фото", "Мені не подобається цей кадр", "Що тобі подобається в ньому?")) {
            val answer = send(chat, comment)
            assertEquals("Completed", answer.status)
            assertEquals("Добре.", answer.text)
            assertEquals("a referent is not an executable action", generated, imageBodies().size)
            assertFalse(answer.text.contains("Не знайшла зображення"))
        }
        continuationDecision = JSONObject().put("action", "IMAGE_LOOKUP")
        val lookup = send(chat, "Покажи це фото ще раз")
        assertEquals("Completed", lookup.status)
        assertTrue(JSONArray(lookup.images).length() > 0)
        assertEquals(generated, imageBodies().size)
        continuationDecision = JSONObject().put("action", "EDIT_EXISTING")
        assertEquals("Completed", send(chat, "Зміни фон на цьому фото").status)
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true)
        assertEquals("Completed", send(chat, "Нове фото").status)
        assertEquals(generated + 2, imageBodies().size)
    }

    /** Pixel 10 rc.9: the same sweater asked again was sent with «the outfit must visibly differ from the previous photo». */
    @Test
    fun anOutfitTheUserNamesIsNeverAlsoToldToDifferFromThePreviousPhoto() {
        val chat = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "kitchen").put("clothing", "grey sweater, blue jeans")
        assertEquals("Completed", send(chat, "Зроби фото на кухні в сірому светрі і джинсах").status)
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        sceneBrief = JSONObject().put("wardrobe_relation", "CHANGE").put("clothing", "grey oversized sweater, blue jeans")
            .put("posture", "seated on the windowsill, photographed from the side, turned toward the camera, looking into the camera and smiling")
            .put("action", "seated on the windowsill, photographed from the side, turned toward the camera, looking into the camera and smiling")
        val again = send(chat, "А тепер ще одне фото: ти на підвіконні в сірому светрі оверсайз і синіх джинсах, знято збоку")
        val prompt = runBlocking { visual.snapshotFor(again.id)!! }.prompt
        assertFalse("no «differ» for the outfit the user named: $prompt", prompt.contains("visibly differ"))
        assertTrue(prompt.contains("sweater"))
        assertEquals("the same action and pose are said once: $prompt", 1, Regex("seated on the windowsill").findAll(prompt).count())
        assertFalse("no word cut in half", Regex("shot from t;|from t;").containsMatchIn(prompt))
    }

    @Test
    fun aSceneSummaryCutsAtAWordAndSaysARepeatedValueOnce() {
        val long = "seated on the windowsill, turned toward the camera, looking into the camera and smiling; shot from the side in warm evening window light"
        val summary = dev.flak.ai.domain.character.visualSceneSummary(dev.flak.ai.domain.character.VisualScene(location = "home kitchen", action = long, posture = long, clothing = "grey sweater, blue jeans"))
        assertEquals(1, Regex("seated on the windowsill").findAll(summary).count())
        val cut = dev.flak.ai.domain.character.wholeWords(long, 100)
        assertTrue("ends on a whole word: $cut", long.split(' ').map { it.trimEnd(',', ';') }.contains(cut.substringAfterLast(' ')))
        assertTrue(summary.contains("outfit: grey sweater, blue jeans"))
    }

    @Test
    fun aWardrobeChangeHoldsForTheNextFrameAndNoSeedRepeats() {
        val chat = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "apartment").put("clothing", "green sweater")
            .put("posture", "sitting by the window")
        val first = send(chat, "Зроби фото вдома")
        assertEquals("Completed", first.status)
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        sceneBrief = JSONObject().put("wardrobe_relation", "CHANGE").put("clothing", "blue linen wrap dress")
            .put("shot_relation", "ANOTHER_FRAME")
        val changed = send(chat, "Інший одяг, легша атмосфера")
        val changedSnapshot = runBlocking { visual.snapshotFor(changed.id)!! }
        assertEquals("Completed", changed.status)
        assertTrue(changedSnapshot.prompt.contains("outfit: blue linen wrap dress"))
        assertFalse(changedSnapshot.prompt.contains("outfit: green sweater"))
        assertTrue(changedSnapshot.prompt.contains("The outfit differs from the previous photo"))
        assertEquals("[\"ra\"]", JSONArray(changedSnapshot.references).toString())
        assertEquals("CHANGE", meta(changed).getJSONObject("visual").getString("wardrobeRelation"))

        sceneBrief = JSONObject().put("wardrobe_relation", "FLEXIBLE").put("shot_relation", "ANOTHER_FRAME")
        val another = send(chat, "Інший кадр")
        val anotherPrompt = runBlocking { visual.snapshotFor(another.id)!! }.prompt
        // The dress she changed into stays for the next frame of the same scene; «flexible» is for a new moment.
        assertTrue(anotherPrompt.contains("outfit: blue linen wrap dress"))
        assertFalse(anotherPrompt.contains("The outfit may differ from the previous photo"))
        assertFalse("fixed character seed must not repeat another frame", anotherPrompt.contains("Seed:"))
    }

    @Test
    fun aChangedOutfitNeverGoesOutAsTheOldOne() {
        // Персонаж 5, 2026-11-13 07:01: «я хотів сексуальне фото) де ти попку покажеш чи сісічки» — the brief answered CHANGE and
        // named no new outfit (or the same one), the stored «a simple top and everyday trousers» stayed, and the prompt said both
        // that outfit and «The outfit differs from the previous photo»: the generator drew the same tank top and sweatpants.
        for (named in listOf("", "a simple top and everyday trousers")) {
            val chat = chat(Conversation.character(runBlocking { characters.character("A")!! }))
            continuationDecision = null
            sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "apartment").put("clothing", "a simple top and everyday trousers, worn the way they sit on her")
            assertEquals("Completed", send(chat, "Зроби фото вдома").status)
            continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
            sceneBrief = JSONObject().put("wardrobe_relation", "CHANGE").put("shot_relation", "ANOTHER_FRAME").put("clothing", named)
            val changed = send(chat, "Хочу сексуальне фото")
            val prompt = runBlocking { visual.snapshotFor(changed.id)!! }.prompt
            assertEquals("Completed", changed.status)
            assertFalse("old outfit kept under CHANGE ($named): $prompt", prompt.contains("simple top and everyday trousers"))
        }
    }

    @Test
    fun cancelledImageCommitIsRemovedFromLineageAndDisk() = runBlocking {
        val chat = chat(Conversation.character(characters.character("A")!!))
        val first = send(chat, "Зроби фото")
        assertEquals("Completed", first.status)
        val previous = visual.state(chat.id)!!
        val scope = conversationResolver.resolve(chat.id)
        val checkpoint = visualEngine.checkpoint(scope)
        val user = Message(conversationId = chat.id, role = "user", text = "Інший кадр")
        dao.save(user)
        val answer = Message(conversationId = chat.id, role = "assistant", status = "ToolCall")
        dao.save(answer)
        val generated = visualEngine.execute(
            scope,
            RoutedIntent(ImageIntent.CHARACTER_PHOTO, 0.95, "test", sceneContinuation = true, shotRelation = ShotRelation.ANOTHER_FRAME),
            user,
            answer.id,
            provider to model,
        )
        assertTrue(generated.images.isNotEmpty())
        assertNotNull(visual.snapshotFor(answer.id))
        assertTrue(dao.imagesForTurn(answer.id).isNotEmpty())
        // The provider billed the picture: its cost stays in Usage though the picture is discarded.
        val billed = dao.usageSince(0).filter { it.kind == "image" }.map { it.id }.toSet()
        assertTrue("the generator reported usage", billed.isNotEmpty())
        visualEngine.discardCancelledTurn(scope, answer.id, checkpoint)
        assertTrue("a discarded picture keeps what it cost", dao.usageSince(0).map { it.id }.containsAll(billed))
        dao.save(answer.copy(status = "Cancelled", images = "[]"))
        assertNull(visual.snapshotFor(answer.id))
        assertTrue(dao.imagesForTurn(answer.id).isEmpty())
        assertFalse(File(generated.images.single().substringAfter('|')).exists())
        assertEquals(previous.activeSnapshotId, visual.state(chat.id)?.activeSnapshotId)
    }

    @Test
    fun samePoseDifferentClothesAndSameClothesDifferentPoseStayIndependent() {
        val chat = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "studio apartment").put("clothing", "cotton shirt")
            .put("posture", "sitting on a chair")
        send(chat, "Зроби фото")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "SAME_SHOT")
        sceneBrief = JSONObject().put("shot_relation", "SAME_SHOT").put("wardrobe_relation", "CHANGE").put("clothing", "red summer dress")
        val changedClothes = send(chat, "Та сама поза, інший одяг")
        val changedPrompt = runBlocking { visual.snapshotFor(changedClothes.id)!! }.prompt
        assertTrue(changedPrompt.contains("pose: sitting on a chair"))
        assertTrue(changedPrompt.contains("outfit: red summer dress"))
        assertFalse(changedPrompt.contains("outfit: cotton shirt"))

        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        sceneBrief = JSONObject().put("shot_relation", "ANOTHER_FRAME").put("wardrobe_relation", "KEEP")
            .put("posture", "standing at the door")
        val changedPose = send(chat, "Той самий одяг, але інша поза")
        val posePrompt = runBlocking { visual.snapshotFor(changedPose.id)!! }.prompt
        assertTrue(posePrompt.contains("outfit: red summer dress"))
        assertTrue(posePrompt.contains("pose: standing at the door"))
    }

    @Test
    fun deicticSamePhotoWithContrastDeltaEditsTheDeliveredImage() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
            .put("change", "look straight into the camera")
        send(a, "зроби селфі")
        // Exact device-fail phrase (RC9, Pixel 10): the local router classifies it as an edit of
        // the delivered image without a decision-model call; the resolver must find that image,
        // pass it on as the edit base, and the contrast delta must reach the compiled request.
        val edit = send(a, "Зроби це саме фото але погляд в камеру")
        assertEquals("CHARACTER_IMAGE_EDIT", meta(edit).getJSONObject("route").getString("intent"))
        assertEquals("Completed", edit.status)
        val snapshot = runBlocking { visual.snapshotFor(edit.id)!! }
        assertTrue(JSONArray(snapshot.references).toString().contains("previous"))
        assertTrue(snapshot.prompt.contains("look straight into the camera"))
    }

    @Test
    fun semanticNewFrameEditAndLookupRemainDistinctProductionActions() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
        send(a, "зроби селфі")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true)
        val newFrame = send(a, "З іншої висоти")
        assertEquals("CHARACTER_PHOTO", meta(newFrame).getJSONObject("route").getString("intent"))
        assertEquals("[\"ra\"]", JSONArray(runBlocking { visual.snapshotFor(newFrame.id)!! }.references).toString())

        continuationDecision = JSONObject().put("action", "EDIT_EXISTING")
        val edit = send(a, "Поміняй тільки відтінок")
        assertEquals("CHARACTER_IMAGE_EDIT", meta(edit).getJSONObject("route").getString("intent"))
        assertTrue(JSONArray(runBlocking { visual.snapshotFor(edit.id)!! }.references).toString().contains("previous"))

        val beforeLookup = imageBodies().size
        continuationDecision = JSONObject().put("action", "IMAGE_LOOKUP")
        val lookup = send(a, "покажи попереднє фото")
        assertEquals(beforeLookup, imageBodies().size)
        assertEquals("Completed", lookup.status)
        assertTrue(JSONArray(lookup.images).length() > 0)
    }

    @Test
    fun contextualNewFrameDefaultsToSuccessfulSceneWhenDecisionOmitsOptionalFields() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
        send(a, "зроби селфі в кафе")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW")
        val answer = send(a, "Інший кут")
        assertEquals("CHARACTER_PHOTO", meta(answer).getJSONObject("route").getString("intent"))
        assertTrue(meta(answer).getJSONObject("route").getBoolean("sceneContinuation"))
        assertEquals("ANOTHER_FRAME", meta(answer).getJSONObject("route").getString("shotRelation"))
        assertTrue(bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second.contains("Stored scene"))
    }

    @Test
    fun activeCharacterPhotoDoesNotTurnQuestionsIntoImageActions() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        send(a, "зроби селфі")
        continuationDecision = JSONObject().put("action", "TEXT_RESPONSE")
        val before = imageBodies().size
        assertEquals("Добре.", send(a, "покажи як це працює").text)
        assertEquals("Добре.", send(a, "скинеш селфі?").text)
        assertEquals(before, imageBodies().size)
    }

    @Test
    fun anotherFrameKeepsIdentitySceneAndClothesButReleasesOldShotProperties() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("photo_type", "SELFIE").put("location", "cafe").put("activity", "drinking tea")
            .put("clothing", "green sweater").put("posture", "standing beside the window").put("emotional", "smiling at the lens")
        send(a, "зроби селфі в кафе")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        // A scene model echoing the old posture/mood cannot turn them into hard constraints.
        val answer = send(a, "Іще зроби")
        val snapshot = runBlocking { visual.snapshotFor(answer.id)!! }
        val refs = JSONArray(snapshot.references).toString()
        assertEquals("[\"ra\"]", refs)
        assertTrue(snapshot.prompt.contains("Subject: Ann"))
        assertTrue(snapshot.prompt.contains("Capture: SELFIE"))
        assertTrue(snapshot.prompt.contains("place: cafe"))
        // What she wears goes on with the scene (Pixel 10, 2026-10-14: «Скинь ще одне фото» came in other clothes); it is
        // the scene's soft continuity, not a lock. Pose and expression are released as before.
        assertTrue("another frame of the same scene keeps what she wears", snapshot.prompt.contains("outfit: green sweater"))
        assertFalse(snapshot.prompt.contains("The outfit may differ from the previous photo"))
        assertFalse(snapshot.prompt.contains("Locked"))
        assertTrue(snapshot.prompt.contains("Same place, a new moment"))
        assertFalse(snapshot.prompt.contains("pose: standing beside the window"))
        assertFalse(snapshot.prompt.contains("Expression: smiling at the lens"))
        assertFalse(snapshot.prompt.contains("Same moment and place as the previous photo"))
    }

    @Test
    fun explicitSameShotKeepsPriorShotAndSceneChangeSupersedesOldPlace() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("photo_type", "SELFIE").put("location", "park").put("activity", "walking")
            .put("posture", "sitting on a bench")
        val first = send(a, "зроби селфі в парку")
        val firstPrompt = runBlocking { visual.snapshotFor(first.id)!! }.prompt
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "SAME_SHOT")
        sceneBrief = JSONObject().put("shot_relation", "SAME_SHOT")
        val same = send(a, "зроби майже так само")
        val sameSnapshot = runBlocking { visual.snapshotFor(same.id)!! }
        assertTrue(JSONArray(sameSnapshot.references).toString().contains("previous_shot"))
        assertTrue(sameSnapshot.prompt.contains("pose: sitting on a bench"))
        assertTrue(sameSnapshot.prompt.contains("Repeat the previous photographic moment"))
        // The compact provider packet carries the Camera line only when a lock, the request or
        // SAME_SHOT specifies the framing; camera variety itself is covered at compiler level
        // (promptCompilerIsActionFirstVariesCameraAndNeverUsesChatPrompt).

        // A fresh location request must not pull the old scene back through the photo pixels.
        sceneBrief = JSONObject().put("location", "kitchen").put("activity", "making breakfast")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", false)
        val kitchen = send(a, "зроби нове фото на кухні")
        val kitchenSnapshot = runBlocking { visual.snapshotFor(kitchen.id)!! }
        assertTrue(kitchenSnapshot.prompt, kitchenSnapshot.prompt.contains("place: kitchen") || kitchenSnapshot.prompt.contains("кухні"))
        assertFalse(kitchenSnapshot.prompt.contains("place: park"))
        assertFalse(JSONArray(kitchenSnapshot.references).toString().contains("previous_shot"))
    }

    @Test
    fun fictionalFailureCannotBecomeSceneAndRealFailureHasNoFictionalAnswer() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
        send(a, "зроби фото в кафе")
        seed(a, "user", "Іще зроби")
        seed(a, "assistant", "Фото не пішло, телефон зламався; я лежу під теплою лампою.")
        // A made-up technical failure is the model's, as the out-of-role judgement reads it (P1-3), and that judgement keeps it out
        // of the brief's exchange. Since IMG-59 «Ще» reads the exchange too: before, only «ще» skipping it kept this line out.
        runBlocking { dao.history(a.id).last { it.role == "assistant" }.let { dao.messageMeta(it.id, JSONObject().put(dev.flak.ai.domain.OUT_OF_ROLE_META, "extraction").toString()) } }
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        val next = send(a, "Ще")
        val prompt = runBlocking { visual.snapshotFor(next.id)!! }.prompt
        assertTrue(prompt.contains("place: cafe"))
        assertFalse(prompt.contains("телефон зламався"))
        assertFalse(prompt.contains("теплою лампою"))
        assertFalse(bodies.last { it.second.contains("CHARACTER_SCENE_BRIEF") }.second.contains("телефон зламався"))

        failImages = true
        val failed = send(a, "Іще зроби")
        assertEquals("Failed", failed.status)
        assertEquals("[]", failed.images)
        assertEquals("", failed.text)
        assertTrue(meta(failed).has("imageFailure"))
        failImages = false
        assertEquals("Completed", send(a, "Ще").status)
    }

    @Test
    fun characterContinuationWithNoGeneratorDoesNotNagOrCallImageProvider() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        send(a, "зроби фото")
        runBlocking { prefs.set("imageModel", "") }
        runBlocking { prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.SEPARATE_GENERATOR.name) }
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        val before = imageBodies().size
        val answer = send(a, "Іще зроби")
        assertEquals(before, imageBodies().size)
        // No usable generator for a photo the user asked for: FlaK's card with the generator choice, as before 0da99a5.
        // An in-role reply («Добре.») promised a photo that never came, or the model invented why she would not send one
        // (Pixel 10, 2026-10-12, docs/CHARACTER_CHAT_STABILITY_AUDIT.md). Images turned off still answer in role.
        assertEquals("Failed", answer.status)
        assertEquals("", answer.text)
        assertTrue(meta(answer).getJSONObject("imageFailure").getBoolean("noImageModel"))
    }

    @Test
    fun shortCommandBuildsTheLogoFromTheWholeConversationAndFollowUpPreservesIt() {
        val c = chat(Conversation())
        seed(c, "user", "Створюємо логотип для AIHub. Темний rounded square.")
        seed(c, "assistant", "Можна зробити маскота — футуристичного кота.")
        seed(c, "user", "Маскот — м'ятний футуристичний кіт. Без фіолетового.")
        seed(c, "assistant", "Чудово, м'ятний кіт на темному квадраті.")
        visualBrief = JSONObject().put("subject", "AIHub logo with a mint futuristic cat mascot").put("composition", "dark rounded square").put("avoid", "purple")
        val logo = send(c, "зроби")
        val v = meta(logo).getJSONObject("visual")
        assertEquals("GENERATE_IMAGE", v.getString("intent"))
        assertTrue(bodies.any { it.second.contains("VISUAL_BRIEF") && it.second.contains("Без фіолетового") && it.second.contains("AIHub") })
        val prompt = imageBodies().single()
        assertTrue(prompt.contains("AIHub") && prompt.contains("dark rounded square") && prompt.contains("purple"))
        val state = runBlocking { visual.state(c.id)!! }
        assertEquals(v.getString("snapshotId"), state.activeSnapshotId)

        visualBrief = JSONObject().put("lighting", "slightly lighter background").put("change", "lighter background")
        val edited = send(c, "зроби фон трохи світлішим, більше нічого не змінюй")
        val ev = meta(edited).getJSONObject("visual")
        assertEquals("EDIT_IMAGE", ev.getString("intent"))
        assertEquals("previous image", ev.getString("referent"))
        val editPrompt = imageBodies().last()
        assertTrue("subject preserved", editPrompt.contains("AIHub") && editPrompt.contains("dark rounded square"))
        assertTrue(editPrompt.contains("change only: lighter background"))
    }

    /**
     * ROUTE-22 (backup 2026-10-31, the main chat, 2026-10-30 08:13): the user's lines named nothing visual; the model's text reply said
     * «картина» in its third line and ended offering more text. «Зроби» went straight to the image generator and, with no image model,
     * ended Failed. The model's words make no visual talk in an ordinary chat; a picture its latest reply offers does.
     */
    @Test
    fun aModelsWordIsNoVisualTalkForABareDoIt() {
        val c = chat(Conversation())
        seed(c, "user", "Проаналізуй журнал доступу за вчора.")
        seed(c, "assistant", "Ось розбір.\n\nЗагальна картина: більшість запитів — звичайні, є кілька повторних спроб входу з однієї адреси.\n\nУ таблиці нижче — адреси, час і коди відповіді.\n\nМожу зробити детальний розбір кожної адреси й правила для фаєрвола.")
        val reply = send(c, "Зроби")
        assertEquals(reply.diagnostics, "Completed", reply.status)
        assertTrue("no picture was made", imageBodies().isEmpty())
        assertFalse(meta(reply).optJSONObject("visual")?.optString("intent").orEmpty().contains("IMAGE"))
        assertTrue("the text model answered", bodies.any { it.first.endsWith("/chat/completions") && it.second.contains("Зроби") })

        val offered = chat(Conversation())
        seed(offered, "user", "Придумай подарунок для сестри.")
        seed(offered, "assistant", "Набір для малювання аквареллю з блокнотом.\n\nМожу згенерувати зображення такого набору.")
        visualBrief = JSONObject().put("subject", "a watercolour painting set with a sketchbook")
        val picture = send(offered, "Зроби")
        assertEquals("GENERATE_IMAGE", meta(picture).getJSONObject("visual").getString("intent"))
        assertEquals(1, imageBodies().size)
    }

    @Test
    fun returnToPreviousUsesSuccessfulSnapshotAndItsScene() {
        val c = chat(Conversation())
        val sea = send(c, "намалюй синє море")
        send(c, "намалюй червону машину")
        visualBrief = JSONObject().put("change", "more daylight")
        val returned = send(c, "поверни попередній варіант")
        val info = meta(returned).getJSONObject("visual")
        assertEquals("PREVIOUS", info.getString("referentResolutionSource"))
        assertTrue(imageBodies().last().contains("синє море"))
        assertFalse(imageBodies().last().contains("червону машину"))
        assertNotEquals(sea.id, returned.id)
    }

    @Test
    fun newChatDoesNotInheritAnotherChatsVisualContext() {
        val a = chat(Conversation())
        send(a, "намалюй червоне спортивне авто на трасі")
        assertTrue(imageBodies().single().contains("червоне спортивне авто"))
        bodies.clear()
        val b = chat(Conversation())
        val answer = send(b, "зроби ще одну")
        assertTrue("no image in chat B", imageBodies().isEmpty())
        assertEquals("[]", answer.images)
        assertTrue(bodies.none { it.second.contains("спортивне") })
        assertNull(runBlocking { visual.state(b.id) })
    }

    @Test
    fun howToQuestionStaysText() {
        val c = chat(Conversation())
        val answer = send(c, "Розкажи, як зробити логотип")
        assertTrue(imageBodies().isEmpty())
        assertEquals("Добре.", answer.text)
    }

    @Test
    fun genericImageInCharacterChatDoesNotUseTheCharacter() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        val answer = send(a, "створи логотип для мого магазину кави")
        val snapshot = runBlocking { visual.snapshotFor(answer.id)!! }
        assertEquals("GENERATE_IMAGE", snapshot.intent)
        assertNull(snapshot.characterId)
        assertFalse(imageBodies().single().contains("Subject: Ann"))
        assertNull("a generic artifact is not Ann's photo", runBlocking { referenceHistory.resolve(a, "", characterOnly = true).primary })
    }

    @Test
    fun semanticEnvironmentRequestInsideCharacterChatExecutesGenericImage() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        worldDecision = JSONObject().put("action", "GENERATE_GENERIC")
        val answer = send(a, "Згенеруй фото міста")
        assertEquals("Completed", answer.status)
        assertEquals("GENERATE_IMAGE", meta(answer).getJSONObject("route").getString("intent"))
        assertNull(runBlocking { visual.snapshotFor(answer.id)!! }.characterId)
        assertFalse(imageBodies().single().contains("Subject: Ann"))
        assertNull(runBlocking { referenceHistory.resolve(a, "", characterOnly = true).primary })
    }

    @Test
    fun missingImageModelIsReportedNotFaked() {
        runBlocking { prefs.set("imageModel", "") }
        runBlocking { prefs.set(ImageRoutingMode.KEY, ImageRoutingMode.SEPARATE_GENERATOR.name) }
        val c = chat(Conversation())
        val answer = send(c, "намалюй кота астронавта")
        assertEquals("[]", answer.images)
        assertEquals("", answer.text)
        val failure = meta(answer).getJSONObject("imageFailure")
        assertTrue(failure.getBoolean("noImageModel"))
        assertEquals("GENERATE_IMAGE", failure.getString("intent"))
        // Retry after choosing a model produces the image in the same message.
        runBlocking { prefs.set("imageModel", "or|openai/gpt-image-2.5-flare") }
        assertNull(runBlocking { engine.retryImage(answer.id) })
        assertEquals(1, JSONArray(runBlocking { dao.message(answer.id)!! }.images).length())
    }

    /** IMG-75 (backup 2026-10-26, 20:19): a failed retry of the missing picture never turns a reply with delivered pictures into Failed. */
    @Test
    fun aFailedRetryKeepsTheDeliveredPicturesAndTheTurnCompleted() {
        val c = chat(Conversation())
        val answer = send(c, "намалюй кота астронавта")
        assertEquals(1, JSONArray(answer.images).length())
        // The turn's other picture failed: its card stays on the reply.
        runBlocking { dao.save(dao.message(answer.id)!!.copy(meta = meta(answer).put("imageFailure", JSONObject()
            .put("kind", "ProviderError").put("message", "provider failed").put("intent", "GENERATE_IMAGE")).toString())) }
        failImages = true
        assertNotNull(runBlocking { engine.retryImage(answer.id) })
        val after = runBlocking { dao.message(answer.id)!! }
        assertEquals("Completed", after.status)
        assertEquals(answer.images, after.images)
        assertEquals("", after.diagnostics)
        assertTrue("the failed picture keeps its card", meta(after).has("imageFailure"))
    }

    @Test
    fun imageModeInCharacterChatIsACharacterPhoto() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        val answer = send(a, "дівчина та сама", force = true)
        assertEquals("CHARACTER_PHOTO", meta(answer).getJSONObject("visual").getString("intent"))
        assertTrue(imageBodies().single().contains("Subject: Ann"))
    }
}
