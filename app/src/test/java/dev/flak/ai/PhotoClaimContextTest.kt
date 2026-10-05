package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.testing.FakeCredentials
import javax.inject.Inject
import kotlinx.coroutines.runBlocking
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
 * Character must never claim a photo was sent unless FlaK actually generated and persisted an
 * image event this turn. Root cause: the only existing safeguard ("Never pretend to send a photo
 * in text") lived solely inside the `generate_character_image` tool's own function-calling
 * description — invisible to the model whenever that tool is not offered (no image model
 * configured, or a model without tool support), and easy to lose amid roleplay-heavy custom
 * instructions even when it is. `ContextAssembler` also only ever established a POSITIVE claim
 * (a past sent photo) and never a corrective one for a failed/cancelled attempt, so a false claim
 * the model made before a tool result came back could replay into history unchallenged forever.
 *
 * Fix: a durable, tool-independent grounding sentence in the character's own CHARACTER_INSTRUCTIONS
 * (always present, never conditional on tool availability), plus [dev.flak.ai.domain.context.imageEventNote]
 * giving every historical turn authoritative DB-truth about whether a photo really went out and
 * whether the user rejected it — never promoting compiler-invented image details into lived state.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class PhotoClaimContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var assembler: ContextAssembler

    private lateinit var character: Character
    private lateinit var conversation: Conversation

    @Before
    fun setUp() = runBlocking {
        hilt.inject()
        character = Character(id = "mira-photo", name = "Міра", canon = "Живе в Одесі.")
        characters.save(character)
        conversation = Conversation.character(character)
        dao.save(conversation)
    }

    private fun assemble() = runBlocking { assembler.assemble(conversation.id, ContextAssembler.Options(model = "test")) }

    /** The tool-independent invariant must reach the model even when no image capability exists at all. */
    @Test
    fun theNeverClaimInvariantIsAlwaysPresentRegardlessOfImageToolAvailability() {
        runBlocking { dao.save(Message(conversationId = conversation.id, role = "user", text = "привіт")) }
        val assembled = assemble()
        assertTrue("the durable grounding rule must be in the character's own instructions, not only inside a tool spec", assembled.system.contains("your words alone never send one"))
    }

    /**
     * dev.20 DEVICE FAIL (section 27): the character narrated "піднімаю телефон і фоткаю себе…" /
     * "Відправляю…" as part of the same streamed reply that (should have) called the photo tool —
     * by the time any corrective tool result comes back, that prose is already live on the user's
     * screen, so no later correction can undo it. The only real prevention is ordering: the model
     * must call the tool before describing the photo as taken/sent, never in the same breath as (or
     * before) calling it. This must hold regardless of phrasing, so it is a standing sequencing rule
     * in the instructions, not a check against the model's own wording.
     */
    @Test
    fun theInstructionsRequireCallingThePhotoToolBeforeNarratingItAsSent() {
        runBlocking { dao.save(Message(conversationId = conversation.id, role = "user", text = "привіт")) }
        val assembled = assemble()
        assertTrue(
            "the model must be told to call the tool before narrating a completed photo action, since a streamed reply cannot be un-shown once sent",
            assembled.system.contains("call it before writing anything that describes the photo as taken or sent"),
        )
    }

    @Test
    fun aPurelyTextualTurnNeverInventsANewlySentPhoto() {
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "як справи?", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "Все добре, дякую!", status = "Completed", created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "чудово", created = 3))
        }
        val text = assemble().turns.joinToString("\n") { it.text }
        assertTrue("the model's real reply must survive untouched", text.contains("Все добре, дякую!"))
        assertFalse("no image event exists this turn, so no sent-photo claim may appear", text.contains("sent a photo"))
    }

    @Test
    fun successfulImageGenerationEstablishesDeliveryWithoutInventedScene() {
        val meta = JSONObject().put("visual", JSONObject().put("photoType", "SELFIE").put("activity", "drinking coffee").put("location", "the kitchen"))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото", created = 1))
            dao.save(
                Message(
                    conversationId = conversation.id,
                    role = "assistant",
                    text = "",
                    images = JSONArray().put("image/png|/tmp/does-not-need-to-exist.png").toString(),
                    meta = meta.toString(),
                    status = "Completed",
                    created = 2,
                ),
            )
            dao.save(Message(conversationId = conversation.id, role = "user", text = "гарне фото", created = 3))
        }
        val text = assemble().turns.joinToString("\n") { it.text }
        assertTrue("a real delivered photo must be established as fact", text.contains("FlaK delivered a successful photo in this turn"))
        assertFalse("compiler photo type is not lived state", text.contains("selfie"))
        assertFalse("compiler activity is not lived state", text.contains("drinking coffee"))
        assertFalse("compiler location is not lived state", text.contains("the kitchen"))
        assertFalse("generic compliment must not receive incidental image details", assemble().system.contains("drinking coffee"))
    }

    @Test
    fun cancelledOrFailedGenerationNeverEstablishesASentPhoto() {
        val meta = JSONObject().put("imageFailure", JSONObject().put("kind", "ProviderError").put("message", "Зображення не створено"))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "", images = "[]", meta = meta.toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "ну і де фото?", created = 3))
        }
        val text = assemble().turns.joinToString("\n") { it.text }
        assertTrue("a failed/cancelled attempt must be recorded as such", text.contains("No photo was actually sent"))
        assertFalse("a failed attempt must never read as a successful delivery", text.contains("FlaK delivered a successful photo"))
    }

    /**
     * dev.20 DEVICE FAIL (section 28): after a real provider content-block, the UI correctly showed
     * the rejection, but the character invented a false physical/technical cause ("щось з камерою",
     * "не збереглося", "глючить телефон") — because the only fact fed back into context was a
     * generic "failed or cancelled", giving the model nothing to distinguish a policy refusal from
     * an actual device/connection problem, so it filled the gap itself. `imageEventNote` must instead
     * tell the model the real category (content moderation, not a technical fault) so it has no
     * reason to invent one.
     */
    @Test
    fun aContentPolicyBlockNeverLetsTheCharacterInventATechnicalExcuse() {
        val meta = JSONObject().put("imageFailure", JSONObject().put("kind", "ProviderError").put("imageKind", "CONTENT_POLICY").put("message", "Провайдер відхилив запит"))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото без одягу", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "", images = "[]", meta = meta.toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "де фото?", created = 3))
        }
        val text = assemble().turns.joinToString("\n") { it.text }
        assertTrue("the real cause (content moderation) must be authoritative FlaK state", text.contains("declined by content moderation"))
        assertTrue("the model must be told this is not a device/technical fault", text.contains("not a camera, phone, connection, or saving problem"))
        assertFalse("a policy block must never read as a successful delivery", text.contains("FlaK delivered a successful photo"))
    }

    @Test
    fun aRejectedPhotoIsCarriedIntoLaterContext() {
        val meta = JSONObject().put("visual", JSONObject().put("photoType", "SELFIE").put("activity", "smiling"))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "", images = JSONArray().put("image/png|/tmp/a.png").toString(), meta = meta.toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "це не ти", created = 3))
        }
        val text = assemble().turns.joinToString("\n") { it.text }
        assertTrue("the user's rejection of the last photo must reach the model as fact", text.contains("asked to redo or rejected this photo"))
    }

    /** Simulates the process being killed and the screen recreated: nothing here is in-memory-only. */
    @Test
    fun theAuthoritativePhotoStateSurvivesRecreationAndIsIdenticalOnEveryReassembly() {
        val meta = JSONObject().put("visual", JSONObject().put("photoType", "SELFIE").put("activity", "reading"))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "", images = JSONArray().put("image/png|/tmp/a.png").toString(), meta = meta.toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "ще щось розкажи", created = 3))
        }
        val first = assemble().turns.joinToString("\n") { it.text }
        val second = assemble().turns.joinToString("\n") { it.text }
        assertEquals("re-deriving the same context from the DB must not depend on any in-memory state", first, second)
        assertTrue(first.contains("FlaK delivered a successful photo in this turn"))
    }

    // ---- FlaK runtime facts about a media turn are context, never the character's speech ----

    private fun assistantContext(meta: JSONObject, images: String = "[]", text: String = ""): String = runBlocking {
        dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото", created = 1))
        dao.save(Message(conversationId = conversation.id, role = "assistant", text = text, images = images, status = "Completed", meta = meta.toString(), created = 2))
        dao.save(Message(conversationId = conversation.id, role = "user", text = "гарно", created = 3))
        assemble().turns.single { it.role == "assistant" }.text
    }

    @Test
    fun aDeliveredPhotoFactReachesTheModelOnlyThroughTheRuntimeChannel() {
        val text = assistantContext(JSONObject().put("mode", "image"), images = """["image/png|/tmp/a.png"]""")
        val split = dev.flak.ai.domain.HiddenBlocks.split(text)
        assertEquals("nothing of it is speech the model could repeat as a reply", "", split.visible.trim())
        assertTrue(split.hidden.single { it.tag == "runtime" }.text.contains("FlaK delivered a successful photo"))
    }

    @Test
    fun anAutonomousPhotoWithProseKeepsTheFactOutOfTheVisibleChannel() {
        val text = assistantContext(JSONObject(), images = """["image/png|/tmp/auto.png"]""", text = "Ось я біля моря!")
        val split = dev.flak.ai.domain.HiddenBlocks.split(text)
        assertFalse(split.visible.contains("FlaK"))
        assertTrue(split.hidden.any { it.tag == "runtime" && it.text.contains("FlaK delivered a successful photo") })
    }

    @Test
    fun aFailedPhotoFactAlsoTravelsAsRuntimeContext() {
        val text = assistantContext(JSONObject().put("mode", "image").put("imageFailure", JSONObject().put("kind", "Timeout")))
        val split = dev.flak.ai.domain.HiddenBlocks.split(text)
        assertEquals("", split.visible.trim())
        assertTrue(split.hidden.single { it.tag == "runtime" }.text.contains("No photo was actually sent"))
    }

    @Test
    fun aVideoTurnCarriesNoInternalMarkerAsSpeech() {
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь відео", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "", status = "Completed",
                meta = JSONObject().put("mode", "video").put("video", "video/mp4|/tmp/v.mp4").toString(), created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "гарно", created = 3))
        }
        assertTrue(assemble().turns.filter { it.role == "assistant" }.none { dev.flak.ai.domain.HiddenBlocks.split(it.text).visible.contains("FlaK") })
    }
}
