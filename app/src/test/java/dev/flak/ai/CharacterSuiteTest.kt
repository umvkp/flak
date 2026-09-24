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

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = mutableListOf<String>()

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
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
        synchronized(bodies) { bodies.drop(before).firstOrNull { runCatching { JSONObject(it).optBoolean("stream") }.getOrDefault(false) }.orEmpty() }
    }

    private fun sse(text: String) = TestServer.sse(Fixtures.chunk(text), Fixtures.finish(), "[DONE]")

    @Test
    fun test1_memorySurvivesLongConversationAndRestart() {
        serve { _, body ->
            if (body.contains("You maintain long-term memory"))
                MockResponse().setBody(
                    JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content",
                        """{"memories":[{"content":"User's favorite drink is coffee","type":"PREFERENCE","certainty":"CONFIRMED","importance":4}]}""")))).toString()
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
        assertTrue(body.contains("User's favorite drink is coffee"))
        assertFalse("the original message fell out of the window", body.contains("My favorite drink is coffee."))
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
        val failure = JSONObject(answer.meta).getJSONObject("imageFailure")
        assertTrue(failure.toString(), failure.getString("message").contains("overloaded") || failure.getString("raw").contains("overloaded"))

        failImages = false
        assertNull(runBlocking { engine.retryPhoto(answer.id) })
        val retried = runBlocking { dao.message(answer.id)!! }
        assertEquals(1, JSONArray(retried.images).length())
        assertFalse(JSONObject(retried.meta).has("imageFailure"))
        val photo = runBlocking { characters.recentPhotos("B", 5).single() }
        val refs = JSONArray(photo.referenceIds)
        for (i in 0 until refs.length()) assertEquals("rb", refs.getString(i))
        assertTrue(runBlocking { characters.recentPhotos("A", 5) }.isEmpty())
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
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.id, content = "User's name is Max", importance = 4))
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
