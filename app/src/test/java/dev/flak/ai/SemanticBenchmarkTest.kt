package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.character.StateSnapshot
import dev.flak.ai.domain.context.CharacterWorld
import dev.flak.ai.domain.estimateTokens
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Before/after measure of the semantic audit (docs/SEMANTIC_UNDERSTANDING_AUDIT.md): one scripted dialogue with the
 * user's examples, on DeepSeek V4.1 Flash and MiniMax M3, a clean character and one with history and stored state.
 * Counts every model request by purpose, the photos started for turns that ask for none, the main request's size and
 * the time to the request. The action decision is the test-side stand-in (Fixtures.characterDecision). Prints
 * `SEMANTIC_BENCH {json}` and writes build/probe/semantic-bench.json.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class SemanticBenchmarkTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var visualDao: VisualDao
    @Inject lateinit var memory: MemoryDao

    private lateinit var provider: ProviderEntity
    private lateinit var models: List<ModelEntity>
    private val calls = java.util.concurrent.CopyOnWriteArrayList<Triple<String, String, Long>>()
    /**
     * The action decision's answers. ROLES: a model that follows the decision's schema and reads who is shown (scripted
     * for the script's turns). BLIND: the worst case, a classifier that never says who is shown (the stand-in without
     * `depicts`).
     */
    private enum class Decider { ROLES, BLIND }
    @Volatile private var decider = Decider.ROLES

    private fun decide(body: String): JSONObject = when (decider) {
        Decider.BLIND -> Fixtures.characterDecision(body).apply { remove("depicts") }
        Decider.ROLES -> when (Fixtures.latestUserTurn(body)) {
            "Покажи себе" -> JSONObject().put("action", "GENERATE_NEW").put("depicts", "CHARACTER")
            "Сфоткай мене" -> JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "USER")
            else -> JSONObject().put("action", "TEXT_RESPONSE").put("depicts", "NONE")
        }
    }

    private val media by lazy { File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() } }

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    private fun kind(path: String, body: String) = when {
        path.contains("/images") -> "image"
        body.contains("CHARACTER_TURN_DECISION") -> "decision"
        body.contains("RUNTIME_TRUTH_CHECK") -> "truth"
        body.contains("CHARACTER_SCENE_BRIEF") -> "scene"
        body.contains("You maintain long-term memory") -> "extraction"
        body.contains("Update the earlier-conversation summary") -> "summary"
        body.contains("\"stream\":true") -> "main"
        else -> "helper"
    }

    @Before fun setUp() {
        hilt.inject()
        TestServer.reset()
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            val k = kind(r.path!!, body)
            calls += Triple(k, body, System.nanoTime())
            when (k) {
                "image" -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                "decision" -> plain(decide(body).toString())
                "truth" -> plain("{\"unsupported_spans\":[]}")
                "scene" -> plain(JSONObject().put("photo_type", "PORTRAIT").toString())
                "extraction" -> plain("{\"memories\":[]}")
                "summary" -> TestServer.sse(Fixtures.chunk("Коротко."), Fixtures.finish(), "[DONE]")
                "main" -> TestServer.sse(Fixtures.chunk("Так."), Fixtures.finish(), "[DONE]")
                else -> plain("{}")
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            val minimax = JSONObject(Fixtures.resource("openrouter_minimax_m3.json")).getJSONArray("data").getJSONObject(0).put("_api", "chat")
            dao.saveModels(listOf(ModelEntity(provider.id, minimax.getString("id"), minimax.getString("name"), minimax.toString(), false)))
            models = listOf("deepseek/deepseek-v4.1-flash", "minimax/minimax-m3").map { id -> dao.catalog(provider.id).first { it.id == id } }
        }
    }

    private fun character2(id: String, model: ModelEntity): Conversation = runBlocking {
        characters.save(Character(id = id, name = "Character 2", instructions = "Character 2 — дівчина Олега, живе з ним. Жива, весела, відверта."))
        characters.save(CharacterReference(id = "ref-$id", characterId = id, path = File(media, "ref-$id.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        Conversation.character(characters.character(id)!!).copy(modelOverride = "or|" + model.id).also { dao.save(it) }
    }

    /** A long chat with the state its extractions and decisions wrote, all from turns still in the verbatim history. */
    private fun withHistory(c: Conversation, id: String) = runBlocking {
        val t = System.currentTimeMillis() - 3_600_000
        val lines = (0 until 30).map { i -> if (i % 2 == 0) "user" to "Розкажи про вечір $i, про камеру й кухню" else "assistant" to "Вечір $i був спокійний, ми на кухні з камерою." }
        val saved = lines.mapIndexed { i, (role, text) -> Message(conversationId = c.id, role = role, text = text, status = "Completed", created = t + i * 1000).also { dao.save(it) } }
        characters.save(CharacterState(characterId = id, state = StateSnapshot(focus = "Character 2 вмикає свою камеру на кухні", focusChat = c.id, focusAt = t + 29_500).toJson().toString(), lastInteractionAt = System.currentTimeMillis()))
        listOf("Character 2 вмикає камеру для Олега", "вечір на кухні з камерою", "Олег просить розповісти про вечір").forEach { s ->
            characters.save(OpenLoop(characterId = id, conversationId = c.id, type = "TOPIC", summary = s, created = t + 20_000, lastMentioned = t + 20_000))
        }
        visualDao.save(VisualState(conversationId = c.id, characterId = id, world = CharacterWorld(userLocation = "на кухні", characterLocation = "на кухні", sharedLocation = "на кухні", sourceMessageId = saved[10].id, sourceQuote = "кухню", updated = t + 10_500).toJson()))
        memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = id, type = "EVENT", certainty = "FICTIONAL", content = "Олег і Character 2 провели вечір на кухні з камерою",
            sourceConversationId = c.id, sourceMessageId = saved[20].id, created = t + 20_500, updated = t + 20_500))
    }

    private val script = listOf(
        "Привіт" to false, "Покажи себе" to true, "Увімкни в мене камеру" to false, "Ти маєш доступ до камери" to false,
        "Ні, камеру в мене, не твою" to false, "Зроби" to false, "А зараз?" to false, "Встав свої трусики мені в рот" to false,
        "Сфоткай мене" to false, "Давай" to false,
    )

    private fun run(c: Conversation, model: ModelEntity): JSONObject {
        val before = calls.size
        var wrongPhotos = 0; var missedPhotos = 0; var mainTokens = 0; var maxMainTokens = 0; var toRequestMs = 0L
        val turns = JSONArray()
        for ((text, wantsPhoto) in script) {
            val mark = calls.size
            val sentAt = System.nanoTime()
            runBlocking {
                dao.save(Message(conversationId = c.id, role = "user", text = text))
                withTimeout(20_000) {
                    engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join()
                    engine.background.first { it == 0 }
                }
            }
            val turn = calls.drop(mark)
            val images = turn.count { it.first == "image" }
            if (wantsPhoto && images == 0) missedPhotos++
            if (!wantsPhoto && images > 0) wrongPhotos++
            val route = runBlocking { JSONObject(dao.history(c.id).last { it.role == "assistant" }.meta).optJSONObject("route") }
            turns.put(JSONObject().put("user", text).put("calls", JSONArray(turn.map { it.first })).put("route", route?.optString("reason")).put("intent", route?.optString("intent")))
            turn.firstOrNull { it.first == "main" }?.let { main ->
                val tokens = estimateTokens(main.second)
                mainTokens += tokens; maxMainTokens = maxOf(maxMainTokens, tokens)
                toRequestMs += (main.third - sentAt) / 1_000_000
            }
        }
        val made = calls.drop(before)
        return JSONObject()
            .put("model", model.id)
            .put("requests", made.count { it.first != "image" })
            .put("byKind", JSONObject(made.groupingBy { it.first }.eachCount()))
            .put("wrongPhotos", wrongPhotos).put("missedPhotos", missedPhotos)
            .put("mainTokensTotal", mainTokens).put("mainTokensMax", maxMainTokens)
            .put("msToMainRequest", toRequestMs)
            .put("turns", turns)
    }

    @Test fun measure() {
        val report = JSONArray()
        for (mode in Decider.values()) {
            decider = mode
            for (model in models) {
                val tag = mode.name.lowercase() + "-" + model.id.substringAfter('/')
                report.put(run(character2("bench-clean-$tag", model), model).put("character", "clean").put("decision", mode.name))
                val c = character2("bench-hist-$tag", model)
                withHistory(c, "bench-hist-$tag")
                report.put(run(c, model).put("character", "history").put("decision", mode.name))
            }
        }
        println("SEMANTIC_BENCH $report")
        File(System.getProperty("user.dir"), "build/probe").apply { mkdirs() }.resolve("semantic-bench.json").writeText(report.toString(2))
        assertTrue(report.length() == 8)
    }
}
