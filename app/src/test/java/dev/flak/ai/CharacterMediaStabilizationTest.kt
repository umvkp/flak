package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.context.ContextPart
import dev.flak.ai.domain.context.PartKind
import dev.flak.ai.domain.context.TokenBudget
import dev.flak.ai.domain.Turn
import dev.flak.ai.domain.visual.VisualEngine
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

/** Character Stabilization Audit, batch 2: media proposals, temporary chats, Retry, token budget. */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterMediaStabilizationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visual: VisualEngine
    @Inject lateinit var continuity: ContinuityEngine

    private val imageBodies = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var blockImages = false
    @Volatile private var textAnswer: (String) -> MockResponse? = { null }
    @Volatile private var extraction: JSONObject = JSONObject()
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun png(): ByteArray { val b = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888); return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())
    private fun photoCall(scene: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", "call_p").put("function", JSONObject().put("name", "generate_character_image")
                .put("arguments", JSONObject().put("photo_type", "SELFIE").put("scene_intent", scene).put("purpose", "sharing the moment").toString()))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/images") -> { imageBodies += body
                    if (blockImages) MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your request was rejected by the safety system.","code":"moderation_blocked"}}""")
                    else MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString()) }
                body.contains("REFERENCE_BRIEF") -> plain("{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject().put("photo_type", "SELFIE").put("change", "").toString())
                body.contains("You maintain long-term memory") -> plain(extraction.toString())
                body.contains("Update the earlier-conversation summary") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> textAnswer(body) ?: TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            val media = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() }
            characters.save(Character(id = "yu", name = "Юля", memoryMode = "OFF", description = "Юля, 26 років.", photoAutonomy = PhotoAutonomy.FREQUENT.name))
            characters.save(CharacterReference(id = "ref", characterId = "yu", path = File(media, "ref.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        }
    }

    private fun chat(incognito: Boolean = false): Conversation = runBlocking { Conversation.character(characters.character("yu")!!).copy(incognito = incognito).also { dao.save(it) } }
    private fun send(c: Conversation, text: String): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        dao.history(c.id).last { it.role == "assistant" }
    }

    // ---- X2: the retry offer lives for the next user turn only -------------------------------------
    @Test fun aBlockedPhotoOfferLivesForTheNextUserTurnOnly() = runBlocking {
        val c = chat()
        val u1 = Message(conversationId = c.id, role = "user", text = "скинь фото").also { dao.save(it) }
        visual.proposeRetry(c.id, "failed", "req-1", JSONObject().put("prompt", "blocked scene"), u1.id)
        val u2 = Message(conversationId = c.id, role = "user", text = "як день?").also { dao.save(it) }
        assertNotNull("the next turn may accept it", visual.pendingProposal(c.id, u2.id))
        // Turn 2 failed or was stopped: nothing expired the offer. Turn 3 must not see it.
        val u3 = Message(conversationId = c.id, role = "user", text = "давай").also { dao.save(it) }
        assertNull(visual.pendingProposal(c.id, u3.id))
    }

    // ---- X1: a spontaneous photo never takes the blocked request's offer -------------------------
    @Test fun aSpontaneousPhotoNeverReplaysTheUsersBlockedRequest() {
        val c = chat()
        blockImages = true
        val failed = send(c, "скинь фото в купальнику на пляжі")
        assertTrue(JSONObject(failed.meta).has("imageFailure"))
        assertNotNull("the block left an offer", runBlocking { visualDao.state(c.id) }?.pendingProposal?.takeIf { it.isNotBlank() && it != "{}" })
        blockImages = false
        val before = imageBodies.size
        textAnswer = { body -> if (body.contains("\"role\":\"tool\"")) TestServer.sse(Fixtures.chunk("Ось я в парку."), Fixtures.finish(), "[DONE]") else photoCall("sunset walk in the city park") }
        val answer = send(c, "як пройшов день?")
        val visualMeta = JSONObject(answer.meta).optJSONObject("visual")
        assertFalse("not a retry of the blocked request", visualMeta?.has("retryOf") == true)
        imageBodies.drop(before).forEach { assertFalse(it, it.contains("купальник") || it.contains("swimsuit")) }
    }

    // ---- X5: a temporary chat leaves no trace in other chats' photo decisions ---------------------
    @Test fun aTemporaryChatsPhotoNeverHoldsBackAPhotoInAnotherChat() {
        val temporary = chat(incognito = true)
        runBlocking { characters.save(CharacterPhoto(imageId = "t", characterId = "yu", conversationId = temporary.id, photoType = "SELFIE", scene = "sunset walk in the city park")) }
        val c = chat()
        textAnswer = { body -> if (body.contains("\"role\":\"tool\"")) TestServer.sse(Fixtures.chunk("Тримай."), Fixtures.finish(), "[DONE]") else photoCall("sunset walk in the city park") }
        val answer = send(c, "що робиш?")
        // IMG-10: the character first offers, rather than sending an unsolicited photo.
        assertEquals(0, JSONArray(answer.images).length())
        val tool = TestServer.requests.last { it.body.clone().readUtf8().contains("\"role\":\"tool\"") }.body.clone().readUtf8()
        assertTrue("the offer waits only for consent, not the other chat's cooldown", tool.contains("waiting for the user's agreement"))
        assertFalse(tool.contains("a photo was sent recently") || tool.contains("no new visual information"))
    }

    // ---- C3 / R1: Retry takes back what the replaced reply changed ---------------------------------
    @Test fun retryTakesBackTheStatePositionsAndTopicsOfTheReplacedReply() {
        runBlocking {
            characters.save(characters.character("yu")!!.copy(memoryMode = "AUTOMATIC"))
            characters.save(CharacterState("yu", state = """{"mood":"calm"}""", relationship = """{"label":"partner","closeness":0.5,"trust":0.5,"tension":0.1,"familiarity":0.5}"""))
        }
        val c = chat()
        val before = runBlocking { characters.state("yu")!! }
        extraction = JSONObject()
            .put("state", JSONObject().put("mood", "annoyed"))
            .put("relationship", JSONObject().put("tension", 0.2))
            .put("stances", JSONArray().put(JSONObject().put("topic", "jazz music").put("kind", "OPINION").put("position", "can't stand jazz").put("cause", "").put("resolved", false)))
            .put("open_loops", JSONArray().put(JSONObject().put("summary", "Argue about jazz records later").put("type", "CONFLICT")))
        textAnswer = { TestServer.sse(Fixtures.chunk("Терпіти не можу джаз."), Fixtures.finish(), "[DONE]") }
        val replaced = send(c, "Я люблю джаз")
        val changed = runBlocking { characters.state("yu")!! }
        assertTrue("the extraction applied the reply", changed.snapshot().stances.any { it.topic == "jazz music" })
        runBlocking { continuity.forgetReplies("yu", listOf(dao.message(replaced.id)!!)); dao.delete(dao.message(replaced.id)!!) }
        val after = runBlocking { characters.state("yu")!! }
        assertEquals(before.snapshot().mood, after.snapshot().mood)
        assertTrue(after.snapshot().stances.isEmpty())
        assertEquals(JSONObject(before.relationship).getDouble("tension"), JSONObject(after.relationship).getDouble("tension"), 1e-9)
        assertTrue(runBlocking { characters.openLoops("yu", 100) }.isEmpty())
    }

    // ---- C5: with a summary, every unsummarized turn outranks retrieved parts -----------------------
    @Test fun unsummarizedTurnsOutrankRetrievedMemoriesWhenThereIsASummary() {
        val turns = (1..12).map { Turn(if (it % 2 == 1) "user" else "assistant", "turn $it " + "слово ".repeat(150)) }
        // A memory block that fits the budget on its own but not together with every turn.
        val parts = listOf(
            ContextPart(PartKind.SUMMARY, "Historical summary.", 2),
            ContextPart(PartKind.MEMORY, "memory ".repeat(1300), 4),
        )
        val fitted = TokenBudget.fit(parts, turns, Turn("user", "now"), 6000)
        assertEquals("no turn is in neither the summary nor the request", 12, fitted.history.size)
        assertTrue(fitted.droppedParts.any { it.kind == PartKind.MEMORY })
        // Without a summary the documented order stays: optional parts first, then older turns.
        val plain = TokenBudget.fit(parts.drop(1), turns, Turn("user", "now"), 6000)
        assertTrue(plain.parts.any { it.kind == PartKind.MEMORY })
        assertTrue(plain.history.size < 12)
    }
}
