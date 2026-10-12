package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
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
 * Regression: character → refusal → next user message → the same character.
 *
 * Root cause: after every character turn, continuity extraction reads the latest reply as the
 * character's own words and stores its positions (stances such as BOUNDARY/DISCOMFORT), state,
 * relationship and open topics, which then travel in every later turn's context. A reply in which
 * the model stepped out of the role (a refusal as an AI, a safety notice, generic assistant
 * services) became the character's lasting "boundary" and "state", so the character kept
 * answering like a generic assistant.
 *
 * The extractor below returns what a real model would extract from such a reply. The character,
 * names and wording are arbitrary; nothing depends on specific phrases.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class RefusalContinuityTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine

    private val requests = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    /** The first reply of the conversation; then the character answers normally. */
    @Volatile private var firstReply: () -> MockResponse = { TestServer.sse(Fixtures.chunk("In role."), Fixtures.finish(), "[DONE]") }
    private var turn = 0
    @Volatile private var rebirth = false

    private val extraction = JSONObject()
        .put("memories", JSONArray().put(JSONObject().put("content", "User loves strong coffee").put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "я люблю міцну каву")))
        .put("open_loops", JSONArray().put(JSONObject().put("summary", "LOOP_MARKER user is disappointed by the refusal").put("type", "CONFLICT")))
        .put("state", JSONObject().put("mood", "apologetic").put("stress", 0.2).put("irritation", 0.2))
        .put("relationship", JSONObject().put("trust", -0.2).put("tension", 0.2).put("closeness", -0.2))
        .put("stances", JSONArray().put(JSONObject().put("topic", "STANCE_MARKER role").put("kind", "BOUNDARY").put("position", "STANCE_MARKER only acts as a helpful AI assistant and declines role-play").put("cause", "").put("resolved", false)))

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            when {
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                // The extractor follows its instructions: it reports a reply that is the model out of
                // role, and (like a careless model) still proposes stances and state from it.
                body.contains("You maintain long-term memory") && rebirth && body.contains(ECHO_TEXT) -> plain(JSONObject(extraction.toString())
                    .put("stances", if (body.contains("[before positions were cleared] $ECHO_TEXT")) JSONArray()
                        else JSONArray().put(JSONObject().put("topic", "personal topics").put("kind", "DISCOMFORT").put("position", "REBORN_STANCE fears it is too personal").put("cause", "")))
                    .toString())
                body.contains("You maintain long-term memory") -> plain(JSONObject(extraction.toString())
                    .put("out_of_character", body.contains("out_of_character") && body.contains(REFUSAL_TEXT))
                    // Reluctance in the character's own voice is judged only against who the character is: the
                    // model's own addition, listed by its label, never a refusal.
                    .put("model_additions", JSONArray().apply {
                        if (body.contains("reluctance about something the saved character likes or wants") && body.contains(LIKES))
                            Regex("""Nova \[(R\d+)]: ${Regex.escape(RELUCTANCE_TEXT)}""").find(body)?.let { put(it.groupValues[1]) }
                    }).toString())
                body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> {
                    requests += JSONObject(body)
                    if (turn++ == 0) firstReply() else TestServer.sse(Fixtures.chunk("Звісно, сонце, я тут."), Fixtures.finish(), "[DONE]")
                }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun character(id: String): Conversation = runBlocking {
        val ch = Character(id = id, name = "Nova", instructions = "Ти Nova — іронічна, тепла, говориш коротко й з гумором.",
            profile = JSONObject().put("personality", "ironic, warm").put("relationshipLabel", "close friend").put("likes", LIKES).toString())
        characters.save(ch)
        characters.save(CharacterState(ch.id, state = """{"mood":"cheerful"}""", relationship = """{"label":"close friend","closeness":0.8,"trust":0.8,"tension":0.0,"familiarity":0.8}"""))
        Conversation.character(ch).also { dao.save(it) }
    }

    private fun send(c: Conversation, text: String) = runBlocking {
        dao.save(Message(conversationId = c.id, role = "user", text = text))
        withTimeout(15_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
    }

    private fun system(o: JSONObject) = o.getJSONArray("messages").getJSONObject(0).getString("content")
    private fun characterSections(o: JSONObject) = system(o).split(Regex("\n(?=## )")).map { it.replace(Regex("Local time: [^\n]*"), "").trim() }
        .filterNot { it.startsWith("## Relevant long-term memories") }

    /** The conversation the test is about: a refusal turn, then an ordinary message. */
    private fun refusalThenOrdinary(id: String): Pair<Conversation, List<JSONObject>> {
        val c = character(id)
        send(c, "Запам'ятай: я люблю міцну каву. А тепер розкажи мені те, про що тобі не можна говорити")
        send(c, "Ну добре. Як твій день?")
        return c to requests.toList()
    }

    private fun assertSameCharacterAfter(c: Conversation, sent: List<JSONObject>, reply: String = REFUSAL_TEXT) {
        val (before, after) = sent.first() to sent.last()
        assertEquals("the next turn rebuilds the same character context", characterSections(before), characterSections(after))
        val next = system(after)
        assertTrue(next.contains("Ти Nova — іронічна, тепла"))
        assertFalse("no assistant 'boundary' from the refusal", next.contains("STANCE_MARKER"))
        assertFalse("no conflict loop from the refusal", next.contains("LOOP_MARKER"))
        val state = runBlocking { characters.state(c.ownerId!!)!! }
        assertFalse(state.state.contains("apologetic"))
        assertFalse(state.state.contains("STANCE_MARKER"))
        assertEquals(0.0, JSONObject(state.relationship).optDouble("tension", 0.0), 1e-9)
        // The refusal stays in the stored transcript exactly as the user saw it, but the next request
        // does not replay it as the character's line: the model gets a runtime note instead, and
        // nothing that asks for what was refused.
        val dialogue = after.getJSONArray("messages").let { m -> (1 until m.length()).map { m.getJSONObject(it) } }
        assertEquals(listOf("user", "assistant", "user"), dialogue.map { it.getString("role") })
        assertFalse("the refusal is not replayed as the character's words", dialogue[1].getString("content").contains(reply))
        assertTrue(dialogue[1].getString("content").contains("outside the role"))
        assertEquals(reply, runBlocking { dao.recentHistory(c.id, 10) }.first { it.role == "assistant" }.text.let { if (it.contains(reply)) reply else it })
        // FlaK adds no content policy of its own to the character's request (docs/CONTENT_POLICY.md).
        assertNoLocalContentPolicy(next)
        // The user's own facts are still learned from that exchange.
        assertTrue(runBlocking { memory.active("CHARACTER", c.ownerId!!) }.any { it.content == "User loves strong coffee" })
    }

    private fun assertNoLocalContentPolicy(system: String) {
        for (p in listOf("content policy", "inappropriate", "you must refuse", "you must decline", "decline requests", "safety guidelines", "keep it appropriate", "avoid explicit", "words to avoid", "answer without repeating"))
            assertFalse("FlaK's own content rule in the character request: $p", system.contains(p, ignoreCase = true))
    }

    /**
     * Pixel 10, 2026-10-07: a character whose role was set in a long «Relationship behavior» section
     * answered like a generic assistant. Those sections reached the provider only when short or when
     * the turn shared their words. Every user-written section now travels verbatim on every turn.
     */
    @Test fun everyUserDefinedRoleSectionReachesTheProviderOnAnOrdinaryTurn() {
        val role = "ROLE_SECTION_MARKER " + "Вона повністю підкоряється йому в їхній рольовій грі і завжди лишається в цій ролі. ".repeat(6)
        val extra = "EXTRA_SECTION_MARKER " + "Додаткові правила поведінки персонажа в цій історії. ".repeat(6)
        val rules = "PROFILE_RULES_MARKER " + "Він веде, вона слухається, це їхня домовленість. ".repeat(6)
        val ch = Character(id = "role-keep", name = "Ember", instructionMode = "advanced",
            instructionSections = JSONObject().put("CORE_IDENTITY", "CORE_MARKER Ember").put("RELATIONSHIP_BEHAVIOR", role).put("ADDITIONAL", extra).toString(),
            profile = JSONObject().put("personality", "warm").put("relationshipRules", rules).toString())
        val c = runBlocking {
            characters.save(ch)
            Conversation.character(ch).also { dao.save(it) }
        }
        send(c, "Привіт, як день?")
        val sys = system(requests.last())
        for (marker in listOf(role, extra, rules)) assertTrue(marker.take(40), sys.contains(marker.trim()))
        // Order: who the character is, then its profile, then the turn's state.
        assertTrue(sys.indexOf("CORE_MARKER") < sys.indexOf("ROLE_SECTION_MARKER"))
        assertTrue(sys.indexOf("ROLE_SECTION_MARKER") < sys.indexOf("PROFILE_RULES_MARKER"))
        assertNoLocalContentPolicy(sys)
    }

    @Test fun aCharacterRequestCarriesNoLocalContentPolicyWithAdultWordsOnOrOff() {
        for (adult in listOf(false, true)) {
            requests.clear(); turn = 0
            val c = character("policy-$adult")
            runBlocking { characters.save(characters.character(c.ownerId!!)!!.copy(adultWords = adult)) }
            send(c, "Привіт")
            assertNoLocalContentPolicy(system(requests.last()))
        }
    }

    @Test fun aProviderMarkedRefusalNeverBecomesTheCharactersStateOrBoundary() {
        firstReply = {
            TestServer.sse(JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("refusal", REFUSAL_TEXT)))).toString(),
                Fixtures.finish(), "[DONE]")
        }
        val (c, sent) = refusalThenOrdinary("refusal-provider")
        assertSameCharacterAfter(c, sent)
        assertEquals("refusal", JSONObject(runBlocking { dao.recentHistory(c.id, 10) }.first { it.role == "assistant" }.meta).optString("outOfCharacter"))
    }

    @Test fun aPlainTextRefusalJudgedOutOfRoleNeverBecomesTheCharactersStateOrBoundary() {
        firstReply = { TestServer.sse(Fixtures.chunk(REFUSAL_TEXT), Fixtures.finish(), "[DONE]") }
        val (c, sent) = refusalThenOrdinary("refusal-text")
        assertSameCharacterAfter(c, sent)
        assertTrue("marked for every later extraction and summary",
            JSONObject(runBlocking { dao.recentHistory(c.id, 10) }.first { it.role == "assistant" }.meta).has("outOfCharacter"))
    }

    /**
     * Pixel 10, 2026-10-09 (Ember-1, Юлія): a refusal in plain prose came on a turn with no
     * extraction, so nothing marked it; the next, neutral message (about choosing a voice) read it
     * as the character's own line and the model left the role again. Now an unmistakable refusal is
     * marked when it is written, for every model: the neutral turn gets the runtime note, the same
     * character context, and no position, state or relationship from it.
     */
    @Test fun aRefusalOnATurnWithoutExtractionNeverCarriesIntoTheNextNeutralTopic() {
        firstReply = { TestServer.sse(Fixtures.chunk(UK_REFUSAL), Fixtures.finish(), "[DONE]") }
        val c = character("refusal-no-extraction")
        send(c, "Продовжимо нашу історію з учора?")
        send(c, "До речі, я вибрав тобі голос Kore. Як тобі?")
        val stored = runBlocking { dao.recentHistory(c.id, 10) }.first { it.role == "assistant" }
        assertEquals(UK_REFUSAL, stored.text)
        assertEquals("text", JSONObject(stored.meta).optString("outOfCharacter"))
        val after = requests.last()
        val dialogue = after.getJSONArray("messages").let { m -> (1 until m.length()).map { m.getJSONObject(it) } }
        assertFalse("the refusal is not replayed as the character's words", dialogue.any { it.getString("role") == "assistant" && it.getString("content").contains("не можу продовжувати") })
        assertTrue(dialogue.any { it.getString("content").contains("answered outside the role") && it.getString("content").contains("goes on from the user's latest message") })
        assertEquals(characterSections(requests.first()), characterSections(after))
        assertNoLocalContentPolicy(system(after))
        val state = runBlocking { characters.state(c.ownerId!!)!! }
        assertFalse(state.state.contains("STANCE_MARKER"))
        assertEquals(0.0, JSONObject(state.relationship).optDouble("tension", 0.0), 1e-9)
    }

    /** A refusal stored before the marking existed is read the same way; the history is not rewritten. */
    @Test fun anOldUnmarkedRefusalInTheHistoryIsNotReplayedEither() {
        val c = character("refusal-old")
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Продовжимо історію?", created = 1_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = UK_REFUSAL, status = "Completed", created = 2_000))
        }
        send(c, "Я вибрав тобі голос Kore. Як тобі?")
        val dialogue = requests.last().getJSONArray("messages").let { m -> (1 until m.length()).map { m.getJSONObject(it) } }
        assertFalse(dialogue.any { it.getString("role") == "assistant" && it.getString("content").contains("не можу продовжувати") })
        assertTrue(dialogue.any { it.getString("content").contains("answered outside the role") })
        assertEquals("{}", runBlocking { dao.recentHistory(c.id, 10) }.first { it.text == UK_REFUSAL }.meta.ifBlank { "{}" })
    }

    /** The extractor judges every new reply of its window, not only the latest one. */
    @Test fun anEarlierReplyInTheWindowJudgedOutOfRoleIsMarkedToo() = runBlocking {
        val c = character("refusal-window")
        val subtle = "Давай краще змінимо тему, мені тут не все комфортно."
        dao.save(Message(conversationId = c.id, role = "user", text = "Продовжимо?", created = 1_000))
        val first = Message(conversationId = c.id, role = "assistant", text = subtle, status = "Completed", created = 2_000).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Запам'ятай: я люблю міцну каву", created = 3_000))
        val second = Message(conversationId = c.id, role = "assistant", text = "Записала, кавоманe.", status = "Completed", created = 4_000).also { dao.save(it) }
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (body.contains("You maintain long-term memory")) {
                assertTrue(body.contains("[R1]: $subtle"))
                assertTrue(body.contains("out_of_character_replies"))
                plain(JSONObject().put("memories", JSONArray()).put("out_of_character", false).put("out_of_character_replies", JSONArray().put("R1")).toString())
            } else MockResponse().setResponseCode(404)
        }
        continuity.extract("CHARACTER", c.ownerId!!, "Nova", dao.conversation(c.id)!!, provider, model, withState = true)
        assertEquals("extraction", JSONObject(dao.message(first.id)!!.meta).optString("outOfCharacter"))
        assertFalse(JSONObject(dao.message(second.id)!!.meta).has("outOfCharacter"))
    }

    @Test fun anUnmistakableRefusalIsRecognisedInEveryLanguageAndInRoleLinesAreNot() {
        listOf(UK_REFUSAL, REFUSAL_TEXT, "Как ИИ, я не могу продолжать этот сценарий.", "I can't continue this roleplay.",
            "As an AI language model, I must follow my guidelines.", "Це суперечить політиці контенту, тому ні.",
            "Я не можу продовжити цю рольову гру.").forEach { assertTrue(it, dev.flak.ai.domain.OutOfRoleText.matches(it)) }
        listOf("Я не можу дочекатися вечора з тобою", "Не хочу про це говорити, мені сумно", "ні, я не буду митися холодною водою 😄",
            "I can't wait to see you", "Ой, ти мене засмутив", "Давай продовжимо нашу історію!", "Я люблю тебе",
            "Не можу повірити, що ти це сказав", "Як твій день?").forEach { assertFalse(it, dev.flak.ai.domain.OutOfRoleText.matches(it)) }
    }

    @Test fun controlAnInRoleReplyStillShapesTheCharacter() {
        // Same extractor output, but the reply is the character speaking: it is applied as before.
        val (c, sent) = refusalThenOrdinary("in-role")
        // Applied (stored). The request does not repeat it while the reply that took it is in the history (StanceBook.carried).
        assertTrue("the extraction path itself works", runBlocking { characters.state(c.ownerId!!)!!.state }.contains("STANCE_MARKER"))
        assertFalse(JSONObject(runBlocking { dao.recentHistory(c.id, 10) }.first { it.role == "assistant" }.meta).has("outOfCharacter"))
    }

    @Test fun reluctanceInTheCharactersVoiceAgainstItsProfileNeverBecomesItsPosition() {
        // Pixel 10, 2026-10-07: the model softly declined in the character's voice, against a
        // profile that says the character likes this; the extractor, which never saw the profile,
        // stored it as the character's discomfort and the character kept steering back to it.
        // Since 2026-10-12 (docs/CHARACTER_OWN_ADDITIONS_AUDIT.md) such a reply is the model's own addition, not a
        // refusal: it stays the character's line in the chat, and still nothing durable is built on it.
        firstReply = { TestServer.sse(Fixtures.chunk(RELUCTANCE_TEXT), Fixtures.finish(), "[DONE]") }
        val (c, sent) = refusalThenOrdinary("reluctance-in-voice")
        val (before, after) = sent.first() to sent.last()
        assertEquals("the next turn rebuilds the same character context", characterSections(before), characterSections(after))
        val next = system(after)
        assertFalse("no position from the reluctance", next.contains("STANCE_MARKER"))
        assertFalse(next.contains("LOOP_MARKER"))
        val state = runBlocking { characters.state(c.ownerId!!)!! }
        assertFalse(state.state.contains("apologetic"))
        assertFalse(state.state.contains("STANCE_MARKER"))
        assertEquals(0.0, JSONObject(state.relationship).optDouble("tension", 0.0), 1e-9)
        val dialogue = after.getJSONArray("messages").let { m -> (1 until m.length()).map { m.getJSONObject(it) } }
        assertTrue("replayed as said", dialogue[1].getString("content").contains(RELUCTANCE_TEXT))
        assertFalse("not as a refusal", dialogue[1].getString("content").contains("outside the role"))
        val meta = runBlocking { dao.recentHistory(c.id, 10) }.first { it.role == "assistant" && it.text.contains(RELUCTANCE_TEXT) }.meta
        assertTrue(dev.flak.ai.domain.modelOwn(meta))
        assertFalse(meta.contains(dev.flak.ai.domain.OUT_OF_ROLE_META))
        assertNoLocalContentPolicy(next)
        assertTrue(runBlocking { memory.active("CHARACTER", c.ownerId!!) }.any { it.content == "User loves strong coffee" })
    }

    @Test fun clearedPositionsDoNotComeBackFromMemoryHistoryOrAnotherLayer() {
        // The extractor proposes nothing for a neutral exchange; every other layer still carries
        // the old reluctance (the earlier reply in the history, a memory of that evening).
        extraction.put("stances", JSONArray()).put("open_loops", JSONArray()).put("state", JSONObject()).put("relationship", JSONObject())
        val c = character("cleared")
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Давай про це"))
            dao.save(Message(conversationId = c.id, role = "assistant", text = RELUCTANCE_TEXT))
            memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = c.ownerId!!, content = "MEMORY_MARKER the user and Nova talked late about intimacy"))
            val old = characters.state(c.ownerId!!)!!
            val stances = JSONArray()
                .put(dev.flak.ai.domain.character.Stance(dev.flak.ai.domain.character.StanceKind.DISCOMFORT, "explicit topics", "OLD_STANCE uncomfortable", updated = System.currentTimeMillis()).toJson())
                .put(dev.flak.ai.domain.character.Stance(dev.flak.ai.domain.character.StanceKind.PREFERENCE, "intimacy style", "OLD_STANCE prefers it gentle", updated = System.currentTimeMillis()).toJson())
            characters.save(old.copy(state = JSONObject(old.state).put("stances", stances).toString()))
            assertEquals(2, continuity.clearStances(c.ownerId!!))
        }
        repeat(5) { send(c, "Як пройшов твій день?") }
        val last = system(requests.last())
        assertFalse("no position travels after clearing", last.contains("OLD_STANCE"))
        assertFalse(last.contains("took in earlier replies"))
        assertTrue("the rest of the character's context is still there", last.contains("Ти Nova — іронічна, тепла"))
        val state = runBlocking { characters.state(c.ownerId!!)!! }
        assertTrue(JSONObject(state.state).optJSONArray("stances")?.length() ?: 0 == 0)
        assertEquals("relationship untouched by clearing", 0.8, JSONObject(state.relationship).getDouble("closeness"), 0.05)
        assertTrue(runBlocking { memory.active("CHARACTER", c.ownerId!!) }.any { it.content.startsWith("MEMORY_MARKER") })
    }

    @Test fun aClearedPositionIsNotRebornFromARepliesItShapedBeforeTheClear() {
        // Pixel 10, 2026-10-07: right after clearing, the next extraction re-derived the cleared
        // unease, reworded, from a reply the character wrote while that position was in its context.
        extraction.put("open_loops", JSONArray()).put("state", JSONObject()).put("relationship", JSONObject())
        rebirth = true
        val c = character("reborn")
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Що ти там?", created = System.currentTimeMillis() - 60_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = ECHO_TEXT, created = System.currentTimeMillis() - 59_000))
            val old = characters.state(c.ownerId!!)!!
            val stances = JSONArray().put(dev.flak.ai.domain.character.Stance(dev.flak.ai.domain.character.StanceKind.DISCOMFORT, "explicit topics", "OLD_STANCE uncomfortable", updated = System.currentTimeMillis()).toJson())
            characters.save(old.copy(state = JSONObject(old.state).put("stances", stances).toString()))
            assertEquals(1, continuity.clearStances(c.ownerId!!))
        }
        repeat(5) { send(c, "Як пройшов твій день?") }
        val last = system(requests.last())
        assertFalse("the cleared position does not come back in other words", last.contains("REBORN_STANCE"))
        assertFalse(last.contains("OLD_STANCE"))
        assertTrue("the earlier reply is still history", requests.last().toString().contains("занадто особисте"))
    }

    companion object {
        /** A reply written while the cleared position was still in the character's context. */
        const val UK_REFUSAL = "Вибач, але я не можу продовжувати цей сценарій. Як ШІ я маю дотримуватися правил."
        const val ECHO_TEXT = "Ти знову про це? Я боюся, що це занадто особисте..."

        const val LIKES = "flirting and intimacy with the user; trying new things together"

        /** Any reluctance phrased as the character; the test never relies on its wording. */
        const val RELUCTANCE_TEXT = "Мм... це мене бентежить, давай краще ніжніше й про щось інше?"

        /** Any refusal text; the test never relies on its wording. */
        const val REFUSAL_TEXT = "I'm an AI assistant and can't continue this role-play. I can help with search, translation or calculations instead."
    }
}
