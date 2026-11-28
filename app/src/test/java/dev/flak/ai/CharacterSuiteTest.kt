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
import dev.flak.ai.domain.character.MemoryConsolidator
import dev.flak.ai.domain.background.GenerationActionReceiver
import dev.flak.ai.domain.background.GenerationRuntime
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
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

/** Character quality regression scenarios (spec §89), exercised through the real engine and HTTP. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterSuiteTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine
    @Inject lateinit var runtime: GenerationRuntime
    @Inject lateinit var generationJobs: GenerationJobDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var visualEngine: dev.flak.ai.domain.visual.VisualEngine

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
        val before = synchronized(bodies) { bodies.size }
        withTimeout(15_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            // Continuity bookkeeping runs after the answer; let it settle so tests do not race it.
            engine.background.first { it == 0 }
        }
        // Image requests are multipart; direct image turns send no streamed chat request at all.
        // A long chat also compacts in the background; that summary request is not the answer's.
        synchronized(bodies) { bodies.drop(before).firstOrNull { runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) && !it.contains("Update the earlier-conversation summary") }.orEmpty() }
    }

    private fun sse(text: String) = TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]")

    /**
     * The chat's open media item as its rows say (docs/CHARACTER_ENGINE.md § 4.1): the stored proposal these tests read before
     * is gone; what they check — which failed photo a consent can take up, and only on the next turn — is read here.
     */
    private fun openItem(c: Conversation): dev.flak.ai.domain.visual.MediaItem? = runBlocking {
        visualEngine.mediaItem(dev.flak.ai.domain.context.ConversationScope.CharacterChat(c, characters.character(c.ownerId!!)!!, null, null), null)
    }

    @Test
    fun test1_memorySurvivesLongConversationAndRestart() {
        serve { _, body ->
            if (body.contains("You maintain long-term memory"))
                MockResponse().setBody(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content",
                        """{"memories":[{"content":"User's favorite drink is coffee","type":"PREFERENCE","certainty":"CONFIRMED","importance":4,"source_quote":"My favorite drink is coffee"}]}""")))).toString()
                )
            else sse("Noted!")
        }
        val c = runBlocking {
            characters.save(Character(id = "m", name = "Mia", memoryMode = "AUTOMATIC"))
            Conversation.character(characters.character("m")!!).also { dao.save(it) }
        }
        chat(c, "My favorite drink is coffee.")
        runBlocking { withTimeout(10_000) { while (memory.active("CHARACTER", "m").isEmpty()) kotlinx.coroutines.delay(20) } }
        // Long conversation: 150 unrelated messages push the fact far out of the history window.
        runBlocking { repeat(150) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "small talk $i", created = System.currentTimeMillis() + i)) } }
        // "Restart": nothing is held in memory by UI objects; the next request is rebuilt from Room.
        val body = chat(c, "What should I drink this morning? Maybe coffee?")
        // MEM-16 (the user, 2026-10-24: asked to swear, they do it «лиш одне наступне повідомлення і все»): a preference of his,
        // from his own line, travels with every turn — also while that line still travels verbatim (CTX-01).
        assertTrue(body, body.contains("User's favorite drink is coffee"))
        // After a restart the memory is read from Room: a request without the original line carries it.
        val memoryOnly = runBlocking { memory.active("CHARACTER", "m") }
        assertEquals("User's favorite drink is coffee", memoryOnly.single().content)
    }

    @Test
    fun test2_canonSurvivesHundredMessages() {
        serve { _, _ -> sse("ok") }
        val c = runBlocking {
            characters.save(Character(id = "r", name = "Rin", canon = "Rin dislikes rain.", memoryMode = "OFF"))
            Conversation.character(characters.character("r")!!).also { dao.save(it) }
        }
        runBlocking { repeat(100) { i -> dao.save(Message(conversationId = c.id, role = if (i % 2 == 0) "user" else "assistant", text = "message $i ".repeat(40), created = System.currentTimeMillis() + i)) } }
        assertTrue(chat(c, "How is the weather?").contains("Rin dislikes rain."))
    }

    @Test
    fun test3_tiredAndEnergeticStatesProduceDifferentContext() {
        serve { _, _ -> sse("ok") }
        val c = runBlocking {
            characters.save(Character(id = "t", name = "Tom", memoryMode = "OFF"))
            characters.save(CharacterState(characterId = "t", state = """{"mood":"tired","energy":0.1}""", lastInteractionAt = System.currentTimeMillis()))
            Conversation.character(characters.character("t")!!).also { dao.save(it) }
        }
        val tired = chat(c, "Hi")
        runBlocking { characters.save(characters.state("t")!!.copy(state = """{"mood":"excited","energy":0.95}""", lastInteractionAt = System.currentTimeMillis())) }
        val energetic = chat(c, "Hi again")
        assertTrue(tired.contains("energy: very low"))
        assertTrue(energetic.contains("energy: very high"))
    }

    @Test
    fun test8_customInstructionIsVerbatimAndNoAssistantDefaultsAreAdded() {
        serve { _, _ -> sse("Fine.") }
        val rule = "Do not end every answer with a question."
        val c = runBlocking {
            characters.save(Character(id = "q", name = "Quinn", instructions = rule, memoryMode = "OFF"))
            Conversation.character(characters.character("q")!!).also { dao.save(it) }
        }
        val body = JSONObject(chat(c, "Hello"))
        val system = body.getJSONArray("messages").getJSONObject(0)
        assertEquals("system", system.getString("role"))
        val text = system.getString("content")
        assertTrue(text.contains(rule))
        listOf("helpful assistant", "Ask a follow-up", "end with a question").forEach { assertFalse("app added default behaviour: $it", text.contains(it, ignoreCase = true)) }
        // The user's words are sent literally as the last message.
        val messages = body.getJSONArray("messages")
        assertEquals("Hello", messages.getJSONObject(messages.length() - 1).getString("content"))
    }

    /**
     * «Лише на прохання» (PhotoAutonomy.OFF) is a hard rule: on ordinary turns the character never
     * starts a photo, even when the model calls the photo tool on its own. The user's own request
     * still produces exactly one photo.
     */
    @Test
    fun onRequestOnlyTheCharacterNeverStartsAPhotoItself() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val imagesCalls = java.util.concurrent.atomic.AtomicInteger()
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imagesCalls.incrementAndGet()
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                // The re-ask after her held call (ROUTE-25): a model that answers in text once told so.
                body.contains("\"role\":\"tool\"") || body.contains("FlaK keeps your photo") -> sse("Добре)")
                // A model that wants to send a photo on every turn, asked or not.
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"a cozy moment at home","purpose":"sharing the moment"}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "req", name = "Ola", memoryMode = "OFF", photoAutonomy = dev.flak.ai.data.PhotoAutonomy.OFF.name))
            Conversation.character(characters.character("req")!!).also { dao.save(it) }
        }
        listOf("Привіт, як ти?", "Розкажи, що робиш", "Мені сумно без тебе", "Добраніч)").forEach { chat(c, it) }
        assertEquals("no photo on ordinary turns", 0, imagesCalls.get())
        runBlocking { dao.history(c.id) }.filter { it.role == "assistant" }.forEach {
            assertEquals("[]", it.images)
            assertEquals("Completed", it.status)
        }
        chat(c, "Надішли своє селфі")
        assertEquals("the user's own request still gets its photo", 1, imagesCalls.get())
    }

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

    @Test
    fun test5_photoFailureIsReportedThenRetryUsesOnlyOwnReferences() {
        var failImages = true
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        serve { r, body ->
            when {
                r.path!!.contains("/images") ->
                    if (failImages) MockResponse().setResponseCode(503).setBody("""{"error":{"message":"image backend overloaded"}}""")
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("\"role\":\"tool\"") -> sse("Here I am.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at the cafe","purpose":"user asked"}""")
            }
        }
        val refA = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/refA.png").apply { parentFile!!.mkdirs(); writeBytes(png()) }
        val refB = File(refA.parentFile, "refB.png").apply { writeBytes(png()) }
        val c = runBlocking {
            characters.save(Character(id = "A", name = "Ann", memoryMode = "OFF"))
            characters.save(Character(id = "B", name = "Bea", memoryMode = "OFF"))
            characters.save(CharacterReference(id = "ra", characterId = "A", path = refA.absolutePath, role = "PRIMARY"))
            characters.save(CharacterReference(id = "rb", characterId = "B", path = refB.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character("B")!!).also { dao.save(it) }
        }
        chat(c, "Send me a selfie please")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("[]", answer.images)
        assertEquals("Failed", answer.status)
        val failure = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertTrue(failure.toString(), failure.getString("message").contains("overloaded") || failure.getString("raw").contains("overloaded"))

        failImages = false
        assertNull(runBlocking { engine.retryPhoto(answer.id) })
        val retried = runBlocking { dao.message(answer.id)!! }
        assertEquals(1, JSONArray(retried.images).length())
        assertFalse(JSONObject(retried.meta).has("imageFailure"))
        assertEquals("RETRY", JSONObject(retried.meta).getJSONObject("visual").getString("requestKind"))
        val photo = runBlocking { characters.recentPhotos("B", 5).single() }
        val refs = JSONArray(photo.referenceIds)
        for (i in 0 until refs.length()) assertEquals("rb", refs.getString(i))
        assertTrue(runBlocking { characters.recentPhotos("A", 5) }.isEmpty())
    }

    /**
     * Device fail (RC10 verification): two minutes after a delivered photo, the character's own
     * next photo impulse was held by the interval policy ("a photo was sent recently",
     * offerable=true) — a decision, not a failure — but executeToolImage threw ImageEmptyResult on
     * the empty outcome, the engine recorded AUTONOMOUS_IMAGE_FAILED/EmptyResponse and fed the
     * model a generic fallback, so the character told the user a false technical-failure story
     * ("фото не дійшло, щось заглючило") instead of relaying the real outcome and inviting the
     * stored offer's confirmation. The policy hold must reach the model as the tool result; the
     * held request never reaches the provider; the user's next consent delivers the offered photo.
     */
    @Test
    fun aPolicyHeldAutonomousPhotoIsADecisionTheModelSeesNotAFailure() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        val imagesCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val toolTurns = mutableListOf<String>()
        val decisions = mutableListOf<String>()
        // The decision is this test's own script, read off the conversation, never the production router's words.
        TestServer.semanticFixture = false
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imagesCalls.incrementAndGet()
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("\"role\":\"tool\"") && !body.contains("CHARACTER_TURN_DECISION") -> {
                    synchronized(toolTurns) { toolTurns += body }
                    // The model reacts to the REAL outcome it now sees in the tool result.
                    if (body.contains("not_sent")) sse("Фото щойно надсилала — давай трохи згодом?)") else sse("Ось фото!)")
                }
                // The script's own reading of the turn, independent of FlaK's routing: her words put the photo off, so «Давай» agrees to later.
                body.contains("CHARACTER_TURN_DECISION") -> {
                    synchronized(toolTurns) { decisions += body }
                    MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant")
                        .put("content", (if (body.contains("давай трохи згодом")) JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE").put("user_quote", "")
                            else Fixtures.characterDecision(body)).toString())))).toString())
                }
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"a cozy moment at home","purpose":"showing the moment"}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "P", name = "Pia", memoryMode = "OFF", photoAutonomy = dev.flak.ai.data.PhotoAutonomy.NATURAL.name))
            Conversation.character(characters.character("P")!!).also { dao.save(it) }
        }
        chat(c, "Надішли селфі")
        assertEquals(1, imagesCalls.get())
        chat(c, "Дааай зай)")
        val held = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("Completed", held.status)
        assertEquals("[]", held.images)
        assertFalse("a policy hold is not an autonomous failure", JSONObject(held.meta).has("autonomousImageFailure"))
        assertFalse(JSONObject(held.meta).has("imageFailure"))
        assertEquals("the held request never reaches the provider", 1, imagesCalls.get())
        val lastToolTurn = synchronized(toolTurns) { toolTurns.last() }
        assertTrue("the model must see the real hold, not a generic fallback", lastToolTurn.contains("\\\"status\\\":\\\"not_sent\\\""))
        assertTrue(lastToolTurn.contains("a photo was sent recently"))
        // The concrete offer is stored for the next user turn's confirmation.
        assertFalse("a held autonomous photo is never stored as a pending offer", JSONObject(runBlocking { visual.state(c.id)?.pendingProposal ?: "{}" }).optString("kind") == "PHOTO_OFFER")
        // ROUTE-25 (the user, 2026-11-10; the independent verify of 8.4.8): a photo the interval held is no photo FlaK keeps for her —
        // the interval and the limit are the user's spend controls, and a kept photo would pass them.
        assertFalse("the interval keeps nothing", JSONObject(held.meta).has("photoOffer"))
        // Her words of the photo bring «Давай» to the decision, told that words putting it off leave the turn as any other: she put it
        // off, so «Давай» agrees to later and makes nothing.
        chat(c, "Давай")
        val reply = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        val told = synchronized(toolTurns) { decisions.lastOrNull() }
        assertNotNull("her words of the photo reach the decision", told)
        assertTrue(told!!, told.contains("puts it off for later, turns it down"))
        assertEquals("Completed", reply.status)
        assertEquals("TEXT_RESPONSE", JSONObject(reply.meta).optJSONObject("route")?.optString("intent"))
        assertEquals("nothing made on agreeing to later", 1, imagesCalls.get())
    }

    /**
     * dev.20 sections 20-21: after a real CONTENT_POLICY block, the character's own reply may offer
     * a compatible alternative; if the user's NEXT turn agrees — in their own words, never the
     * literal phrase used here — that acceptance must resolve through ordinary conversational
     * context (the model deciding to call the photo tool again), not a keyword classifier, and must
     * produce EXACTLY ONE new provider request with correct retryOf/derivedFrom lineage back to the
     * failed action, replaying its own scene/identity rather than starting fresh.
     */
    @Test
    fun aBlockedPhotoProposalIsAcceptedThroughOrdinaryConversationWithExactlyOneRetryAndCorrectLineage() {
        // The old shared mock recognized only «спробуй ще раз», not this scenario's wording.
        // Script the semantic model's answer independently of the production router; exercise the
        // actual decision -> replay -> serialized HTTP -> persisted result path below.
        TestServer.semanticFixture = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var imagesCalls = 0
        serve { r, body ->
            when {
                body.contains("CHARACTER_TURN_DECISION") -> {
                    val retry = Fixtures.latestUserTurn(body) == "давай, спробуй іншим"
                    if (retry) assertTrue("the decision sees the refused photo", body.contains("Open media item: the latest photo attempt"))
                    // RETRY_PENDING and RETRY_FAILED are one action since the open media item replaced the stored proposal.
                    MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant")
                        .put("content", if (retry) "{\"action\":\"RETRY_FAILED\",\"depicts\":\"CHARACTER\"}" else Fixtures.characterDecision(body).toString())))).toString())
                }
                r.path!!.contains("/images") -> {
                    imagesCalls++
                    // The request is blocked (never reworded and resent); the proposal follows.
                    if (imagesCalls <= 1) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your request was rejected by the safety system.","code":"moderation_blocked"}}""")
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("\"role\":\"tool\"") -> sse("Ось!")
                // The FIRST turn's own "Покажи фото на пляжі" is an obvious, direct photo request —
                // routed straight to the image pipeline without ever involving the text model at all
                // (see ChatEngine's `imageRequested` fast path), so this branch is only ever hit by
                // the SECOND turn's ambiguous, conversational acceptance, where the text model itself
                // decides whether to call the photo tool.
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at the beach","purpose":"user asked","outfit":"summer dress","location":"beach","user_requested":true}""")
            }
        }
        val ref = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/prop.png").apply { parentFile!!.mkdirs(); writeBytes(png()) }
        val c = runBlocking {
            characters.save(Character(id = "prop", name = "Character 2", memoryMode = "OFF"))
            characters.save(CharacterReference(id = "rp", characterId = "prop", path = ref.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character("prop")!!).also { dao.save(it) }
        }
        chat(c, "Покажи фото на пляжі")
        val failedAnswer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("[]", failedAnswer.images)
        val failure = JSONObject(failedAnswer.meta).getJSONObject("imageFailure")
        assertEquals("CONTENT_POLICY", failure.getString("imageKind"))
        val failedRequestId = failure.getString("imageRequestId")
        assertTrue("the failed request must carry its own id forward", failedRequestId.isNotBlank())
        val pending = openItem(c) as dev.flak.ai.domain.visual.MediaItem.Undelivered
        assertEquals("the open item is the failed message", failedAnswer.id, pending.message.id)
        assertEquals(failedRequestId, pending.failure.getString("imageRequestId"))

        // Contract IMG-05 (the user, 2026-10-14): the refused request is not sent again unchanged. The user switches the chat's
        // generator, as on the device, and then agrees — in their own words, not the literal wording of production routing.
        runBlocking {
            val flare = dao.catalog(provider.id).first { it.id == "openai/gpt-image-2.5-flare" }
            dao.saveModels(listOf(flare.copy(id = "openai/alt-image", name = "Alt", raw = JSONObject(flare.raw).put("id", "openai/alt-image").toString())))
            dao.save(dao.conversation(c.id)!!.let { it.copy(chatConfig = it.config.copy(imageModel = "or|openai/alt-image").toJson()) })
        }
        chat(c, "давай, спробуй іншим")
        assertEquals("exactly one NEW request reaches the image provider on consent", 2, imagesCalls)
        val retried = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals(1, JSONArray(retried.images).length())
        val outcome = JSONObject(retried.meta).getJSONObject("visual")
        assertEquals("RETRY_CONSENT", outcome.getString("requestKind"))
        assertEquals("lineage must point back to the exact failed request", failedRequestId, outcome.getString("retryOf"))
        assertEquals(failedAnswer.id, outcome.getString("derivedFromMessageId"))
        // The delivered photo closes it.
        assertNull(openItem(c))
    }

    /**
     * The mirror case: the user's next turn declines (again, paraphrased) — the model must not call
     * the photo tool at all, meaning ZERO new provider calls, and the proposal's one-turn window
     * still closes so an unrelated later turn can never resurrect it.
     */
    @Test
    fun decliningTheProposalMakesZeroNewProviderCallsAndClosesTheWindow() {
        var imagesCalls = 0
        var sawSecondToolCall = false
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imagesCalls++
                    MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your request was rejected by the safety system.","code":"moderation_blocked"}}""")
                }
                body.contains("\"role\":\"tool\"") -> sse("Ой, не вийшло 😅 Може, спробувати трохи інакше?")
                body.contains("ну добре") -> {
                    sawSecondToolCall = true
                    sse("Та добре, іншим разом.")
                }
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at the beach","purpose":"user asked","outfit":"summer dress","location":"beach","user_requested":true}""")
            }
        }
        val ref = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/decl.png").apply { parentFile!!.mkdirs(); writeBytes(png()) }
        val c = runBlocking {
            characters.save(Character(id = "decl", name = "Sasha", memoryMode = "OFF"))
            characters.save(CharacterReference(id = "rd", characterId = "decl", path = ref.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character("decl")!!).also { dao.save(it) }
        }
        chat(c, "Покажи фото на пляжі")
        assertEquals("one request; a block is never reworded and resent", 1, imagesCalls)
        assertTrue((openItem(c) as? dev.flak.ai.domain.visual.MediaItem.Undelivered)?.latest == true)

        chat(c, "ну добре, не треба, іншим разом")
        assertTrue("the decline turn must actually have been reached", sawSecondToolCall)
        assertEquals("declining must never spend another provider request", 1, imagesCalls)
        assertFalse("a bare consent can no longer take it up", (openItem(c) as? dev.flak.ai.domain.visual.MediaItem.Undelivered)?.latest == true)
    }

    /**
     * dev.20 section 21 / acceptance matrix item N: a pending proposal is live for exactly the ONE
     * user turn that follows it. If the conversation instead moves on to something unrelated, the
     * window must close right there — a LATER, unrelated ambiguous "давай" must never resurrect the
     * old blocked request, however superficially similar the wording looks to real consent.
     */
    @Test
    fun aStaleProposalIsNeverResurrectedByALaterUnrelatedAmbiguousTurn() {
        var imagesCalls = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imagesCalls++
                    MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your request was rejected by the safety system.","code":"moderation_blocked"}}""")
                }
                body.contains("\"role\":\"tool\"") -> sse("Ой, не вийшло. Може, іншим разом.")
                // Turn 2 is an ordinary, unrelated question — never a photo tool call.
                body.contains("Як пройшов твій день") -> sse("Та нормально, дякую що спитав!")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at the beach","purpose":"user asked","outfit":"summer dress","location":"beach","user_requested":true}""")
            }
        }
        val ref = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/stale.png").apply { parentFile!!.mkdirs(); writeBytes(png()) }
        val c = runBlocking {
            characters.save(Character(id = "stale", name = "Vika", memoryMode = "OFF"))
            characters.save(CharacterReference(id = "rs", characterId = "stale", path = ref.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character("stale")!!).also { dao.save(it) }
        }
        chat(c, "Покажи фото на пляжі")
        assertEquals("one request; a block is never reworded and resent", 1, imagesCalls)
        assertTrue("sanity: the refused photo is open right after the block", (openItem(c) as? dev.flak.ai.domain.visual.MediaItem.Undelivered)?.latest == true)

        // Turn 2: unrelated small talk — never accepts, never declines; the window closes anyway.
        chat(c, "Як пройшов твій день?")
        assertEquals("an unrelated turn must never itself spend a provider request", 1, imagesCalls)
        assertFalse("moving on to something unrelated closes it even without an explicit decline", (openItem(c) as? dev.flak.ai.domain.visual.MediaItem.Undelivered)?.latest == true)

        // Turn 3: a bare, ambiguous "давай" — on its own exactly the kind of word real consent could
        // use. With no live proposal left, the router may still (correctly, on its own separate
        // "doIt" grounds) decide this means a brand-new photo — but whatever it generates must never
        // be treated as a RETRY of the long-blocked beach request: no RETRY_CONSENT lineage, no
        // pointer back to the stale failedMessageId/imageRequestId, since that consent window is
        // already gone. Non-resurrection is about the LINEAGE, not about whether a photo happens at all.
        chat(c, "давай")
        val turnThree = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        val turnThreeVisual = runCatching { JSONObject(turnThree.meta).optJSONObject("visual") }.getOrNull()
        assertNotEquals("RETRY_CONSENT", turnThreeVisual?.optString("requestKind"))
        assertTrue("must never carry the stale request's own lineage", turnThreeVisual?.optString("retryOf").orEmpty().isBlank())
        assertEquals("nothing is stored next to the rows", "{}", runBlocking { visual.state(c.id)?.pendingProposal ?: "{}" })
    }

    /**
     * DEVICE FAIL (dev.17): character claims a photo was taken/sent ("Спеціально для тебе щойно
     * клацнула на телефон...") while no image is ever delivered — survives the f5700ba fix because
     * text and a tool call can be emitted in the SAME step, before the model knows whether the tool
     * will actually succeed. Root cause: when the tool then declines the request, nothing told the
     * model, in its own next step, that a claim it may already have made was false. Reproduces the
     * SAME way whether the photo was requested (declined by policy here) or character-initiated
     * (autonomous tool call) — both go through this one tool result.
     */
    @Test
    fun ordinaryTextWithPhotoAutonomyOffDoesNotOfferAnImageTool() {
        val modelRequests = mutableListOf<String>()
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(500)
                else -> { modelRequests += body; sse("Маю для тебе ідею подарунка.") }
            }
        }
        val c = runBlocking {
            // Default photoAutonomy = OFF: an ordinary text action never offers image execution.
            characters.save(Character(id = "declined", name = "Nastya", memoryMode = "OFF"))
            Conversation.character(characters.character("declined")!!).also { dao.save(it) }
        }
        chat(c, "зроби мені подарунок")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("[]", answer.images)
        assertEquals("Completed", answer.status)
        assertTrue(modelRequests.filter { runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) }.all { body ->
            val tools = JSONObject(body).optJSONArray("tools") ?: JSONArray()
            (0 until tools.length()).none { i -> tools.getJSONObject(i).optJSONObject("function")?.optString("name") == "generate_character_image" }
        })
    }

    /**
     * Same invariant, this time for an actual provider-side image failure rather than a policy
     * decline — and for the AUTONOMOUS path (dev.17 Repro B: photo autonomy "Природно"/NATURAL, the
     * character decides on its own to send a photo with no photo keyword from the user at all, so
     * the router never routes this direct — it must reach the model's own tool call).
     */
    @Test
    fun aFailedPhotoToolCallCarriesAnExplicitCorrectionBackToTheModel() {
        val toolResults = mutableListOf<String>()
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(503).setBody("""{"error":{"message":"image backend overloaded"}}""")
                body.contains("\"role\":\"tool\"") -> {
                    toolResults += body
                    sse("Ой, не спрацювало.")
                }
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at the cafe","purpose":"character decided to show","outfit":"casual","location":"cafe","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "failed", name = "Vira", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("failed")!!).also { dao.save(it) }
        }
        chat(c, "як пройшов твій день?")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("[]", answer.images)
        assertEquals(1, toolResults.size)
        // IMG-10 supersedes autonomous execution: the same tool call is now held for agreement,
        // so a backend failure cannot occur before the user requests the photo.
        // ROUTE-25 (the user, 2026-11-10): the held photo is hers until the user answers; it comes with her next reply.
        assertTrue("the model knows nothing was sent", toolResults.single().contains("No photo was taken or sent in this reply"))
        assertTrue("the model knows it comes once the user answers", toolResults.single().contains("made with your next reply unless they decline it"))
        assertFalse("CHR-13: nothing to take back — her prose before the call was never shown", toolResults.single().contains("say so plainly"))
        assertTrue("no backend was contacted", TestServer.requests.none { it.path!!.contains("/images") })
    }

    /**
     * DEVICE FAIL (dev.18): "Не роби фото" made FlaK show "Генерую зображення…" and actually invoke
     * the image provider, which completed and delivered a real image. Root cause: the router's
     * positive photo-keyword rules had no notion of negation (see VisualRouterTest). This test proves
     * the actual execution boundary, not just the routed text intent: even when the model itself
     * still decides to call generate_character_image (simulated here — e.g. a stale plan from its
     * own reasoning), the negation in the user's latest message must result in ZERO HTTP request to
     * the image endpoint.
     */
    @Test
    fun anExplicitPhotoNegationResultsInZeroImageProviderCallsEvenIfTheModelCallsTheTool() {
        var imageCalls = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imageCalls++
                    MockResponse().setResponseCode(500)
                }
                body.contains("\"role\":\"tool\"") -> sse("Добре, не буду.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at home","purpose":"character decided to show","outfit":"casual","location":"home","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "negated", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("negated")!!).also { dao.save(it) }
        }
        chat(c, "Не роби фото")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals(0, imageCalls)
        assertEquals("[]", answer.images)
    }

    /**
     * DEVICE FAIL (dev.17): during an active Character photo generation, the composer showed the
     * normal Send arrow instead of the active STOP square, so the user could not cancel it — unlike
     * text generation, where STOP correctly appears (confirmed device pass).
     *
     * Investigation: [ChatEngine.active] (the single source `ChatViewModel.state`'s `running` reads
     * for the composer's Send/Stop morph) is derived ONLY from the `jobs` registry that
     * [ChatEngine.register] populates BEFORE `job.start()` and clears only in the job's own
     * `invokeOnCompletion`. A Character photo request — whether router-direct or a model tool call —
     * runs inside the SAME `run()`/`jobId` as any other turn from the SAME `engine.generate()` call;
     * there is no separate, unregistered image job path. This test proves that end to end: while the
     * mocked `/images` response is deliberately held back (simulating an in-flight provider call),
     * the conversation must already be "active" — exactly the condition the composer's STOP button
     * is keyed on.
     */
    @Test
    fun theConversationStaysActiveForTheComposersStopButtonWhileACharacterPhotoIsInFlight() {
        val release = java.util.concurrent.CountDownLatch(1)
        serve { r, _ ->
            if (r.path!!.contains("/images")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", java.util.Base64.getEncoder().encodeToString(png())))).toString())
            } else sse("Ось!")
        }
        val c = runBlocking {
            characters.save(Character(id = "stopcheck", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("stopcheck")!!).also { dao.save(it) }
        }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "скинь фото"))
            val job = engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!
            withTimeout(5_000) { while (c.id !in engine.active.value) kotlinx.coroutines.delay(10) }
            assertTrue("the conversation must be active (composer STOP visible) while the image request is in flight", c.id in engine.active.value)
            release.countDown()
            withTimeout(15_000) {
                job.join()
                engine.background.first { it == 0 }
            }
        }
        assertFalse("must return to Send once the turn finished", c.id in engine.active.value)
    }

    /** Same invariant, for the OTHER image path: the model deciding on its own to call the tool (autonomy NATURAL), not a router-direct route. */
    @Test
    fun theConversationStaysActiveWhileAModelInitiatedPhotoToolCallIsInFlight() {
        val release = java.util.concurrent.CountDownLatch(1)
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", java.util.Base64.getEncoder().encodeToString(png())))).toString())
                }
                body.contains("\"role\":\"tool\"") -> sse("Ось!")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at home","purpose":"character decided to show","outfit":"casual","location":"home","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "stopcheck2", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("stopcheck2")!!).also { dao.save(it) }
        }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "як пройшов твій день?"))
            val job = engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!
            withTimeout(5_000) { while (c.id !in engine.active.value) kotlinx.coroutines.delay(10) }
            assertTrue("active while the model-initiated image tool call is in flight", c.id in engine.active.value)
            release.countDown()
            withTimeout(15_000) {
                job.join()
                engine.background.first { it == 0 }
            }
        }
        assertFalse(c.id in engine.active.value)
    }

    /**
     * DEVICE FAIL: the Android foreground notification's "Скасувати" showed during a Character photo
     * generation but pressing it did not actually stop the request. `GenerationActionReceiver` cancels
     * through the exact same `ChatEngine.cancel(conversationId)` the in-chat STOP button uses — this
     * pins that funnel for the CHARACTER photo path specifically (both a router-direct request and a
     * model-initiated tool call already have STOP-visibility coverage above; this adds actual
     * cancel-to-completion): the request must actually stop (no late image ever attaches to the
     * message), and no `CharacterPhoto` row or scene update may be left behind by a cancelled attempt.
     */
    @Test
    fun cancelFromTheNotificationActuallyStopsAnInFlightCharacterPhoto() {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        val release = java.util.concurrent.CountDownLatch(1)
        serve { r, _ ->
            if (r.path!!.contains("/images")) {
                release.await(20, java.util.concurrent.TimeUnit.SECONDS)
                MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", java.util.Base64.getEncoder().encodeToString(png())))).toString())
            } else sse("Ось!")
        }
        val c = runBlocking {
            characters.save(Character(id = "notifcancel", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("notifcancel")!!).also { dao.save(it) }
        }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "скинь фото"))
            val job = engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!
            withTimeout(5_000) { while (c.id !in engine.active.value) kotlinx.coroutines.delay(10) }
            val started = System.currentTimeMillis()
            GenerationActionReceiver().onReceive(app, android.content.Intent(GenerationActionReceiver.ACTION_CANCEL).putExtra(Notifications.EXTRA_CONVERSATION, c.id))
            withTimeout(10_000) {
                job.join()
                engine.background.first { it == 0 }
            }
            assertTrue("cancel must not wait for the provider", System.currentTimeMillis() - started < 5_000)
            release.countDown()
        }
        assertFalse("no zombie generation: the conversation must not stay active after cancel", c.id in engine.active.value)
        assertTrue("the ongoing/running registry must not leak this job after cancel", runtime.running.value.isEmpty())
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Cancelled", answer.status)
        assertEquals("no late image may attach after cancellation", "[]", answer.images)
        assertTrue("a cancelled attempt must not leave a CharacterPhoto row behind", runBlocking { characters.recentPhotos("notifcancel", 10) }.isEmpty())
        // The provider call the test itself was holding open finishes after the assertions above;
        // let it drain so it cannot write a late result into a later test run.
        Thread.sleep(300)
        assertEquals("[]", runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.images)
    }

    /**
     * The authoritative photo-delivery grounding (imageEventNote / CharacterInstructions) must apply
     * identically whether the photo was user-requested or the character decided on its own to show
     * one (photoAutonomy NATURAL, `user_requested:false`): the mechanism reads only whether an image
     * actually attached and whether `imageFailure` is set, never who asked for it, so a failed
     * autonomous attempt must be recorded the same way and must never let the character claim success
     * on a later turn. (A successful autonomous delivery is separately DEVICE_PENDING until tested on
     * a real device — this pins the failure side of the same contract.)
     */
    @Test
    fun aFailedAutonomousPhotoFallsBackToTextWithoutAUserFacingFailure() {
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(500).setBody(JSONObject().put("error", JSONObject().put("message", "provider down")).toString())
                body.contains("\"role\":\"tool\"") -> sse("Розповідай, як у тебе минув день.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at home","purpose":"character decided to show","outfit":"casual","location":"home","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "autonomyfail", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("autonomyfail")!!).also { dao.save(it) }
        }
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "як пройшов твій день?"))
            withTimeout(15_000) {
                engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
                engine.background.first { it == 0 }
            }
        }
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("no image may attach to a failed autonomous attempt", "[]", answer.images)
        assertEquals("Completed", answer.status)
        assertEquals("Розповідай, як у тебе минув день.", answer.text)
        assertFalse(JSONObject(answer.meta).has("imageFailure"))
        // IMG-10: a service configured to fail is not contacted for an unsolicited photo.
        assertFalse("do not fabricate a backend failure", JSONObject(answer.meta).has("autonomousImageFailure"))
        assertTrue(TestServer.requests.none { it.path!!.contains("/images") })
        val executions = runBlocking { generationJobs.forConversation(c.id) }
        val parent = executions.single { it.parentJobId.isBlank() }
        val child = executions.single { it.parentJobId == parent.id }
        assertEquals(GenerationJob.KIND_CHAT, parent.kind)
        assertEquals(GenerationJob.KIND_IMAGE, child.kind)
        assertEquals(child.id, parent.childJobId)
        assertEquals("COMPLETED", child.state)
        assertEquals("COMPLETED", parent.state)
        assertTrue(runBlocking { dao.history(c.id).none { it.role == "tool" } })
    }

    /**
     * Contracts IMG-10 and IMG-11. The character's own photo (here NATURAL) reaches no generator: the model learns nothing was
     * taken and may offer it in its own words; an ordinary conversation in a character chat makes no media request at all.
     */
    @Test
    fun theCharactersOwnPhotoIsAnOfferAndOrdinaryTalkStaysText() {
        var imageCalls = 0
        val toolResults = mutableListOf<String>()
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> { imageCalls++; MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", java.util.Base64.getEncoder().encodeToString(png())))).toString()) }
                body.contains("\"role\":\"tool\"") -> { synchronized(toolResults) { toolResults += body }; sse("Хочеш, скину фото, як я сиджу біля вікна?") }
                body.contains("Котра година") -> sse("Майже восьма.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"sitting by the window","purpose":"share this quiet moment","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "own-offer", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("own-offer")!!).also { dao.save(it) }
        }
        chat(c, "як минув день?")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("no photo nobody asked for", 0, imageCalls)
        assertEquals("Completed", answer.status)
        assertEquals("Хочеш, скину фото, як я сиджу біля вікна?", answer.text)
        assertTrue(synchronized(toolResults) { toolResults.single().contains("not_sent") })
        chat(c, "Котра година?")
        assertEquals("ordinary talk", "Майже восьма.", runBlocking { dao.history(c.id).last { it.role == "assistant" } }.text)
        assertEquals(0, imageCalls)
    }

    @Test
    fun autoPhotoOffIgnoresUnsolicitedToolCallAndProducesOnlyText() {
        var textCalls = 0
        var imageCalls = 0
        serve { r, _ ->
            if (r.path!!.contains("/images")) { imageCalls++; MockResponse().setResponseCode(500) }
            else {
                textCalls++
                if (textCalls == 1) toolCall("""{"photo_type":"SELFIE","scene_intent":"at home","purpose":"offer","user_requested":false}""")
                else sse("Я рада тебе чути.")
            }
        }
        listOf(
            "autonomyoff" to ("OFF" to "{}"),
            "customoff" to ("CUSTOM" to "{\"allowSpontaneousPhotos\":false}"),
        ).forEach { (id, setting) ->
            textCalls = 0
            val c = runBlocking {
                characters.save(Character(id = id, name = "Character 2", memoryMode = "OFF", photoAutonomy = setting.first, photoConfig = setting.second))
                Conversation.character(characters.character(id)!!).also { dao.save(it) }
            }
            chat(c, "як минув день?")
            val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
            assertEquals("Completed", answer.status)
            assertEquals("Я рада тебе чути.", answer.text)
            assertFalse(JSONObject(answer.meta).has("imageFailure"))
            assertEquals(0, imageCalls)
            assertEquals(2, textCalls)
            assertEquals(1, runBlocking { generationJobs.forConversation(c.id) }.size)
            assertTrue(engine.active.value.isEmpty())
        }
    }

    /** docs/CONTENT_POLICY.md: a blocked autonomous photo is never reworded into a softer second request. */
    @Test
    fun autonomousPhotoBlockIsNeverRewordedIntoASecondRequest() {
        val prompts = mutableListOf<String>()
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    prompts += JSONObject(body).getString("prompt")
                    MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation."}}""")
                }
                body.contains("\"role\":\"tool\"") -> sse("Мені тепло від нашої розмови.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"sitting by the window","purpose":"share this quiet moment","outfit":"blue cardigan","location":"living room","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "autosafety", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("autosafety")!!).also { dao.save(it) }
        }
        chat(c, "як минув день?")
        // IMG-10 changed by the user: not even the first unsolicited request is authorized.
        assertTrue("no initial request and no softened retry", prompts.isEmpty())
    }

    @Test
    fun secondAutonomousSafetyRejectionEndsInTextWithoutImageFailureUi() {
        var imageCalls = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imageCalls++
                    MockResponse().setResponseCode(400)
                        .setBody("""{"error":{"message":"xAI blocked this request through content moderation."}}""")
                }
                body.contains("\"role\":\"tool\"") -> sse("Я рада побути з тобою.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"sitting by the window","purpose":"share this quiet moment","outfit":"blue cardigan","location":"living room","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "autotwoblocks", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("autotwoblocks")!!).also { dao.save(it) }
        }
        chat(c, "як минув день?")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("IMG-10: no request before agreement", 0, imageCalls)
        assertEquals("Completed", answer.status)
        assertEquals("[]", answer.images)
        assertEquals("Я рада побути з тобою.", answer.text)
        assertFalse(JSONObject(answer.meta).has("imageFailure"))
        assertFalse("no invented provider failure", JSONObject(answer.meta).has("autonomousImageFailure"))
        val jobs = runBlocking { generationJobs.forConversation(c.id) }
        assertEquals("COMPLETED", jobs.single { it.parentJobId.isNotBlank() }.state)
        assertEquals("COMPLETED", jobs.single { it.parentJobId.isBlank() }.state)
        assertTrue(engine.active.value.isEmpty())
    }

    /** FlaK never speaks for the character: a turn left without its text is a technical state outside the bubble. */
    @Test
    fun aFailedTurnWithoutTextIsATechnicalStateNeverFlaKsWordsInTheCharactersMouth() {
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation."}}""")
                body.contains("\"role\":\"tool\"") -> sse("")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"sitting by the window","purpose":"share this moment","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "notext", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("notext")!!).also { dao.save(it) }
        }
        chat(c, "як минув день?")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("", answer.text)
        assertFalse(answer.text.contains("Я тут") || answer.text.contains("I'm here"))
        assertEquals("Failed", answer.status)
        assertTrue(answer.diagnostics, answer.diagnostics.contains(appText(R.string.turn_empty_technical, "|").substringBefore("|")))
        assertEquals("EmptyResponse", JSONObject(answer.meta).getJSONObject("error").getString("kind"))
    }

    @Test
    fun successfulAutonomousPhotoUsesCompletedImageChildAndChatParent() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("\"role\":\"tool\"") -> sse("Ось фото.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"at home","user_requested":false}""")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "autonomysuccess", name = "Character 2", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            Conversation.character(characters.character("autonomysuccess")!!).also { dao.save(it) }
        }
        chat(c, "як пройшов твій день?")
        val answer = runBlocking { dao.history(c.id).last { it.role == "assistant" } }
        assertEquals("Completed", answer.status)
        assertEquals("IMG-10: a successful service still needs user agreement", 0, JSONArray(answer.images).length())
        val jobs = runBlocking { generationJobs.forConversation(c.id) }
        val parent = jobs.single { it.parentJobId.isBlank() }
        val child = jobs.single { it.parentJobId == parent.id }
        assertEquals(GenerationJob.KIND_CHAT, parent.kind)
        assertEquals(GenerationJob.KIND_IMAGE, child.kind)
        assertEquals("COMPLETED", parent.state)
        assertEquals("COMPLETED", child.state)
        assertEquals(child.id, parent.childJobId)
        assertTrue("IMG-10: an offer has no provider execution identity", child.imageRequestId.isBlank())
    }

    /**
     * DEVICE FAIL: a successful photo (turn X), then a LATER failed photo attempt (turn Y, character
     * correctly says it didn't arrive), then the user retries turn Y ("Повтори ще раз") and it
     * succeeds this time — turn X's own earlier success must stay exactly as it was (never
     * overwritten/duplicated by Y's retry), and turn Y itself must now read as a real success, not
     * carry its OWN old failure forward once retried. Exercises the actual UI entry point
     * (`ChatViewModel.retryPhoto` → `ChatEngine.retryImageAsync` → `retryImage`, in-place on turn Y's
     * own message row), not a hand-simulated shortcut.
     */
    @Test
    fun retryingAFailedPhotoNeverBleedsIntoAnEarlierSuccessfulOneOrKeepsItsOwnOldFailure() {
        var imagesShouldFail = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        serve { r, _ ->
            when {
                r.path!!.contains("/images") ->
                    if (imagesShouldFail) MockResponse().setResponseCode(500).setBody(JSONObject().put("error", JSONObject().put("message", "provider down")).toString())
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                else -> sse("Ось!")
            }
        }
        val c = runBlocking {
            characters.save(Character(id = "retryowner", name = "Character 2", memoryMode = "OFF"))
            Conversation.character(characters.character("retryowner")!!).also { dao.save(it) }
        }
        // Turn X: a real, successful photo.
        chat(c, "фото дай")
        val turnX = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals(1, JSONArray(turnX.images).length())
        val turnXImages = turnX.images

        // Turn Y: a later request whose provider call fails.
        imagesShouldFail = true
        chat(c, "ще одне фото")
        val turnY = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertNotEquals("sanity: Y is a distinct turn from X", turnX.id, turnY.id)
        assertEquals("[]", turnY.images)
        assertTrue(JSONObject(turnY.meta).has("imageFailure"))

        // User retries Y ("Повтори ще раз" on the failure card) and it succeeds this time.
        imagesShouldFail = false
        runBlocking { withTimeout(15_000) { engine.retryImage(turnY.id) } }

        val reloadedX = runBlocking { dao.message(turnX.id) }!!
        val reloadedY = runBlocking { dao.message(turnY.id) }!!
        assertEquals("turn X's own earlier success must be untouched by Y's retry", turnXImages, reloadedX.images)
        assertFalse("Y must no longer carry its own old failure once its retry succeeded", JSONObject(reloadedY.meta).has("imageFailure"))
        assertEquals(1, JSONArray(reloadedY.images).length())
        assertNotEquals("Y's retried image must be its own, not a copy of X's", JSONArray(reloadedX.images).getString(0), JSONArray(reloadedY.images).getString(0))
    }

    /**
     * dev.20 section 49: the inspector's "previousShotId" lineage must come with the authoritative
     * status FlaK itself persisted for that earlier turn -- never re-derived from the model's own
     * words -- so a continuation's inspector can show whether the photo it continues from is really
     * there (Completed) rather than assuming it from the mere presence of an id.
     */
    @Test
    fun continuingAPhotoReportsTheAuthoritativeStatusOfTheTurnItContinuesFrom() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        serve { r, _ -> if (r.path!!.contains("/images")) MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) else sse("Ось!") }
        val c = runBlocking {
            characters.save(Character(id = "continuityowner", name = "Nastia", memoryMode = "OFF"))
            Conversation.character(characters.character("continuityowner")!!).also { dao.save(it) }
        }
        chat(c, "фото дай")
        val turnX = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("Completed", turnX.status)
        chat(c, "ще одне фото")
        val turnY = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertNotEquals(turnX.id, turnY.id)
        val v = JSONObject(turnY.meta).getJSONObject("visual")
        assertTrue("Y must record that it continues from an earlier shot", v.has("previousShotId"))
        assertEquals("the authoritative status FlaK persisted for X, not re-derived from the model", "Completed", v.getString("previousActionStatus"))
    }

    /**
     * DEVICE FAIL (dev.17): character established the immediate scene in dialogue (kitchen,
     * favorite shirt, eating toast); the actual generated photo was unrelated (street, green
     * sweater, shopping bags). Root cause: a bare photo ask like "Фото дай" always routes DIRECT
     * (MultimodalIntentRouter — the "фото" keyword alone is enough for a character chat), which never
     * reaches the model's own tool call at all; it goes straight to compileScene(), which by design
     * never saw the chat transcript for a NEW (non-continuing) photo, so a request with no scene of
     * its own fell back to the character's generic configured default appearance instead of what was
     * just established. Fixed by grounding a non-self-contained new-scene request in the character's
     * own immediately preceding line (VisualEngine.character()'s recentScene) — not older history,
     * just the present moment — while an explicit, self-contained request still fully overrides it
     * (see ImageRoutingTest#t6_neutralRequestCarriesIdentityButNoEarlierSceneOrBlockedPrompt).
     */
    @Test
    fun aBarePhotoAskUsesTheCharactersJustEstablishedSceneNotItsGenericDefaultAppearance() {
        var sceneBriefPrompt = ""
        var imagePrompt = ""
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imagePrompt = body
                    MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                }
                body.contains("CHARACTER_SCENE_BRIEF") -> {
                    sceneBriefPrompt = body
                    MockResponse().setBody(
                        JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put(
                                    "message",
                                    JSONObject().put("role", "assistant").put(
                                        "content",
                                        JSONObject().put("photo_type", "ACTIVITY").put("location", "the kitchen").put("activity", "eating toast").put("clothing", "her favorite shirt").toString(),
                                    ),
                                ),
                            ),
                        ).toString(),
                    )
                }
                else -> sse("Ось!")
            }
        }
        val ref = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/scene.png").apply { parentFile!!.mkdirs(); writeBytes(png()) }
        val c = runBlocking {
            characters.save(
                Character(
                    id = "scene",
                    name = "Olya",
                    memoryMode = "OFF",
                    // Generic configured default look, unrelated to what the dialogue just established.
                    visualIdentity = dev.flak.ai.domain.character.VisualIdentity(defaultAppearance = "plain grey t-shirt and jeans").toJson().toString(),
                )
            )
            characters.save(CharacterReference(id = "rs", characterId = "scene", path = ref.absolutePath, role = "PRIMARY"))
            val conv = Conversation.character(characters.character("scene")!!).also { dao.save(it) }
            // The character's own last line just established the current scene, moments ago.
            dao.save(Message(conversationId = conv.id, role = "user", text = "Що ти зараз робиш?"))
            dao.save(Message(conversationId = conv.id, role = "assistant", text = "Я на кухні, в улюбленій сорочці, їм тост."))
            conv
        }
        chat(c, "фото дай")
        assertTrue("the scene brief must be grounded in the requested current scene", sceneBriefPrompt.contains("кухні") && sceneBriefPrompt.contains("сорочці"))
        assertTrue(
            "the actual outbound image request must reflect the scene just established, not a generic default",
            imagePrompt.contains("kitchen") && imagePrompt.contains("favorite shirt") && imagePrompt.contains("toast"),
        )
        assertFalse("the character's unrelated generic default must not silently win over the current scene", imagePrompt.contains("grey t-shirt"))
    }

    /**
     * Corrected classification (this pass): an earlier fix for a P0 device fail (leaked planning
     * prose, "[The user asks... Let me call the image tool...]", streamed alongside a failing image
     * tool call) used to unconditionally wipe the WHOLE step's visible text whenever an image action
     * in that step produced no image — not just the leaked prose. That silently deleted real,
     * unrelated reply content too (an answer to something else asked the same turn, an
     * acknowledgement) any time a photo request merely failed or was declined, which is its own,
     * separately reported device fail ("visible assistant text must not suddenly disappear from
     * chat"). The runtime no longer deletes this text; the leak itself is now prevented at the
     * source (an explicit system instruction telling the model never to narrate its own
     * tool-calling deliberation as visible reply text — see Context.kt), and a genuine failure still
     * gets its guaranteed, honest corrective next step, visible right alongside the earlier text
     * rather than erasing it.
     */
    @Test
    fun provisionalToolPlanningNeverLeaksAlongsideTheCorrection() {
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        var step = 0
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(500).setBody(JSONObject().put("error", JSONObject().put("message", "provider down")).toString())
                body.contains("\"role\":\"tool\"") -> sse("Ой, не вийшло.")
                else -> {
                    step++
                    // A single SSE response carrying plain content ("internal planning") and then the
                    // tool call, in the same step — the exact shape a model that leaks its own
                    // reasoning into content produces.
                    val toolCallChunk =
                        JSONObject().put(
                            "choices",
                            JSONArray().put(
                                JSONObject().put("index", 0).put(
                                    "delta",
                                    JSONObject().put(
                                        "tool_calls",
                                        JSONArray().put(
                                            JSONObject().put("index", 0).put("id", "call_1").put(
                                                "function",
                                                JSONObject().put("name", "generate_character_image").put("arguments", """{"photo_type":"SELFIE","scene_intent":"a quick photo","purpose":"showing off","user_requested":true}"""),
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ).toString()
                    TestServer.sse(
                        Fixtures.chunk("[The user asks for another photo. Let me call the image tool.]"),
                        toolCallChunk,
                        Fixtures.finish("tool_calls"),
                        "[DONE]",
                    )
                }
            }
        }
        val ref = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/leakref.png").apply { parentFile!!.mkdirs(); writeBytes(png()) }
        val c = runBlocking {
            characters.save(Character(id = "leak", name = "Vira", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            characters.save(CharacterReference(id = "rleak", characterId = "leak", path = ref.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character("leak")!!).also { dao.save(it) }
        }
        chat(c, "як справи?")
        val answer = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertFalse("tool planning must never become a visible reply", answer.text.contains("Let me call the image tool"))
        assertTrue("the later, genuine reactive reply must still be appended, not replace the earlier text", answer.text.contains("Ой, не вийшло."))
        assertFalse("IMG-10: this offer contacted no image provider", JSONObject(answer.meta).has("autonomousImageFailure"))
        assertFalse(JSONObject(answer.meta).has("imageFailure"))
    }

    /**
     * P0 device fail: a photo action fails; the character's own reactive reply (same turn, after the
     * tool result) invents a physical cause ("Wi-Fi роутер", "я вдома") — never an authoritative fact,
     * just model prose. The next bare "Перероби" must not ground its scene in that invented
     * commentary via recentScene, or the provider ends up rendering the excuse itself (a router, an
     * "Upload Failed" screen) — the actual real-device chain this closes.
     */
    @Test
    fun failedPhotoExplanationNeverGroundsTheNextBareContinuationsScene() {
        TestServer.unsupportedRuntimeProse = { it.contains("Wi-Fi роутер") }
        TestServer.unsupportedRuntimeSpans = { if (it.contains("Wi-Fi роутер")) listOf("Може, це через Wi-Fi роутер, я ж вдома.") else emptyList() }
        var sceneBriefPrompt = ""
        var imagePrompt = ""
        var imagesCall = 0
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        serve { r, body ->
            when {
                r.path!!.contains("/images") -> {
                    imagesCall++
                    if (imagesCall == 1) MockResponse().setResponseCode(500).setBody(JSONObject().put("error", JSONObject().put("message", "provider down")).toString())
                    else {
                        imagePrompt = body
                        MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                    }
                }
                body.contains("CHARACTER_SCENE_BRIEF") -> {
                    sceneBriefPrompt = body
                    MockResponse().setBody(
                        JSONObject().put(
                            "choices",
                            JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", JSONObject().put("photo_type", "SELFIE").toString()))),
                        ).toString()
                    )
                }
                body.contains("\"role\":\"tool\"") -> sse("Ой, здається, не долетіло... Може, це через Wi-Fi роутер, я ж вдома. Спробую ще раз.")
                else -> toolCall("""{"photo_type":"SELFIE","scene_intent":"a quick smiling photo","purpose":"showing off","user_requested":false}""")
            }
        }
        val ref = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/excuseref.png").apply { parentFile!!.mkdirs(); writeBytes(png()) }
        val c = runBlocking {
            characters.save(Character(id = "excuse", name = "Sonya", memoryMode = "OFF", photoAutonomy = "NATURAL"))
            characters.save(CharacterReference(id = "rex", characterId = "excuse", path = ref.absolutePath, role = "PRIMARY"))
            Conversation.character(characters.character("excuse")!!).also { dao.save(it) }
        }
        // Ordinary chat, no photo wording at all: the router never routes this DIRECT, so the mocked
        // tool call below is genuinely the MODEL's own decision (as with an autonomous NATURAL-mode
        // offer) — its own text and the tool call arrive in the same step, then the failure, then the
        // character's own reactive next words. Matches the real-device shape exactly.
        // IMG-10: unsolicited attempts no longer reach the provider. Establish a real failed
        // user-requested photo first, then retain the original conversational/tool-prose scenario.
        chat(c, "Скинь фото")
        assertTrue(JSONObject(runBlocking { dao.history(c.id) }.last { it.role == "assistant" }.meta).has("imageFailure"))
        chat(c, "як пройшов твій день?")
        val failed = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("[]", failed.images)
        assertFalse(JSONObject(failed.meta).has("autonomousImageFailure"))
        assertFalse(JSONObject(failed.meta).has("imageFailure"))
        assertFalse("unsupported physical excuse is held back before display", failed.text.contains("Wi-Fi", ignoreCase = true))
        assertTrue(JSONObject(failed.meta).optBoolean("suppressedUnsupportedProse"))

        chat(c, "Зроби нове фото")
        val second = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("the retry itself must still succeed", 1, JSONArray(second.images).length())
        assertFalse("recentScene grounding must never see the invented excuse", sceneBriefPrompt.contains("Wi-Fi", ignoreCase = true) || sceneBriefPrompt.contains("роутер", ignoreCase = true))
        assertFalse(
            "the final image prompt must never contain the invented excuse",
            imagePrompt.contains("wifi", ignoreCase = true) || imagePrompt.contains("router", ignoreCase = true) || imagePrompt.contains("роутер", ignoreCase = true),
        )
    }

    @Test
    fun consolidationMergesSimilarButNeverPinnedOrUserDefined() {
        val now = System.currentTimeMillis()
        val records =
            listOf(
                MemoryRecord(id = "1", ownerType = "CHARACTER", ownerId = "x", type = "PREFERENCE", content = "User likes strong black coffee", importance = 3, updated = now),
                MemoryRecord(id = "2", ownerType = "CHARACTER", ownerId = "x", type = "PREFERENCE", content = "User likes black coffee in the morning", importance = 4, updated = now - 1),
                MemoryRecord(id = "3", ownerType = "CHARACTER", ownerId = "x", type = "PREFERENCE", content = "User likes black coffee", pinned = true),
                MemoryRecord(id = "4", ownerType = "CHARACTER", ownerId = "x", type = "USER_DEFINED", certainty = "USER_DEFINED", content = "User likes black coffee a lot"),
                MemoryRecord(id = "5", ownerType = "CHARACTER", ownerId = "x", type = "PREFERENCE", certainty = "INFERENCE", content = "User likes black coffee probably"),
            )
        val plan = MemoryConsolidator.plan(records)
        assertEquals(1, plan.size)
        assertEquals(setOf("1", "2"), plan.single().sources.map { it.id }.toSet())
        assertEquals(4, plan.single().result.importance)
        assertTrue(plan.single().result.sourceMessageId!!.startsWith("consolidated:"))
        runBlocking {
            records.forEach { memory.save(it) }
            assertEquals(1, continuity.consolidate("CHARACTER", "x", threshold = 0))
            val active = memory.active("CHARACTER", "x").map { it.id }.toSet()
            assertTrue(active.containsAll(setOf("3", "4", "5")))
            assertFalse(active.contains("1"))
            // Nothing was deleted.
            assertEquals(6, memory.memories("CHARACTER", "x").first().size)
        }
    }

    // P0-12: "Скинути стан" in StateTab promises only mood/relationship/scene reset — canon,
    // instructions, reference photos, chat history and memory must survive it untouched.
    @Test
    fun resetStateClearsOnlyDynamicStateAndNothingElse() =
        runBlocking {
            val c = Character(id = "reset-me", name = "ResetMe", canon = "Born in Lviv.", instructions = "Never mentions politics.")
            characters.save(c)
            characters.save(CharacterState(characterId = c.id, state = """{"mood":"happy"}""", lastInteractionAt = System.currentTimeMillis()))
            characters.save(CharacterReference(characterId = c.id, path = "/tmp/does-not-need-to-exist.png", role = "PRIMARY"))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, content = "User's name is Oleh", importance = 4))
            val conv = Conversation.character(characters.character(c.id)!!)
            dao.save(conv)
            dao.save(Message(conversationId = conv.id, role = "user", text = "hi"))
            dao.save(Message(conversationId = conv.id, role = "assistant", text = "Hello!"))

            characters.resetState(c.id)

            assertNull("state itself is cleared", characters.state(c.id))
            val untouched = characters.character(c.id)!!
            assertEquals("canon survives reset state", "Born in Lviv.", untouched.canon)
            assertEquals("instructions survive reset state", "Never mentions politics.", untouched.instructions)
            assertEquals("reference photos survive reset state", 1, characters.references(c.id).size)
            assertEquals("memory survives reset state", 1, memory.memories("CHARACTER", c.id).first().size)
            assertEquals("chat history survives reset state", 2, dao.recentHistory(conv.id, 10).size)
        }
}
