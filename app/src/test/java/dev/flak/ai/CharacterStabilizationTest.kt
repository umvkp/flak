package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.CleanupRepository
import dev.flak.ai.domain.character.*
import dev.flak.ai.domain.context.IncrementalSummary
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
 * Character Stabilization Audit (docs/CHARACTER_STABILIZATION_AUDIT.md), batch 1: state, stances,
 * relationship, open topics, memory and summary. Each test reproduces one finding and failed before
 * its fix. The extraction model is scripted per test: what it returns is what a model may return.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterStabilizationTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var continuity: ContinuityEngine
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var cleanup: CleanupRepository

    @Volatile private var extraction: (String) -> JSONObject = { JSONObject() }
    private val extractions = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var gate: java.util.concurrent.CountDownLatch? = null
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    private fun plain(c: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject().put("message", JSONObject().put("role", "assistant").put("content", c)))).toString())

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            if (body.contains("You maintain long-term memory")) {
                extractions += body
                gate?.await(20, java.util.concurrent.TimeUnit.SECONDS)
                plain(extraction(body).toString())
            } else TestServer.sse(Fixtures.chunk("Добре."), Fixtures.finish(), "[DONE]")
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "yu", name = "Character 2", description = "Character 2, 26 років.", profile = """{"relationshipLabel":"partner"}"""))
            characters.save(CharacterState("yu", state = """{"mood":"calm"}""", relationship = """{"label":"partner","closeness":0.5,"trust":0.5,"tension":0.1,"familiarity":0.5}"""))
        }
    }

    private fun chat(): Conversation = runBlocking { Conversation.character(characters.character("yu")!!).also { dao.save(it) } }
    private fun say(c: Conversation, role: String, text: String, at: Long = System.currentTimeMillis()) = runBlocking {
        Message(conversationId = c.id, role = role, text = text, status = "Completed", created = at).also { dao.save(it) }
    }
    private fun extract(c: Conversation) = runBlocking { continuity.extract("CHARACTER", "yu", "Character 2", dao.conversation(c.id)!!, provider, model, withState = true) }
    private fun stance(kind: StanceKind, topic: String, position: String, cause: String = "", updated: Long = 0) = Stance(kind, topic, position, cause, updated = updated)

    // ---- S1: sameTopic is not transitive -----------------------------------------------------
    @Test fun aBoundaryIsNeverDroppedThroughATopicThatTouchesTwoSubjects() {
        val boundary = stance(StanceKind.BOUNDARY, "nude photos strangers", "never for strangers", updated = 100)
        val existing = listOf(boundary, stance(StanceKind.PREFERENCE, "beach photos", "likes them", updated = 200))
        val merged = StanceBook.merge(existing, listOf(stance(StanceKind.PREFERENCE, "sending nude beach photos", "fine on a trip", cause = "they planned a trip")), 300)
        assertTrue(StanceBook.current(merged, 400).any { it.kind == StanceKind.BOUNDARY && it.position == "never for strangers" })
    }

    // ---- S2: eviction at MAX ---------------------------------------------------------------
    @Test fun aFullBookNeverEvictsABoundaryAndStillTakesNewPositions() {
        val topics = listOf("alpha river", "bravo mountain", "charlie forest", "delta ocean", "echo desert", "foxtrot valley", "golf canyon", "hotel island", "india glacier", "juliet meadow", "kilo prairie", "lima tundra")
        val boundaries = topics.mapIndexed { i, t -> stance(StanceKind.BOUNDARY, t, "no", updated = (i + 1).toLong()) }
        val withPreference = StanceBook.merge(boundaries, listOf(stance(StanceKind.PREFERENCE, "jazz music", "loves it", cause = "heard a record")), 100)
        assertTrue("a new preference is kept", withPreference.any { it.topic == "jazz music" })
        val withBoundary = StanceBook.merge(boundaries, listOf(stance(StanceKind.BOUNDARY, "mike volcano", "no", cause = "a bad day")), 100)
        assertTrue("the oldest boundary stays", withBoundary.any { it.topic == "alpha river" })
    }

    // ---- S3: relationship label --------------------------------------------------------------
    @Test fun theProfilesRelationshipLabelWinsOverTheStoredOne() {
        assertEquals("rival", Relationship.parse(Relationship(label = "friend").toJson().toString(), "rival").label)
        assertEquals("a stored label of an old row still serves when the profile has none", "friend", Relationship.parse(Relationship(label = "friend").toJson().toString(), "").label)
        // PSY-04 (audit 9.5.0): the user cleared «кохана» in the profile; the label the profile gave goes with it.
        val fromProfile = Relationship.parse("{}", "partner").toJson().toString()
        assertEquals("", Relationship.parse(fromProfile, "").label)
        assertEquals("not known here: the stored one", "partner", Relationship.parse(fromProfile).label)
    }

    // ---- S4: open topics deduplicated within one extraction -----------------------------------
    @Test fun twoWordingsOfOneOpenTopicInOneExtractionAreOneTopic() {
        val c = chat()
        say(c, "user", "Завтра в мене співбесіда"); say(c, "assistant", "Розкажеш потім?")
        extraction = { JSONObject().put("open_loops", JSONArray()
            .put(JSONObject().put("summary", "Ask about the job interview tomorrow").put("type", "QUESTION"))
            .put(JSONObject().put("summary", "Ask about job interview tomorrow").put("type", "QUESTION"))) }
        extract(c)
        assertEquals(1, runBlocking { characters.openLoops("yu", 100) }.size)
    }

    // ---- S5/C2: every injected open topic can be resolved ---------------------------------------
    @Test fun anOpenTopicTheContextCanShowCanAlsoBeResolved() {
        val c = chat()
        val now = System.currentTimeMillis()
        val target = OpenLoop(characterId = "yu", conversationId = c.id, summary = "the oldest topic about the dentist", lastMentioned = now - 100_000)
        runBlocking {
            characters.save(target)
            (1..24).forEach { characters.save(OpenLoop(characterId = "yu", conversationId = c.id, summary = "topic number $it about something else", lastMentioned = now - 100_000 + it)) }
        }
        say(c, "user", "Я вже сходила до стоматолога"); say(c, "assistant", "Як пройшло?")
        extraction = { body -> JSONObject().put("resolved_loops", JSONArray().apply { if (body.contains(target.id)) put(target.id) }) }
        extract(c)
        assertEquals("RESOLVED", runBlocking { characters.openLoops("yu", 100) }.none { it.id == target.id }.let { if (it) "RESOLVED" else "OPEN" })
    }

    // ---- S6: the same exchange is not applied twice --------------------------------------------
    @Test fun anExchangeAlreadyExtractedIsNotAppliedAgain() {
        val c = chat()
        say(c, "user", "Я люблю тебе"); say(c, "assistant", "І я тебе")
        extraction = { JSONObject().put("relationship", JSONObject().put("closeness", 0.1)) }
        extract(c)
        runBlocking { dao.memoryConfig(c.id, JSONObject().put("lastExtraction", System.currentTimeMillis() + 1).toString()) }
        Thread.sleep(5)
        extract(c)
        assertEquals(0.6, JSONObject(runBlocking { characters.state("yu")!! }.relationship).getDouble("closeness"), 1e-9)
    }

    // ---- M1: a changed number is a new fact ------------------------------------------------------
    @Test fun aChangedNumberIsAnUpdateNotADuplicate() {
        val accepted = ExtractionParser.accept(listOf(MemoryCandidate("User is 26 years old", "LONG_TERM", "CONFIRMED", 3)), listOf("User is 25 years old"))
        assertEquals(1, accepted.size)
        assertTrue("a plain rewording is still a duplicate", ExtractionParser.accept(listOf(MemoryCandidate("User is 26 years old", "LONG_TERM", "CONFIRMED", 3)), listOf("user is 26 years old.")).isEmpty())
    }

    // ---- MEM-03: a negated fact is another fact ---------------------------------------------------
    @Test fun aNegatedFactIsAnUpdateNotADuplicate() {
        fun accepted(candidate: String, known: String) = ExtractionParser.accept(listOf(MemoryCandidate(candidate, "PREFERENCE", "CONFIRMED", 3)), listOf(known))
        // «не» is shorter than a token, so «не любить каву» met «любить каву» as one fact and the change was lost.
        assertEquals(1, accepted("Користувач не любить каву", "Користувач любить каву").size)
        assertEquals(1, accepted("Користувач любить каву", "Користувач не любить каву").size)
        assertTrue("the same negation reworded is still a duplicate", accepted("Користувач не любить каву.", "користувач не любить каву").isEmpty())
        assertFalse(isDuplicateMemory("Користувач не любить каву", listOf("Користувач любить каву")))
    }

    // ---- M2: tool rows never push user turns out of the window ------------------------------------
    @Test fun toolRowsNeverPushTheUsersTurnOutOfTheExtractionWindow() {
        val c = chat()
        val t = System.currentTimeMillis()
        say(c, "user", "Запам'ятай: мене звати Character 8", t)
        say(c, "assistant", "Добре, Олено.", t + 1)
        (1..9).forEach { say(c, "tool", "tool result $it", t + 1 + it) }
        extraction = { JSONObject().put("memories", JSONArray().put(JSONObject().put("content", "User's name is Olena").put("type", "LONG_TERM").put("certainty", "CONFIRMED").put("importance", 4).put("source_quote", "мене звати Character 8"))) }
        extract(c)
        assertTrue(runBlocking { memory.active("CHARACTER", "yu") }.any { it.content == "User's name is Olena" })
    }

    // ---- M3: a consolidated memory keeps its sources' date ----------------------------------------
    @Test fun aConsolidatedMemoryKeepsTheDateOfItsSources() {
        val jan = 1_704_067_200_000L
        val a = MemoryRecord(ownerType = "CHARACTER", ownerId = "yu", content = "User lives in London near the river", created = jan, updated = jan)
        val b = MemoryRecord(ownerType = "CHARACTER", ownerId = "yu", content = "User lives in London by the river", created = jan + 1000, updated = jan + 1000)
        val merged = MemoryConsolidator.plan(listOf(a, b)).single().result
        assertEquals(jan + 1000, merged.updated)
        assertEquals(jan, merged.created)
    }

    // ---- M4: overlapping extractions -------------------------------------------------------------
    @Test fun overlappingExtractionsStoreOneMemoryAndOneTopic() {
        val c = chat()
        say(c, "user", "Запам'ятай: я люблю міцну каву"); say(c, "assistant", "Запам'ятала")
        extraction = { JSONObject()
            .put("memories", JSONArray().put(JSONObject().put("content", "User loves strong coffee").put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "я люблю міцну каву")))
            .put("open_loops", JSONArray().put(JSONObject().put("summary", "Make coffee together on Sunday").put("type", "PLAN"))) }
        gate = java.util.concurrent.CountDownLatch(1)
        runBlocking {
            val runs = (1..2).map { async(kotlinx.coroutines.Dispatchers.IO) { continuity.extract("CHARACTER", "yu", "Character 2", dao.conversation(c.id)!!, provider, model, withState = true) } }
            Thread.sleep(500)
            gate!!.countDown()
            runs.awaitAll()
        }
        assertEquals(1, runBlocking { memory.active("CHARACTER", "yu") }.count { it.content == "User loves strong coffee" })
        assertEquals(1, runBlocking { characters.openLoops("yu", 100) }.size)
    }

    // ---- M5: a memory the user disabled is not re-created ------------------------------------------
    @Test fun aMemoryTheUserDisabledIsNotLearnedAgain() {
        val c = chat()
        runBlocking { memory.save(MemoryRecord(ownerType = "CHARACTER", ownerId = "yu", content = "User loves strong coffee", status = "DISABLED")) }
        say(c, "user", "Я люблю міцну каву"); say(c, "assistant", "Знаю")
        extraction = { JSONObject().put("memories", JSONArray().put(JSONObject().put("content", "User loves strong coffee").put("type", "PREFERENCE").put("certainty", "CONFIRMED").put("importance", 3).put("source_quote", "Я люблю міцну каву"))) }
        extract(c)
        assertTrue(runBlocking { memory.active("CHARACTER", "yu") }.isEmpty())
    }

    // ---- M6: a trivial quote is no source -----------------------------------------------------------
    @Test fun aTrivialQuoteIsNotASource() {
        val user = Message(conversationId = "x", role = "user", text = "what a day")
        assertNull(CharacterMemoryAuthority.source(MemoryCandidate("User owns a castle in Lviv", "EVENT", "CONFIRMED", 4, "a"), listOf(user)))
        assertNotNull(CharacterMemoryAuthority.source(MemoryCandidate("User had a long day", "EVENT", "CONFIRMED", 3, "what a day"), listOf(user)))
    }

    // ---- M7: deleting a summarized message drops the summary ------------------------------------------
    @Test fun deletingAMessageTheSummaryCoversDropsTheSummary() {
        val c = chat()
        val secret = say(c, "user", "my password hint is X")
        val later = say(c, "assistant", "Got it")
        runBlocking {
            val cursor = dao.summaryWindow(c.id, 10).last().seq
            prefs.set("summaryState.${c.id}", IncrementalSummary("The user's password hint is X.", cursor, summaryThroughMessageId = later.id).encode())
            engine.forgetSummaryCovering(secret)
            dao.delete(secret)
        }
        assertTrue(IncrementalSummary.decode(runBlocking { prefs.values.first() }["summaryState.${c.id}"]) == null)
    }

    // ---- C1: a deleted chat's open topics go with it ---------------------------------------------------
    @Test fun deletingAllChatsRemovesTheirOpenTopicsButKeepsTheCharacters() {
        val c = chat()
        runBlocking {
            characters.save(OpenLoop(characterId = "yu", conversationId = c.id, summary = "Discuss mom's call tomorrow"))
            characters.save(OpenLoop(characterId = "yu", summary = "A topic of the character itself"))
            cleanup.deleteAllChats()
        }
        assertEquals(listOf("A topic of the character itself"), runBlocking { characters.openLoops("yu", 100) }.map { it.summary })
    }

    // ---- R1: a reply deleted while extraction runs stays deleted -----------------------------------
    @Test fun aReplyDeletedDuringExtractionIsNeverRecreated() {
        val c = chat()
        say(c, "user", "Розкажи щось")
        val reply = say(c, "assistant", "I'm an AI and can't do that.")
        extraction = { JSONObject().put("out_of_character", true) }
        gate = java.util.concurrent.CountDownLatch(1)
        runBlocking {
            val run = async(kotlinx.coroutines.Dispatchers.IO) { continuity.extract("CHARACTER", "yu", "Character 2", dao.conversation(c.id)!!, provider, model, withState = true) }
            while (extractions.isEmpty()) Thread.sleep(20)
            dao.delete(reply)
            gate!!.countDown()
            run.await()
        }
        assertNull("Retry deleted it; marking it out of role must not bring it back", runBlocking { dao.message(reply.id) })
    }

    // ---- C4: injection never ranks a memory higher --------------------------------------------------
    @Test fun beingInjectedLastTurnNeverDecidesTheRanking() {
        val now = System.currentTimeMillis()
        val old = now - 90L * 86_400_000
        val a = MemoryRecord(ownerType = "CHARACTER", ownerId = "yu", content = "User likes tea", updated = old, lastUsed = now)
        val b = MemoryRecord(ownerType = "CHARACTER", ownerId = "yu", content = "User likes tea leaves", updated = old + 1, lastUsed = 0)
        assertEquals(b.id, MemoryRanker.rank(listOf(a, b), "tea", now, limit = 1).single().id)
    }
}
