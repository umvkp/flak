package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.FailureCategory
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.Support
import dev.flak.ai.domain.visual.ImageParameterUnsupported
import dev.flak.ai.domain.visual.ImageParams
import dev.flak.ai.domain.visual.ImageIntent
import dev.flak.ai.domain.visual.ReferenceModes
import dev.flak.ai.domain.visual.RouteRejections
import dev.flak.ai.domain.visual.SceneMode
import dev.flak.ai.domain.visual.referenceInput
import dev.flak.ai.domain.visual.maxReferences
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
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Real-device image bugs, checked on the FINAL outbound payload captured by the fake provider:
 * capability-aware identity routing (a canonical face never silently dropped), image parameters
 * only where the model/route supports them, content-policy refusals terminal and attributed to the
 * downstream provider, NEW vs CONTINUE scene (no contamination from earlier turns), and Retry that
 * replays its own request. Prior-context lines are neutral placeholder markers with unique tokens.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ImageRoutingTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var visualEngine: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var generationJobs: GenerationJobDao
    @Inject lateinit var images: ImageService
    @Inject lateinit var referenceStore: dev.flak.ai.domain.character.CharacterReferenceStore

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()
    private lateinit var faceBytes: ByteArray
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** Image endpoint answer for a request body (default: one generated image). */
    @Volatile private var imageAnswer: (String) -> MockResponse? = { null }
    /** Chat answer for a normal turn (default: plain text). */
    @Volatile private var chatAnswer: () -> MockResponse = { TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]") }
    @Volatile private var decisionAnswer: (String) -> JSONObject = { Fixtures.characterDecision(it) }
    /** The chat model's rewrite of a refused photo (MediaRevision); null: the ordinary chat answer. */
    @Volatile private var reviseAnswer: ((String) -> MockResponse)? = null

    /** Real OpenRouter images-API metadata of the model from the device repro (captured 2026-09). */
    private val grok =
        JSONObject(
            """{"id":"x-ai/grok-imagine-image-quality","name":"SpaceXAI: Grok Imagine Image Quality","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
               "supported_parameters":{"resolution":{"type":"enum","values":["1K","2K"]},"aspect_ratio":{"type":"enum","values":["1:1","3:4","4:3","9:16","16:9","2:3","3:2","auto"]},"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":3}},
               "supports_streaming":false,"_api":"images"}"""
        )

    private fun png(size: Int): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.setPixel(0, 0, android.graphics.Color.RED)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    /** The scene LLM "understands" only what it is given: it echoes places named in its input. */
    private fun sceneBrief(body: String): MockResponse {
        val o = JSONObject().put("photo_type", "SELFIE")
        when {
            body.contains("кухні") -> o.put("location", "home kitchen").put("held_objects", "a cup of coffee").put("activity", "drinking coffee")
            body.contains("ZXQ-PARK") -> o.put("location", "city park ZXQ-PARK")
            body.contains("ZXQ-BLOCKED-PROMPT") -> o.put("location", "ZXQ-BLOCKED-SCENE").put("clothing", "ZXQ-BLOCKED-OUTFIT")
        }
        // Anything the model was shown leaks into its answer — so if old context reached it, the test sees it.
        Regex("ZXQ-[A-Z0-9-]+").findAll(body).map { it.value }.filter { it !in setOf("ZXQ-PARK", "ZXQ-BLOCKED-PROMPT") }.toSet().takeIf { it.isNotEmpty() }?.let { o.put("accessories", it.joinToString(" ")) }
        return plain(o.toString())
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        RouteRejections.clear()
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> imageAnswer(body) ?: MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> sceneBrief(body)
                body.contains("CHARACTER_TURN_DECISION") -> plain(Fixtures.withSubject(JSONObject(decisionAnswer(body).toString()), body).toString())
                body.contains("REFERENCE_BRIEF") -> plain("{}")
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                body.contains("An image provider refused") && reviseAnswer != null -> reviseAnswer!!(body)
                r.path!!.endsWith("/chat/completions") -> chatAnswer()
                else -> MockResponse().setResponseCode(404)
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
            credentials.put(provider.id, "sk-secret-key-123")
            dao.saveModels(listOf(ModelEntity(provider.id, grok.getString("id"), grok.getString("name"), grok.toString(), true)))
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "mira", name = "Mira", memoryMode = "OFF", description = "Mira, 27 years old."))
            faceBytes = png(9)
            referenceStore.add("mira", "face.png", faceBytes, "image/png", tags = listOf(ReferenceTag.FACE))
        }
    }

    private fun chat(imageModel: String = "or|x-ai/grok-imagine-image-quality"): Conversation =
        runBlocking { Conversation.character(characters.character("mira")!!).copy(chatConfig = ChatConfig(imageModel = imageModel).toJson()).also { dao.save(it) } }

    private fun send(c: Conversation, text: String, images: String = "[]"): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text, images = images))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }.map { JSONObject(it.second) }

    private fun briefBodies() = bodies.filter { it.second.contains("CHARACTER_SCENE_BRIEF") }.map { it.second }

    private fun failure(m: Message) = JSONObject(m.meta).getJSONObject("imageFailure")

    @Test
    fun rejectedPhotoThenOrdinaryAddressStaysTextAndExplicitNewPhotoCreatesFreshImageJob() = runBlocking {
        val c = chat().copy(chatConfig = ChatConfig(imageModel = "or|x-ai/grok-imagine-image-quality", adaptation = "SAFE").toJson()).also { dao.save(it) }
        imageAnswer = { MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation."}}""") }
        val failed = send(c, "Скинь селфі")
        assertEquals("Failed", failed.status)
        assertEquals("one request; a block is never reworded and resent (docs/CONTENT_POLICY.md)", 1, imageBodies().size)
        decisionAnswer = { JSONObject().put("action", "IMAGE_LOOKUP") } // Bad model choice cannot veto current intent.
        val prose = send(c, "Киця")
        assertEquals("Completed", prose.status)
        assertEquals("Добре.", prose.text)
        assertEquals(1, imageBodies().size)
        imageAnswer = { null }
        val photo = send(c, "Нове фото звісно!")
        assertEquals("Completed", photo.status)
        assertEquals(1, JSONArray(photo.images).length())
        assertEquals(2, imageBodies().size)
        assertEquals("NEW_IMAGE", JSONObject(photo.meta).getJSONObject("route").getString("action"))
        assertEquals(GenerationJob.KIND_IMAGE, generationJobs.forMessage(photo.id)?.kind)
        assertNull(dao.latestDeliveredImage(c.id)?.takeIf { it.id == failed.id })
    }

    /**
     * Device: «Character 2 зроби фото в бікіні на пляжі» stopped with «Уточніть зображення — підходять
     * кілька зображень» and never reached the generator. With two earlier beach photos in the chat,
     * the new request still goes to the provider once, and the request carries the user's words.
     */
    @Test
    fun aNewPhotoRequestReachesTheGeneratorWhenSeveralOlderPhotosMatchItsWords() = runBlocking {
        val c = chat()
        listOf("Скинь фото в бікіні на пляжі", "Скинь селфі в бікіні на пляжі на заході сонця").forEach {
            assertEquals("Completed", send(c, it).status)
        }
        assertEquals(2, imageBodies().size)
        val photo = send(c, "Character 2 зроби фото в бікіні на пляжі")
        assertEquals(photo.diagnostics, "Completed", photo.status)
        assertEquals("one new provider request, no question about old photos", 3, imageBodies().size)
        assertFalse(JSONObject(photo.meta).has("imageFailure"))
        assertTrue(imageBodies().last().getString("prompt").contains("бікіні", ignoreCase = true) ||
            imageBodies().last().getString("prompt").contains("bikini", ignoreCase = true))
    }

    private fun sentImages(body: JSONObject) = body.optJSONArray("input_references")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getJSONObject("image_url").getString("url") } }.orEmpty()

    /**
     * «зроби так само», «повтори позу», «залиш позу, зміни одяг», «інший ракурс»: the turn decision
     * defaulted every new frame to ANOTHER_FRAME — the previous photo was not sent and its pose was
     * blanked, so the provider drew an arbitrary new photo. Checked on the request the provider got.
     */
    @Test
    fun followUpsAboutThePreviousPhotoCarryItAndKeepWhatWasNotAskedToChange() = runBlocking {
        val c = chat()
        // The decision model keeps proposing an unrelated new frame; the user's words decide.
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("shot_relation", "ANOTHER_FRAME") }
        assertEquals("Completed", send(c, "Скинь селфі на пляжі в бікіні, сидиш на піску").status)
        val first = imageBodies().last()
        val faceOnly = sentImages(first).size
        fun next(text: String): JSONObject {
            val before = imageBodies().size
            val m = send(c, text)
            assertEquals("$text: ${m.diagnostics}", "Completed", m.status)
            assertEquals("$text: one provider request", before + 1, imageBodies().size)
            // The «Промпт» panel shows what the provider got, and counts the previous photo it got.
            val inspector = JSONObject(m.meta).getJSONObject("visual")
            assertEquals("$text: inspector prompt is the sent prompt", imageBodies().last().getString("prompt"), inspector.getString("prompt"))
            assertEquals("$text: the previous photo is listed", 1, inspector.getJSONObject("referenceTags").optInt("PREVIOUS_IMAGE"))
            return imageBodies().last()
        }
        val same = next("зроби так само")
        assertEquals("the previous photo travels with the face", faceOnly + 1, sentImages(same).size)
        assertTrue(same.getString("prompt"), same.getString("prompt").contains("Repeat the previous photographic moment: the same pose, outfit, place"))
        val pose = next("повтори позу")
        assertEquals(faceOnly + 1, sentImages(pose).size)
        assertTrue(pose.getString("prompt").contains("Repeat the previous photographic moment"))
        val edit = next("залиш позу, зміни одяг на червону сукню")
        assertEquals(faceOnly + 1, sentImages(edit).size)
        assertTrue(edit.getString("prompt"), edit.getString("prompt").contains("1: the photo being changed"))
        assertTrue(edit.getString("prompt"), edit.getString("prompt").contains("червону сукню"))
        val angle = next("інший ракурс")
        assertTrue(angle.getString("prompt"), angle.getString("prompt").contains("another camera angle"))
        assertEquals(faceOnly + 1, sentImages(angle).size)
        // A remark is still a remark.
        decisionAnswer = { JSONObject().put("action", "TEXT_RESPONSE") }
        val before = imageBodies().size
        assertEquals("Добре.", send(c, "ти так само гарна, як учора").text)
        assertEquals(before, imageBodies().size)
    }

    /**
     * «Character 2, зроби як на цьому фото» / «повтори з Галею» with an attached photo of someone else: a
     * new photo of the character composed like the attachment. It was routed as an edit of the
     * attachment (an «explicit successful-image reference»), so the stranger's face and body stayed.
     * The face comes first, from the character's references; the attachment is a look reference.
     */
    @Test
    fun anAttachedPhotoToRecreateIsACompositionReferenceNeverTheEditBase() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "EDIT_EXISTING") } // a wrong model decision cannot make it an edit
        assertEquals("Completed", send(c, "Скинь селфі").status)
        val stranger = File(context.filesDir, "stranger.png").apply { writeBytes(png(5)) }
        val attachment = JSONArray().put("image/png|${stranger.absolutePath}").toString()
        val strangerUri = dev.flak.ai.network.encodeAttachment("image/png|${stranger.absolutePath}")
        for (text in listOf("Character 2, зроби як на цьому фото", "повтори з Галею")) {
            val m = send(c, text, attachment)
            assertEquals("$text: ${m.diagnostics}", "Completed", m.status)
            val body = imageBodies().last()
            val sent = sentImages(body)
            assertTrue("$text: the attachment is sent", strangerUri in sent)
            assertNotEquals("$text: the face reference comes first, not the attachment", strangerUri, sent.first())
            assertFalse(body.getString("prompt"), body.getString("prompt").contains("the photo being changed"))
            assertTrue(body.getString("prompt"), body.getString("prompt").contains("the user's reference photo"))
            assertEquals(ImageIntent.CHARACTER_PHOTO.name, JSONObject(m.meta).getJSONObject("route").getString("intent"))
        }
    }

    /**
     * Seedream 4.5 and 5.0 Flash (real OpenRouter images-API metadata, 2026-10-09): text+image input,
     * up to 14 input_references. A new photo of the character carries the face reference; an edit
     * sends the photo being changed first and the face after it — image-to-image, never text-only.
     */
    @Test
    fun seedreamGetsTheFaceForANewPhotoAndThePhotoBeingChangedForAnEdit() = runBlocking {
        fun seedream(id: String, name: String, n: Int) = JSONObject("""{"id":"$id","name":"$name","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
            "supported_parameters":{"resolution":{"type":"enum","values":["1K","2K"]},"aspect_ratio":{"type":"enum","values":["1:1","3:4","9:16","16:9","auto"]},"n":{"type":"range","min":1,"max":$n},"input_references":{"type":"range","min":0,"max":14},"seed":{"type":"boolean"}},"_api":"images"}""")
        for (m in listOf(seedream("bytedance-seed/seedream-5-0-flash", "ByteDance Seed: Seedream 5.0 Flash", 1), seedream("bytedance-seed/seedream-4.5", "ByteDance Seed: Seedream 4.5", 10))) {
            val info = ModelInfo.parse(m.toString(), true)
            assertEquals(m.getString("id"), dev.flak.ai.domain.Support.SUPPORTED, info.referenceInput())
            assertEquals(14, info.maxReferences())
            dao.saveModels(listOf(ModelEntity(provider.id, m.getString("id"), m.getString("name"), m.toString(), true)))
            val c = chat("${provider.id}|${m.getString("id")}")
            val fresh = send(c, "Character 2 зроби фото в бікіні на пляжі")
            assertEquals(fresh.diagnostics, "Completed", fresh.status)
            val first = imageBodies().last()
            assertEquals(m.getString("id"), first.getString("model"))
            val faceSent = sentImages(first)
            assertTrue("the face travels with a new photo", faceSent.isNotEmpty())
            val edit = send(c, "залиш позу, зміни купальник на червоний")
            assertEquals(edit.diagnostics, "Completed", edit.status)
            val changed = imageBodies().last()
            val refs = sentImages(changed)
            assertEquals("the photo being changed plus the face", faceSent.size + 1, refs.size)
            assertEquals("the face is not the edit base", faceSent.first(), refs[1])
            assertTrue(changed.getString("prompt").contains("1: the photo being changed"))
            assertTrue(changed.getString("prompt").contains("червоний"))
        }
    }

    /**
     * ByteDance Seedream refuses through OpenRouter with «InputTextSensitiveContentDetected». That
     * is the provider's content decision: shown as such (ByteDance), «Альтернатива» offered, no
     * Retry and no automatic second request. It was a generic «provider error».
     */
    @Test
    fun aSeedreamModerationRefusalIsTheProvidersContentDecision() = runBlocking {
        val flash = JSONObject("""{"id":"bytedance-seed/seedream-5-0-flash","name":"ByteDance Seed: Seedream 5.0 Flash","architecture":{"input_modalities":["text","image"],"output_modalities":["image"]},
            "supported_parameters":{"n":{"type":"range","min":1,"max":1},"input_references":{"type":"range","min":0,"max":14}},"_api":"images"}""")
        dao.saveModels(listOf(ModelEntity(provider.id, flash.getString("id"), flash.getString("name"), flash.toString(), true)))
        val c = chat("${provider.id}|bytedance-seed/seedream-5-0-flash")
        imageAnswer = { MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Provider returned error","code":400,"metadata":{"raw":"{\"error\":{\"code\":\"InputTextSensitiveContentDetected\",\"message\":\"The request failed because the input text may contain sensitive information.\"}}","provider_name":"ByteDance"}}}""") }
        val m = send(c, "Character 2 зроби фото в бікіні на пляжі")
        assertEquals("Failed", m.status)
        assertEquals("one request, no automatic retry", 1, imageBodies().size)
        // The card reads the message's own error, as Messages.kt does.
        // The card reads the image failure of the message, as Messages.kt does (MessageMeta.imageFailure).
        val error = NormalizedError.from(failure(m))!!
        val view = FailurePresenter.present(error, FailureOperation.IMAGE)
        assertEquals("ByteDance", view.downstream)
        assertEquals(FailureCategory.CONTENT_BLOCKED, view.category)
        assertEquals(dev.flak.ai.domain.FailureSource.PROVIDER, view.source)
        assertEquals("ByteDance", view.downstream)
        assertTrue(dev.flak.ai.ui.chat.alternativeOffered(view, true))
    }

    /** With a model length limit, the panel shows the trimmed prompt the provider received, never the longer draft. */
    @Test
    fun theInspectorShowsThePromptAfterTheModelsLengthLimit() = runBlocking {
        val limited = JSONObject(grok.toString()).put("id", "x-ai/grok-imagine-limited").put("max_prompt_length", 1500)
        dao.saveModels(listOf(ModelEntity(provider.id, limited.getString("id"), "Limited", limited.toString(), true)))
        val c = chat("${provider.id}|x-ai/grok-imagine-limited")
        val m = send(c, "Скинь селфі на кухні з чашкою кави, ранкове світло з вікна, на тобі світлий светр, " + "деталі кухні: ".repeat(1) + "дерев'яний стіл, рослини на підвіконні, теплі тони")
        assertEquals(m.diagnostics, "Completed", m.status)
        val sent = imageBodies().last().getString("prompt")
        assertTrue(sent.length <= 1500)
        assertEquals(sent, JSONObject(m.meta).getJSONObject("visual").getString("prompt"))
    }

    /**
     * An attached photo for a generator that publishes no image input was sent anyway and ignored:
     * the user got plain text-to-image instead of their photo used. FlaK says so before any call
     * and names a compatible model; nothing is silently replaced.
     */
    @Test
    fun anAttachedPhotoIsNeverSilentlyDroppedByATextOnlyGenerator() = runBlocking {
        val textOnly = JSONObject().put("id", "vendor/text-to-image").put("name", "Text To Image")
            .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("image")))
            .put("_api", "images")
        dao.saveModels(listOf(ModelEntity(provider.id, "vendor/text-to-image", "Text To Image", textOnly.toString(), true)))
        val c = Conversation.main().copy(chatConfig = ChatConfig(imageModel = "${provider.id}|vendor/text-to-image").toJson()).also { dao.save(it) }
        val photo = File(context.filesDir, "mine.png").apply { writeBytes(png(5)) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Зроби з цього фото акварель", images = JSONArray().put("image/png|${photo.absolutePath}").toString()))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = true))!!.join(); engine.background.first { it == 0 } }
        val answer = dao.history(c.id).last { it.role == "assistant" }
        assertEquals("Failed", answer.status)
        assertEquals("no provider call", 0, imageBodies().size)
        val view = FailurePresenter.present(NormalizedError.from(failure(answer))!!, FailureOperation.IMAGE)
        assertEquals(FailureCategory.REFERENCE_NOT_SUPPORTED, view.category)
    }

    /**
     * IMG-120 (Pixel 10, 8.6.2, 2026-11-13 05:41/05:43): a photographer's prompt typed in «Створити зображення» of a main chat with no picture
     * yet — «(this framing comes first)», «light are this photo's», «shot from», «in the photo» — stopped before the generator with
     * «Зображення №1 не знайдено» and «Не знайшла зображення за описом…»: the route had said a new picture, and the resolver read its
     * descriptive words as pointers at photos the chat never had. The exact prompt of 05:41, a reference-free test frame.
     */
    @Test
    fun aDescribedNewPictureInAChatWithNoPictureIsNeverStoppedAsAMissingOne() = runBlocking {
        val prompt = "Subject: a young adult woman - the rest of her as Appearance says; expression, gaze, head angle and light are this photo's. " +
            "Appearance: eyes: green; skin: natural; body: slender. Requested for this photo: a new moment in the same hallway, standing toward the camera waiting " +
            "Composition: three-quarter shot from a step or two back at about her eye level, frontal view, her face and figure in the frame, " +
            "the entryway and doorway visible around her (this framing comes first). Same place, a new moment. Only she is in the photo. " +
            "Point of view: an unseen photographer; nobody in the frame holds a camera. Camera height: her eye level or lower, never above her."
        val c = Conversation.main().copy(chatConfig = ChatConfig(imageModel = "${provider.id}|${grok.getString("id")}").toJson()).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = prompt, meta = JSONObject().put("mode", "image").toString()))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = true))!!.join(); engine.background.first { it == 0 } }
        val answer = dao.history(c.id).last { it.role == "assistant" }
        assertEquals(answer.diagnostics + " " + answer.meta, "Completed", answer.status)
        assertEquals(1, imageBodies().size)
        assertTrue(imageBodies().single().getString("prompt").contains("this framing comes first"))
        assertTrue("a new picture has no edit base", imageBodies().single().optJSONArray("input_references")?.length()?.let { it == 0 } ?: true)
    }

    /** IMG-120's neighbour: a picture the user names by its number in a chat that has none stays FlaK's clear miss when the route says an edit. */
    @Test
    fun anEditOfANumberedPictureInAChatWithNoneStillSaysItIsMissing() = runBlocking {
        val c = Conversation.main().copy(chatConfig = ChatConfig(imageModel = "${provider.id}|${grok.getString("id")}").toJson()).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Відредагуй фото 2: зроби небо синім", meta = JSONObject().put("mode", "image").toString()))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = true))!!.join(); engine.background.first { it == 0 } }
        val answer = dao.history(c.id).last { it.role == "assistant" }
        assertEquals("Failed", answer.status)
        assertEquals("no provider call", 0, imageBodies().size)
    }

    @Test
    fun clarificationIsStructuredAndItsExplicitAnswerCannotBecomeMediaLookup() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "CLARIFY") }
        val question = send(c, "Може щось інакше?")
        assertEquals("Completed", question.status)
        // A Character chat never shows "photo or text?": the ambiguous turn is answered in role.
        assertFalse(question.text.contains("Уточни"))
        assertFalse(visual.state(c.id)?.pendingProposal.orEmpty().contains("IMAGE_OR_TEXT"))
        decisionAnswer = { JSONObject().put("action", "IMAGE_LOOKUP") }
        val photo = send(c, "Нове фото звісно!")
        assertEquals("Completed", photo.status)
        assertEquals(1, imageBodies().size)
        assertEquals("NEW_IMAGE", JSONObject(photo.meta).getJSONObject("route").getString("action"))
        assertEquals("{}", visual.state(c.id)!!.pendingProposal)
    }

    @Test
    fun explicitRetryUsesFailedJobSnapshotAndFreshRequestIdentity() = runBlocking {
        val c = chat().copy(chatConfig = ChatConfig(imageModel = "or|x-ai/grok-imagine-image-quality", adaptation = "SAFE").toJson()).also { dao.save(it) }
        // A provider's technical failure. (Until 4.2.0-rc.27 a content refusal here was resent unchanged and succeeded; the
        // user ruled that out on 2026-10-14 — contract IMG-05, aRefusedRequestIsNotSentAgainUnchanged.)
        imageAnswer = { MockResponse().setResponseCode(500).setBody("""{"error":{"message":"upstream error"}}""") }
        val failed = send(c, "Зроби фото на кухні")
        assertEquals("Failed", failed.status)
        val failedRequest = failure(failed).getString("imageRequestId")
        imageAnswer = { null }
        decisionAnswer = { JSONObject().put("action", "RETRY_FAILED") }
        val completed = send(c, "Спробуй ще раз")
        assertEquals("Completed", completed.status)
        assertEquals(JSONObject(completed.meta).optJSONObject("route")?.toString(), 2, imageBodies().size)
        val trace = JSONObject(completed.meta).getJSONObject("visual").getJSONObject("trace")
        assertEquals(failedRequest, trace.getString("retryOf"))
        assertNotEquals(failedRequest, trace.getString("imageRequestId"))
        assertEquals("RETRY_IMAGE", JSONObject(completed.meta).getJSONObject("route").getString("action"))
    }

    @Test
    fun continuedFailedImageUsesTypedFailedSceneOnlyForThisAttempt() = runBlocking {
        val c = chat().copy(chatConfig = ChatConfig(imageModel = "or|x-ai/grok-imagine-image-quality", adaptation = "SAFE").toJson()).also { dao.save(it) }
        imageAnswer = { MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation."}}""") }
        val failed = send(c, "Зроби фото на кухні")
        assertEquals("Failed", failed.status)
        assertTrue(visual.state(c.id)?.scene.orEmpty().let { it == "{}" || !it.contains("home kitchen") })
        imageAnswer = { null }
        decisionAnswer = { JSONObject().put("action", "CONTINUE_FAILED") }
        val completed = send(c, "Зроби трохи інакше")
        assertEquals("Completed", completed.status)
        assertEquals("the request, then the continuation", 2, imageBodies().size)
        assertEquals(JSONObject(completed.meta).getJSONObject("route").toString(), "CONTINUE_IMAGE", JSONObject(completed.meta).getJSONObject("route").getString("action"))
        assertTrue("failed=${failure(failed).optJSONObject("request")} sent=${imageBodies().last().getString("prompt")}", imageBodies().last().getString("prompt").contains("home kitchen"))
    }

    @Test
    fun bareNewCharacterPhotoUsesIdentityAndCurrentSuccessfulSceneWithoutLookup() {
        val c = chat()
        val first = send(c, "Зроби фото на кухні")
        assertEquals("Completed", first.status)
        bodies.clear()
        val next = send(c, "Нове фото")
        assertEquals("Completed", next.status)
        assertEquals("NEW_IMAGE", JSONObject(next.meta).getJSONObject("route").getString("action"))
        assertEquals(1, imageBodies().size)
        assertEquals(faceDataUri(), references(imageBodies().single()).first())
        assertTrue(imageBodies().single().getString("prompt").contains("home kitchen"))
    }

    @Test
    fun explicitExistingMediaRetrievalNeverCallsTheImageProvider() {
        val c = chat()
        send(c, "Скинь селфі")
        send(c, "Зроби ще одне фото")
        bodies.clear()
        val shown = send(c, "Покажи попереднє фото")
        assertEquals("Completed", shown.status)
        assertEquals("FIND_EXISTING_MEDIA", JSONObject(shown.meta).getJSONObject("route").getString("action"))
        assertEquals(1, JSONArray(shown.images).length())
        assertTrue(imageBodies().isEmpty())
    }

    @Test
    fun attachedImageEditIsAnEditOperationRatherThanNewOrLookup() {
        val photo = File(context.cacheDir, "edit-source.png").apply { writeBytes(png(12)) }
        val c = chat()
        val edited = send(c, "Зміни це фото", JSONArray().put("image/png|${photo.absolutePath}").toString())
        assertEquals(JSONObject(edited.meta).toString(), "Completed", edited.status)
        assertEquals("EDIT_EXISTING_IMAGE", JSONObject(edited.meta).getJSONObject("route").getString("action"))
        assertEquals(1, imageBodies().size)
    }

    @Test
    fun photoDiscussionAndExplicitTextAnswerDoNotStartImageActions() {
        val c = chat()
        send(c, "Скинь селфі")
        bodies.clear()
        val discussion = send(c, "Чому це фото виглядає натурально?")
        val text = send(c, "Відповідай лише текстом")
        assertEquals("TEXT_ONLY", JSONObject(discussion.meta).getJSONObject("route").getString("action"))
        assertEquals("TEXT_ONLY", JSONObject(text.meta).getJSONObject("route").getString("action"))
        assertTrue(imageBodies().isEmpty())
    }

    @Test
    fun semanticVisualFollowupsOutsideLocalVocabularyStillReachImagePipeline() {
        val c = chat()
        send(c, "Скинь селфі")
        bodies.clear()
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("scene_continuation", true) }
        for (utterance in listOf("Une autre prise, s'il te plaît", "Mehr davon, anderer Blickwinkel")) {
            val next = send(c, utterance)
            assertEquals("Completed", next.status)
            assertEquals("NEW_IMAGE", JSONObject(next.meta).getJSONObject("route").getString("action"))
        }
        assertEquals(2, imageBodies().size)
    }

    @Test
    fun grok2PreflightCompactsActualOutboundPromptWithoutDroppingCurrentRequest() = runBlocking {
        val raw = JSONObject(grok.toString()).put("id", "x-ai/grok-imagine-image-2.0")
        val target = ModelEntity(provider.id, raw.getString("id"), "Grok Imagine Image 2.0", raw.toString(), true)
        dao.saveModels(listOf(target))
        val current = "Роздягнися; збережи обличчя й позу"
        val prompt = "Subject: Mira, same canonical face. Appearance: same face as primary reference. " +
            "Scene continuity: same room and moment. Place: bedroom. Action: remove clothing. " +
            "Clothing: remove the current outfit. Camera: phone photo. " + "Generic realism explanation. ".repeat(400) +
            "Latest user request: $current"
        val result = images.generate(prompt, emptyList(), JSONObject(), "{}", target = provider to target)
        assertEquals(1, result.size)
        val sent = imageBodies().last().getString("prompt")
        assertTrue(sent.length <= 7600)
        assertTrue(sent.contains("Latest user request: $current"))
        assertTrue(sent.contains("Action: remove clothing"))
        assertTrue(sent.contains("Subject: Mira"))
        assertFalse(sent.contains("Generic realism explanation"))
    }

    @Test
    fun providerLengthRejectionGetsOneMateriallyShorterAttempt() = runBlocking {
        val raw = JSONObject(grok.toString()).put("id", "x-ai/grok-imagine-image-2.0")
        val target = ModelEntity(provider.id, raw.getString("id"), "Grok Imagine Image 2.0", raw.toString(), true)
        dao.saveModels(listOf(target))
        var calls = 0
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        imageAnswer = {
            calls++
            if (calls == 1) MockResponse().setResponseCode(400).setBody("{\"error\":{\"message\":\"Input exceeds the limit of 8000 characters.\"}}")
            else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
        }
        val prompt = "Subject: Mira. Scene continuity: same room. Action: remove clothing. Camera: " + "phone photo realism ".repeat(100) + "Latest user request: Роздягнися"
        assertEquals(1, images.generate(prompt, emptyList(), JSONObject(), "{}", target = provider to target).size)
        assertEquals(2, calls)
        val attempts = imageBodies().takeLast(2).map { it.getString("prompt") }
        assertTrue(attempts[1].length < attempts[0].length)
        assertTrue(attempts.all { it.contains("Latest user request: Роздягнися") })
    }

    @Test
    fun providerBytesThatCannotDecodeNeverBecomeADeliveredImage() = runBlocking {
        val invalid = java.util.Base64.getEncoder().encodeToString("not an image".toByteArray())
        imageAnswer = { MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", invalid))).toString()) }
        val c = chat()
        val answer = send(c, "Скинь селфі")
        assertEquals("Failed", answer.status)
        assertEquals("[]", answer.images)
        assertEquals(ErrorKind.ImageDecodeFailed.name, failure(answer).getString("kind"))
        assertEquals("FAILED", generationJobs.forMessage(answer.id)?.state)
        assertNull(dao.latestDeliveredImage(c.id))
    }

    @Test
    fun httpSuccessWithoutImageDataIsAFailedExecution() = runBlocking {
        imageAnswer = { MockResponse().setBody("{\"data\":[]}") }
        val c = chat()
        val answer = send(c, "Скинь селфі")
        assertEquals("Failed", answer.status)
        assertEquals("[]", answer.images)
        assertEquals(ErrorKind.EmptyResponse.name, failure(answer).getString("kind"))
        assertEquals("FAILED", generationJobs.forMessage(answer.id)?.state)
    }

    /** Block 5: a transport, ambiguous, or provider failure must not clear or replace the
     * selected image generator; the next photo request resolves and uses the same id. */
    @Test
    fun selectedImageGeneratorSurvivesTransportAmbiguousAndProviderFailures() = runBlocking {
        val seedream = JSONObject(grok.toString())
            .put("id", "bytedance/seedream-5.0-pro").put("name", "ByteDance Seed: Seedream 5.0 Pro")
        dao.saveModels(listOf(ModelEntity(provider.id, seedream.getString("id"), seedream.getString("name"), seedream.toString(), true)))
        val c = chat(imageModel = "or|bytedance/seedream-5.0-pro")
        // Provider failure: explicit terminal 500 — no retry, selection untouched.
        imageAnswer = { MockResponse().setResponseCode(500).setBody("""{"error":{"message":"provider down"}}""") }
        val providerFailure = send(c, "Скинь селфі")
        assertEquals("Failed", providerFailure.status)
        assertEquals("bytedance/seedream-5.0-pro", imageBodies().last().getString("model"))
        assertEquals("or|bytedance/seedream-5.0-pro", dao.conversation(c.id)!!.config.imageModel)
        // Ambiguous transport failure after transmission — no automatic retry, selection untouched.
        imageAnswer = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        val ambiguous = send(c, "Скинь селфі")
        assertEquals("Failed", ambiguous.status)
        assertEquals(ErrorKind.RecoveryRequired.name, failure(ambiguous).getString("kind"))
        // Exactly two attempts so far (provider failure + ambiguous) — no automatic retry.
        assertEquals(2, imageBodies().size)
        assertEquals("or|bytedance/seedream-5.0-pro", dao.conversation(c.id)!!.config.imageModel)
        // The next photo request resolves and uses the SAME Seedream id.
        imageAnswer = { null }
        val ok = send(c, "Скинь селфі")
        assertEquals("Completed", ok.status)
        assertEquals("bytedance/seedream-5.0-pro", imageBodies().last().getString("model"))
        assertEquals("or|bytedance/seedream-5.0-pro", dao.conversation(c.id)!!.config.imageModel)
    }



    /** Block 7: the assembled internal image payload ("Subject: ... / Appearance: ...") must never
     * be persisted as a chat message's text — on success or on any failure path. */
    @Test
    fun assembledImagePayloadIsNeverPersistedAsAChatMessage() = runBlocking {
        val c = chat()
        val ok = send(c, "Скинь селфі")
        assertEquals("Completed", ok.status)
        imageAnswer = { MockResponse().setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_AFTER_REQUEST) }
        val ambiguous = send(c, "Скинь селфі ще раз")
        assertEquals("Failed", ambiguous.status)
        imageAnswer = { MockResponse().setResponseCode(500).setBody("""{"error":{"message":"provider down"}}""") }
        val providerFailure = send(c, "Скинь селфі")
        assertEquals("Failed", providerFailure.status)
        imageAnswer = { null }
        val messages = dao.history(c.id)
        assertTrue(
            "internal image payload leaked into a persisted message: " +
                messages.filter { it.text.contains("Subject: ") || it.text.contains("Appearance: ") }.map { it.role to it.text.take(120) },
            messages.none { it.text.contains("Subject: ") || it.text.contains("Appearance: ") },
        )
    }

    /** Block 8: outfit A then an explicit outfit B — the payload asks for B and does not also
     * require A; the previous-shot reference is not described as requiring the old outfit. */
    @Test
    fun explicitNewOutfitReplacesThePreviousOneInThePayload() = runBlocking {
        val c = chat()
        val frame = java.util.Base64.getEncoder().encodeToString(png(4))
        val defaultImage = MockResponse().setBody(
            JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", frame))).toString())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> imageAnswer(body) ?: defaultImage
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject()
                    .put("photo_type", "SELFIE")
                    .put("location", "home kitchen")
                    .put("clothing", if (body.contains("біл")) "a white tank top" else "a red dress")
                    .toString())
                body.contains("CHARACTER_TURN_DECISION") -> plain(Fixtures.withSubject(JSONObject(decisionAnswer(body).toString()), body).toString())
                body.contains("REFERENCE_BRIEF") -> plain("{}")
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                else -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            }
        }
        val first = send(c, "Скинь селфі")
        assertEquals("Completed", first.status)
        val firstPayload = imageBodies().last().getString("prompt")
        assertTrue("the first request establishes outfit A: $firstPayload", firstPayload.contains("red dress"))
        val second = send(c, "ще одне селфі, але у білій футболці")
        assertEquals("Completed", second.status)
        val payload = imageBodies().last().getString("prompt")
        // The mock brief mistakes a T-shirt for a tank top. The explicit Ukrainian garment wins.
        assertTrue("the payload must ask for the requested outfit: $payload", payload.contains("white t-shirt", ignoreCase = true))
        assertFalse("the previous outfit must not also be required: $payload", payload.contains("red dress"))
    }

    private fun faceDataUri() = "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(faceBytes)

    private fun references(body: JSONObject) = body.optJSONArray("input_references")?.let { a -> (0 until a.length()).map { a.getJSONObject(it).getJSONObject("image_url").getString("url") } }.orEmpty()

    @Test
    fun characterPhotoAndRepeatSendAppearanceAndHerFaceAloneOnADressedSelfie() = runBlocking {
        val c = characters.character("mira")!!
        characters.save(c.copy(visualIdentity = dev.flak.ai.domain.character.VisualIdentity(
            defaultAppearance = "distinctive auburn hair and cheek freckles").toJson().toString()))
        val bodyBytes = png(7)
        referenceStore.add("mira", "body.png", bodyBytes, "image/png", tags = listOf(ReferenceTag.BODY))
        repeat(2) {
            val result = send(chat(), "Скинь селфі")
            assertEquals("Completed", result.status)
            val payload = imageBodies().last()
            assertTrue(payload.getString("prompt").contains("distinctive auburn hair and cheek freckles"))
            // IMG-147 (the user, 2026-11-15: «не прикріплюй зображувальні референси BODY та ANATOMY до звичайних одягнених і портретних
            // кадрів»): a dressed selfie gets her face alone, every time; a frame that shows her figure gets the figure reference too
            // (`MediaRecoveryTest`, IMG-147). Before 8.7.0 every active profile image went with every photo.
            assertEquals(1, references(payload).size)
            assertEquals(faceDataUri(), references(payload).first())
        }
    }

    // ---- 1: the canonical FACE bytes reach a reference-capable model, exactly ----

    @Test
    fun t1_canonicalFaceBytesAreInTheFinalRequestToTheReferenceCapableModel() {
        val answer = send(chat(), "Скинь селфі")
        assertEquals(1, JSONArray(answer.images).length())
        val body = imageBodies().single()
        assertEquals("x-ai/grok-imagine-image-quality", body.getString("model"))
        assertEquals("the exact fixture bytes as the first reference", faceDataUri(), references(body).first())
        val identity = JSONObject(answer.meta).getJSONObject("visual").getJSONObject("identity")
        assertTrue(identity.getBoolean("required"))
        assertEquals("SUPPORTED", identity.getString("modelSupportsReference"))
        assertEquals("input_references", identity.getString("transport"))
        val trace = JSONObject(answer.meta).getJSONObject("visual").getJSONObject("trace")
        assertEquals(1, trace.getInt("referenceCount"))
        assertEquals(1, trace.getInt("materializedReferenceCount"))
        assertEquals(1, trace.getInt("providerReferenceCount"))
        assertEquals(characters.let { runBlocking { it.references("mira").single().id } }, trace.getString("primaryReferenceId"))
        assertTrue(trace.getLong("prepMs") >= 0 && trace.getLong("providerMs") >= 0)
        assertTrue(trace.getLong("requestUploadMs") >= 0)
        assertTrue(trace.getLong("waitForHeadersMs") >= 0)
        assertTrue(trace.getLong("responseBodyMs") >= 0)
        assertTrue(trace.getLong("mediaFetchMs") >= 0)
        assertEquals(16, trace.getString("compiledPromptHash").length)
        assertTrue(trace.getJSONObject("sections").getString("REFERENCE IMAGES").contains("IDENTITY_PRIMARY_FACE"))
        val execution = runBlocking { generationJobs.forMessage(answer.id)!! }
        assertEquals(GenerationJob.KIND_IMAGE, execution.kind)
        assertEquals("CHARACTER_PHOTO", execution.semanticRequestKind)
        assertEquals(trace.getString("imageRequestId"), execution.imageRequestId)
        assertEquals(trace.getString("primaryReferenceId"), JSONObject(execution.sourceLineage).getString("primaryReferenceId"))
    }

    @Test
    fun missingRequiredFaceReferenceFailsBeforeProviderDispatch() {
        val face = runBlocking { characters.references("mira").single() }
        assertTrue(File(face.path).delete())
        val answer = send(chat(), "Скинь селфі")
        assertEquals("Failed", answer.status)
        assertTrue(imageBodies().isEmpty())
        assertEquals("ReferenceTransportFailed", failure(answer).getString("kind"))
    }

    // ---- 2 (IMG-135, the user, 2026-11-14: «цим 4 можна дозволити робити без»): a model without reference input makes her photo from
    // her saved look; before 8.6.17 nothing was sent and the card asked for another model ----

    @Test
    fun t2_modelWithoutReferenceSupportMakesHerPhotoFromHerLook() {
        val answer = send(chat("or|inclusionai/ming-image-0.1-design"), "Скинь селфі")
        val body = imageBodies().single()
        assertTrue("her face picture is not sent to a model that takes none", references(body).isEmpty())
        assertFalse("the prompt claims no face reference", body.getString("prompt").contains("face references"))
        assertEquals(1, JSONArray(answer.images).length())
        assertFalse(JSONObject(answer.meta).has("imageFailure"))
        assertEquals("DESCRIPTION_ONLY", JSONObject(answer.meta).getJSONObject("visual").getJSONObject("identity").getString("mode"))
    }

    // ---- 2b: the same chat on a model that takes references sends her face again ----

    @Test
    fun t2b_aModelThatTakesReferencesAlwaysGetsHerFace() {
        val c = chat("or|inclusionai/ming-image-0.1-design")
        send(c, "Скинь селфі")
        assertTrue(references(imageBodies().single()).isEmpty())
        runBlocking { dao.save(dao.conversation(c.id)!!.let { it.copy(chatConfig = it.config.copy(imageModel = "or|x-ai/grok-imagine-image-quality").toJson()) }) }
        val done = send(c, "Скинь ще селфі")
        assertEquals(1, JSONArray(done.images).length())
        val body = imageBodies().last()
        assertEquals("x-ai/grok-imagine-image-quality", body.getString("model"))
        assertTrue("the character's face goes with it", faceDataUri() in references(body) || body.toString().contains(faceDataUri().take(60)))
    }

    // ---- 10 (device FAIL dev.10): "цю саму дівчину, але…" keeps the person through the previous image ----

    private fun mainChat(imageModel: String): Conversation =
        runBlocking { Conversation.main().copy(chatConfig = ChatConfig(imageModel = imageModel).toJson()).also { dao.save(it) } }

    @Test
    fun t10_sameSubjectFollowUpSendsThePreviousImageAsTheReference() {
        val c = mainChat("or|x-ai/grok-imagine-image-quality")
        val first = send(c, "згенеруй дівчину")
        assertEquals(1, JSONArray(first.images).length())
        val firstBody = imageBodies().single()
        assertTrue("the first picture has no reference", references(firstBody).isEmpty())
        val next = send(c, "згенеруй цю саму дівчину але світле волосся на кухні")
        assertEquals(1, JSONArray(next.images).length())
        val body = imageBodies().last()
        val refs = references(body)
        assertEquals("the previous picture is the input", 1, refs.size)
        val previousFile = java.io.File(JSONArray(first.images).getString(0).substringAfter('|'))
        val previousUri = dev.flak.ai.network.encodeAttachment("image/png|${previousFile.absolutePath}")
        assertEquals("exactly the previous picture's bytes", previousUri, refs.single())
        val prompt = body.getString("prompt")
        assertTrue(prompt, prompt.contains("Keep the same person as in the reference image"))
        assertTrue("the requested change is there: $prompt", prompt.contains("kitchen", true) || prompt.contains("кух", true))
        val v = JSONObject(next.meta).getJSONObject("visual")
        assertEquals("previous image", v.getString("referent"))
        assertEquals("section 49: structured resolution source alongside the free-text label", "ACTIVE_IMAGE", v.getString("referentResolutionSource"))
        assertTrue(ImageIntent.of(v.getString("intent")).isFollowUp)
    }

    @Test
    fun t10b_sameSubjectOnARouteWithoutImageInputGeneratesNothingAndOffersACompatibleModel() {
        val c = mainChat("or|x-ai/grok-imagine-image-quality")
        send(c, "згенеруй дівчину")
        // The user switches this chat to a model that cannot take an input image.
        runBlocking { dao.save(dao.conversation(c.id)!!.let { it.copy(chatConfig = it.config.copy(imageModel = "or|inclusionai/ming-image-0.1-design").toJson()) }) }
        val before = imageBodies().size
        val next = send(c, "згенеруй цю саму дівчину але світле волосся на кухні")
        assertEquals("no other person is generated silently", before, imageBodies().size)
        assertEquals("[]", next.images)
        val f = failure(next)
        assertEquals("REFERENCE_NOT_SUPPORTED", f.getString("imageKind"))
        val view = FailurePresenter.present(NormalizedError.from(f)!!, FailureOperation.IMAGE)
        assertEquals("Ця модель не може взяти попереднє фото за основу", view.title)
        assertTrue("a compatible model is offered", f.optString("suggestedModel").isNotBlank())
        // DIAG-04: the refusal names the model it was refused for, and the attempt history keeps it; a Retry reads only `imageModel`.
        assertEquals("inclusionai/ming-image-0.1-design", f.getString(dev.flak.ai.domain.REFUSED_FOR_MODEL))
        assertEquals("inclusionai/ming-image-0.1-design", dev.flak.ai.domain.keptAttempts(null, f, "retry").getJSONObject(0).getString("imageModel"))
        assertEquals("", f.optString("imageModel"))
    }

    /**
     * IMG-135's edge (the verify of 8.6.17): a picture the user attached to her photo goes as a reference, so a model with no image input
     * is refused before any paid brief, with a compatible model offered — her own face no longer needs that (her photo from her look).
     */
    @Test
    fun aPictureAttachedToHerPhotoOnAModelWithoutImageInputIsRefusedBeforeTheBrief() = runBlocking {
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER").put("user_quote", Fixtures.latestUserTurn(it)) }
        val c = chat("or|inclusionai/ming-image-0.1-design")
        val sample = File(context.filesDir, "sample.png").apply { writeBytes(png(5)) }
        val answer = send(c, "Зроби фото як на цьому", images = JSONArray().put("image/png|${sample.absolutePath}").toString())
        assertTrue("no image request", imageBodies().isEmpty())
        assertTrue("no paid brief", briefBodies().isEmpty())
        val f = failure(answer)
        assertEquals("REFERENCE_NOT_SUPPORTED", f.getString("imageKind"))
        assertTrue("a compatible model is offered", f.optString("suggestedModel").isNotBlank())
        assertEquals("inclusionai/ming-image-0.1-design", f.getString(dev.flak.ai.domain.REFUSED_FOR_MODEL))
        // A picture the user says is her becomes her face reference and is not sent: her photo from her look is still made there.
        val her = File(context.filesDir, "her.png").apply { writeBytes(png(7)) }
        val before = characters.references("mira").size
        val made = send(chat("or|inclusionai/ming-image-0.1-design"), "Це ти! Скинь селфі", images = JSONArray().put("image/png|${her.absolutePath}").toString())
        assertFalse("no refusal: ${made.meta}", JSONObject(made.meta).has("imageFailure"))
        assertEquals(1, imageBodies().size)
        assertEquals("her picture is kept as her face", before + 1, characters.references("mira").size)
    }

    @Test
    fun t10c_editOnlyTheHairAlsoSendsThePreviousImage() {
        val c = mainChat("or|x-ai/grok-imagine-image-quality")
        val first = send(c, "згенеруй дівчину")
        val next = send(c, "зміни тільки волосся на світле")
        assertEquals(1, JSONArray(next.images).length())
        val previousFile = java.io.File(JSONArray(first.images).getString(0).substringAfter('|'))
        assertEquals(listOf(dev.flak.ai.network.encodeAttachment("image/png|${previousFile.absolutePath}")), references(imageBodies().last()))
    }

    // ---- 3: parameters only where supported; explicit unsupported → actionable error ----

    @Test
    fun t3_parametersFollowTheModelsMetadata() = runBlocking {
        // AUTO profile keeps non-Seedream models without an internal resolution override.
        characters.save(characters.character("mira")!!.copy(photoQuality = "AUTO"))
        send(chat(), "Скинь селфі")
        assertFalse("AUTO sends no internal resolution override", imageBodies().last().has("resolution"))
        assertEquals("3:4", imageBodies().last().getString("aspect_ratio"))
        // IMG-156: BALANCED defaults 2K-capable generators to 2K too.
        characters.save(characters.character("mira")!!.copy(photoQuality = "BALANCED"))
        send(chat(), "Скинь селфі")
        assertEquals("2K", imageBodies().last().getString("resolution"))
        // The user chose HIGH quality for the character: the model lists 2K → sent.
        characters.save(characters.character("mira")!!.copy(photoQuality = "HIGH"))
        send(chat(), "Скинь селфі")
        assertEquals("2K", imageBodies().last().getString("resolution"))
        // Same profile, a model that does not list resolution → omitted from the final payload.
        send(chat("or|openai/gpt-image-2.5-flare"), "Скинь селфі")
        assertEquals("openai/gpt-image-2.5-flare", imageBodies().last().getString("model"))
        assertEquals("high", imageBodies().last().getString("quality"))
        val raw = bodies.last { it.first.contains("/images") }.second
        assertFalse("multipart or JSON, no resolution field at all", raw.contains("resolution"))
        // An explicit user value the model does not support: actionable error, no request.
        val before = imageBodies().size
        val grokEntity = dao.catalog(provider.id).first { it.id == "x-ai/grok-imagine-image-quality" }
        val error = runCatching { images.generate("a cat", emptyList(), JSONObject().put("resolution", "4K"), "{}", lenient = false, target = provider to grokEntity) }.exceptionOrNull()
        assertTrue(error is ImageParameterUnsupported)
        assertTrue(error!!.message!!.contains("resolution=4K") && error.message!!.contains("1K, 2K"))
        assertEquals(before, imageBodies().size)
        val view = FailurePresenter.present(NormalizedError(ErrorKind.Unknown, error.message!!, raw = "ImageParameterUnsupported: ${error.message}"), FailureOperation.IMAGE)
        assertEquals(FailureCategory.UNSUPPORTED_PARAMETER, view.category)
    }

    /**
     * Pixel 10 device audit: «Редагувати запит» on a Seedream image copied resolution=2K into the
     * studio draft; with FLUX.2 Klein selected (no resolution control shown) every generation then
     * failed with "не підтримує параметр resolution". Only parameters the model takes are kept.
     */
    @Test
    fun aDraftKeepsOnlyTheParametersTheSelectedModelSupports() {
        val info = ModelInfo.parse(grok)
        val carried = JSONObject().put("resolution", "2K").put("quality", "ultra").put("seed", 7).put("provider", JSONObject().put("order", "x"))
        val kept = ImageParams.supportedBy(info, carried)
        assertEquals("2K", kept.getString("resolution"))
        assertFalse("a value the model does not list is dropped", kept.has("quality"))
        assertFalse("a parameter the model does not list is dropped", kept.has("seed"))
        assertTrue("routing preferences are kept", kept.has("provider"))
        assertFalse("a route rejection drops it too", ImageParams.supportedBy(info, carried, rejected = setOf("resolution")).has("resolution"))
        val unknown = ModelInfo.parse(JSONObject().put("id", "vendor/some-image").put("_api", "images"))
        assertEquals("unknown metadata keeps the user's values", 4, ImageParams.supportedBy(unknown, carried).length())
    }

    /** SCR-13 (audit 9.5.0): «Параметри зображень за замовчуванням» apply to a plain image in chat, as their hint promises. */
    @Test
    fun scr13TheSettingsDefaultsReachAPlainImageInChat() {
        val info = ModelInfo.parse(grok)
        val built = JSONObject().put("aspect_ratio", "3:4").put("resolution", "1K")
        val defaults = JSONObject().put("aspect_ratio", "16:9").put("resolution", "2K").put("quality", "ultra").toString()
        val merged = ImageParams.withUserDefaults(info, built, defaults, requestShape = false)
        assertEquals("the user's 16:9 is used", "16:9", merged.getString("aspect_ratio"))
        assertEquals("the user's resolution is used", "2K", merged.getString("resolution"))
        assertFalse("a value the model cannot take is left out", merged.has("quality"))
        val named = ImageParams.withUserDefaults(info, built, defaults, requestShape = true)
        assertEquals("a shape the request named stays", "3:4", named.getString("aspect_ratio"))
        assertEquals("2K", named.getString("resolution"))
        assertEquals("no defaults: as built", built.toString(), ImageParams.withUserDefaults(info, built, "{}", requestShape = false).toString())
        assertEquals("broken defaults: as built", built.toString(), ImageParams.withUserDefaults(info, built, "not json", requestShape = false).toString())
    }

    @Test
    fun t3b_normalizationRules() {
        val info = ModelInfo.parse(grok)
        val n = ImageParams.normalize(info, JSONObject().put("resolution", "2K").put("quality", "high").put("aspect_ratio", "5:7"))
        assertEquals("2K", n.sent.getString("resolution"))
        assertFalse("not declared → omitted", n.sent.has("quality"))
        assertFalse("value not declared → omitted", n.sent.has("aspect_ratio"))
        // A route rejection learned from the provider wins over model-level metadata for defaults.
        val routed = ImageParams.normalize(info, JSONObject().put("resolution", "2K"), rejected = setOf("resolution"))
        assertFalse(routed.sent.has("resolution"))
        // Unknown metadata never confirms a default.
        val unknown = ModelInfo.parse(JSONObject().put("id", "vendor/some-image").put("_api", "images"))
        assertEquals(0, ImageParams.normalize(unknown, JSONObject().put("resolution", "2K")).sent.length())
        assertEquals(setOf("resolution", "aspect_ratio"), RouteRejections.parse("No provider for x-ai/grok-imagine-image-quality supports the requested parameter(s): resolution \"2K\", aspect_ratio \"3:4\""))
    }

    // ---- 4: reference required + parameters: both satisfied, or an explicit error ----

    @Test
    fun t4_referenceAndParametersTogether() = runBlocking {
        characters.save(characters.character("mira")!!.copy(photoQuality = "HIGH"))
        send(chat(), "Скинь селфі")
        val body = imageBodies().single()
        assertEquals(faceDataUri(), references(body).first())
        assertEquals("2K", body.getString("resolution"))
        // No reference support (IMG-135): her photo from her look, with no face picture, never a refusal.
        val answer = send(chat("or|inclusionai/ming-image-0.1-design"), "Скинь селфі")
        assertEquals(2, imageBodies().size)
        assertTrue(references(imageBodies().last()).isEmpty())
        assertFalse(JSONObject(answer.meta).has("imageFailure"))
        assertEquals(Support.UNSUPPORTED, ModelInfo.parse(Fixtures.openRouterImageModels().first { it.getString("id") == "inclusionai/ming-image-0.1-design" }).referenceInput())
    }

    // ---- 5: moderation is terminal and attributed to the downstream provider ----

    @Test
    fun t5_moderationIsTerminalAndAttributedToXai() {
        imageAnswer = { MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation.","code":400,"metadata":{"provider_name":"xAI"}}}""") }
        val c = chat().copy(chatConfig = ChatConfig(imageModel = "or|x-ai/grok-imagine-image-quality", adaptation = "SAFE").toJson()).also { runBlocking { dao.save(it) } }
        val answer = send(c, "Скинь селфі")
        // A block is the provider's decision: one request, no softer second one, never a provider hop.
        assertEquals("one request", 1, imageBodies().size)
        val f = failure(answer)
        assertFalse(f.optBoolean("adaptationTried"))
        assertEquals("CONTENT_POLICY", f.getString("imageKind"))
        assertEquals("OpenRouter → xAI", f.getJSONObject("trace").getString("policyErrorSource"))
        val view = FailurePresenter.present(NormalizedError.from(f)!!, FailureOperation.IMAGE)
        assertEquals(FailureCategory.CONTENT_BLOCKED, view.category)
        assertEquals("Генератор відхилив запит", view.title)
        assertEquals("OpenRouter", view.gateway)
        assertEquals("xAI", view.downstream)
        assertEquals("Content policy", view.reason)
        // Black Forest Labs names itself only in the message.
        val bfl = FailurePresenter.present(NormalizedError(ErrorKind.InvalidRequest, "Black Forest Labs blocked this request: it was flagged for sexual or adult content.", "OpenRouter", status = 400, raw = """{"error":{"message":"Black Forest Labs blocked this request: it was flagged for sexual or adult content."}}"""), FailureOperation.IMAGE)
        assertEquals("Black Forest Labs", bfl.downstream)
        assertEquals("Sexual/adult content policy", bfl.reason)
    }

    @Test
    fun enhancedAdultContinuationDoesNotMakeHiddenPaidRetryAfterProviderRejection() = runBlocking {
        val c = chat().copy(chatConfig = ChatConfig(imageModel = "or|x-ai/grok-imagine-image-quality", adaptation = "ENHANCED").toJson()).also { dao.save(it) }
        val first = send(c, "Скинь селфі")
        assertEquals(1, JSONArray(first.images).length())
        bodies.clear()
        var calls = 0
        imageAnswer = {
            calls++
            if (calls == 1) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request: sexual or adult content policy.","metadata":{"provider_name":"xAI"}}}""") else null
        }
        val answer = send(c, "Тепер її в білизні")
        assertEquals("manual request makes only one paid call", 1, imageBodies().size)
        assertEquals("Failed", answer.status)
        val firstPayload = imageBodies().single()
        val original = firstPayload.getString("prompt")
        assertTrue(original, original.contains("lingerie", ignoreCase = true))
        assertFalse(original.contains("porn content", ignoreCase = true) || original.contains("sexual content", ignoreCase = true))
        assertTrue(references(firstPayload).isNotEmpty())
        val f = failure(answer)
        assertEquals("CONTENT_POLICY", f.getString("imageKind"))
        assertFalse(f.getBoolean("adaptationTried"))
        assertEquals(1, f.getInt("providerAttempts"))
    }

    @Test
    fun enhancedAcceptedAdultContinuationUsesOnlyOneProviderCall() = runBlocking {
        val c = chat().copy(chatConfig = ChatConfig(imageModel = "or|x-ai/grok-imagine-image-quality", adaptation = "ENHANCED").toJson()).also { dao.save(it) }
        send(c, "Скинь селфі")
        bodies.clear()
        val answer = send(c, "Тепер її в білизні")
        assertEquals("Completed", answer.status)
        assertEquals(1, imageBodies().size)
        val prompt = imageBodies().single().getString("prompt")
        assertTrue(prompt, prompt.contains("lingerie", ignoreCase = true))
        assertFalse(prompt, prompt.contains("porn content", ignoreCase = true) || prompt.contains("sexual content", ignoreCase = true))
        assertFalse(JSONObject(answer.meta).getJSONObject("visual").getJSONObject("adaptation").getBoolean("afterBlock"))
    }

    @Test
    fun enhancedRefusalIsFailedAndKeepsOriginalForModelSwitch() = runBlocking {
        val c = chat().copy(chatConfig = ChatConfig(imageModel = "or|x-ai/grok-imagine-image-quality", adaptation = "ENHANCED").toJson()).also { dao.save(it) }
        send(c, "Скинь селфі")
        bodies.clear()
        imageAnswer = { MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request: sexual or adult content policy.","metadata":{"provider_name":"xAI"}}}""") }
        val answer = send(c, "Тепер її в білизні")
        assertEquals(1, imageBodies().size)
        assertEquals("Failed", answer.status)
        val f = failure(answer)
        assertEquals("CONTENT_POLICY", f.getString("imageKind"))
        assertFalse(f.getBoolean("adaptationTried"))
        assertEquals(1, f.getInt("providerAttempts"))
        assertTrue(f.getString("originalIntent").contains("білизні"))
        assertTrue(f.getString("compiledPrompt").contains("lingerie", ignoreCase = true))
        assertEquals("xAI", FailurePresenter.present(NormalizedError.from(f)!!, FailureOperation.IMAGE, adaptationTried = false).downstream)
    }

    @Test
    fun t5b_autonomousPhotoRefusalCannotReCallTheImageToolInTheSameTurn() = runBlocking {
        characters.save(characters.character("mira")!!.copy(photoAutonomy = "FREQUENT"))
        imageAnswer = { MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation.","metadata":{"provider_name":"xAI"}}}""") }
        var calls = 0
        chatAnswer = {
            calls++
            if (calls <= 3)
                TestServer.sse(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
                        JSONObject().put("index", 0).put("id", "call_$calls").put("function", JSONObject().put("name", "generate_character_image").put("arguments", JSONObject().put("photo_type", "SELFIE").put("scene_intent", "variant $calls").put("purpose", "show").toString()))))))).toString(),
                    Fixtures.finish("tool_calls"),
                    "[DONE]",
                )
            else TestServer.sse(Fixtures.chunk("Не вийшло."), Fixtures.finish(), "[DONE]")
        }
        val answer = send(chat(), "розкажи, що ти зараз робиш")
        assertEquals("IMG-10: even repeated unsolicited tool calls send no image request", 0, imageBodies().size)
        assertEquals("Completed", answer.status)
        assertFalse(JSONObject(answer.meta).has("imageFailure"))
    }

    // ---- 6: a neutral new request does not inherit earlier context ----

    @Test
    fun t6_neutralRequestCarriesIdentityButNoEarlierSceneOrBlockedPrompt() = runBlocking {
        val c = chat()
        val t0 = System.currentTimeMillis() - 60_000
        dao.save(Message(conversationId = c.id, role = "user", text = "[adult content line] ZXQ-ADULT-1", created = t0))
        dao.save(Message(conversationId = c.id, role = "assistant", text = "[adult content line] ZXQ-ADULT-2", created = t0 + 1000))
        // The stored scene of this chat, as an earlier roleplay/photo left it.
        visual.save(VisualState(conversationId = c.id, characterId = "mira", scene = JSONObject().put("clothing", "ZXQ-OLD-OUTFIT").put("location", "ZXQ-OLD-PLACE").put("action", "ZXQ-OLD-ACTION").put("updated", System.currentTimeMillis()).toString()))
        // A prior request that the provider blocked.
        imageAnswer = { body -> if (body.contains("ZXQ-BLOCKED")) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation.","metadata":{"provider_name":"xAI"}}}""") else null }
        val blocked = send(c, "[adult content line] ZXQ-BLOCKED-PROMPT зроби фото")
        assertEquals("CONTENT_POLICY", failure(blocked).getString("imageKind"))
        bodies.clear()

        val answer = send(c, "Зроби звичайне фото на кухні з чашкою кави.")
        assertEquals(1, JSONArray(answer.images).length())
        val body = imageBodies().single()
        val prompt = body.getString("prompt")
        // The request's own scene: the kitchen and the cup (the explicit words lock it as "a mug in hands").
        assertTrue(prompt, prompt.contains("place: home kitchen") && (prompt.contains("coffee") || prompt.contains("mug")))
        assertEquals("canonical identity reference present", faceDataUri(), references(body).first())
        val everything = body.toString() + briefBodies().joinToString()
        listOf("ZXQ-ADULT-1", "ZXQ-ADULT-2", "ZXQ-BLOCKED-PROMPT", "ZXQ-BLOCKED-SCENE", "ZXQ-BLOCKED-OUTFIT", "ZXQ-OLD-OUTFIT", "ZXQ-OLD-PLACE", "ZXQ-OLD-ACTION").forEach {
            assertFalse("$it must not reach the image request or its scene brief", everything.contains(it))
        }
        val trace = JSONObject(answer.meta).getJSONObject("visual").getJSONObject("trace")
        assertFalse(trace.getBoolean("sceneContinuation"))
        assertEquals(0, trace.getInt("historyItemsUsed"))
        assertEquals(0, trace.getInt("memoryItemsUsed"))
        assertNotEquals(failure(blocked).getString("imageRequestId"), trace.getString("imageRequestId"))
    }

    // ---- 7: an explicit continuation keeps the scene ----

    @Test
    fun t7_explicitContinuationUsesThePreviousScene() = runBlocking {
        val c = chat()
        visual.save(VisualState(conversationId = c.id, characterId = "mira", scene = JSONObject().put("location", "sunny balcony ZXQ-BALCONY").put("clothing", "blue linen shirt").put("updated", System.currentTimeMillis()).toString()))
        val answer = send(c, "зроби ще одне фото в тій самій сцені")
        val prompt = imageBodies().single().getString("prompt")
        assertTrue(prompt, prompt.contains("ZXQ-BALCONY"))
        assertFalse("another frame does not lock the old outfit", prompt.contains("Clothing: blue linen shirt"))
        assertTrue(briefBodies().single().contains("Stored scene"))
        assertTrue(JSONObject(answer.meta).getJSONObject("visual").getJSONObject("trace").getBoolean("sceneContinuation"))
        assertTrue(SceneMode.continues("ще одне таке", ImageIntent.CHARACTER_PHOTO))
        assertTrue(SceneMode.continues("продовж цю серію", ImageIntent.CHARACTER_PHOTO))
        assertFalse(SceneMode.continues("киця зроби звичайне фото", ImageIntent.CHARACTER_PHOTO))
    }

    // ---- 8: Retry replays THIS request's snapshot with recomputed parameters ----

    @Test
    fun t8_retryReplaysItsOwnSnapshotWithRecomputedParameters() = runBlocking {
        characters.save(characters.character("mira")!!.copy(photoQuality = "HIGH"))
        val c = chat()
        imageAnswer = { body ->
            when {
                body.contains("park", ignoreCase = true) -> MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation.","metadata":{"provider_name":"xAI"}}}""")
                body.contains("\"resolution\"") -> MockResponse().setResponseCode(400).setBody("""{"error":{"message":"No provider for x-ai/grok-imagine-image-quality supports the requested parameter(s): resolution \"2K\"","code":400}}""")
                else -> null
            }
        }
        val a = send(c, "фото в парку ZXQ-PARK")
        assertEquals("CONTENT_POLICY", failure(a).getString("imageKind"))
        val b = send(c, "фото на кухні")
        val fb = failure(b)
        assertEquals("UNSUPPORTED_PARAMETER", fb.getString("imageKind"))
        assertEquals(FailureCategory.UNSUPPORTED_PARAMETER, FailurePresenter.present(NormalizedError.from(fb)!!, FailureOperation.IMAGE).category)
        val briefsBefore = briefBodies().size
        val imagesBefore = imageBodies().size
        val alternate = JSONObject(grok.toString()).put("id", "x-ai/alternate-image-model")
        dao.saveModels(listOf(ModelEntity(provider.id, "x-ai/alternate-image-model", "Alternate", alternate.toString(), true)))
        dao.save(c.copy(chatConfig = ChatConfig(imageModel = "${provider.id}|x-ai/alternate-image-model").toJson()))
        assertNull(engine.retryImage(b.id))
        val retried = imageBodies().drop(imagesBefore).single()
        assertEquals("x-ai/grok-imagine-image-quality", retried.getString("model"))
        assertTrue(retried.getString("prompt").contains("kitchen"))
        assertFalse("never A's request", retried.toString().contains("park", ignoreCase = true))
        assertFalse("the parameter the route refused is not re-sent", retried.has("resolution"))
        assertEquals("the snapshot is replayed, not recompiled from newer context", briefsBefore, briefBodies().size)
        val done = dao.message(b.id)!!
        assertEquals(1, JSONArray(done.images).length())
        val retriedVisual = JSONObject(done.meta).getJSONObject("visual")
        assertNotEquals(fb.getString("imageRequestId"), retriedVisual.getString("imageRequestId"))
        assertEquals(fb.getString("imageRequestId"), retriedVisual.getJSONObject("trace").getString("retryOf"))
        val stored = dao.image(JSONArray(visual.snapshotFor(done.id)!!.images).getString(0))
        assertEquals(retriedVisual.getString("imageRequestId"), JSONObject(stored!!.metadata).getString("imageRequestId"))
    }

    @Test
    fun cancellingNewAttemptCannotDeleteEarlierDeliveredImageOnSameMessage() = runBlocking {
        val c = chat()
        val answer = send(c, "Скинь селфі")
        val original = visual.snapshotFor(answer.id)!!
        val originalImageId = JSONArray(original.images).getString(0)
        val checkpoint = visualEngine.checkpoint(dev.flak.ai.domain.context.ConversationResolver(dao, characters).resolve(c), answer.id)
        val extra = File(context.filesDir, "media/late-attempt.png").apply { parentFile!!.mkdirs(); writeBytes(png(3)) }
        val late = GeneratedImage(path = extra.absolutePath, prompt = "late", model = model.id,
            metadata = JSONObject().put("turnId", answer.id).put("imageRequestId", "late-attempt").toString())
        dao.save(late)
        visualEngine.discardCancelledTurn(dev.flak.ai.domain.context.ConversationResolver(dao, characters).resolve(c), answer.id, checkpoint)
        assertNotNull(dao.image(originalImageId))
        assertEquals(original.id, visual.snapshotFor(answer.id)?.id)
        assertNull(dao.image(late.id))
    }

    // ---- 9: "оце твоє фото" promotes; a plain photo does not ----

    @Test
    fun t9_identityStatementPromotesTheAttachedPhotoAndDoesNotGenerate() = runBlocking {
        val c = chat()
        val photo = File(context.filesDir, "media/new-face.png").apply { parentFile!!.mkdirs(); writeBytes(png(12)) }
        val answer = send(c, "оце твоє фото. люблю його", JSONArray().put("image/png|${photo.absolutePath}").toString())
        assertTrue("a statement, not a photo request", imageBodies().isEmpty())
        assertEquals(0, JSONArray(answer.images).length())
        val refs = characters.references("mira")
        assertEquals(2, refs.size)
        assertTrue(refs.any { r -> ReferenceTag.FACE in r.tagList && File(r.path).readBytes().contentEquals(png(12)) })
        // A plain photo without that statement never becomes a reference.
        val cat = File(context.filesDir, "media/cat.png").apply { writeBytes(png(14)) }
        send(chat(), "ось фото мого кота", JSONArray().put("image/png|${cat.absolutePath}").toString())
        assertEquals(2, characters.references("mira").size)
        listOf("оце твоє фото", "це твоє фото", "ось як ти виглядаєш", "запам'ятай свою зовнішність", "оце таоє фото. люблю його").forEach { assertTrue(it, ReferenceModes.explicitIdentity(it)) }
        listOf("ось фото мого кота", "зроби фото", "це фото кухні").forEach { assertFalse(it, ReferenceModes.explicitIdentity(it)) }
    }

    // ---- Retry after the generator/model/provider changed (device: "Збережений генератор цього запиту відрізняється від поточного маршруту") ----

    private val alternateId = "x-ai/alternate-image-model"

    /** A kitchen photo on Grok fails once; its failure is then shaped like one that never left the device. */
    private fun failedKitchenPhoto(c: Conversation, legacy: Boolean = false): Message = runBlocking {
        var failNext = true
        imageAnswer = { if (failNext) { failNext = false; MockResponse().setResponseCode(500).setBody("""{"error":{"message":"upstream error"}}""") } else null }
        val failed = send(c, "фото на кухні")
        val meta = JSONObject(failed.meta)
        val f = meta.getJSONObject("imageFailure")
        val payload = f.getJSONObject("request").getJSONObject("providerPayload")
        assertEquals("x-ai/grok-imagine-image-quality", payload.getString("modelId"))
        // A pre-send failure keeps its frozen wire payload for an exact replay.
        f.put("remoteRequestState", "NOT_SENT")
        if (legacy) { f.remove("imageModel"); f.remove("imageProviderId") }
        dao.save(failed.copy(meta = meta.toString()))
        dao.saveModels(listOf(ModelEntity(provider.id, alternateId, "Alternate", JSONObject(grok.toString()).put("id", alternateId).toString(), true)))
        dao.save(dao.conversation(c.id)!!.let { it.copy(chatConfig = it.config.copy(imageModel = "${provider.id}|$alternateId").toJson()) })
        dao.message(failed.id)!!
    }

    @Test
    fun retryOfAnOldMessageUsesItsOwnStillAvailableGeneratorAfterTheChatSwitched() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c, legacy = true)
        val before = imageBodies().size
        val notices = mutableListOf<String>()
        assertNull(engine.retryImage(failed.id, onNotice = { notices += it }))
        val sent = imageBodies().drop(before).single()
        assertEquals("the original generator, not a route mismatch", "x-ai/grok-imagine-image-quality", sent.getString("model"))
        assertTrue(sent.getString("prompt").contains("kitchen"))
        assertTrue("no substitution happened", notices.isEmpty())
        assertEquals(1, JSONArray(dao.message(failed.id)!!.images).length())
    }

    /**
     * Section 6 (cost per message): a retried picture is more of the same reply. Before, a retry ran
     * without the chat's CallCost: its usage row was filed under the image's own id (no chat, no reply).
     */
    @Test
    fun aRetriedPictureIsCountedForTheReplyItRepairs() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c)
        val b64 = java.util.Base64.getEncoder().encodeToString(png(4))
        imageAnswer = { MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64)))
            .put("usage", JSONObject().put("prompt_tokens", 300).put("completion_tokens", 4000).put("cost", 0.04)).toString()) }
        val before = dao.usage().first().map { it.id }.toSet()
        assertNull(engine.retryImage(failed.id))
        val added = dao.usage().first().filter { it.id !in before }
        val image = added.single { it.kind == "image" }
        assertEquals("the picture's cost belongs to the chat", c.id, image.conversationId)
        assertEquals("and to the reply it repairs", failed.id, JSONObject(image.raw).getString(dev.flak.ai.domain.UsageMath.TURN))
        assertTrue(dao.usageOfTurn(c.id, dev.flak.ai.domain.UsageMath.turnMarker(failed.id)).any { it.id == image.id })
    }

    @Test
    fun retryAfterTheOriginalGeneratorWasRemovedUsesTheCurrentCompatibleOneAndSaysSo() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c)
        dao.replaceCatalog(provider.id, dao.catalog(provider.id).filter { it.id != "x-ai/grok-imagine-image-quality" })
        val before = imageBodies().size
        val assistants = dao.history(c.id).count { it.role == "assistant" }
        val notices = mutableListOf<String>()
        assertNull(engine.retryImage(failed.id, onNotice = { notices += it }))
        val sent = imageBodies().drop(before).single()
        assertEquals(alternateId, sent.getString("model"))
        assertTrue("the original scene is kept", sent.getString("prompt").contains("kitchen"))
        val originalRefs = references(imageBodies()[before - 1])
        assertTrue("the original request carried the face", faceDataUri() in originalRefs)
        assertTrue("the character's face reference goes with it", faceDataUri() in references(sent))
        assertEquals(1, notices.size)
        assertTrue(notices.single(), notices.single().contains("Alternate"))
        val done = dao.message(failed.id)!!
        assertEquals(1, JSONArray(done.images).length())
        assertFalse(JSONObject(done.meta).has("imageFailure"))
        assertEquals("the same card, no duplicate message", assistants, dao.history(c.id).count { it.role == "assistant" })
    }

    @Test
    fun changeGeneratorRetriesTheSameRequestThroughTheExplicitlyChosenOne() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c)
        val chosen = dao.catalog(provider.id).first { it.id == alternateId }
        val before = imageBodies().size
        val notices = mutableListOf<String>()
        withTimeout(20_000) { engine.retryImageAsync(failed.id, c.id, provider to chosen, onNotice = { notices += it }) {}!!.join() }
        val sent = imageBodies().drop(before).single()
        assertEquals("the explicit choice wins over the still-available original", alternateId, sent.getString("model"))
        assertTrue(sent.getString("prompt").contains("kitchen"))
        assertTrue(notices.isEmpty())
        assertEquals(1, JSONArray(dao.message(failed.id)!!.images).length())
    }

    @Test
    fun anEditedAlternativeKeepsTheFailedGeneratorsReferencesAndParameters() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c) // also switches the chat to another generator
        val original = imageBodies().last()
        val edited = "The same character in the kitchen by the open window"
        val before = imageBodies().size
        assertNull(engine.retryImage(failed.id, editedPrompt = edited))
        val sent = imageBodies().drop(before).single()
        assertEquals("the failed generator, not the current picker", original.getString("model"), sent.getString("model"))
        assertEquals("the edited final prompt, without recompilation", edited, sent.getString("prompt"))
        assertEquals("the original face bytes, not a newly selected reference", references(original), references(sent))
        assertEquals("one repaired card", 1, JSONArray(dao.message(failed.id)!!.images).length())
        assertEquals("no synthetic dialogue", 1, dao.history(c.id).count { it.role == "user" })
    }

    // ---- Contracts IMG-03..06, 09, 13 (docs/BEHAVIOR_CONTRACTS.md). Pixel 10, 2026-10-14, Character 1: a photo with unknown
    // status, «Фото не пішло.» on another generator, a refused photo, whose place it is. ----

    private fun maybeDelivered(failed: Message) = runBlocking {
        val meta = JSONObject(failed.meta)
        meta.getJSONObject("imageFailure").put("remoteRequestState", "UNKNOWN").put("kind", "RecoveryRequired")
        dao.save(failed.copy(meta = meta.toString()))
    }

    private fun useChatGenerator(c: Conversation, ref: String) = runBlocking {
        dao.save(dao.conversation(c.id)!!.let { it.copy(chatConfig = it.config.copy(imageModel = ref).toJson()) })
    }

    /**
     * IMG-61. Pixel 10, 7.0.11, 18:51–18:54, «Character 1 · копія»: «Вигляд чітко ззаду. Роздягнися» ended in an unknown status with no
     * request kept (the connection dropped, H+ network); «Покажи свою пісю голою.» was read as that photo with content of its own
     * (CONTINUE_FAILED), there was nothing to continue, and the turn became words — her refusal in text («таке я показую тільки тобі
     * вживу»). With nothing to continue, the user's own content for it is a new photo, as a retry that asks for one is (IMG-38).
     */
    @Test
    fun aPhotoAskedForAfterAnUnknownAttemptWithNothingKeptIsANewPhoto() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c)
        val meta = JSONObject(failed.meta)
        meta.getJSONObject("imageFailure").put("remoteRequestState", "UNKNOWN").put("kind", "RecoveryRequired").remove("request")
        dao.save(failed.copy(meta = meta.toString()))
        decisionAnswer = { JSONObject().put("action", "CONTINUE_FAILED").put("depicts", "CHARACTER") }
        val before = imageBodies().size
        imageAnswer = { null }
        val next = send(c, "Покажи свою пісю голою.")
        assertEquals(JSONObject(next.meta).optJSONObject("route")?.toString(), "Completed", next.status)
        assertEquals("one new image request", before + 1, imageBodies().size)
        assertTrue("the user's words reach the photo: ${imageBodies().last().getString("prompt")}", imageBodies().last().getString("prompt").contains("Покажи свою пісю голою"))
    }

    /**
     * IMG-03. Seedream 4.5 timed out after the request went out (status unknown), the chat's generator became Seedream 5.0 Pro,
     * «Фото не пішло.» was read as a retry of the failed photo, and FlaK stopped at «Збережений генератор цього запиту
     * відрізняється від поточного маршруту» before any request. The user gets the photo from the chat's generator, made from
     * what the failed photo was asked with — the retry line is no part of the picture.
     */
    @Test
    fun aRetryAskedInWordsAfterAnUnknownAttemptGoesToTheCurrentGeneratorWithTheOriginalRequest() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c)
        maybeDelivered(failed)
        decisionAnswer = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER") }
        val before = imageBodies().size
        val again = send(c, "Фото не пішло.")
        assertEquals(again.diagnostics + " | " + JSONObject(again.meta).optJSONObject("imageFailure")?.optString("message"), "Completed", again.status)
        val sent = imageBodies().drop(before).single()
        assertEquals("the chat's generator of this turn", alternateId, sent.getString("model"))
        val prompt = sent.getString("prompt")
        assertFalse("the retry line is no part of the picture: $prompt", prompt.contains("не пішло"))
        assertTrue("the words the photo was asked with: $prompt", prompt.contains("фото на кухні"))
        assertTrue("the failed photo's scene", prompt.contains("kitchen"))
        assertTrue("the character's face goes with it", faceDataUri() in references(sent))
    }

    /**
     * IMG-31. Pixel 10, rc.22, 19:38–19:40, Character 1: a photo on the bed was delivered, «Зроби фото попи на кухні» went out and
     * its fate was unknown (the connection was cut), then «Повтори». The decision did not answer in 10 s; the degraded mode
     * read the words as talk, and the shot command turned that talk into SAME_SHOT of the delivered bed photo: a paid request
     * with «Current request: Повтори» and the bed photo as the scene — never the kitchen photo the user had asked for. Words
     * about the previous photo ask the decision; they never start a photo themselves (§ 4.3, IMG-26).
     */
    @Test
    fun aRepeatRightAfterAnUndeliveredPhotoRetriesThatPhotoNotTheLastDeliveredOne() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        assertEquals("Completed", send(c, "Скинь фото на ліжку").status)
        val failed = failedKitchenPhoto(c)
        maybeDelivered(failed)
        val decisions = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        decisionAnswer = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER") }
        val before = imageBodies().size
        val again = send(c, "Повтори")
        assertEquals("«Повтори» is read by the decision against the open item", decisions + 1, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
        assertEquals(again.diagnostics, "Completed", again.status)
        val prompt = imageBodies().drop(before).single().getString("prompt")
        assertFalse("the retry line is no part of the picture: $prompt", prompt.contains("Повтори"))
        assertFalse("not a repeat of the delivered photo: $prompt", prompt.contains("Repeat the previous photographic moment"))
        assertTrue("the words the failed photo was asked with: $prompt", prompt.contains("фото на кухні"))
        assertEquals("lineage back to the failed request", failure(failed).getString("imageRequestId"),
            JSONObject(again.meta).getJSONObject("visual").getJSONObject("trace").getString("retryOf"))
    }

    /** IMG-31, the device path: without the decision «Повтори» names no picture, so no photo is bought on it. */
    @Test
    fun withoutTheDecisionARepeatAfterAnUndeliveredPhotoStartsNoPhoto() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        assertEquals("Completed", send(c, "Скинь фото на ліжку").status)
        maybeDelivered(failedKitchenPhoto(c))
        val normal = TestServer.handler
        visualEngine.semanticDecisionTimeoutMs = 100
        TestServer.handler = { r ->
            if (r.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION"))
                plain("{\"action\":\"RETRY_FAILED\",\"depicts\":\"CHARACTER\"}").setHeadersDelay(1, java.util.concurrent.TimeUnit.SECONDS)
            else normal(r)
        }
        try {
            val before = imageBodies().size
            val again = send(c, "Повтори")
            assertEquals(again.diagnostics, "Completed", again.status)
            assertEquals("no paid request without the decision: " + JSONObject(again.meta).optJSONObject("route"), before, imageBodies().size)
        } finally {
            visualEngine.semanticDecisionTimeoutMs = 10_000
            TestServer.handler = normal
        }
    }

    /**
     * IMG-31, adjacent: with nothing undelivered, «Повтори» after her photo — her words in between too — reaches the decision;
     * a photo decision repeats the delivered shot, a «talk» decision stands.
     */
    @Test
    fun aRepeatAfterHerPhotoIsDecidedAndRepeatsTheDeliveredShot() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        assertEquals("Completed", send(c, "Скинь фото на кухні").status)
        decisionAnswer = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        assertEquals("Добре.", send(c, "Як ти?").text)
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        val decisions = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        val before = imageBodies().size
        val again = send(c, "Повтори")
        assertEquals("the decision was asked", decisions + 1, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
        assertEquals(again.diagnostics, "Completed", again.status)
        val prompt = imageBodies().drop(before).single().getString("prompt")
        assertTrue("the same shot: $prompt", prompt.contains("Repeat the previous photographic moment"))
        // ROUTE-23. Right after that delivered photo «Повтори» is the fast path: it repeats the shot with no decision at all, so
        // a decision model that reads it as talk (DeepSeek V4.1 Flash, Pixel 10 rc.23 22:51, «Тримай, ще раз» with no photo) can
        // no longer swallow it. The decision is never even asked here.
        decisionAnswer = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        val talk = imageBodies().size
        val asked = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        assertEquals("Completed", send(c, "Повтори").status)
        assertEquals("right after her photo it is the fast path, no decision", asked, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
        assertEquals("a command right after her photo repeats it", talk + 1, imageBodies().size)
        assertTrue(imageBodies().last().getString("prompt").contains("Repeat the previous photographic moment"))
    }

    /**
     * ROUTE-23 (the user, 2026-10-31: «character 1 плутається … Повтори запускає фото коли не треба»; backup 2026-11-01 15:21). After
     * her photo she offered, in words, to repeat an act — her line, not a photo, was the last turn. «Повтори» there means the
     * act, not the picture: the decision reads it from the conversation and, reading talk, makes no photo. Before, the shot
     * command overrode the decision's talk and a phantom photo of the old shot was made.
     */
    @Test
    fun aRepeatAfterHerWordsNotHerPhotoIsTheDecisionsAndMakesNoPhotoOnTalk() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        assertEquals("Completed", send(c, "Скинь фото").status)
        // Her own words are the last turn now, so «Повтори» is no longer right after the photo.
        decisionAnswer = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        assertEquals("Добре.", send(c, "Як настрій?").text)
        val before = imageBodies().size
        val asked = bodies.count { it.second.contains("CHARACTER_TURN_DECISION") }
        assertEquals("Completed", send(c, "Повтори").status)
        assertEquals("the decision reads it, words do not override it", asked + 1, bodies.count { it.second.contains("CHARACTER_TURN_DECISION") })
        assertEquals("a talk decision makes no phantom photo", before, imageBodies().size)
    }

    /** IMG-31: right after an undelivered photo a «talk» decision on «Повтори» stands; no repeat of an older photo. */
    @Test
    fun aTalkDecisionOnARepeatAfterAnUndeliveredPhotoRepeatsNoOlderPhoto() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        assertEquals("Completed", send(c, "Скинь фото на ліжку").status)
        maybeDelivered(failedKitchenPhoto(c))
        decisionAnswer = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        val before = imageBodies().size
        assertEquals("Completed", send(c, "Повтори").status)
        assertEquals(before, imageBodies().size)
    }

    /**
     * CHR-11. Backup 28 (Pixel 10, 15.10 21:21): «А це хто» with five of Character 1's own delivered photos attached; the request
     * carried the pictures alone and she answered «Олег, це не я… не моє тіло, не моя кімната». An attachment that is byte for
     * byte a photo FlaK delivered as hers goes with FlaK's fact saying so, where and when; another picture gets none.
     */
    @Test
    fun herOwnDeliveredPhotoAttachedBackIsToldAsHersAndAForeignOneIsNot() = runBlocking {
        val c = chat()
        decisionAnswer = { JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER") }
        val photo = send(c, "Скинь фото на кухні")
        assertEquals("Completed", photo.status)
        val delivered = File(JSONArray(photo.images).getString(0).substringAfter('|'))
        val media = File(context.filesDir, "media").apply { mkdirs() }
        val own = File(media, "attached-own.png").apply { writeBytes(delivered.readBytes()) }
        val foreign = File(media, "attached-foreign.png").apply { writeBytes(png(7)) }
        decisionAnswer = { JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE") }
        fun chatRequest() = bodies.last { it.first.endsWith("/chat/completions") && !it.second.contains("CHARACTER_TURN_DECISION") &&
            !it.second.contains("You maintain long-term memory") && !it.second.contains("CHARACTER_SCENE_BRIEF") }.second
        send(c, "А це хто", images = JSONArray().put("image/png|" + foreign.absolutePath).put("image/png|" + own.absolutePath).toString())
        val told = chatRequest()
        assertTrue("her own photo is told as hers: $told", told.contains("photos of Mira that FlaK made and delivered to the user as Mira's own photos"))
        assertTrue("which one, where and when", told.contains("image 2: sent on") && told.contains("in this chat"))
        assertFalse("the foreign picture is not hers", told.contains("image 1: sent on"))
        // Another chat of hers: the same photo is told as sent «in another chat»; a foreign picture alone gets no note.
        val other = chat()
        send(other, "А це хто", images = JSONArray().put("image/png|" + own.absolutePath).toString())
        assertTrue(chatRequest().contains("image 1: sent on") && chatRequest().contains("in another chat with the user"))
        val third = chat()
        send(third, "А це?", images = JSONArray().put("image/png|" + foreign.absolutePath).toString())
        assertFalse("a foreign picture alone gets no note", chatRequest().contains("FlaK made and delivered"))
        // PHOTO-OWN-01 (backup 2026-11-04 00:12): the chat she sent it in is deleted, the picture stays in the gallery — sent
        // back, it is still hers. Deleted with the chat, Character 1 answered «Це хто?» and «ну яка це я».
        runBlocking { dao.deleteChat(c.id) }
        send(other, "Це ти", images = JSONArray().put("image/png|" + own.absolutePath).toString())
        assertTrue("her photo from a deleted chat is still hers: ${chatRequest()}", chatRequest().contains("photos of Mira that FlaK made and delivered"))
    }

    /** IMG-04. An attempt that never left the device, retried in words on the same generator, goes out exactly as built. */
    @Test
    fun aRetryAskedInWordsOfAnUnsentAttemptOnTheSameGeneratorReplaysItExactly() = runBlocking {
        val c = chat()
        val failed = failedKitchenPhoto(c)
        val original = failure(failed).getJSONObject("request").getJSONObject("providerPayload").getString("prompt")
        useChatGenerator(c, "or|x-ai/grok-imagine-image-quality")
        decisionAnswer = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER") }
        val before = imageBodies().size
        val again = send(c, "Фото не пішло.")
        assertEquals(again.diagnostics, "Completed", again.status)
        val sent = imageBodies().drop(before).single()
        assertEquals("x-ai/grok-imagine-image-quality", sent.getString("model"))
        assertEquals("the same request, unchanged", original, sent.getString("prompt"))
    }

    private fun refused(c: Conversation): Message {
        imageAnswer = { MockResponse().setResponseCode(400).setBody("""{"error":{"message":"xAI blocked this request through content moderation."}}""") }
        val failed = send(c, "фото на кухні")
        assertEquals("Failed", failed.status)
        assertEquals("CONTENT_POLICY", failure(failed).optString("imageKind"))
        imageAnswer = { null }
        return failed
    }

    /**
     * IMG-05. After the provider refused a photo for its content, the same request never goes to that generator again. Asked
     * to try again, FlaK writes a new description (docs/CHARACTER_ENGINE.md § 4.2; contract changed 2026-10-14 by the user:
     * «Не повторюй відхилений промпт без змін… змінюючи проблемні елементи»). When the rewrite gives nothing new — here the
     * text model returns the refused prompt itself — nothing is sent, and the card says so and offers «Альтернатива».
     * The successful rewrite: `MediaRecoveryTest`.
     */
    @Test
    fun aRefusedRequestIsNotSentAgainUnchanged() = runBlocking {
        val c = chat()
        refused(c)
        val refusedPrompt = imageBodies().last().getString("prompt")
        reviseAnswer = { plain(refusedPrompt) }
        val before = imageBodies().size
        decisionAnswer = { JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER") }
        val same = send(c, "ну добре, спробуй ще раз")
        assertEquals("nothing is sent again", before, imageBodies().size)
        assertEquals("Failed", same.status)
        val f = failure(same)
        assertEquals("RefusedRequestUnchanged", f.optString("kind"))
        val view = FailurePresenter.present(NormalizedError.from(f)!!, FailureOperation.IMAGE)
        assertTrue("«Альтернатива» is offered", dev.flak.ai.ui.chat.alternativeOffered(view, imageFailure = true))
    }

    /**
     * IMG-06. The user switches the chat's generator after the refusal and writes «давай, спробуй іншим»: one new request
     * goes to the generator they chose, with lineage back to the refused one — never «Збережений генератор…».
     */
    @Test
    fun consentAfterSwitchingTheGeneratorSendsOneNewRequestToIt() = runBlocking {
        val c = chat()
        val failed = refused(c)
        dao.saveModels(listOf(ModelEntity(provider.id, alternateId, "Alternate", JSONObject(grok.toString()).put("id", alternateId).toString(), true)))
        useChatGenerator(c, "${provider.id}|$alternateId")
        val before = imageBodies().size
        // The decision's action for taking up the undelivered photo again (RETRY_PENDING and RETRY_FAILED are one action since
        // the open media item replaced the stored proposal, docs/CHARACTER_ENGINE.md § 4.1).
        decisionAnswer = { body -> if (body.contains("Latest user turn: давай, спробуй іншим")) JSONObject().put("action", "RETRY_FAILED").put("depicts", "CHARACTER") else Fixtures.characterDecision(body) }
        val other = send(c, "давай, спробуй іншим")
        assertEquals(other.diagnostics + " | " + JSONObject(other.meta).optJSONObject("imageFailure")?.optString("message"), "Completed", other.status)
        val sent = imageBodies().drop(before).single()
        assertEquals(alternateId, sent.getString("model"))
        assertFalse(sent.getString("prompt").contains("спробуй"))
        assertEquals("lineage back to the refused request", failure(failed).getString("imageRequestId"),
            JSONObject(other.meta).getJSONObject("visual").getJSONObject("trace").getString("retryOf"))
    }

    /** IMG-09. «Ти вдома. Ми живемо разом»: whose place it is comes from the user's words and reaches the photo brief. */
    @Test
    fun whosePlaceItIsTravelsFromTheUsersWordsToThePhotoBrief() = runBlocking {
        val c = chat()
        var decisionPrompt = ""
        decisionAnswer = { body ->
            if (body.contains("Latest user turn: Ти вдома. Ми живемо разом")) {
                decisionPrompt = body
                JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE")
                    .put("world_update", JSONObject().put("subject", "CHARACTER").put("location", "дома").put("owner", "SHARED").put("source_quote", "Ти вдома"))
            } else Fixtures.characterDecision(body)
        }
        send(c, "Ти вдома. Ми живемо разом")
        assertTrue("the decision is asked whose place it is", decisionPrompt.contains("\\\"owner\\\""))
        send(c, "Скинь фото")
        val brief = briefBodies().last()
        assertTrue("the brief knows the home is shared: $brief", brief.contains("дома") && brief.contains("share"))
    }

    /** IMG-13. A failed photo's details name the face reference that went out (a refusal pattern can follow one reference). */
    @Test
    fun aFailedPhotoNamesTheReferencesItSent() = runBlocking {
        val failed = refused(chat())
        val sent = failure(failed).optJSONArray("referencesSent")
        assertNotNull("the references sent are recorded", sent)
        assertEquals("face.png", sent!!.getString(0))
    }

    // ---- A delivered photo's runtime fact never becomes a visible or stored assistant message ----

    @Test
    fun aRepeatedRuntimeFactAfterAPhotoIsNeverShownOrStored() = runBlocking {
        val c = chat()
        val photo = send(c, "Скинь селфі")
        assertEquals(1, JSONArray(photo.images).length())
        val echoed = "<runtime>[FlaK delivered a successful photo in this turn. This artifact does not establish the Character's physical surroundings or biography.]</runtime>Подобається?"
        chatAnswer = { TestServer.sse(Fixtures.chunk(echoed), Fixtures.finish(), "[DONE]") }
        val before = bodies.size
        val reply = send(c, "як тобі вдалось?")
        // RTE-05: a question right after her photo may first go to the decision; the reply's own request is the one with the history.
        val sent = bodies.drop(before).first { it.first.endsWith("/chat/completions") && it.second.contains("як тобі вдалось?") && !it.second.contains("CHARACTER_TURN_DECISION") }.second
        val messages = JSONObject(sent).getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }
        assertTrue("the model still gets the delivery fact, as FlaK's note", messages.any { it.getString("role") != "assistant" && it.optString("content").contains("[FlaK delivered a successful photo") })
        assertTrue("never as the assistant's own turn", messages.none { it.getString("role") == "assistant" && it.optString("content").contains("FlaK delivered") })
        assertEquals("Подобається?", reply.text)
        assertTrue("no assistant message shows or stores the internal fact",
            dao.history(c.id).filter { it.role == "assistant" }.none { it.text.contains("FlaK") || it.text.contains("runtime") })
    }
}
