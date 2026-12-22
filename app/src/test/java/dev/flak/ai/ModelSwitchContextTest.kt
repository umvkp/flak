package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.context.ContextAssembler
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.visual.VisualEngine
import dev.flak.ai.domain.visual.VisualContext
import dev.flak.ai.domain.character.VisualScene
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import java.io.File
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
 * TASKS #8: the real outbound request of a character chat after the model was switched mid-conversation,
 * for every dialect (OpenRouter, OpenAI-compatible — e.g. the Gemini preset —, Anthropic): the
 * character's system prompt is delivered once and first, the history written by the previous model
 * is complete and in order, the latest user message is last and not duplicated, and the new model
 * is the one asked.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ModelSwitchContextTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var assembler: ContextAssembler
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var visualEngine: VisualEngine

    @Test
    fun anEllipticalObjectCorrectionRetainsTheSuccessfulEditStateAcrossModelSwitch() = runBlocking {
        val chat = Conversation()
        dao.save(chat)
        val file = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "edit.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val image = GeneratedImage(path = file.absolutePath, prompt = "", model = "old", metadata = "{}")
        dao.save(image)
        val request = Message(conversationId = chat.id, role = "user", text = "перемісти брелок на центр")
        val delivered = Message(conversationId = chat.id, role = "assistant", images = JSONArray().put("image/png|${file.absolutePath}").toString(), status = "Completed")
        dao.save(request); dao.save(delivered)
        val snapshot = VisualSnapshot(conversationId = chat.id, messageId = delivered.id, requestMessageId = request.id, intent = "EDIT_IMAGE", images = JSONArray().put(image.id).toString())
        visual.save(snapshot)
        visual.save(VisualState(conversationId = chat.id, activeImage = "image/png|${file.absolutePath}", activeSnapshotId = snapshot.id, lastIntent = "EDIT_IMAGE",
            context = VisualContext(objects = "keys, fob, purple bunny", editTarget = "fob", editOperation = "move", editDestination = "centre").toJson().toString()))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Зайчик"))
        val first = assembler.assemble(chat.id, ContextAssembler.Options(model = "old", vision = false))
        dao.modelOverride(chat.id, "next|new-model")
        val second = assembler.assemble(chat.id, ContextAssembler.Options(model = "new-model", vision = false))
        assertTrue(second.timings.has("DB_HISTORY") && second.timings.has("REFERENCE_LOOKUP") && second.timings.has("MEMORY_QUERY_FORMAT") && second.timings.has("REFERENCE_MATERIALIZATION"))
        assertEquals(first.system, second.system)
        assertTrue(second.system.contains("target=fob; operation=move; destination=centre"))
        assertTrue(second.system.contains("If the user corrects the target"))
        assertEquals("Зайчик", second.turns.last().text)
    }

    @Test
    fun modelSwitchRetainsFilesPendingSceneVisualStateAndMemoryAfterCorrection() = runBlocking {
        val character = Character(id = "continuity", name = "Rita", canon = "Never change the canonical face", memoryMode = "MANUAL")
        characters.save(character)
        val chat = Conversation.character(character)
        dao.save(chat)
        val root = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "switch-context").apply { mkdirs() }
        val imageFile = File(root, "photo.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val document = File(root, "note.txt").apply { writeText("FILE_FACT_423") }
        val image = GeneratedImage(path = imageFile.absolutePath, prompt = "Rita in bedroom wearing sweater", model = "old", metadata = "{}")
        dao.save(image)
        val ask = Message(conversationId = chat.id, role = "user", text = "Покажи фото", created = 10)
        val answer = Message(conversationId = chat.id, role = "assistant", images = JSONArray().put("image/png|${imageFile.absolutePath}").toString(), created = 11)
        dao.save(ask); dao.save(answer)
        // Simulate a wall clock correction after the photo. The user's later edit still wins.
        val snapshot = VisualSnapshot(conversationId = chat.id, messageId = answer.id, requestMessageId = ask.id,
            created = System.currentTimeMillis() + 10_000L, intent = "CHARACTER_PHOTO", characterId = character.id,
            context = VisualScene(location = "bedroom", clothing = "wool sweater").toJson().toString(), images = JSONArray().put(image.id).toString())
        visual.save(snapshot)
        visual.save(VisualState(conversationId = chat.id, characterId = character.id, activeImage = "image/png|${imageFile.absolutePath}", activeSnapshotId = snapshot.id,
            scene = VisualScene(location = "bedroom", clothing = "wool sweater").toJson().toString(), pendingProposal = JSONObject().put("failedMessageId", "pending").toString()))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = character.id, content = "MEMORY_FACT_731", pinned = true, importance = 5))
        val current = Message(conversationId = chat.id, role = "user", text = "Ні, на кухні, у синій сорочці замість светра",
            meta = JSONObject().put("files", JSONArray().put(JSONObject().put("name", "note.txt").put("path", document.absolutePath))).toString(), created = 20)
        dao.save(current)
        visualEngine.reconcileCorrection(resolver.resolve(chat.id), current)
        assertTrue(visual.state(chat.id)!!.pendingProposal.contains("pending"))
        val first = assembler.assemble(chat.id, ContextAssembler.Options(model = "old", vision = false))
        dao.modelOverride(chat.id, "next|new-model")
        val second = assembler.assemble(chat.id, ContextAssembler.Options(model = "new-model", vision = false))
        assertEquals(first.system, second.system)
        assertEquals(first.turns, second.turns)
        assertTrue(second.system.contains("MEMORY_FACT_731"))
        // A stored proposal no longer reaches the context: offers and undelivered photos are told by FlaK's notes on their own
        // rows (docs/CHARACTER_ENGINE.md § 4.1). What a model switch must keep here is the rest: files, scene, memory.
        assertTrue(second.system.contains("kitchen") && second.system.contains("shirt"))
        assertFalse(second.system.substringBefore("## Recent successful images").contains("wool sweater"))
        assertTrue(second.turns.last().documents.any { it.second.contains("FILE_FACT_423") })
        assertEquals("next|new-model", dao.conversation(chat.id)!!.modelOverride)
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            when {
                r.body.clone().readUtf8().contains("RUNTIME_TRUTH_CHECK") -> {
                    val decision = "{\"unsupported_runtime_claim\":false}"
                    if (r.path!!.endsWith("/messages")) MockResponse().setHeader("Content-Type", "application/json").setBody(JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", decision))).put("stop_reason", "end_turn").toString())
                    else MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", decision)))).toString())
                }
                r.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION") -> {
                    val decision = "{\"action\":\"TEXT_RESPONSE\"}"
                    if (r.path!!.endsWith("/messages")) MockResponse().setHeader("Content-Type", "application/json").setBody(JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", decision))).put("stop_reason", "end_turn").toString())
                    else MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", decision)))).toString())
                }
                r.path!!.endsWith("/messages") -> MockResponse().setHeader("Content-Type", "text/event-stream").setBody("event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"index\":0,\"delta\":{\"type\":\"text_delta\",\"text\":\"Ага.\"}}\n\nevent: message_stop\ndata: {\"type\":\"message_stop\"}\n\n")
                r.path!!.endsWith("/chat/completions") -> TestServer.sse(Fixtures.chunk("Ага."), Fixtures.finish(), "[DONE]")
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private val history = listOf("user" to "U1 ти любиш каву?", "assistant" to "A1 Ні, тільки чай.", "user" to "U2 а зелений?", "assistant" to "A2 Зелений — так, особливо ввечері.")

    /** A character chat with history written by model A, then a new turn answered by [model] (model B). */
    private fun turnAfterSwitch(provider: ProviderEntity, model: ModelEntity, previousModel: String): JSONObject = runBlocking {
        characters.save(Character(id = "rita", name = "Rita", description = "Rita, 30, a barista who drinks only tea. ZQ-CANON-MARK", memoryMode = "OFF"))
        val c = Conversation.character(characters.character("rita")!!).copy(modelOverride = "${provider.id}|${model.id}")
        dao.save(c)
        val base = System.currentTimeMillis() - 60_000
        history.forEachIndexed { i, (role, text) -> dao.save(Message(conversationId = c.id, role = role, text = text, created = base + i * 1000, model = if (role == "assistant") previousModel else "")) }
        dao.save(Message(conversationId = c.id, role = "user", text = "U3 а що ти п'єш зараз?", created = base + 10_000))
        val before = TestServer.requests.size
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
            engine.background.first { it == 0 }
        }
        // The semantic router may use the same provider endpoint before the actual answer.
        // Inspect the final text request, not an assumed sole HTTP request for the turn.
        val request = TestServer.requests.drop(before).last { (it.path!!.endsWith("/chat/completions") || it.path!!.endsWith("/messages")) &&
            !it.body.clone().readUtf8().contains("CHARACTER_TURN_DECISION") && !it.body.clone().readUtf8().contains("RUNTIME_TRUTH_CHECK") }
        val answer = dao.history(c.id).last { it.role == "assistant" }
        assertEquals("answered by the new model", model.id, answer.model)
        assertEquals("Completed", answer.status)
        JSONObject(request.body.readUtf8())
    }

    private fun text(m: JSONObject): String =
        when (val content = m.get("content")) {
            is String -> content
            is JSONArray -> (0 until content.length()).map { content.getJSONObject(it) }.filter { it.optString("type") == "text" }.joinToString("\n") { it.getString("text") }
            else -> content.toString()
        }

    private fun checkConversation(turns: List<JSONObject>) {
        val tail = turns.map { it.getString("role") to text(it) }
        val expected = history.map { (r, t) -> r to t } + ("user" to "U3 а що ти п'єш зараз?")
        assertEquals("history complete, in order, latest last", expected, tail.takeLast(expected.size).map { (r, t) -> r to t.trim() })
        assertEquals("the latest message is sent once", 1, tail.count { it.second.contains("U3") })
        assertEquals("nothing else sneaks between the system prompt and the history", expected.size, tail.size)
    }

    private fun checkSystem(system: String) {
        assertTrue("character canon delivered", system.contains("ZQ-CANON-MARK"))
        assertTrue("addressed as the character", system.contains("Rita"))
    }

    @Test
    fun openRouterAfterSwitch() {
        val provider = runBlocking { Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)) }
        val model = runBlocking { dao.catalog(provider.id).first { !it.image && it.id.startsWith("google/") } }
        val body = turnAfterSwitch(provider, model, previousModel = "anthropic/claude-opus-5.5")
        assertEquals(model.id, body.getString("model"))
        val messages = JSONArray(body.getJSONArray("messages").toString()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        // The fixed instructions lead; this turn's changing state rides right before the latest message
        // (prompt-cache layout, docs/COST_OPTIMIZATION.md) — nowhere else between them and the history.
        val systems = messages.indices.filter { messages[it].getString("role") == "system" }
        assertEquals("the fixed system prompt and this turn's state", listOf(0, messages.lastIndex - 1), systems)
        checkSystem(text(messages.first()))
        checkConversation(messages.drop(1).filterIndexed { i, _ -> i != messages.lastIndex - 2 })
    }

    @Test
    fun openAiCompatibleGeminiPresetAfterSwitch() {
        val provider = runBlocking { ProviderEntity(id = "gm", name = "Google Gemini", baseUrl = TestServer.baseUrl()).also { dao.save(it) } }
        val model = runBlocking { ModelEntity("gm", "gemini-2.5-flash", "Gemini 2.5 Flash", JSONObject().put("id", "models/gemini-2.5-flash").toString()).also { dao.saveModels(listOf(it)) } }
        val body = turnAfterSwitch(provider, model, previousModel = "gpt-5")
        assertEquals("gemini-2.5-flash", body.getString("model"))
        val messages = JSONArray(body.getJSONArray("messages").toString()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertEquals(1, messages.count { it.getString("role") == "system" })
        assertEquals("system", messages.first().getString("role"))
        checkSystem(text(messages.first()))
        checkConversation(messages.drop(1))
    }

    @Test
    fun anthropicAfterSwitch() {
        val provider = runBlocking { ProviderEntity(id = "an", name = "Anthropic", baseUrl = TestServer.baseUrl(), protocol = "ANTHROPIC", chatPath = "messages").also { dao.save(it) } }
        val model = runBlocking { ModelEntity("an", "claude-sonnet-4-5", "Claude Sonnet 4.5", JSONObject().put("id", "claude-sonnet-4-5").toString()).also { dao.saveModels(listOf(it)) } }
        val body = turnAfterSwitch(provider, model, previousModel = "gemini-2.5-flash")
        assertEquals("claude-sonnet-4-5", body.getString("model"))
        checkSystem(systemText(body))
        val messages = JSONArray(body.getJSONArray("messages").toString()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        assertTrue("no system role inside messages", messages.none { it.getString("role") == "system" })
        checkConversation(messages)
    }
}
