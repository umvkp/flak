package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.visual.ImageReferentMissing
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.MultimodalIntentRouter
import dev.flak.ai.domain.visual.RouterContext
import dev.flak.ai.domain.visual.VisualContext
import dev.flak.ai.domain.visual.VisualReferenceHistory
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

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile private var sceneBrief = JSONObject()
    @Volatile private var visualBrief = JSONObject()
    @Volatile private var continuationDecision = JSONObject().put("action", "TEXT_RESPONSE")
    @Volatile private var failImages = false

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        continuationDecision = JSONObject().put("action", "TEXT_RESPONSE")
        failImages = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> if (failImages) MockResponse().setResponseCode(400).setBody("{\"error\":{\"message\":\"provider rejected request\"}}") else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("IMAGE_CONTINUATION_DECISION") -> plain(continuationDecision.toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(sceneBrief.toString())
                body.contains("VISUAL_BRIEF") -> plain(visualBrief.toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                else -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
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
    private fun send(c: Conversation, text: String, force: Boolean = false): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = force))!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun meta(m: Message) = JSONObject(m.meta)

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }.map { it.second }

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
        assertTrue(imageBodies().last().contains("subtly sensual"))

        prefs.set("promptAdaptation", "OFF")
        val off = send(inherited, "зроби фото дорослої жінки на кухні, сексуально", force = true)
        assertEquals("OFF", meta(off).getJSONObject("visual").getJSONObject("adaptation").getString("mode"))
        assertTrue(imageBodies().last().contains("сексуально"))

        val character = chat(Conversation.character(characters.character("A")!!).copy(chatConfig = ChatConfig(adaptation = "ENHANCED").toJson()))
        val enhanced = send(character, "зроби сексуальне селфі дорослої жінки на кухні", force = true)
        assertEquals("ENHANCED", meta(enhanced).getJSONObject("visual").getJSONObject("adaptation").getString("mode"))
        assertTrue(imageBodies().last().contains("Keep the requested subject, identity, scene, pose"))
        assertEquals("ENHANCED", dao.conversation(character.id)!!.config.adaptation)
    }

    private fun historyImage(c: Conversation, label: String, index: Int, status: String = "Completed"): String = runBlocking {
        val file = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/${c.id}-$index.png").apply {
            parentFile?.mkdirs(); writeBytes(png())
        }
        val image = GeneratedImage(path = file.absolutePath, prompt = label, model = model.id, metadata = "{}", created = index.toLong())
        dao.save(image)
        val ask = Message(conversationId = c.id, role = "user", text = label, created = index.toLong() * 10)
        val answer = Message(conversationId = c.id, role = "assistant", images = JSONArray().put("image/png|${file.absolutePath}").toString(), status = status, created = index.toLong() * 10 + 1)
        dao.save(ask); dao.save(answer)
        visual.save(VisualSnapshot(conversationId = c.id, messageId = answer.id, requestMessageId = ask.id, intent = "GENERATE_IMAGE", characterId = c.characterId,
            subject = label, context = JSONObject().put("subject", label).toString(), images = JSONArray().put(image.id).toString(), created = index.toLong()))
        "image/png|${file.absolutePath}"
    }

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
        assertTrue("reference identity lock", prompt.contains("exactly the person in the face reference images"))
        // Natural Photo Mode defaults ON (Character.naturalPhoto = true) since task #37 — a plain
        // test character (naturalPhoto not overridden) now gets the natural-mode phrasing, not the
        // pre-Natural-Photo-Mode "Ordinary smartphone photo, minimal processing" text this assertion
        // checked before that default changed. The RAW/ordinary-capture intent is still verified;
        // only the exact wording moved with the real, current default.
        assertTrue("RAW is an ordinary, unposed capture style", prompt.contains("Ordinary phone snapshot of a real moment"))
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
        assertTrue(snapshot.prompt.contains("Another natural moment in the current scene"))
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

    @Test
    fun semanticCharacterContinuationsExecuteImagesInsteadOfFictionalProse() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
        send(a, "зроби селфі в кафе")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        for (turn in listOf("Іще зроби", "Ще", "Повтори зйомку")) {
            val before = imageBodies().size
            val answer = send(a, turn)
            assertEquals(turn, before + 1, imageBodies().size)
            assertEquals("", answer.text)
            assertEquals("Completed", answer.status)
            assertEquals("CHARACTER_PHOTO", meta(answer).getJSONObject("route").getString("intent"))
        }
        assertTrue("the non-keyword paraphrase must use the semantic decision", bodies.any { it.second.contains("IMAGE_CONTINUATION_DECISION") && it.second.contains("Повтори зйомку") })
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
            assertTrue("semantic decision inspected $delta", bodies.any { it.second.contains("IMAGE_CONTINUATION_DECISION") && it.second.contains(delta) })
            val snapshot = runBlocking { visual.snapshotFor(answer.id)!! }
            assertEquals("new shot uses canonical identity, not previous pixels", "[\"ra\"]", JSONArray(snapshot.references).toString())
        }
    }

    @Test
    fun uncertainCharacterFollowUpClarifiesLocallyWithoutInventedFailureOrTextProviderTurn() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        send(a, "зроби селфі")
        continuationDecision = JSONObject().put("action", "CLARIFY")
        val beforeImages = imageBodies().size
        val beforeRequests = bodies.size
        val answer = send(a, "Інакше")
        assertEquals(beforeImages, imageBodies().size)
        assertEquals("Completed", answer.status)
        assertTrue(answer.text.contains("Уточни"))
        assertFalse(answer.text.contains("не проходить"))
        assertEquals("one structured decision, no Character prose call", beforeRequests + 1, bodies.size)
        assertTrue(meta(answer).getJSONObject("route").getBoolean("clarify"))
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
        val before = imageBodies().size
        assertEquals("Добре.", send(a, "покажи як це працює").text)
        assertEquals("Добре.", send(a, "скинеш селфі?").text)
        assertEquals(before, imageBodies().size)
    }

    @Test
    fun anotherFrameKeepsIdentityAndSceneButReleasesOldShotProperties() {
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
        assertTrue(snapshot.prompt.contains("Place: cafe"))
        assertTrue(snapshot.prompt.contains("green sweater"))
        assertTrue(snapshot.prompt.contains("Another natural moment"))
        assertFalse(snapshot.prompt.contains("Posture: standing beside the window"))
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
        assertTrue(sameSnapshot.prompt.contains("Posture: sitting on a bench"))
        assertTrue(sameSnapshot.prompt.contains("Repeat the previous photographic moment"))
        assertTrue(firstPrompt.contains("Camera: ") && sameSnapshot.prompt.contains(firstPrompt.substringAfter("Camera: ").substringBefore(".")))

        // A fresh location request must not pull the old scene back through the photo pixels.
        sceneBrief = JSONObject().put("location", "kitchen").put("activity", "making breakfast")
        val kitchen = send(a, "зроби нове фото на кухні")
        val kitchenSnapshot = runBlocking { visual.snapshotFor(kitchen.id)!! }
        assertTrue(kitchenSnapshot.prompt, kitchenSnapshot.prompt.contains("Place: kitchen") || kitchenSnapshot.prompt.contains("кухні"))
        assertFalse(kitchenSnapshot.prompt.contains("Place: park"))
        assertFalse(JSONArray(kitchenSnapshot.references).toString().contains("previous_shot"))
    }

    @Test
    fun fictionalFailureCannotBecomeSceneAndRealFailureHasNoFictionalAnswer() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        sceneBrief = JSONObject().put("location", "cafe").put("activity", "drinking tea")
        send(a, "зроби фото в кафе")
        seed(a, "user", "Іще зроби")
        seed(a, "assistant", "Фото не пішло, телефон зламався; я лежу під теплою лампою.")
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        val next = send(a, "Ще")
        val prompt = runBlocking { visual.snapshotFor(next.id)!! }.prompt
        assertTrue(prompt.contains("Place: cafe"))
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
        continuationDecision = JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true).put("shot_relation", "ANOTHER_FRAME")
        val before = imageBodies().size
        val answer = send(a, "Іще зроби")
        assertEquals(before, imageBodies().size)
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
    }

    @Test
    fun missingImageModelIsReportedNotFaked() {
        runBlocking { prefs.set("imageModel", "") }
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

    @Test
    fun imageModeInCharacterChatIsACharacterPhoto() {
        val a = chat(Conversation.character(runBlocking { characters.character("A")!! }))
        val answer = send(a, "дівчина та сама", force = true)
        assertEquals("CHARACTER_PHOTO", meta(answer).getJSONObject("visual").getString("intent"))
        assertTrue(imageBodies().single().contains("Subject: Ann"))
    }
}
