package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.GenerationState
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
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
 * An agent whose own "Генерація зображень" checkbox is off (i.e. "generate_image" is not in
 * [Agent.tools]) must never reach the image provider — not from the router's own "this looks like
 * an image request" fast path (the reported bug: [dev.flak.ai.domain.ChatEngine]'s direct-image
 * branch used to run before tool selection ever consulted the agent's own tools), not from the
 * model calling the tool anyway, not with a missing/blank/malformed capability value, and not
 * after the checkbox was toggled off mid-conversation without restarting anything. See
 * dev.flak.ai.domain.ToolRegistry.imageAllowed and dev.flak.ai.domain.ImageGenerationDisabled.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class AgentImageCapabilityTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()

    /** When true, the very first (non-tool-result) model turn "calls" generate_image itself. */
    @Volatile private var toolCall = false

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        toolCall = false
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                toolCall && !body.contains("\"role\":\"tool\"") ->
                    // The model tries to call generate_image itself, whether or not it was actually
                    // offered the tool — simulating a model that ignores (or a bug that leaks) the
                    // tool list, to prove the engine's own re-validation, not just the offer, blocks it.
                    TestServer.sse(
                        JSONObject()
                            .put(
                                "choices",
                                JSONArray().put(
                                    JSONObject().put("index", 0).put(
                                        "delta",
                                        JSONObject().put(
                                            "tool_calls",
                                            JSONArray().put(
                                                JSONObject().put("index", 0).put("id", "call_1")
                                                    .put("function", JSONObject().put("name", "generate_image").put("arguments", """{"prompt":"a red fox"}""")),
                                            ),
                                        ),
                                    ),
                                ),
                            )
                            .toString(),
                        Fixtures.finish("tool_calls"),
                        "[DONE]",
                    )
                else -> TestServer.sse(Fixtures.chunk("Ось текстова відповідь."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        }
    }

    private fun agent(tools: String, id: String = "researcher") = Agent(id = id, name = "Дослідник AI", instruction = "Ти дослідник.", tools = tools)

    private fun conversation(a: Agent): Conversation {
        runBlocking { dao.save(a) }
        val c = Conversation.agent(a)
        runBlocking { dao.save(c) }
        return c
    }

    private fun send(c: Conversation, text: String, force: Boolean = false): Message = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = force))!!.join()
            engine.background.first { it == 0 }
        }
        dao.history(c.id).last { it.role == "assistant" }
    }

    private fun imageBodies() = bodies.filter { it.first.contains("/images") }

    private fun chatBodies() = bodies.filter { it.first.contains("/chat/completions") }.map { it.second }

    // A. imageGeneration = false + an ordinary text request -> the image API is never called.
    @Test
    fun disabledAgentPlainTextRequestNeverCallsImageApi() {
        val c = conversation(agent("project_search,calculator"))
        val answer = send(c, "Привіт! Як справи?")
        assertTrue(imageBodies().isEmpty())
        assertEquals("Ось текстова відповідь.", answer.text)
        assertEquals("[]", answer.images)
        // Layer 1: the model was never even offered the tool.
        assertFalse(chatBodies().first().contains("\"generate_image\""))
    }

    // B. imageGeneration = false + the model calls generate_image anyway -> the image API is never
    // called, the tool call is rejected, and the turn still completes normally (no broken chat).
    @Test
    fun disabledAgentModelToolCallIsRejectedWithoutBreakingTheChat() {
        toolCall = true
        val c = conversation(agent("project_search,calculator"))
        val answer = send(c, "Намалюй лисицю")
        assertTrue(imageBodies().isEmpty())
        assertEquals(GenerationState.Completed.name, answer.status)
        assertEquals("Ось текстова відповідь.", answer.text)
        val toolResult = runBlocking { dao.history(c.id) }.first { it.role == "tool" }
        assertTrue("rejected, not a stack trace", toolResult.text.contains("not enabled"))
        assertFalse(toolResult.text.contains("Exception"))
    }

    // C. imageGeneration = false + the router's own "this looks like an image request" heuristic
    // fires on ordinary text -> the image API is never called; the reported bug (the direct-route
    // fast path used to run before tool selection ever consulted the agent's tools).
    @Test
    fun disabledAgentDirectImageHeuristicNeverCallsImageApi() {
        val c = conversation(agent("project_search,calculator"))
        val answer = send(c, "намалюй кота астронавта")
        assertTrue("no request ever reached the image provider", imageBodies().isEmpty())
        assertEquals("Ось текстова відповідь.", answer.text)
        assertEquals("[]", answer.images)
        assertNotEquals("image", runCatching { JSONObject(answer.meta).optString("mode") }.getOrDefault(""))
    }

    // C (variant). Same heuristic, but via the explicit "create image" UI action (forceImage) --
    // the capability gate applies there too, not only to the automatic router.
    @Test
    fun disabledAgentExplicitImageModeNeverCallsImageApi() {
        val c = conversation(agent("project_search,calculator"))
        val answer = send(c, "лисиця в лісі", force = true)
        assertTrue(imageBodies().isEmpty())
        assertEquals("[]", answer.images)
    }

    // D. imageGeneration missing/blank/malformed -> never treated as enabled (fail closed).
    @Test
    fun blankOrMalformedToolsNeverAllowsImages() {
        val blank = conversation(agent("", id = "blank"))
        assertTrue(imageBodies().isEmpty())
        send(blank, "намалюй кота астронавта")
        assertTrue("blank tools", imageBodies().isEmpty())

        val malformed = conversation(agent("project_search, Generate_Image , generate-image", id = "malformed"))
        send(malformed, "намалюй кота астронавта")
        assertTrue("near-miss spellings are not the same capability", imageBodies().isEmpty())

        val default = Agent(id = "default-tools", name = "Default", instruction = "")
        assertFalse("generate_image is not in the Agent entity's own default tool set", default.tools.split(',').map { it.trim() }.contains("generate_image"))
    }

    // E. imageGeneration = true + a valid image request -> generation still works (the fix must
    // not disable the feature for agents that do have it).
    @Test
    fun enabledAgentDirectImageHeuristicStillGeneratesImages() {
        val c = conversation(agent("project_search,calculator,generate_image"))
        val answer = send(c, "намалюй кота астронавта")
        assertEquals(1, imageBodies().size)
        assertEquals(1, JSONArray(answer.images).length())
    }

    // F. Toggling the checkbox true -> false takes effect on the very next message, no restart.
    @Test
    fun togglingCapabilityOffTakesEffectOnTheNextMessageWithoutRestart() {
        val a = agent("project_search,calculator,generate_image")
        val c = conversation(a)
        send(c, "намалюй кота астронавта")
        assertEquals("capability on: first message generates", 1, imageBodies().size)

        runBlocking { dao.save(a.copy(tools = "project_search,calculator")) }
        val second = send(c, "намалюй собаку")
        assertEquals("capability off: no new image request", 1, imageBodies().size)
        assertEquals("[]", second.images)
    }
}
