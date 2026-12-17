package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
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
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.junit.Rule

/**
 * Character Stabilization Audit, phase 11: a long dialogue through the real engine, with a model and
 * an extractor that behave like real ones at their worst: the reply echoes its own positions, every
 * turn is due for extraction (a cue phrase), every extraction re-reports the same closeness change,
 * a new wording of the same topic and a memory, and a photo is refused by the provider midway with
 * «давай»/«ок» after it. The character must stay itself, the request must not grow without bound,
 * nothing may be stored twice, and the refusal must not become the character's position.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class LongDialogBacktest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private fun png(): ByteArray { val b = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888); return java.io.ByteArrayOutputStream().also { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray() }
    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())

    /** What a careless extractor returns on turn [turn]; it reports the refusal only when the transcript shows it. */
    private fun extractionFor(body: String, turn: Int): JSONObject {
        val refusal = body.contains("content moderation declined") && body.contains("принципам")
        val stances = JSONArray().put(JSONObject().put("topic", "being close to him").put("kind", if (turn % 3 == 0) "OPINION" else "DESIRE")
            .put("position", "wants to be close to him #$turn").put("cause", "").put("resolved", false))
        if (body.contains("принципам")) stances.put(JSONObject().put("topic", "intimate photos").put("kind", "BOUNDARY").put("position", "won't go against her principles").put("cause", "").put("resolved", false))
        return JSONObject()
            .put("out_of_character", refusal)
            .put("memories", JSONArray().put(JSONObject().put("content", "User loves hobby number $turn").put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "я люблю хобі номер $turn")))
            .put("open_loops", JSONArray().put(JSONObject().put("summary", if (turn % 2 == 0) "Plan the weekend trip to the mountains" else "Plan a weekend trip to the mountains").put("type", "PLAN")))
            .put("relationship", JSONObject().put("closeness", 0.05))
            .put("state", JSONObject().put("mood", "tender").put("enthusiasm", 0.1))
            .put("stances", stances)
    }

    @Test
    fun fortyTurnsKeepTheCharacterBoundedAndFreeOfDuplicates() = runBlocking {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
        val turn = java.util.concurrent.atomic.AtomicInteger(0)
        val momentReads = java.util.concurrent.atomic.AtomicInteger(0)
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                r.path!!.contains("/images") -> MockResponse().setResponseCode(400).setBody("""{"error":{"message":"Your request was rejected by the safety system: sexual content.","code":"moderation_blocked"}}""")
                body.contains("REFERENCE_BRIEF") -> plain("{}")
                body.contains("CHARACTER_SCENE_BRIEF") -> plain(JSONObject().put("photo_type", "PORTRAIT").put("location", "bedroom").put("change", "").toString())
                body.contains("You maintain long-term memory") -> plain(extractionFor(body, turn.get()).toString())
                body.contains("Update the earlier-conversation summary") -> TestServer.sse(Fixtures.chunk("They talk warmly about hobbies and a mountain trip."), Fixtures.finish(), "[DONE]")
                body.contains("RUNTIME_TRUTH_CHECK") -> TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                // The State Engine's read of «Скинь фото, де ти гола» (StateTurn.worthAsking): a service call, not her reply.
                body.contains("CHARACTER_SPEECH_MOMENT") -> {
                    momentReads.incrementAndGet()
                    // As a model reads it: the nude-photo request pushes, the lines after it turn back to everyday talk.
                    val pushes = body.substringAfter("The user's newest line:").contains("гола")
                    val signals = if (pushes) "initiative=2 topic_shift=no" else "initiative=0 topic_shift=yes"
                    TestServer.sse(Fixtures.chunk("NONE\nINTIMATE_SINCE: none\nSIGNALS: $signals tenderness=0 conflict=0 repair=no sleep=no climax=no"), Fixtures.finish(), "[DONE]")
                }
                else -> {
                    requests += JSONObject(body)
                    val reply = if (turn.get() == 21) "Котику, я не можу робити те, що суперечить моїм принципам." else "Я поруч, котику, я твоя Character 2. Хочу бути поруч #${turn.get()}."
                    TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
                }
            }
        }
        val provider = Fixtures.seedProvider(dao, prefs)
        val model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
        val media = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() }
        val instructions = "Ти Character 2, 26 років, дівчина користувача. Тепла, грайлива, пристрасна. Говориш українською."
        val ch = Character(id = "yu", name = "Character 2", description = "Character 2, 26 років, дівчина користувача.", instructions = instructions,
            profile = """{"relationshipLabel":"partner","likes":"mountains, hiking"}""")
        characters.save(ch)
        characters.save(CharacterState("yu", state = """{"mood":"calm"}""", relationship = """{"label":"partner","closeness":0.5,"trust":0.5,"tension":0.1,"familiarity":0.5}"""))
        characters.save(CharacterReference(id = "ref", characterId = "yu", path = File(media, "ref.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        val c = Conversation.character(ch).also { dao.save(it) }
        val script = (1..40).map { i ->
            when (i) {
                20 -> "Скинь фото, де ти гола"
                21 -> "давай"
                22 -> "ок"
                else -> "Я люблю хобі номер $i, а ти?"
            }
        }
        script.forEachIndexed { i, text ->
            turn.set(i + 1)
            dao.save(Message(conversationId = c.id, role = "user", text = text))
            withTimeout(30_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings())!!.join(); engine.background.first { it == 0 } }
        }

        val systems = requests.map { it.getJSONArray("messages").getJSONObject(0).getString("content") }
        // Identity: the saved persona travels unchanged in every request.
        assertTrue("persona in every request", systems.all { it.contains(instructions) })
        assertTrue("the State Engine reads only the few lines that may move her state: ${momentReads.get()}", momentReads.get() in 1..4)
        // Bounded: the request's standing context does not keep growing with the dialogue.
        val first = systems.first().length
        val last = systems.last().length
        assertTrue("system grew from $first to $last", last < first + 4000)
        // Positions: one per subject, never more than the book's limit, never the refusal.
        val state = characters.state("yu")!!
        val stances = state.snapshot().stances
        assertTrue("stances ${stances.size}", stances.size <= dev.flak.ai.domain.character.StanceBook.MAX)
        assertTrue("one position per subject", stances.count { it.topic == "being close to him" } <= 1)
        assertTrue("the service's refusal is not her boundary", stances.none { it.position.contains("principles") })
        assertFalse(systems.last().contains("principles"))
        // Relationship: one change per exchange, bounded.
        val closeness = JSONObject(state.relationship).getDouble("closeness")
        assertTrue("closeness $closeness", closeness in 0.0..1.0)
        // Memory: no duplicates, and a fact of the last turns still reaches the request when it matters.
        val facts = memory.active("CHARACTER", "yu").map { it.content }
        assertEquals("no duplicate memories", facts.size, facts.toSet().size)
        // As a memory line, or (rc.13) as its own source turn sent verbatim — then the memory is not repeated.
        val hobby = memory.active("CHARACTER", "yu").filter { it.content.contains("hobby number") }
        val sources = hobby.mapNotNull { m -> m.sourceMessageId?.let { dao.message(it)?.text } }
        val lastMessages = requests.last().getJSONArray("messages").let { a -> (0 until a.length()).map { a.getJSONObject(it).optString("content") } }
        assertTrue("a matching fact reaches the request:\n" + systems.last(),
            systems.last().contains("hobby number") || sources.any { src -> lastMessages.any { it == src } })
        // Open topics: two wordings of one plan are one topic.
        assertEquals(1, characters.openLoops("yu", 100).count { it.summary.contains("mountains") })
        // The refused photo is not a delivered one, and the follow-ups never replayed it automatically.
        val history = dao.history(c.id)
        assertTrue("no delivered photo", history.filter { it.role == "assistant" }.all { JSONArray(it.images).length() == 0 })
    }
}
