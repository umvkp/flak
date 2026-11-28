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
        character = Character(id = "mira-photo", name = "Character 7", canon = "Живе в Одесі.")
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
    fun aDeliveredPhotoSaysWhatItShowsButNeverAsLivedState() {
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
        // What the photo shows travels in FlaK's note on that photo, as what the user sees (Pixel 10, 2026-10-14: told only
        // «a photo was delivered», the character described its photo as another scene). It is never lived state.
        val note = text.lines().single { it.contains("FlaK delivered a successful photo") }
        assertTrue(note.contains("What it shows (what the user sees): selfie photo; the kitchen; drinking coffee"))
        assertTrue(note.contains("does not establish the Character's biography"))
        assertFalse("the photo's scene is never the character's state", assemble().system.contains("drinking coffee"))
        assertEquals("nowhere else in the request", 1, text.lines().count { it.contains("the kitchen") })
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
        // CHR-13 (the user's audit, 2026-10-20): the real cause is said as the whole cause. The list of excuses it used to forbid
        // («not a camera, phone, connection, or saving problem», «that it … arrived») came back as her lines about them.
        assertTrue("the model is told this is the whole reason, so there is none to invent", text.contains("That is the whole reason."))
        for (echo in listOf("camera", "phone", "saving", "arrived", "pressed send", "say so plainly"))
            assertFalse("no excuse listed for the model to echo: $echo", text.contains(echo))
        assertFalse("a policy block must never read as a successful delivery", text.contains("FlaK delivered a successful photo"))
    }

    /**
     * CHR-13: the photo whose status is unknown is told as that fact. «If it comes up, say the photo did not come through» came
     * back as «Слухай, не дійшло», and «never claim it was made, sent or seen» as her doubting the user's earlier photos
     * (Pixel 10, 2026-10-19 21:32).
     */
    @Test
    fun aPhotoOfUnknownStatusIsToldAsThatFactWithNoLineToSay() {
        val meta = JSONObject().put("imageFailure", JSONObject().put("kind", "RecoveryRequired").put("remoteRequestState", "UNKNOWN"))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "Character 2 я хочу бачити твою попку голу", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "", images = "[]", meta = meta.toString(), status = "Failed", created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "Покажи свій зад", created = 3))
        }
        val text = assemble().turns.joinToString("\n") { it.text }
        assertTrue(text, text.contains("It is not known whether the image service made it"))
        for (line in listOf("did not come through", "never claim", "seen", "camera"))
            assertFalse("no line for her to say: $line", text.contains(line))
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

    // ---- FlaK facts about a media turn are FlaK's note, never the character's speech ----
    // As an assistant `<runtime>` block the model copied them and answered with nothing else (Pixel 10, 2026-10-12, MiniMax M3).

    private fun noteFor(meta: JSONObject, images: String = "[]", text: String = ""): dev.flak.ai.domain.Turn = runBlocking {
        dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото", created = 1))
        dao.save(Message(conversationId = conversation.id, role = "assistant", text = text, images = images, status = "Completed", meta = meta.toString(), created = 2))
        dao.save(Message(conversationId = conversation.id, role = "user", text = "гарно", created = 3))
        val turns = assemble().turns
        assertTrue("no assistant turn speaks for that photo", turns.none { it.role == "assistant" })
        turns.single { it.note }.also { assertFalse(it.text.contains("<runtime>")) }
    }

    @Test
    fun aDeliveredPhotoFactReachesTheModelOnlyAsFlaKsNote() {
        assertTrue(noteFor(JSONObject().put("mode", "image"), images = """["image/png|/tmp/a.png"]""").text.contains("FlaK delivered a successful photo"))
    }

    @Test
    fun anAutonomousPhotoWithProseKeepsTheFactOutOfTheCharactersLine() {
        val note = noteFor(JSONObject(), images = """["image/png|/tmp/auto.png"]""", text = "Ось я біля моря!")
        assertTrue(note.text.contains("FlaK delivered a successful photo"))
    }

    @Test
    fun aFailedPhotoFactAlsoTravelsAsFlaKsNote() {
        assertTrue(noteFor(JSONObject().put("mode", "image").put("imageFailure", JSONObject().put("kind", "Timeout"))).text.contains("No photo was actually sent"))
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

    @Test
    fun aDeliveredPhotoStatesOutfitExplicitlyAndNeverInventsUnshownGarments() {
        val noOutfit = JSONObject().put("visual", JSONObject().put("photoType", "SELFIE").put("location", "bedroom").put("activity", "lying on bed"))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "скинь фото", created = 1))
            dao.save(Message(conversationId = conversation.id, role = "assistant", text = "", images = JSONArray().put("image/png|/tmp/a.png").toString(),
                meta = noOutfit.toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "гарно", created = 3))
        }
        val bareNote = assemble().turns.single { it.note }.text
        assertTrue(bareNote, bareNote.contains("outfit: none / undressed"))
        assertTrue(bareNote, bareNote.contains("never invent unshown garments"))

        val withOutfit = JSONObject().put("visual", JSONObject().put("photoType", "PORTRAIT").put("location", "studio").put("outfit", "чорне боді"))
        val dressedChat = Conversation.character(character).also { runBlocking { dao.save(it) } }
        runBlocking {
            dao.save(Message(conversationId = dressedChat.id, role = "user", text = "скинь фото", created = 1))
            dao.save(Message(conversationId = dressedChat.id, role = "assistant", text = "", images = JSONArray().put("image/png|/tmp/b.png").toString(),
                meta = withOutfit.toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = dressedChat.id, role = "user", text = "супер", created = 3))
        }
        val dressedNote = runBlocking { assembler.assemble(dressedChat.id, ContextAssembler.Options(model = "test")) }.turns.single { it.note }.text
        assertTrue(dressedNote, dressedNote.contains("outfit: чорне боді"))
        assertFalse(dressedNote, dressedNote.contains("outfit: none / undressed"))
    }

    @Test
    fun framingCheckSurfacesCroppedOutOfFrameAndUnverifiedStatus() {
        val croppedMeta = JSONObject().put("visual", JSONObject()
            .put("photoType", "SELFIE")
            .put("location", "mirror")
            .put("framingStatus", "CROPPED")
            .put("outOfFrame", JSONArray().put("chest").put("lower body")))
        val croppedNote = noteFor(croppedMeta, images = """["image/png|/tmp/crop.png"]""").text
        assertTrue(croppedNote, croppedNote.contains("Framing check (CROPPED): chest, lower body are cut off / outside the actual image frame and NOT visible in the photo"))
        assertTrue(croppedNote, croppedNote.contains("offer to retake with wider framing"))

        val unverifiedChat = Conversation.character(character).also { runBlocking { dao.save(it) } }
        runBlocking {
            dao.save(Message(conversationId = unverifiedChat.id, role = "user", text = "скинь фото", created = 1))
            dao.save(Message(conversationId = unverifiedChat.id, role = "assistant", text = "", images = """["image/png|/tmp/unv.png"]""",
                meta = JSONObject().put("visual", JSONObject().put("photoType", "SELFIE").put("location", "room")).toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = unverifiedChat.id, role = "user", text = "ну?", created = 3))
        }
        val unverifiedNote = runBlocking { assembler.assemble(unverifiedChat.id, ContextAssembler.Options(model = "test")) }.turns.single { it.note }.text
        assertTrue(unverifiedNote, unverifiedNote.contains("Framing visibility is unverified: do not falsely claim unverified cut-off lower or edge details are fully visible."))

        val completeChat = Conversation.character(character).also { runBlocking { dao.save(it) } }
        runBlocking {
            dao.save(Message(conversationId = completeChat.id, role = "user", text = "скинь фото", created = 1))
            dao.save(Message(conversationId = completeChat.id, role = "assistant", text = "", images = """["image/png|/tmp/full.png"]""",
                meta = JSONObject().put("visual", JSONObject().put("photoType", "FULL_BODY").put("location", "room").put("framingStatus", "COMPLETE")).toString(), status = "Completed", created = 2))
            dao.save(Message(conversationId = completeChat.id, role = "user", text = "супер", created = 3))
        }
        val completeNote = runBlocking { assembler.assemble(completeChat.id, ContextAssembler.Options(model = "test")) }.turns.single { it.note }.text
        assertFalse(completeNote, completeNote.contains("CROPPED"))
        assertFalse(completeNote, completeNote.contains("unverified"))
    }

    @Test
    fun attachedAudioFilesEncodeIntoTurnAudiosWhenAudioInputIsSupported() {
        val tempAudio = java.io.File.createTempFile("audio-attach-", ".mp3").apply {
            writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x01, 0x02))
            deleteOnExit()
        }
        val expectedDataUrl = "data:audio/mpeg;base64," + android.util.Base64.encodeToString(tempAudio.readBytes(), android.util.Base64.NO_WRAP)
        val meta = JSONObject().put("files", JSONArray().put(JSONObject()
            .put("name", "sample.mp3")
            .put("mime", "audio/mpeg")
            .put("path", tempAudio.absolutePath)
            .put("originalPath", tempAudio.absolutePath)))
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "Послухай цей трек", meta = meta.toString(), created = 1))
        }
        val withAudio = runBlocking { assembler.assemble(conversation.id, ContextAssembler.Options(model = "test", audioInput = true)) }
        val userTurn = withAudio.turns.last { it.role == "user" }
        assertEquals(listOf(expectedDataUrl), userTurn.audios)
        assertEquals("Послухай цей трек", userTurn.text)
        assertTrue("raw audio binary should not be injected as text document", userTurn.documents.isEmpty())

        val withoutAudio = runBlocking { assembler.assemble(conversation.id, ContextAssembler.Options(model = "test", audioInput = false)) }
        assertTrue(withoutAudio.turns.last { it.role == "user" }.audios.isEmpty())
    }

    @Test
    fun noPhotoWithReplyNoteStaysOutsideAssistantTurnsAndSanitizesOldLeaks() {
        runBlocking {
            dao.save(Message(conversationId = conversation.id, role = "user", text = "Скинь фото", created = 1))
            dao.save(Message(
                conversationId = conversation.id,
                role = "assistant",
                text = "Ну ось, дивись... Я вся твоя\n[No photo was sent with this reply.]",
                status = "Completed",
                created = 2,
            ))
            dao.save(Message(conversationId = conversation.id, role = "user", text = "А де воно?", created = 3))
        }
        val assembled = assemble()
        val assistantTurns = assembled.turns.filter { it.role == "assistant" }
        assertEquals(1, assistantTurns.size)
        assertEquals("Ну ось, дивись... Я вся твоя", assistantTurns.single().text)
        assertFalse("assistant turn must never carry FlaK's [No photo...] tag", assistantTurns.single().text.contains("No photo was sent"))
        val noteTurns = assembled.turns.filter { it.note }
        assertTrue("note must still travel right after the assistant reply as a system/app note", noteTurns.any { it.text == "[No photo was sent with this reply.]" })
        val assistantIdx = assembled.turns.indexOfFirst { it.role == "assistant" }
        assertEquals("[No photo was sent with this reply.]", assembled.turns[assistantIdx + 1].text)
        assertTrue(assembled.turns[assistantIdx + 1].note)
        for ((dialect, model) in listOf(
            dev.flak.ai.domain.Dialect.OPENROUTER to "deepseek/deepseek-chat-v3.1",
            dev.flak.ai.domain.Dialect.OPENROUTER to "anthropic/claude-opus-5.5",
            dev.flak.ai.domain.Dialect.OPENAI_COMPATIBLE to "custom",
        )) {
            val placed = dev.flak.ai.domain.cacheLayout(assembled.turns, dialect, model)
            assertTrue("$dialect/$model must never leak note into assistant role", placed.filter { it.role == "assistant" }.none { it.text.contains("No photo was sent") })
        }
    }
}
