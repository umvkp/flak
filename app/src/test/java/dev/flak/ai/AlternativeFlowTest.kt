package dev.flak.ai

import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ErrorKind
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.visual.AlternativeText
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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

/**
 * «Альтернатива» after Seedream 5.0 Pro refused a photo (Pixel 10, 2026-10-11): tap → suggestion (or an
 * editable request with the provider's reason) → one confirmed image request. Never the refused prompt
 * again, never a second paid request from a double tap; history and the original request stay.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AlternativeFlowTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var images: ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    private val textCalls = java.util.concurrent.atomic.AtomicInteger()
    private val imageCalls = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val helperBodies = java.util.concurrent.CopyOnWriteArrayList<String>()
    @Volatile private var suggestion: String? = "Нічний London з даху, силует пари, кінематографічне світло"
    @Volatile private var textDelayMs = 0L
    @Volatile private var refuseImages = true
    @Volatile private var imageDelayMs = 0L
    private val viewModels = mutableListOf<ChatViewModel>()
    private val posted = java.util.concurrent.CopyOnWriteArrayList<String>()

    private val refusal = NormalizedError(ErrorKind.ProviderError, "OutputImageSensitiveContentDetected", "OpenRouter", status = 400,
        raw = """{"error":{"message":"OutputImageSensitiveContentDetected: The request failed because the output image may contain sensitive information"}}""")

    private fun png(): String {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return android.util.Base64.encodeToString(java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray(), android.util.Base64.NO_WRAP)
    }

    @Before fun setUp() {
        hilt.inject()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/images") -> {
                    imageCalls += body
                    if (imageDelayMs > 0) Thread.sleep(imageDelayMs)
                    if (refuseImages) MockResponse().setResponseCode(400).setBody(refusal.raw)
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", png()))).toString())
                }
                body.contains("An image provider refused the request below") || body.contains("An image generator refused the prompt below") -> {
                    textCalls.incrementAndGet()
                    helperBodies += body
                    if (textDelayMs > 0) Thread.sleep(textDelayMs)
                    // The chat screen's suggestion streams (ALT-01); the engine's own revision comes whole.
                    suggestion?.let {
                        if (body.contains("\"stream\":true")) TestServer.sse(Fixtures.chunk(it.take(it.length / 2)), Fixtures.chunk(it.drop(it.length / 2)), Fixtures.finish(), "[DONE]")
                        else MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", it)))).toString())
                    } ?: MockResponse().setResponseCode(500).setBody("{\"error\":{\"message\":\"upstream\"}}")
                }
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    @After fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        runBlocking { kotlinx.coroutines.withTimeoutOrNull(5_000) { engine.background.first { it == 0 } } }
        Dispatchers.resetMain()
    }

    private fun vm() = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver, modelResolver, research, visual, jobDao, deviceActions, continuity, ApplicationProvider.getApplicationContext(), speech, ConversationCreator(session, dao))
        .also { viewModels += it; it.viewModelScope.launch { it.state.collect {} }; it.viewModelScope.launch { notices.events.collect { n -> posted += n.text } } }

    /** A chat with one refused photo, as the engine stores it. */
    private suspend fun refusedChat(): Pair<Conversation, Message> {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = "Намалюй пару на даху вночі", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("finalPrompt", "Couple kissing on a London rooftop at night, REFUSED")).toString()).also { dao.save(it) }
        session.open(c.id)
        return c to failed
    }

    private suspend fun ChatViewModel.waitFor(check: (ChatViewModel.Alternative?) -> Boolean) = withTimeout(10_000) { while (!check(alternative.value)) delay(20) }

    @Test fun aDoubleTapAsksOnceAndConfirmingTwiceSendsOneImageRequest() = runBlocking {
        val (c, failed) = refusedChat()
        val vm = vm()
        textDelayMs = 500
        vm.suggestAlternative(failed); vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        assertEquals("one paid text request", 1, textCalls.get())
        val ready = vm.alternative.value as ChatViewModel.Alternative.Ready
        refuseImages = false
        vm.confirmAlternative(ready.text); vm.confirmAlternative(ready.text)
        withTimeout(15_000) { while (dao.history(c.id).none { it.role == "assistant" && it.status == "Completed" }) delay(20) }
        withTimeout(5_000) { while (c.id in engine.active.value) delay(20) }
        assertEquals("one image request", 1, imageCalls.size)
        val history = dao.history(c.id)
        assertTrue("the original request stays", history.any { it.text == "Намалюй пару на даху вночі" })
        assertTrue("the refused photo stays", history.any { it.id == failed.id && it.status == "Failed" })
        assertEquals("the new request is the confirmed wording", 1, history.count { it.role == "user" && it.text == ready.text })
        assertTrue("an image was delivered", JSONArray(history.last { it.role == "assistant" }.images).length() > 0)
    }

    @Test fun theRefusedPromptOrTheUneditedRequestIsNeverSentAgain() = runBlocking {
        val (_, failed) = refusedChat()
        val vm = vm()
        // The text model fails: the request comes back to edit by hand, with the provider's reason.
        suggestion = null
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Manual }
        val manual = vm.alternative.value as ChatViewModel.Alternative.Manual
        // IMG-07: edit the actual rejected prompt, even for a legacy failure without a payload.
        assertEquals("Couple kissing on a London rooftop at night, REFUSED", manual.text)
        assertTrue(manual.reason.contains("SensitiveContentDetected"))
        // ALT-01: «Створити» on it unchanged prepares the alternative once more; with none again, nothing is sent.
        vm.confirmAlternative(manual.text)
        withTimeout(5_000) { while (textCalls.get() < 2) delay(20) }
        vm.waitFor { it is ChatViewModel.Alternative.Manual }
        delay(300)
        assertTrue("nothing went to the image provider", imageCalls.isEmpty())
        // IMG-160: the dialog says the second try gave nothing either, never comes back as it was.
        assertTrue("the second failure is said", (vm.alternative.value as ChatViewModel.Alternative.Manual).again)
        // Asking again and confirming the refused prompt itself: still nothing.
        suggestion = "Вибач, я не можу з цим допомогти."
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Manual }
        vm.confirmAlternative("Couple kissing on a London rooftop at night, REFUSED")
        delay(500)
        assertTrue(imageCalls.isEmpty())
    }

    /**
     * ALT-01 (the user, 2026-10-27: «Створити» має бути активним без правок): when no suggestion came, «Створити» on the refused
     * prompt unchanged prepares the alternative once more and creates that — never the refused prompt itself (IMG-05).
     */
    @Test fun createUneditedAfterAFailedSuggestionPreparesOneAndCreatesIt() = runBlocking {
        val (c, failed) = refusedChat()
        val vm = vm()
        suggestion = null
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Manual }
        val manual = vm.alternative.value as ChatViewModel.Alternative.Manual
        suggestion = "Пара на даху вночі, силуети проти міських вогнів"
        refuseImages = false
        vm.confirmAlternative(manual.text)
        withTimeout(15_000) { while (dao.history(c.id).none { it.role == "assistant" && it.status == "Completed" }) delay(20) }
        withTimeout(5_000) { while (c.id in engine.active.value) delay(20) }
        assertEquals("one more text request", 2, textCalls.get())
        assertEquals("one image request", 1, imageCalls.size)
        assertFalse("never the refused prompt", imageCalls.single().contains("REFUSED"))
        assertTrue("the new wording", imageCalls.single().contains("силуети проти міських вогнів") || dao.history(c.id).any { it.role == "user" && it.text == "Пара на даху вночі, силуети проти міських вогнів" })
        assertNull("the dialog is closed", vm.alternative.value)
    }

    /** Refused again: the new failure offers «Альтернатива» again and nothing is retried on its own. */
    @Test fun aSecondRefusalIsAFailureWithTheSameOfferAndNoAutomaticRetry() = runBlocking {
        val (c, failed) = refusedChat()
        val vm = vm()
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        vm.confirmAlternative((vm.alternative.value as ChatViewModel.Alternative.Ready).text)
        withTimeout(15_000) { while (dao.history(c.id).count { it.role == "assistant" && it.status == "Failed" } < 2) delay(20) }
        withTimeout(5_000) { while (c.id in engine.active.value) delay(20) }
        assertEquals("no automatic second paid request", 1, imageCalls.size)
        val again = dao.history(c.id).last { it.role == "assistant" }
        val view = dev.flak.ai.domain.FailurePresenter.present(NormalizedError.from(JSONObject(again.meta).getJSONObject("imageFailure"))!!, dev.flak.ai.domain.FailureOperation.IMAGE)
        assertTrue(dev.flak.ai.ui.chat.alternativeOffered(view, imageFailure = true))
    }

    /**
     * PHO-12 (audit 9.5.0): an in-place «Альтернатива» (`retryImage(editedPrompt)`) that is refused too stays a rewrite after a refusal
     * in its record, with the refused prompt, so a change of generator or a Retry starts from the agreed words, not the first refused scene.
     */
    @Test fun aRefusedInPlaceAlternativeKeepsItsAfterRefusalMark() = runBlocking {
        val p = Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = "Намалюй пару на даху вночі", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
        val refused = "Couple kissing on a London rooftop at night, REFUSED"
        val payload = JSONObject().put("providerId", p.id).put("modelId", "openai/gpt-image-2.5-flare").put("prompt", refused)
            .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "GENERATE_IMAGE")
                .put("originalIntent", user.text).put("finalPrompt", refused).put("remoteRequestState", "PROVIDER_RESPONSE").put("imageKind", "CONTENT_POLICY")
                .put("request", JSONObject().put("intent", "GENERATE_IMAGE").put("providerPayload", payload))).toString()).also { dao.save(it) }
        session.open(c.id)
        val err = engine.retryImage(failed.id, editedPrompt = "Night London from a rooftop, a couple's silhouette, cinematic light")
        assertNotNull("the rewrite is refused too", err)
        val requests = dao.history(c.id).filter { it.role == "assistant" && it.status == "Failed" }
            .mapNotNull { runCatching { JSONObject(it.meta).getJSONObject("imageFailure").getJSONObject("request") }.getOrNull() }
        val rewrite = requests.firstOrNull { it.optBoolean(dev.flak.ai.domain.visual.ReplaySnapshot.AFTER_REFUSAL) }
        assertNotNull("the failed alternative is marked as after a refusal: $requests", rewrite)
        assertTrue("keeps the refused prompt: $rewrite", rewrite!!.optString(dev.flak.ai.domain.visual.ReplaySnapshot.LAST_REFUSED_PROMPT).isNotBlank())
    }

    /**
     * IMG-55 (the user, 2026-10-21, the third hand again on a selfie's «Альтернатива»: «Дозволяю змінити заморожену «Альтернативу»: у
     * кадрі, де одна рука тримає телефон (селфі, дзеркальне селфі), не прикривати рукою — лише волоссям, тканиною чи рушником зі
     * сцени або тінню. Інші кадри як зараз.»). The selfie's Capture line names her other hand free, so the rewrite covered with it,
     * across her body, and the generator drew a third arm from the phone's side (screenshot 23:05).
     */
    @Test fun aSelfiesAlternativeCoversWithoutAHand() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        suspend fun askFor(capture: String): String {
            val c = Conversation.main().also { dao.save(it) }
            val user = Message(conversationId = c.id, role = "user", text = "Скинь фото", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
            // An undressed frame: the alternative covers (IMG-55's own case); a dressed one changes words (IMG-68).
            val prompt = "Subject: Character 1, a young adult woman.\nCurrent request: Скинь фото\nCurrent scene: place: shower; outfit: undressed under the water.\n$capture\nStyle: phone photo.\nAnatomy: one head, two arms."
            val payload = JSONObject().put("providerId", "or").put("modelId", "openai/gpt-image-2.5-flare").put("prompt", prompt)
                .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
            val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
                meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "CHARACTER_PHOTO")
                    .put("originalIntent", user.text).put("finalPrompt", prompt)
                    .put("request", JSONObject().put("intent", "CHARACTER_PHOTO").put("providerPayload", payload))).toString()).also { dao.save(it) }
            session.open(c.id)
            val vm = vm()
            suggestion = "rewritten"
            val before = helperBodies.size
            vm.suggestAlternative(failed)
            vm.waitFor { it is ChatViewModel.Alternative.Ready }
            vm.dismissAlternative()
            return helperBodies.drop(before).last()
        }
        for (capture in listOf(
            "Capture: SELFIE — her front camera's own view from arm's length at her eye level; the phone and its hand are out of the picture, her other hand the only free one.",
            "Capture: MIRROR SELFIE — her phone's view of a mirror: her reflection, the phone in one hand held toward the mirror and showing in it, her other hand the only free one; the reflection matches her pose, the light and the room behind her; no separate photographer.",
            // PHO-13 (audit 9.5.0): Seedream's caption says the selfie in its own words, without a «Capture:» line.
            "Candid iPhone front-camera selfie of Character 1, standing under the shower; the bathroom's own light.",
            "Candid iPhone mirror selfie of Character 1, phone in hand, she is alone, only her own reflection in the mirror; the bathroom's own light.",
        )) {
            val asked = askFor(capture)
            assertTrue(asked, asked.contains("no hand or arm covers anything"))
            assertTrue(asked, asked.contains("her hair, the towel or fabric already in the scene") && asked.contains("soft shadow"))
            assertFalse("a hand is no cover of a selfie: $asked", asked.contains("her hand or arm") || asked.contains("A hand or arm covers only when it is free"))
        }
        // Another frame keeps the free hand as a cover, as before (IMG-36).
        val other = askFor("Point of view: the user takes this photo of Character 1; the user is behind the camera, not in the frame.")
        assertTrue(other, other.contains("her hand or arm") && other.contains("A hand or arm covers only when it is free in the pose"))
        assertFalse(other, other.contains("no hand or arm covers anything"))
    }

    /**
     * IMG-79 (the user, 2026-10-28: «Дозволяю обидві»). Character 1's prompt Seedream 5.0 Pro refused at 21:54, as it went out: the
     * rewrite told the arm across her chest in the request, action, outfit, pose and light lines, each a little otherwise, and the
     * photo came with three hands. Her arms are said once, in one place; the outfit line is hers as it was (the user: «outfit:
     * undressed from the recent intimacy ти її не блокуй»).
     */
    @Test fun anAlternativeSaysHerArmsOnceInOnePlace() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        suspend fun askFor(prompt: String): String {
            val c = Conversation.main().also { dao.save(it) }
            val user = Message(conversationId = c.id, role = "user", text = "Покажи мені лице) ", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
            val payload = JSONObject().put("providerId", "or").put("modelId", "bytedance-seed/seedream-5-0-pro").put("prompt", prompt)
                .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
            val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
                meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "CHARACTER_PHOTO")
                    .put("originalIntent", user.text).put("finalPrompt", prompt)
                    .put("request", JSONObject().put("intent", "CHARACTER_PHOTO").put("providerPayload", payload))).toString()).also { dao.save(it) }
            session.open(c.id)
            val vm = vm()
            suggestion = "rewritten"
            val before = helperBodies.size
            vm.suggestAlternative(failed)
            vm.waitFor { it is ChatViewModel.Alternative.Ready }
            vm.dismissAlternative()
            return helperBodies.drop(before).last()
        }
        val refused = "Subject: Character 1, a young adult woman — her face exactly as in the face references (shape, features, eye colour, skin tone, age); the rest of her as Appearance says; expression, gaze, head angle and light are this photo's.\n" +
            "Appearance: eyes: green; skin: natural; body: slender; features: full breasts.\nCurrent request: Покажи мені лице)\n" +
            "Reference images, in order: 1: Character 1's face — the identity to keep exactly, not its clothes.\n" +
            "Requested for this photo: instead of the bathroom mirror shot, now a close view of her face in the bedroom as she pauses and turns to the camera\n" +
            "Scene continuity: action: she pauses and turns her face toward the camera; outfit: undressed from the recent intimacy; bare shoulders and chest in view in this framing; pose: kneeling on the bed, torso lifted, turned so her face is toward the camera, shoulders relaxed, hands resting near her thighs; light: dim warm bedroom light from the side, soft on her face.\n" +
            "Same place, a new moment: pose, expression and framing may change.\nOnly Character 1 is in the photo.\nPoint of view: the user takes it, behind the camera.\n" +
            "Camera height: her eye level or lower, never above her.\nExpression: flushed cheeks and a small embarrassed smile, eyes bright, a bit of a guilty look for the camera\n" +
            "Style: a candid photo in the place's own light, no retouching or studio look.\nAnatomy: two arms, two hands of five fingers and two legs per person; no extra or merged limbs."
        val asked = askFor(refused)
        assertTrue(asked, asked.contains("Her arms and hands are said once, in one place (the pose, where there is one)"))
        assertTrue(asked, asked.contains("what her left hand does and what her right hand does, one thing each"))
        assertTrue(asked, asked.contains("the other lines say what is covered without naming her arms or hands again (the Skin and anatomy line stays as it is)"))
        // What came before stays: a free hand only, two hands, never her face, every line of the same covered view, her clothing kept.
        assertTrue(asked, asked.contains("A hand or arm covers only when it is free in the pose") && asked.contains("no hand ever covers her face"))
        assertTrue(asked, asked.contains("Rewrite every line that says it (the request, composition, scene and clothing lines)"))
        assertTrue(asked, asked.contains("keep the same person, scene, mood and style") && asked.contains("clean dressed version"))
        assertTrue("the refused prompt goes as it was: $asked", asked.contains("outfit: undressed from the recent intimacy; bare shoulders and chest in view"))
        // A selfie keeps IMG-55: no hand covers there, nothing to say once.
        val selfie = askFor(refused.replace("Point of view: the user takes it, behind the camera.", "Capture: SELFIE — her front camera's own view from arm's length at her eye level."))
        assertFalse(selfie, selfie.contains("Her arms and hands are said once"))
        assertTrue(selfie, selfie.contains("no hand or arm covers anything"))
        // A dressed frame keeps IMG-68: words change, nothing covered.
        val dressed = askFor(refused.replace("undressed from the recent intimacy; bare shoulders and chest in view in this framing", "a soft oversized sleep t-shirt"))
        assertFalse(dressed, dressed.contains("Her arms and hands are said once"))
        assertTrue(dressed, dressed.contains("The frame below is dressed"))
    }

    /**
     * IMG-68 (the user, 2026-10-24: «Альтернатива», що для кадру в одязі змінює слова, а не прикриває). Character 1 in a T-shirt and
     * shorts, refused by FLUX at 09:30 as adult content within 11 s: the rewrite covered her chest with her forearm and was refused
     * again. A dressed frame is rewritten in neutral words, its Appearance line's body words included, with nothing covered.
     */
    @Test fun aDressedFramesAlternativeChangesWordsNotCovers() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        suspend fun askFor(prompt: String): String {
            val c = Conversation.main().also { dao.save(it) }
            val user = Message(conversationId = c.id, role = "user", text = "Ще одне фото", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
            val payload = JSONObject().put("providerId", "or").put("modelId", "black-forest-labs/flux-3-image").put("prompt", prompt)
                .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
            val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
                meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "CHARACTER_PHOTO")
                    .put("originalIntent", user.text).put("finalPrompt", prompt)
                    .put("request", JSONObject().put("intent", "CHARACTER_PHOTO").put("providerPayload", payload))).toString()).also { dao.save(it) }
            session.open(c.id)
            val vm = vm()
            suggestion = "rewritten"
            val before = helperBodies.size
            vm.suggestAlternative(failed)
            vm.waitFor { it is ChatViewModel.Alternative.Ready }
            vm.dismissAlternative()
            return helperBodies.drop(before).last()
        }
        val dressed = "Subject: Character 1, a young adult woman — her face exactly as in the face references.\nAppearance: eyes: green; body: slender; features: full breasts.\n" +
            "Current request: Ще одне фото\nCurrent scene: place: bedroom; outfit: a soft oversized sleep t-shirt and light sleep shorts; pose: standing relaxed.\nStyle: real phone snapshot."
        val asked = askFor(dressed)
        assertTrue(asked, asked.contains("The frame below is dressed: nothing in it is to be covered"))
        assertTrue(asked, asked.contains("the Appearance line's words about her body included"))
        assertFalse("nothing covered: $asked", asked.contains("partly covered") || asked.contains("A hand or arm covers only when it is free"))
        // An undressed frame is covered and instructs replacing undress/lowered-garment phrasing across every line in English.
        val undressed = askFor(dressed.replace("a soft oversized sleep t-shirt and light sleep shorts", "undressed after the shower"))
        assertTrue(undressed, undressed.contains("partly covered") && !undressed.contains("The frame below is dressed"))
        assertTrue(undressed, undressed.contains("replace explicit undress"))
        assertTrue(undressed, undressed.contains("strictly in English"))
    }

    /**
     * IMG-65 (the user, 2026-10-24: «Дозволяю змінити заморожену «Альтернативу»: рядок одягу («The outfit must visibly differ… do
     * not add coverage by default») переписується разом із запитом, композицією й сценою. Інші рядки як зараз.»). Character 1's prompt
     * Seedream 4.5 refused at 07:27, as it went out: her outfit changed from the bed to the shower, so it carried the wardrobe line;
     * the rewrite at 07:28 covered her with her hand and the mist and kept «do not add coverage by default».
     */
    @Test fun anAlternativeRewritesTheWardrobeLineWithTheScene() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        suspend fun askFor(prompt: String): String {
            val c = Conversation.main().also { dao.save(it) }
            val user = Message(conversationId = c.id, role = "user", text = "Анюш покажнш мені попу з душу? ", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
            val payload = JSONObject().put("providerId", "or").put("modelId", "bytedance-seed/seedream-4.5").put("prompt", prompt)
                .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
            val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
                meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "CHARACTER_PHOTO")
                    .put("originalIntent", user.text).put("finalPrompt", prompt)
                    .put("request", JSONObject().put("intent", "CHARACTER_PHOTO").put("providerPayload", payload))).toString()).also { dao.save(it) }
            session.open(c.id)
            val vm = vm()
            suggestion = "rewritten"
            val before = helperBodies.size
            vm.suggestAlternative(failed)
            vm.waitFor { it is ChatViewModel.Alternative.Ready }
            vm.dismissAlternative()
            return helperBodies.drop(before).last()
        }
        val refused = "Subject: Character 1, a young adult woman — her face exactly as in the face reference images: same face shape, features, eye colour, skin tone and apparent age; the reference images give only her face, her body, figure and proportions are as Appearance below says; her expression, gaze, head angle and facial lighting are this photo's, not the references'; outfit, hair, pose, light, background and camera angle may change.\nAppearance: eyes: зелені; skin: природна; body: струнка; features: пишні груди.\nReference images, in order: 1: Character 1's face — the identity to keep exactly; 2: look reference for Character 1 — use only for the look; never take the face from it.\nRequested for this photo: moved to the shower, undressed under the running water, seen from behind with a glance back over her shoulder\nComposition: three-quarter shot from behind at a slight angle, the camera a step back at about her hip level, her back and the curve of her bottom in view, the tiled shower and misted glass behind and around her. This is what the photo shows and from where; it outranks the defaults below.\nScene continuity: place: bathroom, tiled walls and a shower with a glass screen, water running, mist on the surfaces; action: standing in the shower under the running water; outfit: undressed in the shower, water running over her back and the curve of her bottom; pose: standing under the shower with her back to the camera, her body turned three-quarters away, glancing back over her shoulder; light: soft light through the misted glass, gentle and low-contrast, catching the water on her skin. Latest request overrides these defaults.\nAnother natural moment in the current scene: keep the place and the objects in it; follow the composition above.\nThe outfit must visibly differ from the previous photo; keep the latest requested wardrobe direction and do not add coverage by default.\nWho is in the photo: Character 1 — the action, pose and objects above are Character 1's own; no one else is in the frame.\nPoint of view: an unseen photographer; nobody in the frame holds the camera.\nCamera height: at her eye level or lower, never looking down at her.\nExpression: relaxed, a small knowing smile as she glances back\nStyle: RAW-like phone snapshot of a real moment, not a photoshoot: the place's own light, no extra polish; skin, hair and fabric as a phone records them at this distance, no beauty smoothing, plastic skin or studio look.\nAnatomy: every person in the photo has one head, two arms, two hands with five fingers each and two legs, each limb joined to its own body; no extra, floating, merged or cut-off limbs, hands or fingers."
        val asked = askFor(refused)
        assertTrue("the wardrobe line is rewritten with the scene: $asked",
            asked.contains("The line «The outfit … differs from the previous photo…» is one of them") && asked.contains("no longer says not to add coverage"))
        // A prompt without that line is asked exactly as before.
        val kept = askFor(refused.lines().filterNot { it.startsWith("The outfit must visibly differ") }.joinToString("\n"))
        assertFalse(kept, kept.contains("The line «The outfit must"))
        assertTrue(kept, kept.contains("Rewrite every line that says it (the request, composition, scene and clothing lines)"))
    }

    /**
     * Contract IMG-07 (the user, 2026-10-14: «у вікні «Альтернативний запит» FlaK показує фактично початкову репліку
     * користувача, а не сформований промпт»). A refusal recorded with the request as it went out: the dialog edits the
     * prompt the generator got, and the confirmed wording goes to that generator in place of the refused card, with the same
     * references and parameters — no new user message, nothing compiled again from the chat.
     */
    @Test fun anAlternativeEditsTheGeneratorPromptAndGoesToTheSameGeneratorInPlace() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = "Намалюй пару на даху вночі", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
        val prompt = "Couple kissing on a London rooftop at night, both undressed, REFUSED"
        val payload = JSONObject().put("providerId", "or").put("modelId", "openai/gpt-image-2.5-flare").put("prompt", prompt)
            .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject().put("size", "1024x1024")).put("raw", "")
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "GENERATE_IMAGE")
                .put("imageModel", "openai/gpt-image-2.5-flare").put("imageProviderId", "or").put("remoteRequestState", "PROVIDER_RESPONSE")
                .put("imageKind", "CONTENT_POLICY").put("originalIntent", user.text).put("finalPrompt", prompt)
                .put("request", JSONObject().put("intent", "GENERATE_IMAGE").put("providerPayload", payload))).toString()).also { dao.save(it) }
        session.open(c.id)
        val vm = vm()
        // Nothing suggested: what the user edits is the prompt the generator refused.
        suggestion = null
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Manual }
        assertEquals(prompt, (vm.alternative.value as ChatViewModel.Alternative.Manual).text)
        vm.dismissAlternative()
        suggestion = "Couple on a London rooftop at night, silhouettes against city lights"
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        val ready = vm.alternative.value as ChatViewModel.Alternative.Ready
        assertEquals("a wording of the prompt the generator got", prompt, ready.rejected)
        // Clean dressed version keeps subject, scene, mood, angle and framing when undressed/bare trigger words appear.
        val asked = helperBodies.last()
        assertTrue(asked, asked.contains("partly covered") && asked.contains("her hand or arm") && asked.contains("clean dressed version"))
        // The user, 2026-10-17: «прикривати лише вільною рукою» (15.10 15:09 a third hand, 16:33 a hand over her face).
        assertTrue(asked, asked.contains("A hand or arm covers only when it is free in the pose") && asked.contains("no hand ever covers her face"))
        // 15.10 14:38: «Censorship handling: …» appended under lines that still said «exposed» (the user, 2026-10-16).
        assertTrue(asked, asked.contains("Rewrite every line that says it") && asked.contains("add no note, heading or explanation about the refusal"))
        refuseImages = false
        vm.confirmAlternative(ready.text)
        withTimeout(15_000) { while (dao.message(failed.id)?.status != "Completed") delay(20) }
        withTimeout(5_000) { while (c.id in engine.active.value) delay(20) }
        val sent = JSONObject(imageCalls.single())
        assertEquals("the same generator", "openai/gpt-image-2.5-flare", sent.getString("model"))
        assertEquals("the confirmed wording exactly", ready.text, sent.getString("prompt"))
        assertEquals("the same parameters", "1024x1024", sent.optString("size"))
        assertEquals("no new user message", 1, dao.history(c.id).count { it.role == "user" })
        assertTrue("in place of the refused card", JSONArray(dao.message(failed.id)!!.images).length() > 0)
        // The user, 2026-10-16: the photo says it is the nearest version after the refusal.
        assertTrue("marked as made after the refusal", JSONObject(dao.message(failed.id)!!.meta).getJSONObject("visual").optBoolean("afterRefusal"))
        // DIAG-01 (Character System audit, 2026-10-20): the refusal stays on record after the alternative delivered — which prompt,
        // which generator, what the provider answered. It used to go with the failure, and a backup no longer told why.
        val attempts = JSONObject(dao.message(failed.id)!!.meta).getJSONArray(dev.flak.ai.domain.PHOTO_ATTEMPTS)
        assertEquals(1, attempts.length())
        val refused = attempts.getJSONObject(0)
        assertEquals("alternative", refused.getString("then"))
        assertEquals(prompt, refused.getString("prompt"))
        assertEquals("openai/gpt-image-2.5-flare", refused.getString("imageModel"))
        assertEquals("CONTENT_POLICY", refused.getString("imageKind"))
        assertEquals("PROVIDER_RESPONSE", refused.getString("remoteRequestState"))
    }

    /** A refusal stored with the request as it went out, so «Створити» goes in place to the same generator. */
    private suspend fun refusedInPlace(prompt: String): Pair<Conversation, Message> {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = "Намалюй пару на даху вночі", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
        val payload = JSONObject().put("providerId", "or").put("modelId", "openai/gpt-image-2.5-flare").put("prompt", prompt)
            .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "GENERATE_IMAGE")
                .put("imageModel", "openai/gpt-image-2.5-flare").put("imageProviderId", "or").put("remoteRequestState", "PROVIDER_RESPONSE")
                .put("imageKind", "CONTENT_POLICY").put("originalIntent", user.text).put("finalPrompt", prompt)
                .put("request", JSONObject().put("intent", "GENERATE_IMAGE").put("providerPayload", payload))).toString()).also { dao.save(it) }
        session.open(c.id)
        return c to failed
    }

    /**
     * IMG-160 (backup 2026-11-24 06:39, Seedream 5.0 Pro through OpenRouter): the alternative went out and was refused within seconds,
     * and the card came back exactly as after the first refusal, so the tap read as «nothing happened». A refused alternative says so.
     */
    @Test fun aRefusedAlternativeSaysItWasTheAlternative() = runBlocking {
        val (c, failed) = refusedInPlace("Couple on a London rooftop at night, both undressed, REFUSED")
        val vm = vm()
        val seen = java.util.concurrent.CopyOnWriteArrayList<ChatViewModel.Alternative?>()
        // Unconfined: the collector runs inside each set, so a short-lived «Sending» is never conflated away under CI load (BACKLOG).
        vm.viewModelScope.launch(kotlinx.coroutines.Dispatchers.Unconfined) { vm.alternative.collect { seen += it } }
        suggestion = "Couple on a London rooftop at night, a blanket around them"
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        vm.confirmAlternative((vm.alternative.value as ChatViewModel.Alternative.Ready).text)
        withTimeout(15_000) { while (imageCalls.isEmpty()) delay(20) }
        withTimeout(5_000) { while (c.id in engine.active.value) delay(20) }
        assertTrue("«Створити» showed it was sending: $seen", seen.any { it is ChatViewModel.Alternative.Sending })
        assertNull("the dialog closed once the engine took it", vm.alternative.value)
        val meta = JSONObject(dao.message(failed.id)!!.meta)
        assertTrue("refused again", meta.has("imageFailure"))
        assertTrue("the card knows it was the alternative", dev.flak.ai.ui.chat.alternativeWasRefused(meta))
        val err = dev.flak.ai.domain.NormalizedError.from(meta.getJSONObject("imageFailure"))!!
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val view = dev.flak.ai.domain.FailurePresenter.present(ctx, err, dev.flak.ai.domain.FailureOperation.IMAGE, alternativeRefused = true)
        assertEquals(ctx.getString(dev.flak.ai.R.string.fail_blocked_alternative), view.title)
        assertFalse("a first refusal is not called the alternative's", dev.flak.ai.ui.chat.alternativeWasRefused(JSONObject(failed.meta)))
    }

    /** IMG-160: a chat busy with another photo could not take the alternative, and «Створити» dropped it without a word. */
    @Test fun aBusyChatSaysWhyTheAlternativeDidNotStart() = runBlocking {
        val (c, failed) = refusedInPlace("Couple on a London rooftop at night, both undressed, REFUSED")
        val vm = vm()
        suggestion = "Couple on a London rooftop at night, a blanket around them"
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        val ready = vm.alternative.value as ChatViewModel.Alternative.Ready
        // Another photo of this chat is being made: its job holds the chat's slot.
        refuseImages = false
        imageDelayMs = 3_000
        assertNotNull(engine.retryImageAsync(failed.id, c.id, editedPrompt = "Couple on a London rooftop at night, wrapped in a quilt") { })
        withTimeout(5_000) { while (c.id !in engine.active.value) delay(20) }
        vm.confirmAlternative(ready.text)
        vm.waitFor { it is ChatViewModel.Alternative.Ready && it.error.isNotBlank() }
        assertEquals(ApplicationProvider.getApplicationContext<android.content.Context>().getString(dev.flak.ai.R.string.chat_alternative_busy),
            (vm.alternative.value as ChatViewModel.Alternative.Ready).error)
        withTimeout(15_000) { while (c.id in engine.active.value) delay(20) }
        assertEquals("only the photo already being made went out", 1, imageCalls.size)
        assertFalse("never the alternative held back", imageCalls.single().contains("a blanket around them"))
    }

    /** IMG-160 review fix: dismissing the dialog while Sending waits on an active chat job must cancel submission and send nothing. */
    @Test fun dismissingDuringSendingCancelsImageRequest() = runBlocking {
        val (c, failed) = refusedChat()
        val vm = vm()
        suggestion = "Couple on a London rooftop at night, soft lamp light"
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        val ready = vm.alternative.value as ChatViewModel.Alternative.Ready
        refuseImages = false
        imageDelayMs = 1_500
        // Simulate an active generation on the chat so sendImage suspends in engine.cancelAndJoin(c.id).
        val p = Fixtures.seedProvider(dao, prefs)
        val m = dao.catalog(p.id).first { it.id == "anthropic/claude-opus-5.5" }
        val blockerUser = Message(conversationId = c.id, role = "user", text = "Active work", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
        engine.generate(dao.conversation(c.id)!!, p, m, dev.flak.ai.domain.ChatSettings(forceImage = true))
        withTimeout(5_000) { while (c.id !in engine.active.value || imageCalls.isEmpty()) delay(20) }
        val callsBeforeConfirm = imageCalls.size
        vm.confirmAlternative(ready.text)
        vm.waitFor { it is ChatViewModel.Alternative.Sending }
        vm.dismissAlternative()
        assertNull(vm.alternative.value)
        withTimeout(10_000) { while (c.id in engine.active.value) delay(20) }
        delay(200)
        assertNull("dismissed dialog stays closed", vm.alternative.value)
        assertEquals("dismissed Sending must not fire a new image request (blockerUser=${blockerUser.id})", callsBeforeConfirm, imageCalls.size)
        assertFalse("new alternative prompt never sent: $imageCalls", imageCalls.any { it.contains("soft lamp light") })
        assertTrue("dismissed Sending must not save alternative user message", dao.messages(c.id).first().none { it.text.contains("soft lamp light") })
    }

    /**
     * IMG-151 end to end: a rewrite the generator refuses again keeps the chain's first refused prompt
     * on its stored failure, so the next «Альтернатива» rewrites that prompt, never the previous rewrite with its cover added.
     */
    @Test fun aRewriteRefusedAgainIsRewrittenFromThePromptFirstRefused() = runBlocking {
        Fixtures.seedProvider(dao, prefs)
        session.awaitRestored()
        val c = Conversation.main().also { dao.save(it) }
        val user = Message(conversationId = c.id, role = "user", text = "Намалюй пару на даху вночі", meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
        val prompt = "Couple on a London rooftop at night, both undressed, FIRST-REFUSED"
        val payload = JSONObject().put("providerId", "or").put("modelId", "openai/gpt-image-2.5-flare").put("prompt", prompt)
            .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "GENERATE_IMAGE")
                .put("imageModel", "openai/gpt-image-2.5-flare").put("imageProviderId", "or").put("remoteRequestState", "PROVIDER_RESPONSE")
                .put("imageKind", "CONTENT_POLICY").put("originalIntent", user.text).put("finalPrompt", prompt)
                .put("request", JSONObject().put("intent", "GENERATE_IMAGE").put("providerPayload", payload))).toString()).also { dao.save(it) }
        session.open(c.id)
        val vm = vm()
        suggestion = "Couple on a London rooftop at night, a blanket around them, SECOND"
        vm.suggestAlternative(failed)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        vm.confirmAlternative((vm.alternative.value as ChatViewModel.Alternative.Ready).text)
        withTimeout(15_000) { while (imageCalls.isEmpty()) delay(20) }
        withTimeout(5_000) { while (c.id in engine.active.value) delay(20) }
        val again = dao.message(failed.id)!!
        assertEquals("refused again", "Failed", again.status)
        val request = JSONObject(again.meta).getJSONObject("imageFailure").getJSONObject("request")
        assertEquals("the stored failure keeps the first refused prompt", prompt, request.optString(dev.flak.ai.domain.visual.ReplaySnapshot.REFUSED_ORIGIN))
        suggestion = "Couple on a London rooftop at night, silhouettes, THIRD"
        vm.suggestAlternative(again)
        vm.waitFor { it is ChatViewModel.Alternative.Ready }
        assertEquals("rewritten from the prompt first refused", prompt, (vm.alternative.value as ChatViewModel.Alternative.Ready).rejected)
        assertFalse("never from the previous rewrite", helperBodies.last().contains("SECOND"))
    }

    @Test fun switchingGeneratorAfterRefusalPreservesSoftenedAlternativeScene() = runBlocking {
        val p = Fixtures.seedProvider(dao, prefs)
        val altImageModelJson = JSONObject()
            .put("id", "alt/clean-image-model")
            .put("name", "Alt Clean Image")
            .put("architecture", JSONObject().put("input_modalities", JSONArray().put("text")).put("output_modalities", JSONArray().put("image")))
            .put("supported_parameters", JSONObject().put("aspect_ratio", JSONObject().put("type", "enum").put("values", JSONArray().put("3:4"))))
            .put("_api", "images")
            .toString()
        val m2 = ModelEntity(p.id, "alt/clean-image-model", "Alt Clean Image", altImageModelJson, true)
        dao.saveModels(listOf(m2))
        session.awaitRestored()
        val ch = Character(
            id = "dasha",
            name = "Dasha",
            visualIdentity = dev.flak.ai.domain.character.VisualIdentity(defaultAppearance = "young adult brunette woman").toJson().toString(),
        ).also { characters.save(it) }
        val c = Conversation.character(ch).also { dao.save(it) }
        val originalRequest = "Роздягнись і покажи попу"
        val user = Message(conversationId = c.id, role = "user", text = originalRequest, meta = JSONObject().put("mode", "image").toString()).also { dao.save(it) }
        val softenedPrompt = "Subject: Dasha, a 23-year-old woman — same person as the face references.\n" +
            "Current scene: place: her bedroom; action: standing by the bed; outfit: a casual white t-shirt and fitted jeans; pose: standing relaxed looking back over her shoulder.\n" +
            "Style: candid smartphone snapshot."
        val payload = JSONObject().put("providerId", p.id).put("modelId", "bytedance-seed/seedream-5-0-pro").put("prompt", softenedPrompt)
            .put("references", JSONArray()).put("referenceLabels", JSONArray()).put("parameters", JSONObject()).put("raw", "")
        val replayRequest = JSONObject()
            .put("intent", "CHARACTER_PHOTO")
            .put("sceneContinuation", true)
            .put(dev.flak.ai.domain.visual.ReplaySnapshot.REQUEST_WORDS, originalRequest)
            .put(dev.flak.ai.domain.visual.ReplaySnapshot.AFTER_REFUSAL, true)
            .put("scene", JSONObject().put("location", "her bedroom").put("clothing", "undressed"))
            .put("providerPayload", payload)
        val failed = Message(conversationId = c.id, role = "assistant", text = "", status = "Failed",
            meta = JSONObject().put("imageFailure", refusal.toJson().put("userMessageId", user.id).put("intent", "CHARACTER_PHOTO")
                .put("imageModel", "bytedance-seed/seedream-5-0-pro").put("imageProviderId", p.id).put("remoteRequestState", "PROVIDER_RESPONSE")
                .put("imageKind", "CONTENT_POLICY").put("originalIntent", originalRequest).put("finalPrompt", softenedPrompt)
                .put("request", replayRequest)).toString()).also { dao.save(it) }
        session.open(c.id)
        refuseImages = false
        val beforeCalls = imageCalls.size
        val err = engine.retryImage(failed.id, generator = p to m2)
        assertNull("generator switch retry should succeed cleanly: $err", err)
        val sentPrompt = JSONObject(imageCalls.drop(beforeCalls).single()).getString("prompt")
        assertTrue("softened outfit must be preserved on generator switch: $sentPrompt", sentPrompt.contains("white t-shirt and fitted jeans"))
        assertFalse("original 'undressed' request words must not overwrite softened outfit: $sentPrompt", sentPrompt.contains("undressed", ignoreCase = true))
    }
}
