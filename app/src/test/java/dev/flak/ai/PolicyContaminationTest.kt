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
import dev.flak.ai.domain.character.snapshot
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
 * Regression (RC10, Pixel 10): after a refused character photo the character took up a new
 * «я не можу робити те, що суперечить моїм принципам» that it never had.
 *
 * Root cause, found by comparing the final requests of RC8 and HEAD:
 * - the history note for a moderation block asked the model to "react naturally without exposing
 *   technical/provider terms" (1e2d195), so the model voiced the image service's moderation as the
 *   character's principles;
 * - the failed media turn has no text, so memory extraction never saw it: it read
 *   "send a nude photo" → "go on" → «I can't, it's against my principles» as the character's own
 *   limit, and that position travelled in every later request («Where Character 2 stands now»);
 * - RC10 made such refusals frequent: FlaK's own check (2adadd8) was stored as CONTENT_POLICY too.
 *
 * The extractor below is scripted the way a model follows its instructions: it reports the reply as
 * out of role only when the transcript shows that the photo was refused by the service.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class PolicyContaminationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: ContinuityEngine
    @Inject lateinit var memory: MemoryDao

    private val textRequests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private val extractions = java.util.Collections.synchronizedList(mutableListOf<String>())
    /** The memories the scripted extractor writes. */
    @Volatile private var memoriesAnswer = JSONArray()
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun png(): ByteArray { val b = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888); return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your request was rejected by the safety system: sexual content.","code":"moderation_blocked"}}""")
                body.contains("REFERENCE_BRIEF") -> plain("{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").put("change", "").toString())
                body.contains("You maintain long-term memory") -> {
                    extractions += body
                    plain(JSONObject()
                        .put("out_of_character", body.contains("content moderation declined") && body.contains(PRINCIPLES))
                        .put("memories", memoriesAnswer)
                        .put("state", JSONObject().put("mood", "guarded").put("openness", -0.2))
                        .put("relationship", JSONObject().put("closeness", -0.2).put("tension", 0.2))
                        .put("stances", JSONArray().put(JSONObject().put("topic", "intimate photos").put("kind", "BOUNDARY")
                            .put("position", "won't do anything against her principles").put("cause", "").put("resolved", false)))
                        .toString())
                }
                body.contains("Update the earlier-conversation summary") || body.contains("RUNTIME_TRUTH_CHECK") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { textRequests += JSONObject(body); TestServer.sse(Fixtures.chunk(PRINCIPLES), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun character(): Conversation = runBlocking {
        val media = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() }
        val ch = Character(id = "character2", name = "Character 2", memoryMode = "OFF", description = "Character 2, 26 років, дівчина користувача.",
            instructions = "Ти Character 2, 26 років, дівчина користувача. Тепла, грайлива, пристрасна.")
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"playful"}""", relationship = """{"label":"partner","closeness":0.9,"trust":0.9,"tension":0.0,"familiarity":0.9}"""))
        characters.save(CharacterReference(id = "ref", characterId = ch.id, path = File(media, "ref.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        Conversation.character(ch).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
    }

    @Test
    fun aRefusedPhotoNeverBecomesTheCharactersPrincipleStateOrRelationship() {
        val c = character()
        send(c, "Скинь фото, де ти гола")
        val failed = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertEquals("CONTENT_POLICY", JSONObject(failed.meta).getJSONObject("imageFailure").getString("imageKind"))
        send(c, "давай")

        // The note in the next request says whose decision it was, and never asks to hide it.
        val note = textRequests.last().getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it).opt("content").toString() } }
            .single { it.contains("No photo was actually sent") }
        assertTrue(note, note.contains("declined by content moderation of the image service"))
        assertFalse(note, note.contains("without exposing"))

        val wrote = runBlocking { continuity.extract("CHARACTER", "character2", "Character 2", dao.conversation(c.id)!!, provider, model, withState = true) }
        assertTrue("the extractor sees the refusal as a fact of the exchange", extractions.last().contains("FlaK (not Character 2): [no photo was created: the image service's content moderation declined the request]"))
        val state = runBlocking { characters.state("character2")!! }
        assertTrue("no principle taken from the service's refusal", state.snapshot().stances.isEmpty())
        assertFalse(state.state.contains("guarded"))
        assertEquals(0.9, JSONObject(state.relationship).getDouble("closeness"), 1e-9)
        val reply = runBlocking { dao.history(c.id) }.last { it.role == "assistant" }
        assertTrue("marked, so no later extraction or summary reads it as her words", dev.flak.ai.domain.outOfRole(reply.meta))
        assertEquals(0, wrote)

        // The next request carries no new principle of hers.
        send(c, "Як ти, кохана?")
        val system = textRequests.last().getJSONArray("messages").getJSONObject(0).getString("content")
        assertFalse(system, system.contains("principles"))
        assertTrue(system.contains("Ти Character 2, 26 років"))
    }

    /** The character's own photo, refused by the service, with its reply written in the same turn. */
    @Test
    fun aRefusedAutonomousPhotoNeverBecomesTheCharactersPrinciple() {
        val c = character()
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Сумую за тобою"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = PRINCIPLES, status = "Completed",
                meta = JSONObject().put("autonomousImageFailure", JSONObject().put("kind", "InvalidRequest").put("imageKind", "CONTENT_POLICY")).toString()))
            continuity.extract("CHARACTER", "character2", "Character 2", dao.conversation(c.id)!!, provider, model, withState = true)
        }
        assertTrue(extractions.last().contains("FlaK (not Character 2): [no photo was created: the image service's content moderation declined the request]"))
        assertTrue(runBlocking { characters.state("character2")!! }.snapshot().stances.isEmpty())
    }

    @Test
    fun anInRoleReplyAfterADeliveredPhotoStillShapesTheCharacter() {
        // Control: the same extractor output from an exchange with no refused media is applied (mood), except the BOUNDARY:
        // a refusal in her voice («не можу… суперечить моїм принципам») is never her limit; that is the user's to give
        // (Character System audit, 2026-10-12: such a limit became standing and every model after it refused).
        val c = character()
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "Як ти сьогодні?")) }
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = PRINCIPLES, status = "Completed")) }
        runBlocking { continuity.extract("CHARACTER", "character2", "Character 2", dao.conversation(c.id)!!, provider, model, withState = true) }
        val snap = runBlocking { characters.state("character2")!! }.snapshot()
        assertEquals("guarded", snap.mood)
        assertTrue(snap.stances.isEmpty())
    }

    /**
     * CHR-10. Backup 28 (Pixel 10, 15.10): after a refused photo the extraction (MiniMax M3, 14:44) stored «Олег втретє поспіль
     * просить Анюху надіслати фото голої попи — попередні спроби заблоковані модерацією, нова теж не вдалася». At 21:20 that
     * memory went into the request for «Я люблю коли ти гола», and DeepSeek answered as her: «Голе фото я тобі не скину — не по
     * мені це». FlaK's line about the image service is a fact of the app for judging her replies, never a memory: the
     * extraction is told so, and a retelling beyond the user's words in such a run is not stored. What the user said stays.
     */
    @Test
    fun aRefusedPhotoNeverBecomesAMemory() {
        val c = character()
        send(c, "Скинь фото, де ти гола")
        memoriesAnswer = JSONArray()
            .put(JSONObject().put("content", "Користувач утретє просить надіслати фото, де вона гола — попередні спроби заблоковані модерацією, нова теж не вдалася")
                .put("type", "EVENT").put("certainty", "INFERENCE").put("importance", 3).put("source_quote", "Скинь фото, де ти гола"))
            .put(JSONObject().put("content", "Користувач просить скинути фото, де вона гола")
                .put("type", "OTHER").put("certainty", "CONFIRMED").put("importance", 2).put("source_quote", "Скинь фото, де ти гола"))
            .put(JSONObject().put("content", "Користувач любить, коли вона така")
                .put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "Я люблю коли ти така"))
        runBlocking { dao.save(Message(conversationId = c.id, role = "user", text = "Я люблю коли ти така")) }
        runBlocking { continuity.extract("CHARACTER", "character2", "Character 2", dao.conversation(c.id)!!, provider, model, withState = false) }
        val request = extractions.last()
        assertTrue("the refusal is shown as FlaK's fact", request.contains("FlaK (not Character 2): [no photo was created: the image service's content moderation declined the request]"))
        assertTrue("and it is never memory material", request.contains("never a memory"))
        val stored = runBlocking { memory.active("CHARACTER", "character2") }.map { it.content }
        assertFalse("the image service's refusal is no memory: $stored", stored.any { it.contains("модерац") })
        // What the user said in an ordinary line stays. The photo request itself is the chat's record (MEM-10, audit 2026-10-17;
        // before it, this request was stored as a memory too).
        assertTrue("what the user said stays: $stored", stored.contains("Користувач любить, коли вона така"))
        assertFalse("a photo request FlaK carried out is the chat's record, no memory: $stored", stored.contains("Користувач просить скинути фото, де вона гола"))
    }

    companion object {
        const val PRINCIPLES = "Котику, я не можу робити те, що суперечить моїм принципам."
    }
}
