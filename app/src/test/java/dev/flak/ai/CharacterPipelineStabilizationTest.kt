package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.estimateTokens
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.RecordedRequest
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
 * Character chat pipeline stabilization (sections 1-8): photo-offer state machine, autonomous
 * photo path, reference resolution, error taxonomy, context optimization and telemetry — exercised
 * through the real engine, router and HTTP, with wording that is not hardcoded in production.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterPipelineStabilizationTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var visualEngine: VisualEngine
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = mutableListOf<String>()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun serve(handler: (RecordedRequest, String) -> MockResponse) {
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            synchronized(bodies) { bodies += body }
            handler(r, body)
        }
    }

    private fun chat(c: Conversation, text: String): String = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        synchronized(bodies) { bodies.lastOrNull { runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) }.orEmpty() }
    }

    private fun sse(text: String) = TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]")

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun toolCall(args: String) =
        TestServer.sse(
            JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                JSONObject().put("index", 0).put("id", "call_1").put("function", JSONObject().put("name", "generate_character_image").put("arguments", args))))))).toString(),
            Fixtures.finish("tool_calls"),
            "[DONE]",
        )

    private fun lastAssistant(c: Conversation): Message = runBlocking { dao.history(c.id).last { it.role == "assistant" } }

    private fun storeOffer(c: Conversation, scene: String = "walking by the river", photoType: String = "PORTRAIT") = runBlocking {
        val trigger = Message(conversationId = c.id, role = "user", text = "Як справи?")
        dao.save(trigger)
        // An offer stored by a build before the rows became its one record (MediaLedger, docs/CHARACTER_ENGINE.md § 4.1):
        // such data must never make a photo and is dropped at the next turn.
        visual.save(dev.flak.ai.data.VisualState(conversationId = c.id, pendingProposal = JSONObject().put("kind", "PHOTO_OFFER").put("afterUserMessageId", trigger.id)
            .put("photoType", photoType).put("scene", scene).put("outfit", "blue jacket").put("location", "riverside").toString()))
        assertEquals("PHOTO_OFFER", JSONObject(visual.state(c.id)!!.pendingProposal).getString("kind"))
    }

    // ---------------------------------------------------------------- section 5: context

    /**
     * A short ordinary turn must not carry the image-pipeline's own configuration (visual identity
     * sheet, image style/rules, photo behavior) or long situational sections irrelevant to the
     * turn — while the persona core, canon and state always stay.
     */
    @Test
    fun shortTextTurnDropsMediaAndIrrelevantLongSectionsButKeepsThePersonaCore() {
        val photoBehavior = "PHOTO_BEHAVIOR_MARKER: ".plus("надсилай селфі спонтанно, улюблені ракурси, дзеркало, ранкове світло. ".repeat(12))
        val visualIdentity = "VISUAL_IDENTITY_MARKER: ".plus("{\"character_design\":{\"hair\":\"long chestnut\", \"skin\":\"fair\"}}".plus(" детальні пропорції та риси обличчя. ".repeat(12)))
        val imageRules = "IMAGE_RULES_MARKER: ".plus("стиль зображень, камера, освітлення, заборони. ".repeat(12))
        val additional = "ADDITIONAL_GARDENING_MARKER: обговорюємо тільки садівництво та кімнатні рослини, полив, пересадка, добрива. ".repeat(10)
        val goals = "Мета Character 2 — щовечора готувати нові страви та вивчати французьку кухню, книги та плани на подорожі GOALS_MARKER.".repeat(3)
        val c = runBlocking {
            characters.save(Character(
                id = "ctx", name = "Character 2", memoryMode = "OFF", instructionMode = "advanced",
                instructions = "Завжди жартуй добре.",
                instructionSections = JSONObject()
                    .put("CORE_IDENTITY", "Ти Character 2 — жива дівчина з Львова CORE_MARKER.")
                    .put("PERSONALITY", "Жива, іронічна, тепла.")
                    .put("PHOTO_BEHAVIOR", photoBehavior)
                    .put("VISUAL_IDENTITY", visualIdentity)
                    .put("IMAGE_RULES", imageRules)
                    .put("ADDITIONAL", additional)
                    .toString(),
                profile = JSONObject()
                    .put("identity", "Character 2, 24 роки")
                    .put("personality", "тепла, іронічна")
                    .put("goals", goals)
                    .put("likes", "кава, книги")
                    .toString(),
                canon = "Character 2 виросла в Одесі CANON_MARKER.",
            ))
            Conversation.character(characters.character("ctx")!!).also { dao.save(it) }
        }
        serve { _, _ -> sse("Привіт!)") }
        chat(c, "привіт")
        val assembled = runBlocking { assembler.assemble(resolver.resolve(c.id), ContextAssembler.Options(model = "test")) }
        val system = assembled.system
        // Everything in core instructions and canon travels on every turn; situational likes/goals and media sections stay out on generic greetings.
        listOf("You are Character 2", "CORE_MARKER", "CANON_MARKER", "Завжди жартуй добре.", "Local time:", "ADDITIONAL_GARDENING_MARKER").forEach {
            assertTrue("the character's own definition must survive: $it", system.contains(it))
        }
        listOf("кава, книги", "GOALS_MARKER").forEach {
            assertFalse("background profile field stays out on unrelated greeting: $it", system.contains(it))
        }
        listOf("PHOTO_BEHAVIOR_MARKER", "VISUAL_IDENTITY_MARKER", "IMAGE_RULES_MARKER").forEach {
            assertFalse("media section must not ride a chat turn: $it", system.contains(it))
        }
        val report = assembled.report
        assertEquals("media instructions never enter a chat turn", 0, report.sections["mediaInstructions"])
        assertTrue("core instructions contribute", (report.sections["coreInstructions"] ?: 0) > 0)
        assertTrue("canon contributes", (report.sections["canon"] ?: 0) > 0)
        assertTrue("history contributes", (report.sections["recentHistory"] ?: 0) > 0)
        // Measured before/after for the report: the old composition carried every section on every
        // turn; the optimized one carries core + short sections only.
        val excluded = listOf(photoBehavior, visualIdentity, imageRules, additional, goals)
        val before = report.approxTokens + excluded.sumOf { estimateTokens(it) + 8 }
        println("CONTEXT short turn: before≈$before tokens, after=${report.approxTokens} tokens, saved≈${before - report.approxTokens}")
        assertTrue("optimization must remove the bulk (before≈$before, after=${report.approxTokens})", report.approxTokens < before - 300)
    }

    /** Core profile fields travel on every turn, while situational goals surface only on topical match. */
    @Test
    fun aLongProfileSectionTravelsOnEveryTopic() {
        val values = "Цінності Character 2 — щирість і підтримка VALUES_MARKER.".repeat(3)
        val goals = "Мета Character 2 — щовечора готувати нові страви та вивчати французьку кухню GOALS_MARKER, а ще плани на подорожі та книги.".repeat(3)
        val c = runBlocking {
            characters.save(Character(
                id = "ctx2", name = "Character 2", memoryMode = "OFF", instructionMode = "advanced",
                instructionSections = JSONObject().put("CORE_IDENTITY", "Ти Character 2.").toString(),
                profile = JSONObject().put("identity", "Character 2").put("values", values).put("goals", goals).toString(),
            ))
            Conversation.character(characters.character("ctx2")!!).also { dao.save(it) }
        }
        serve { _, _ -> sse("Добре.") }
        fun systemFor(text: String): String = runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = text))
            assembler.assemble(resolver.resolve(c.id), ContextAssembler.Options(model = "test")).system
        }
        for (turn in listOf("що готуєш на вечерю?", "яка твоя улюблена машина?", "що ще готуєш з французької кухні?")) {
            assertTrue(turn, systemFor(turn).contains("VALUES_MARKER"))
        }
        assertFalse("off-topic turn hides Goals", systemFor("яка твоя улюблена машина?").contains("GOALS_MARKER"))
        assertTrue("topical turn surfaces Goals", systemFor("що ще готуєш з французької кухні?").contains("GOALS_MARKER"))
    }

    // ---------------------------------------------------------------- section 1: photo offer

    /** Natural consents to a Character's own offer stay conversation: the offer is never a pending media intent. */
    @Test
    fun naturalConsentsToACharacterOfferStayConversation() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var imageCalls = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imageCalls++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("\"role\":\"tool\"") -> sse("Ось!")
                else -> sse("Добре.)")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "offer1", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("offer1")!!).also { dao.save(it) }
        }
        // "так", "давай зай", and a paraphrase — each against its own freshly stored offer.
        listOf("так", "давай зай", "ну авжеж, надсилай").forEachIndexed { index, consent ->
            storeOffer(c, scene = "scene number $index")
            chat(c, consent)
            val answer = lastAssistant(c)
            assertEquals("consent «$consent» stays text", "[]", answer.images)
            assertEquals("Completed", answer.status)
            assertFalse(runBlocking { visual.state(c.id)!!.pendingProposal }.contains("PHOTO_OFFER"))
        }
        assertEquals("no image request for any consent", 0, imageCalls)
    }

    /** Rejection and an unrelated reply never generate; both close the one-turn window. */
    @Test
    fun photoOfferRejectionAndUnrelatedReplyCloseTheWindowWithoutGenerating() {
        var imageCalls = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imageCalls++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", png()))).toString()) }
                body.contains("\"role\":\"tool\"") -> sse("Ок.")
                body.contains("як погода") -> sse("Тепло і сонячно!")
                else -> sse("Добре.")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "offer2", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("offer2")!!).also { dao.save(it) }
        }
        storeOffer(c)
        chat(c, "не треба, не надсилай")
        assertEquals("a decline never spends a provider request", 0, imageCalls)
        assertEquals("{}", runBlocking { visual.state(c.id)!!.pendingProposal })
        storeOffer(c)
        chat(c, "як погода за вікном?")
        assertEquals("an unrelated reply never spends a provider request", 0, imageCalls)
        assertEquals("the window closes on an unrelated turn", "{}", runBlocking { visual.state(c.id)!!.pendingProposal })
    }

    /** An explicit new request wins over a live offer: it executes on its own terms and the offer expires unused. */
    @Test
    fun explicitNewRequestWinsOverALiveOfferWithoutConsumingIt() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var imagePrompt = ""
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imagePrompt = body; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_SCENE_BRIEF") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                    JSONObject().put("role", "assistant").put("content", JSONObject().put("photo_type", "PORTRAIT").put("location", "the kitchen").toString())))).toString())
                else -> sse("Ось!")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "offer3", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("offer3")!!).also { dao.save(it) }
        }
        storeOffer(c, scene = "walking by the river")
        chat(c, "зроби фото на кухні")
        val answer = lastAssistant(c)
        assertEquals(1, JSONArray(answer.images).length())
        assertTrue("the explicit request's own scene wins", imagePrompt.contains("kitchen"))
        assertFalse("the offered scene must not leak into the explicit request", imagePrompt.contains("river"))
        assertEquals("the unused offer expires with the turn", "{}", runBlocking { visual.state(c.id)!!.pendingProposal })
    }

    /** A bare consent never executes a Character offer, even when the semantic decision is unavailable. */
    @Test
    fun aConsentNeverExecutesACharacterOfferEvenWithoutTheSemanticDecision() {
        TestServer.semanticFixture = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var imageCalls = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imageCalls++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_TURN_DECISION") -> MockResponse().setResponseCode(500)
                else -> sse("Ось!)")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "offer4", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("offer4")!!).also { dao.save(it) }
        }
        storeOffer(c)
        chat(c, "давай")
        val answer = lastAssistant(c)
        assertEquals("«давай» continues the conversation", "[]", answer.images)
        assertEquals("Completed", answer.status)
        assertEquals("Ось!)", answer.text)
        assertFalse(runBlocking { visual.state(c.id)!!.pendingProposal }.contains("PHOTO_OFFER"))
        assertEquals(0, imageCalls)
    }

    // ---------------------------------------------------------------- section 2: autonomous path

    /**
     * The character's own photo impulse during ordinary conversation must not read the user's
     * text as an image-reference selector: a demonstrative phrase that matches nothing delivered
     * ("те фото з гори") used to kill the whole autonomous turn with ReferentNotFound before any
     * provider call, and a matching phrase could silently promote a discussed old image into the
     * new photo's base. The autonomous photo follows the character's own tool scene instead.
     */
    @Test
    fun autonomousPhotoDoesNotTreatConversationalTextAsAnImageReference() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val imagePrompts = mutableListOf<String>()
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imagePrompts += body; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("CHARACTER_SCENE_BRIEF") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                    JSONObject().put("role", "assistant").put("content", JSONObject().put("photo_type", "SELFIE").put("location", "the kitchen").toString())))).toString())
                body.contains("\"role\":\"tool\"") -> sse("Ось фото!)")
                else -> toolCall("""{"photo_type":"PORTRAIT","scene_intent":"at the climbing gym","purpose":"sharing the moment","user_requested":false}""")
            }
        }
        val c = runBlocking {
            // Zero minimum interval: the test delivers a photo seconds before the autonomous
            // impulse, and the 30-minute NATURAL interval gate must not be the subject here —
            // the reference-resolution behavior is.
            characters.save(Character(id = "auto1", name = "Character 2", memoryMode = "OFF",
                photoAutonomy = "CUSTOM", photoConfig = "{\"minimumPhotoInterval\":0}"))
            Conversation.character(characters.character("auto1")!!).also { dao.save(it) }
        }
        // Turn 1: a delivered photo establishes history (kitchen scene).
        chat(c, "скинь фото")
        assertEquals(1, imagePrompts.size)
        val deliveredImage = JSONArray(lastAssistant(c).images).getString(0)
        // Turn 2: ordinary conversation discussing "те фото з гори" — nothing mountain-like was
        // ever delivered; the model still decides on its own to send a photo.
        chat(c, "розкажи про те фото з гори")
        val answer = lastAssistant(c)
        assertEquals("Completed", answer.status)
        assertEquals("IMG-10: the impulse is held for user agreement, not delivered", 1, imagePrompts.size)
        assertFalse("no autonomous failure may be recorded", JSONObject(answer.meta).has("autonomousImageFailure"))
        assertFalse("no invented completed photo", JSONObject(answer.meta).has("visual"))
        assertEquals("no phantom delivered artifact", "[]", answer.images)
        assertEquals("the offer never substitutes the previously delivered reference", deliveredImage,
            runBlocking { visual.state(c.id)!!.activeImage })
    }

    // ---------------------------------------------------------------- section 3: references

    /** A genuinely missing explicit reference still fails with the correct ReferentNotFound. */
    @Test
    fun missingExplicitReferenceStillFailsWithReferentNotFound() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var imageCalls = 0
        serve { r, _ ->
            when {
                r.path!!.contains("/images") -> { imageCalls++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                else -> sse("Ось!")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "ref1", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("ref1")!!).also { dao.save(it) }
        }
        chat(c, "скинь фото")
        assertEquals(1, imageCalls)
        chat(c, "зміни друге фото")
        val answer = lastAssistant(c)
        assertEquals("Failed", answer.status)
        assertEquals("[]", answer.images)
        assertEquals(ErrorKind.ReferentNotFound.name, JSONObject(answer.meta).getJSONObject("imageFailure").getString("kind"))
        assertEquals("the failed explicit request never reaches the provider", 1, imageCalls)
    }

    // ---------------------------------------------------------------- section 4: error taxonomy

    /** A user-requested photo held by the character's own photo policy shows ITS reason — never "provider returned nothing". */
    @Test
    fun photoPolicyHoldOnUserRequestShowsItsOwnReasonNotProviderEmpty() {
        var imageCalls = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imageCalls++; MockResponse().setBody("{}") }
                body.contains("CHARACTER_SCENE_BRIEF") -> MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message",
                    JSONObject().put("role", "assistant").put("content", JSONObject().put("photo_type", "ENVIRONMENT").toString())))).toString())
                else -> sse("Добре.")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "policy1", name = "Character 2", memoryMode = "OFF",
                photoAutonomy = "CUSTOM", photoConfig = "{\"allowEnvironmentPhotos\":false}"))
            Conversation.character(characters.character("policy1")!!).also { dao.save(it) }
        }
        chat(c, "покажи фото що навколо тебе")
        val answer = lastAssistant(c)
        assertEquals("the held request never reaches the provider", 0, imageCalls)
        assertEquals("Failed", answer.status)
        val failure = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertEquals(ErrorKind.PhotoPolicyHold.name, failure.getString("kind"))
        assertTrue(failure.getString("message").contains("disabled in character settings"))
        val view = FailurePresenter.present(NormalizedError(ErrorKind.PhotoPolicyHold, failure.getString("message")), FailureOperation.IMAGE)
        assertEquals(dev.flak.ai.domain.FailureCategory.PHOTO_POLICY, view.category)
        assertTrue("the explanation names the real cause", view.explanation.contains("налаштуваннях"))
        assertFalse("no retry advice for a cause retrying cannot lift", view.explanation.contains("Спробуйте ще раз"))
    }

    /** An autonomous photo held by the conversation limit reaches the model with its own reason and is never a failure. */
    @Test
    fun photoLimitHoldIsRelayedWithItsOwnReasonAndNeverAFailure() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var imageCalls = 0
        val toolTurns = mutableListOf<String>()
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imageCalls++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("\"role\":\"tool\"") -> { synchronized(toolTurns) { toolTurns += body }; sse("Сьогодні вже досить фото — давай трохи згодом?)") }
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"a cozy moment at home","purpose":"sharing","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "policy2", name = "Character 2", memoryMode = "OFF",
                photoAutonomy = "CUSTOM", photoConfig = "{\"maximumPhotosPerConversation\":1,\"allowSpontaneousPhotos\":true,\"allowCharacterInitiatedPhotos\":true}"))
            Conversation.character(characters.character("policy2")!!).also { dao.save(it) }
        }
        chat(c, "Надішли селфі")
        assertEquals(1, imageCalls)
        chat(c, "як минув день?")
        val answer = lastAssistant(c)
        assertEquals("Completed", answer.status)
        assertEquals("[]", answer.images)
        assertFalse(JSONObject(answer.meta).has("autonomousImageFailure"))
        assertFalse(JSONObject(answer.meta).has("imageFailure"))
        val lastTool = synchronized(toolTurns) { toolTurns.last() }
        assertTrue("the model sees the real limit reason", lastTool.contains("photo limit for this conversation reached"))
        assertTrue("the hold is telemetried with its own reason", JobLog.events.any { it.startsWith("AUTONOMOUS_PHOTO_HELD") && it.contains("photo limit") })
        assertFalse("a held autonomous photo is not stored as a pending offer", JSONObject(runBlocking { visual.state(c.id)?.pendingProposal ?: "{}" }).optString("kind") == "PHOTO_OFFER")
        assertEquals(1, imageCalls)
    }

    /** A real provider empty response and a moderation rejection keep their own kinds — never folded together. */
    @Test
    fun providerEmptyResponseAndModerationKeepTheirOwnKinds() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var mode = "empty"
        serve { r, body ->
            when {
                r.path!!.contains("/images") ->
                    if (mode == "empty") MockResponse().setBody("{\"data\":[]}")
                    else MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your request was rejected by the safety system.","code":"moderation_blocked"}}""")
                body.contains("\"role\":\"tool\"") -> sse("Ой.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at home","purpose":"sharing","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "tax1", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("tax1")!!).also { dao.save(it) }
        }
        // IMG-10: exercise real service failures on authorized requests, not unsolicited photos.
        chat(c, "Скинь фото")
        var failure = JSONObject(lastAssistant(c).meta).getJSONObject("imageFailure")
        assertEquals("a real provider empty response is EmptyResponse", ErrorKind.EmptyResponse.name, failure.getString("kind"))

        mode = "moderation"
        chat(c, "Скинь нове фото")
        failure = JSONObject(lastAssistant(c).meta).getJSONObject("imageFailure")
        assertEquals("moderation is a provider content-policy rejection", "CONTENT_POLICY", failure.optString("imageKind"))
        assertNotEquals("never an internal FlaK bug", ErrorKind.InternalError.name, failure.getString("kind"))
    }

    // ---------------------------------------------------------------- section 6: isolation

    /** A pending photo offer is conversation state: it never reaches another character's context. */
    @Test
    fun photoOffersNeverCrossBetweenCharacterChats() {
        val a = runBlocking {
            characters.save(Character(id = "isoA", name = "Анна", memoryMode = "OFF"))
            Conversation.character(characters.character("isoA")!!).also { dao.save(it) }
        }
        val b = runBlocking {
            characters.save(Character(id = "isoB", name = "Біла", memoryMode = "OFF"))
            Conversation.character(characters.character("isoB")!!).also { dao.save(it) }
        }
        runBlocking { dao.save(Message(conversationId = b.id, role = "user", text = "привіт")) }
        // Her offer is her line in her chat (docs/CHARACTER_ENGINE.md § 4.1), not a stored proposal.
        runBlocking {
            dao.save(Message(conversationId = a.id, role = "user", text = "Як справи?"))
            dao.save(Message(conversationId = a.id, role = "assistant", status = "Completed", text = "Хочеш, скину фото SECRET_OFFER_SCENE_RIVERSIDE?"))
            dao.save(Message(conversationId = a.id, role = "user", text = "Почекай"))
        }
        val requestA = runBlocking { assembler.assemble(resolver.resolve(a.id), ContextAssembler.Options(model = "test")) }
        val requestB = runBlocking { assembler.assemble(resolver.resolve(b.id), ContextAssembler.Options(model = "test")) }
        assertTrue("the owner chat sees its own offer", requestA.turns.any { it.text.contains("SECRET_OFFER_SCENE_RIVERSIDE") })
        assertFalse("another character's chat must never see the offer", requestB.system.contains("SECRET_OFFER_SCENE_RIVERSIDE") ||
            requestB.turns.any { it.text.contains("SECRET_OFFER_SCENE_RIVERSIDE") })
    }
}
