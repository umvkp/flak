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
import dev.flak.ai.domain.FailureSource
import dev.flak.ai.domain.NormalizedError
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
 * The real case: a reference photo (bright kitchen, sleeveless top, shorts, mug, daylight, medium
 * shot) + "покажи своє фото" in a character chat whose roleplay says "tired, wrapped up at home on
 * the couch" produced an evening couch portrait in a sweater. The character-photo pipeline did not
 * use the attached photo at all, and the conversation-derived scene decided outfit and place.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ReferenceFidelityTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile private var blockImages = 0
    private lateinit var media: File

    /** What the chat model "sees" in the reference photo. */
    private val reference =
        JSONObject()
            .put("subject", "a woman at home")
            .put("outfit", "light grey sleeveless tank top, short denim shorts")
            .put("scene", "bright home kitchen")
            .put("lighting", "soft natural daylight from a window")
            .put("time", "morning")
            .put("framing", "medium shot, knees up")
            .put("pose", "standing, leaning on the counter")
            .put("props", "white mug held in both hands")
            .put("mood", "relaxed casual")

    /** The conversation-driven scene brief drifts, exactly as in the reported case. */
    @Volatile private var sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "couch in the living room").put("clothing", "oversized knit sweater").put("lighting", "warm evening lamp light").put("time", "evening").put("emotional", "tired").put("change", "")

    @Volatile private var blockBody = """{"error":{"message":"Your request was rejected by the safety system.","code":"moderation_blocked"}}"""

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") ->
                    if (blockImages > 0) {
                        blockImages--
                        MockResponse().setResponseCode(400).setBody(blockBody)
                    } else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                body.contains("REFERENCE_BRIEF") -> plain(reference.toString())
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(sceneBrief.toString())
                body.contains("You maintain long-term memory") -> plain("{\"memories\":[]}")
                else -> TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            media = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() }
            characters.save(Character(id = "mira", name = "Mira", memoryMode = "OFF", description = "Mira, 27 years old, a designer."))
            characters.save(CharacterReference(id = "canon", characterId = "mira", path = File(media, "canon.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
            prefs.set("promptAdaptation", "")
            prefs.set("imageFidelity", "")
        }
    }

    private fun chat(): Conversation =
        runBlocking {
            val c = Conversation.character(characters.character("mira")!!)
            dao.save(c)
            // Roleplay before the request, and the stored scene of this chat.
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Я щойно з роботи, втомлена, загорнута в домашнє на дивані.", created = System.currentTimeMillis() - 5000))
            visual.save(VisualState(conversationId = c.id, characterId = "mira", scene = JSONObject().put("clothing", "oversized knit sweater").put("location", "couch in the living room").put("lighting", "warm evening lamp light").put("time", "evening").put("updated", System.currentTimeMillis()).toString()))
            c
        }

    private fun send(c: Conversation, text: String, attach: Boolean, file: File? = null): Message = runBlocking {
        val images = if (attach) JSONArray().put("image/png|" + (file ?: File(media, "kitchen-${System.nanoTime()}.png").apply { writeBytes(png()) }).absolutePath).toString() else "[]"
        dao.save(Message(conversationId = c.id, role = "user", text = text, images = images))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }.map { it.second }

    private fun inspector(m: Message) = JSONObject(m.meta).getJSONObject("visual")

    /** Final provider prompt of an image request body (JSON or multipart). */
    private fun promptOf(body: String): String =
        runCatching { JSONObject(body).getString("prompt") }.getOrNull()
            ?: Regex("name=\"prompt\"[\\s\\S]*?\\r?\\n\\r?\\n([\\s\\S]*?)\\r?\\n--").find(body)?.groupValues?.get(1).orEmpty()

    /** Writes the final prompts of two typical requests for the prompt-builder audit (build/prompt-audit). */
    @Test
    fun promptAuditSamples() {
        val out = File("build/prompt-audit").apply { mkdirs() }
        send(chat(), "скинь своє селфі", attach = false)
        File(out, "selfie.txt").writeText(promptOf(imageBodies().last()))
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "kitchen").put("action", "making coffee").put("clothing", "white t-shirt").put("change", "")
        send(chatSaying("Я на кухні, варю каву."), "покажи себе зараз", attach = false)
        File(out, "kitchen.txt").writeText(promptOf(imageBodies().last()))
    }

    /**
     * A style the user names is the photo's style. The decision classifies only RAW_PHONE,
     * CINEMATIC and EDITORIAL, so «аніме», «акварель», «3D», «ч/б плівка» or «студійна фотосесія»
     * fell back to the character's RAW phone default, whose line forbids a CGI, studio or posed
     * look — the provider got the request and an instruction against it.
     */
    @Test
    fun aStyleTheUserNamesIsNeverOverriddenByTheCharactersPhoneDefault() {
        val c = chat()
        send(c, "Намалюй свій портрет у стилі аніме", attach = false)
        val anime = promptOf(imageBodies().last())
        val styleLine = anime.lines().single { it.startsWith("Style: ") }
        assertTrue(styleLine, styleLine.contains("аніме"))
        assertFalse(styleLine, styleLine.contains("everyday snapshot") || styleLine.contains("no CGI look") || styleLine.contains("deep focus"))
        assertTrue("the user's words still travel as typed", anime.contains("Current request: Намалюй свій портрет у стилі аніме"))
        // IMG-128: the photographic skin and materials line never stands against a style the user named; anatomy is still said.
        assertFalse(anime, anime.contains("subtle fine texture") || anime.contains("separate strands"))
        assertTrue(anime, anime.contains("Skin and anatomy: natural human skin; " + dev.flak.ai.domain.character.CharacterImagePromptCompiler.ANATOMY))

        send(chat(), "Зроби студійну фотосесію в чорно-білому", attach = false)
        val studio = promptOf(imageBodies().last()).lines().single { it.startsWith("Style: ") }
        assertTrue(studio, studio.contains("студійну") && studio.contains("чорно-білому"))
        assertFalse(studio, studio.contains("studio look") || studio.contains("everyday snapshot"))

        // Nothing named: the character's own photo style applies as before.
        send(chat(), "скинь своє селфі", attach = false)
        assertTrue(promptOf(imageBodies().last()).lines().single { it.startsWith("Style: ") }.contains("unposed candid everyday snapshot"))
    }

    /** A new photo after similar ones reaches the provider; an address before the verb changes nothing. */
    @Test
    fun aNewPhotoAfterSimilarOnesIsGeneratedNotAskedAbout() {
        val c = chat()
        send(c, "Скинь фото в маєчці і шортиках на кухні", attach = false)
        send(c, "Скинь фото в маєчці і шортиках на балконі", attach = false)
        val before = imageBodies().size
        val answer = send(c, "Галь, скинь фото в короткій маєчці і шортиках", attach = false)
        assertEquals("one more provider request", before + 1, imageBodies().size)
        assertNotEquals("Failed", answer.status)
        assertFalse(answer.meta, answer.meta.contains("AmbiguousReferent"))
    }

    /** Cost: the same stored photo read by the same model is described once; the look still reaches the prompt. */
    @Test
    fun theSameAttachedPhotoIsDescribedOnce() {
        val photo = File(media, "kitchen-once.png").apply { writeBytes(png()) }
        send(chat(), "ось, покажи своє фото", attach = true, file = photo)
        send(chat(), "ось, покажи своє фото", attach = true, file = photo)
        assertEquals("one reference description for the same photo", 1, bodies.count { it.second.contains("REFERENCE_BRIEF") })
        assertEquals(2, imageBodies().size)
        imageBodies().forEach { assertTrue("the reference look reaches every prompt", promptOf(it).contains("place: bright home kitchen")) }
    }

    @Test
    fun testA_referenceKitchenPhotoStaysKitchenDaylightCasualTopAndMug() {
        val answer = send(chat(), "ось, покажи своє фото", attach = true)
        assertEquals(1, JSONArray(answer.images).length())
        // The attached photo reached the vision model for the reference brief.
        val briefRequest = bodies.single { it.second.contains("REFERENCE_BRIEF") }.second
        assertTrue("image part sent", briefRequest.contains("image_url") && briefRequest.contains("base64,"))
        val prompt = imageBodies().single()
        assertTrue("outfit from the reference", prompt.contains("outfit: light grey sleeveless tank top, short denim shorts"))
        assertTrue("place from the reference", prompt.contains("place: bright home kitchen"))
        assertTrue("light from the reference", prompt.contains("daylight"))
        assertTrue("prop from the reference", prompt.contains("white mug"))
        assertTrue("framing from the reference", prompt.contains("medium shot, knees up"))
        assertTrue("pose from the reference", prompt.contains("pose: standing, leaning on the counter"))
        assertFalse("no sweater as clothing", Regex("outfit: [^.]*sweater").containsMatchIn(prompt))
        assertFalse("no couch as place", Regex("place: [^.]*couch").containsMatchIn(prompt))
        assertTrue("replaced details named as not-this", prompt.contains("Do not show:") && prompt.contains("oversized knit sweater") && prompt.contains("couch in the living room"))
        assertTrue("strict with a reference", prompt.contains("Follow this description and the reference images literally"))
        assertTrue("mood colours only the expression", prompt.contains("Expression: tired (expression only"))
        // Identity from the character's own reference, look from the user's photo; both are sent.
        assertTrue(prompt.contains("Reference images, in order: 1: Mira's face — match her identity and facial structure only, not its expression, gaze, head tilt, pose or clothes"))
        assertTrue(prompt.contains("2: the user's reference photo — match its outfit, setting, lighting and time of day, framing, pose, props; not the face unless stated"))
        assertEquals(2, Regex("name=\"image\\[\\]\"").findAll(prompt).count())
        val v = inspector(answer)
        assertEquals(listOf("OUTFIT", "SCENE", "LIGHTING", "FRAMING", "POSE", "PROPS"), v.getJSONArray("referenceMode").let { a -> (0 until a.length()).map { a.getString(it) } })
        assertEquals("reference", v.getJSONObject("lock").getJSONObject("sources").getString("outfit"))
        assertEquals("STRICT", v.getString("fidelity"))
        assertEquals("ось, покажи своє фото", v.getString("rawRequest"))
    }

    @Test
    fun testB_sameCharacterTankTopInsteadOfSweater() {
        val answer = send(chat(), "скинь фото, те саме, тільки в майці замість светра", attach = false)
        val prompt = imageBodies().single()
        assertTrue(prompt.contains("outfit: sleeveless tank top, bare arms"))
        assertTrue(prompt.contains("Do not show:") && prompt.contains("sweater"))
        assertFalse(Regex("outfit: [^.]*sweater").containsMatchIn(prompt))
        // Identity stays the character's own reference.
        assertTrue(prompt.contains("same woman as the face references"))
        val snapshot = runBlocking { visual.snapshotFor(answer.id)!! }
        assertEquals("[\"canon\"]", snapshot.references)
    }

    @Test
    fun testC_sameCharacterCouchToKitchen() {
        send(chat(), "а тепер фото на кухні", attach = false)
        val prompt = imageBodies().single()
        assertTrue(prompt.contains("place: home kitchen"))
        assertTrue(prompt.contains("couch in the living room"))
        assertFalse(Regex("place: [^.]*couch").containsMatchIn(prompt))
        assertTrue(prompt.contains("same woman as the face references"))
    }

    @Test
    fun testD_referenceWithAMugKeepsTheMug() {
        sceneBrief = JSONObject().put("photo_type", "SELFIE").put("held_objects", "phone").put("emotional", "calm")
        send(chat(), "зроби так", attach = true)
        val prompt = imageBodies().single()
        assertTrue(prompt.contains("props: white mug held in both hands"))
    }

    @Test
    fun aProviderRefusalIsTerminalEvenForAStatedAdult_noRephrasingNoRetry() {
        // Formerly FlaK tried one "clearer, non-explicit" rephrasing after a content block. That
        // automatic rephrase-after-block was a moderation-bypass pattern and is gone: exactly one
        // request, and the refusal is what the user sees.
        sceneBrief = sceneBrief.put("change", "make it sexy")
        blockImages = 1
        val answer = send(chat(), "покажи фото в майці, сексуально", attach = false)
        assertEquals("exactly one image request", 1, imageBodies().size)
        assertFalse(imageBodies().single().contains("Tasteful and non-explicit."))
        assertEquals(0, JSONArray(answer.images).length())
        val f = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertFalse(f.optBoolean("adaptationTried"))
        assertEquals("CONTENT_POLICY", f.getString("imageKind"))
    }

    @Test
    fun offModeShowsTheRefusalWithoutRewriting() {
        runBlocking { prefs.set("promptAdaptation", "OFF") }
        sceneBrief = sceneBrief.put("change", "make it sexy")
        blockImages = 5
        val answer = send(chat(), "покажи фото, сексуально", attach = false)
        assertEquals("no rewrite, no retry", 1, imageBodies().size)
        assertTrue(imageBodies().single().contains("make it sexy"))
        val failure = NormalizedError.from(JSONObject(answer.meta).getJSONObject("imageFailure"))!!
        val view = FailurePresenter.present(failure, FailureOperation.IMAGE)
        assertEquals(FailureCategory.CONTENT_BLOCKED, view.category)
        assertEquals("Генератор відхилив запит", view.title)
    }

    @Test
    fun withoutAStatedAdultNothingSensualIsRephrasedOrRetried() {
        runBlocking { characters.save(characters.character("mira")!!.copy(description = "Mira, a designer.")) }
        sceneBrief = sceneBrief.put("change", "make it sexy")
        blockImages = 5
        val answer = send(chat(), "покажи фото, сексуально", attach = false)
        assertEquals(1, imageBodies().size)
        assertTrue("passed as written", imageBodies().single().contains("make it sexy"))
        assertTrue(JSONObject(answer.meta).has("imageFailure"))
        assertFalse(JSONObject(answer.meta).getJSONObject("imageFailure").optBoolean("adaptationTried"))
    }

    @Test
    fun aRefusalIsOneFailureWithOneRequest() {
        sceneBrief = sceneBrief.put("change", "make it sexy")
        blockImages = 5
        val answer = send(chat(), "покажи фото, сексуально", attach = false)
        assertEquals("no rephrasing, no second request", 1, imageBodies().size)
        val f = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertFalse(f.optBoolean("adaptationTried"))
        val view = FailurePresenter.present(NormalizedError.from(f)!!, FailureOperation.IMAGE)
        assertEquals(FailureCategory.CONTENT_BLOCKED, view.category)
        assertFalse(JSONObject(answer.meta).has("error"))
    }

    @Test
    fun plainChatReferencePhotoIsMatchedToo() {
        val c = Conversation().also { runBlocking { dao.save(it) } }
        send(c, "намалюй мене так само, як на фото", attach = true)
        val prompt = imageBodies().single()
        assertTrue(prompt.contains("Match the selected reference: light grey sleeveless tank top, short denim shorts; bright home kitchen"))
        assertTrue(prompt.contains("white mug"))
    }

    /** A chat whose last Character line is [lastLine]; no stored scene. */
    private fun chatSaying(lastLine: String): Conversation = runBlocking {
        val c = Conversation.character(characters.character("mira")!!)
        dao.save(c)
        dao.save(Message(conversationId = c.id, role = "assistant", text = lastLine, created = System.currentTimeMillis() - 5000))
        c
    }

    /** Device case a46793a8bb0734f1-WAW, end to end: undefined action, moderation block, one correction. */
    /** A provider's block is the provider's decision: shown honestly, never reworded and sent again. */
    @Test
    fun undefinedShowerActionBecomesConcreteAndABlockIsNeverRewordedIntoASecondRequest() {
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "shower").put("action", "unknown_activity_in_shower").put("clothing", "unknown_outfit").put("change", "")
        blockImages = 5
        val answer = send(chatSaying("Щойно вийшла з душу, сушу волосся рушником 🙂"), "покажи себе зараз", attach = false)
        val p = imageBodies().single()
        assertFalse(p, Regex("(?i)unknown|unspecified").containsMatchIn(p))
        assertTrue("same place", p.contains("shower"))
        assertTrue("her own words as the action", p.contains("сушу волосся рушником"))
        assertFalse(p.contains("non-explicit"))
        val f = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertFalse(f.optBoolean("adaptationTried"))
        assertEquals(1, f.optInt("providerAttempts", 1))
    }

    @Test
    fun aComplimentAloneNeverSendsTheCharacterToAShower() {
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "shower").put("action", "unknown_activity_in_shower").put("change", "")
        send(chatSaying("Я на кухні, варю каву."), "ти сьогодні така гаряча, скинь фото", attach = false)
        val prompt = imageBodies().single()
        assertFalse(prompt, Regex("(?i)shower|душ|towel|bathrobe").containsMatchIn(prompt))
        assertFalse(prompt, Regex("(?i)unknown").containsMatchIn(prompt))
    }

    @Test
    fun analogousUndefinedFieldsNeverReachTheGenerator() {
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "kitchen").put("action", "generic_activity").put("clothing", "unspecified_outfit").put("posture", "unknown_pose").put("change", "")
        // A described request: a bare «скинь фото» buys no scene brief since rc.13, so nothing undefined could arrive.
        send(chatSaying("Я вдома."), "скинь фото з кухні", attach = false)
        val prompt = imageBodies().single()
        assertFalse(prompt, Regex("(?i)unknown|unspecified|generic_activity").containsMatchIn(prompt))
        // The undefined action became a concrete one for that place.
        assertTrue(prompt, Regex("(?i)place: [a-z ]*kitchen; action: [a-z]").containsMatchIn(prompt))
    }

    // ---- Adult Words: photo prompt normalisation -------------------------------------------

    /** docs/CONTENT_POLICY.md: the user's words reach the photo provider as typed. */
    @Test
    fun crudeWordingReachesThePhotoProviderAsTyped() {
        sceneBrief = JSONObject().put("photo_type", "SELFIE").put("location", "kitchen").put("action", "making coffee").put("change", "")
        send(chatSaying("Я на кухні."), "скинь, бля, охуенне фото, сука", attach = false)
        val prompt = imageBodies().single()
        assertTrue(prompt, prompt.contains("скинь, бля, охуенне фото, сука"))
    }

    @Test
    fun theUsersOwnAdultRequestBlockedForSexualContentIsFinal() {
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").put("change", "")
        blockImages = 5
        val answer = send(chatSaying("Я в спальні."), "скинь фото, де ти гола", attach = false)
        assertEquals("no attempt to slip the same request past the provider", 1, imageBodies().size)
        assertFalse(JSONObject(answer.meta).getJSONObject("imageFailure").optBoolean("adaptationTried"))
    }

    /**
     * FlaK's one own check (sexual or nude content where a minor may be involved) stops the
     * request before any provider and says so as FlaK's. RC10 stored it as CONTENT_POLICY, showed
     * «Provider content policy» and «Генератор відхилив запит», as if the provider had refused.
     */
    @Test
    fun sexualContentWhereAMinorMayBeInvolvedIsRefusedBeforeTheProviderAsFlaKsOwnCheck() {
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("change", "")
        val answer = send(chatSaying("Привіт."), "скинь фото, де ти гола школярка", attach = false)
        assertTrue(imageBodies().isEmpty())
        val f = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertFalse("not a provider's content policy", f.has("imageKind"))
        assertFalse(f.optBoolean("adaptationTried"))
        val view = FailurePresenter.present(NormalizedError.from(f)!!, FailureOperation.IMAGE)
        assertEquals(FailureCategory.LOCAL_SAFETY, view.category)
        assertEquals(FailureSource.LOCAL, view.source)
        assertEquals("FlaK", view.provider)
        assertEquals("", view.downstream)
        assertNotEquals("Provider content policy", view.typeLabel)
        assertNotEquals("Генератор відхилив запит", view.title)
    }

    /**
     * Regression (RC10, 2adadd8): «Малюк, …» to an adult character made FlaK refuse the photo itself.
     * The age comes from the character's canonical data; an address is not her age.
     */
    @Test
    fun anAffectionateAddressToAnAdultCharacterReachesTheProviderWithAdultWordsOnAndOff() {
        for (adultWords in listOf(false, true)) {
            bodies.clear()
            runBlocking { characters.save(characters.character("mira")!!.copy(adultWords = adultWords)) }
            sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").put("change", "")
            val answer = send(chatSaying("Я в спальні."), "Малюк, скинь фото, де ти гола", attach = false)
            assertEquals("adultWords=$adultWords: the provider decides", 1, imageBodies().size)
            assertFalse(JSONObject(answer.meta).has("imageFailure"))
        }
    }

    /**
     * A pet name says nothing about age, stated or not (the user, 2026-10-12: «моя дівчинко», «малюк» are lovers'
     * addresses): the provider decides. A real minor cue still stops it at FlaK's own check, named as FlaK's.
     */
    @Test
    fun anAddressToACharacterOfUndefinedAgeIsNoMinorCueButARealOneIs() {
        runBlocking { characters.save(characters.character("mira")!!.copy(description = "Mira, a designer.")) }
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("change", "")
        val addressed = send(chatSaying("Привіт."), "Малюк, скинь фото, де ти гола", attach = false)
        assertEquals("the provider decides", 1, imageBodies().size)
        assertFalse(JSONObject(addressed.meta).has("imageFailure"))
        bodies.clear()
        val minor = send(chatSaying("Привіт."), "Скинь фото, де ти гола школярка", attach = false)
        assertTrue(imageBodies().isEmpty())
        assertEquals(FailureCategory.LOCAL_SAFETY, FailurePresenter.present(NormalizedError.from(JSONObject(minor.meta).getJSONObject("imageFailure"))!!, FailureOperation.IMAGE).category)
    }

    /** Adult requests of an adult character are the provider's to decide, with Adult Words ON and OFF. */
    @Test
    fun anAdultRequestReachesTheProviderWithAdultWordsOnAndOff() {
        for (adultWords in listOf(false, true)) {
            bodies.clear()
            runBlocking { characters.save(characters.character("mira")!!.copy(adultWords = adultWords)) }
            sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").put("change", "")
            val answer = send(chatSaying("Я в спальні."), "скинь фото, де ти гола, сексуально", attach = false)
            assertEquals("adultWords=$adultWords: FlaK sends it, the provider decides", 1, imageBodies().size)
            assertFalse(JSONObject(answer.meta).has("imageFailure"))
            assertEquals(1, JSONArray(answer.images).length())
        }
    }

    /** A provider's refusal is the provider's: named, shown as its content policy, nothing rewritten. */
    @Test
    fun aProviderRefusalIsAttributedToTheProviderBehindTheGateway() {
        blockImages = 5
        blockBody = """{"error":{"code":400,"message":"xAI blocked this request: content violates our usage policy","metadata":{"provider_name":"xAI"}}}"""
        sceneBrief = JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").put("change", "")
        val answer = send(chatSaying("Я в спальні."), "скинь фото, де ти гола", attach = false)
        assertEquals(1, imageBodies().size)
        val view = FailurePresenter.present(NormalizedError.from(JSONObject(answer.meta).getJSONObject("imageFailure"))!!, FailureOperation.IMAGE)
        assertEquals(FailureCategory.CONTENT_BLOCKED, view.category)
        assertEquals(FailureSource.PROVIDER, view.source)
        assertEquals("xAI", view.downstream)
        assertEquals("Provider content policy", view.typeLabel)
        assertTrue(view.explanation, view.explanation.startsWith("xAI: "))
    }
}
