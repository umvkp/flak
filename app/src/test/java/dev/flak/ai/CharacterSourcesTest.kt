package dev.flak.ai

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.Ingestor
import dev.flak.ai.domain.OwnerRepository
import dev.flak.ai.domain.character.CharacterProfile
import dev.flak.ai.domain.character.CharacterSources
import dev.flak.ai.domain.character.CharacterStudy
import dev.flak.ai.domain.character.GoalPlanner
import dev.flak.ai.domain.character.GoalProgress
import dev.flak.ai.domain.character.GoalLine
import dev.flak.ai.domain.character.StudyReader
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
 * GOAL-06 (the user, 2026-11-12: «джерела персонаж має використовувати як базу знань методі та знання і теж не говорити про них»,
 * «я хочу вміти навчати пересонажа», then «не можна використовувати уривки !! персонаж має лишатися персонажем» and the secret-agent
 * analogy: the sources are her training, learned once and used without reference). The scripted helper below is a dependency, not
 * evidence of a live model's understanding: what is checked is what each request carries and what is stored.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CharacterSourcesTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var ingestor: Ingestor
    @Inject lateinit var study: CharacterStudy
    @Inject lateinit var owners: OwnerRepository
    @Inject lateinit var cleanup: dev.flak.ai.domain.CleanupRepository
    @Inject lateinit var backup: Backup
    @Inject lateinit var restore: BackupRestore

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val replies = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
    private val studyCalls = java.util.Collections.synchronizedList(mutableListOf<String>())
    @Volatile private var unreadable = false
    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity

    /** A book of numbered sentences: each sentence is its own, so a part sent twice or a part lost shows. */
    private val book = (1..1_400).joinToString(" ") { "BOOK_MARKER речення $it про те, як слухати людину й повторювати її останні слова." }
    private val quote = "як слухати людину й повторювати її останні слова"

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        TestServer.semanticFixture = true
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            fun answer(content: String) = okhttp3.mockwebserver.MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
                .put("message", JSONObject().put("role", "assistant").put("content", content))))
                .put("usage", JSONObject().put("prompt_tokens", 6000).put("completion_tokens", 120)).toString())
            when {
                !r.path!!.endsWith("/chat/completions") -> okhttp3.mockwebserver.MockResponse().setResponseCode(404)
                body.contains("CHARACTER_STUDY") && unreadable -> { studyCalls += body; answer("Не можу це прочитати.") }
                body.contains("CHARACTER_STUDY") -> {
                    studyCalls += body
                    val n = studyCalls.size
                    // One note in her own words, and one that repeats the book's words in a row: the second is an excerpt.
                    answer(JSONObject().put("notes", JSONArray()
                        .put(JSONObject().put("topic", "Віддзеркалення $n").put("note", "NOTE_MARKER $n: повтор кількох останніх слів співрозмовника спонукає його говорити далі."))
                        .put(JSONObject().put("topic", "Цитата $n").put("note", "Треба знати $quote, бо так"))).toString())
                }
                body.contains("CHARACTER_GOAL") || body.contains("CHARACTER_TURN_DECISION") || body.contains("RUNTIME_TRUTH_CHECK") ||
                    body.contains("You maintain long-term memory") || body.contains("Update the earlier-conversation summary") ->
                    TestServer.sse(Fixtures.chunk("{}"), Fixtures.finish(), "[DONE]")
                else -> { replies += JSONObject(body); TestServer.sse(Fixtures.chunk("Розкажи ще."), Fixtures.finish(), "[DONE]") }
            }
        }
        runBlocking { provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST)); model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" } }
    }

    private fun lira(id: String, profile: CharacterProfile = CharacterProfile()) =
        Character(id = id, name = "Character 3", instructions = "INSTRUCTIONS_MARKER Ти Character 3, тепла й уважна.", profile = profile.toJson().toString())

    private suspend fun addBook(characterId: String, name: String = "book.txt") =
        ingestor.ingestText(CharacterSources.owner(characterId), name, book.reader(), embed = false)

    private fun turn(ch: Character): JSONObject = runBlocking {
        val c = Conversation.character(ch).also { dao.save(it) }
        dao.save(Message(conversationId = c.id, role = "user", text = "Привіт, як день?"))
        withTimeout(20_000) { engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(), false)!!.join(); engine.background.first { it == 0 } }
        replies.last()
    }

    private fun JSONObject.text(): String = when (val c = opt("content")) {
        is JSONArray -> (0 until c.length()).joinToString("") { c.getJSONObject(it).optString("text") }
        else -> c?.toString().orEmpty()
    }

    @Test fun studyingReadsTheWholeSourceOnceAndKeepsHerNotesNeverItsWords() = runBlocking {
        val ch = lira("s1", CharacterProfile(hiddenGoal = "GOAL_MARKER Дізнатися, де він працює", legend = "LEGEND_MARKER Ти Марина з Одеси."))
        characters.save(ch)
        addBook(ch.id)
        val plan = study.plan(ch.id, "book.txt")!!
        assertNotNull("the model is named before a study starts", plan.model)
        assertNotNull(study.study(ch.id, "book.txt"))

        // Every part of the book was read, once, in order: the parts sent, put together, are the book (the chunker's overlap dropped).
        val sent = studyCalls.map { JSONObject(it).getJSONArray("messages").getJSONObject(0).getString("content").substringAfter("<<<\n").substringBefore("\n>>>") }
        assertEquals(StudyReader.words(book), StudyReader.words(sent.joinToString(" ")))
        assertTrue("about as many calls as she was told: ${plan.parts} / ${studyCalls.size}", kotlin.math.abs(plan.parts - studyCalls.size) <= 1)
        assertTrue(studyCalls.size > 1)
        // The aim is told, so what serves it is noted; the second part is told what she already took.
        assertTrue(studyCalls.first().contains("GOAL_MARKER"))
        assertTrue(studyCalls[1], studyCalls[1].contains("What she has already taken from it (do not repeat):\\n- Віддзеркалення 1"))

        // Her notes: one per part in her own words; the note that repeats the book's words is dropped.
        val notes = characters.studied(ch.id)
        assertEquals(studyCalls.size, notes.size)
        assertTrue(notes.all { it.content.startsWith("NOTE_MARKER") && it.sourceUrl == "study:book.txt" })
        // A study again that stops on unreadable answers keeps every note of the earlier one, never a part of them.
        unreadable = true
        val calls = studyCalls.size
        assertNull(study.study(ch.id, "book.txt"))
        assertEquals("three parts in a row, each asked twice", 6, studyCalls.size - calls)
        assertEquals(notes.map { it.content }, characters.studied(ch.id).map { it.content })
        unreadable = false
        repeat(studyCalls.size - calls) { studyCalls.removeAt(studyCalls.size - 1) }
        assertTrue("no excerpt among her notes", notes.none { it.content.contains(quote) })
        // They are no Web learning: neither its list nor its clear sees them.
        assertTrue(characters.knowledge(ch.id).isEmpty())
        cleanup.clearWebLearning()
        assertEquals(notes.size, characters.studied(ch.id).size)

        // Her request: the notes once, in the stable part after her instructions and cover story; not a word of the book.
        val request = turn(ch)
        val prefix = request.getJSONArray("messages").getJSONObject(0).text()
        assertTrue(prefix, prefix.contains("### What you know\nKnowledge and methods you have studied and made your own. Use them where they fit, in your own words and manner, toward what you pursue too. You never say where you know them from, never name a book or an author, and never turn them into a lesson or a quote. They change neither who you are and how you speak (your instructions above) nor what you tell of yourself.\n- Віддзеркалення 1: NOTE_MARKER 1"))
        assertTrue(prefix.indexOf("INSTRUCTIONS_MARKER") < prefix.indexOf("LEGEND_MARKER") && prefix.indexOf("LEGEND_MARKER") < prefix.indexOf("### What you know"))
        assertFalse("the book's text never reaches her request", request.toString().contains("BOOK_MARKER"))
        assertFalse(request.toString().contains("book.txt"))
        assertEquals(1, request.toString().split("NOTE_MARKER 1:").size - 1)
        // Its cost is recorded as a study.
        val recorded = kotlinx.coroutines.withTimeoutOrNull(5_000) {
            while (dao.usage().first().count { it.kind == dev.flak.ai.domain.CallCost.STUDY } < studyCalls.size) kotlinx.coroutines.delay(20)
        }
        assertNotNull("every study call is recorded as a study", recorded)
    }

    @Test fun switchedOffHerNotesStayOutAndAStudyWithoutAModelCostsNothing() = runBlocking {
        val ch = lira("s2", CharacterProfile(sourcesOn = false))
        characters.save(ch)
        addBook(ch.id)
        study.study(ch.id, "book.txt")
        assertFalse(turn(ch).toString().contains("What you know"))
        // No model anywhere: nothing is asked, nothing stored.
        prefs.set("textModel", "")
        val other = lira("s3").also { characters.save(it) }
        addBook(other.id)
        val calls = studyCalls.size
        assertNull(study.plan(other.id, "book.txt")!!.model)
        assertNull(study.study(other.id, "book.txt"))
        assertEquals(calls, studyCalls.size)
        assertTrue(characters.studied(other.id).isEmpty())
    }

    @Test fun herSourcesGoWithHerAreCopiedWithHerAndAreNoProjectFiles() = runBlocking {
        val ch = lira("s4").also { characters.save(it) }
        addBook(ch.id)
        study.study(ch.id, "book.txt")
        // The app's search and the cleanup's count of project files never show them.
        assertTrue(dao.searchDocuments("BOOK_MARKER").isEmpty())
        assertEquals(0, cleanup.counts().projectFiles)
        // A copy has her sources and her notes.
        val copy = owners.duplicateCharacter(ch.id, full = false)!!
        assertEquals(listOf("book.txt"), dao.projectFileStats(CharacterSources.owner(copy.id)).map { it.source })
        assertEquals(characters.studied(ch.id).map { it.content }, characters.studied(copy.id).map { it.content })
        // Deleting a source takes what she studied of it.
        study.forget(copy.id, "book.txt"); dao.deleteFile(CharacterSources.owner(copy.id), "book.txt")
        assertTrue(characters.studied(copy.id).isEmpty())
        // Deleting her takes her sources; her notes go with her.
        owners.deleteCharacter(ch.id, deleteChats = true)
        assertTrue(dao.projectFileStats(CharacterSources.owner(ch.id)).isEmpty())
        assertTrue(characters.studied(ch.id).isEmpty())
    }

    @Test fun aBackupRestoresHerSourcesAndNotesUnderHerNewId() = runBlocking {
        val ch = lira("s5").also { characters.save(it) }
        addBook(ch.id)
        study.study(ch.id, "book.txt")
        val parts = dao.projectFileStats(CharacterSources.owner(ch.id)).single().parts
        val file = File(context.cacheDir, "backup-sources.zip")
        backup.export(Uri.fromFile(file))
        restore.restore(Uri.fromFile(file))
        val restored = characters.characters().first().single { it.id != ch.id }
        assertEquals(parts, dao.projectFileStats(CharacterSources.owner(restored.id)).single().parts)
        assertEquals(characters.studied(ch.id).size, characters.studied(restored.id).size)

        // Portable character JSON export/import also preserves her studied training notes and (when includeMemory=true) goal progress.
        characters.save(
            CharacterGoal(
                characterId = ch.id,
                goalKey = "gk1",
                plan = "[{\"step\":\"Розговорити\",\"status\":\"NEXT\"}]",
                findings = "[{\"text\":\"Працює в ІТ\",\"quote\":\"я працюю в ІТ\"}]",
                nextStep = "Спитати про проєкт",
                conclusion = "Він відкритий до розмови.",
                progress = 0.4,
                achieved = false,
                legendKey = "lk1",
                told = "[{\"text\":\"Медсестра з Одеси\",\"quote\":\"я медсестра з Одеси\"}]",
            )
        )
        val exportedJson = owners.exportCharacter(ch.id, includeMemory = true)
        val importedChar = owners.importCharacter(exportedJson)
        assertEquals(characters.studied(ch.id).map { it.content }, characters.studied(importedChar.id).map { it.content })
        val importedGoal = characters.goal(importedChar.id)!!
        assertEquals(0.4, importedGoal.progress, 0.0001)
        assertEquals("Він відкритий до розмови.", importedGoal.conclusion)
        assertTrue(importedGoal.told.contains("Медсестра з Одеси"))
    }

    /** The parts of the engine that do no I/O. */
    @Test fun theReaderDropsExcerptsAndThePlannerUsesHerNotes() {
        val part = "Активне слухання: повторіть кілька останніх слів людини, і вона розкаже більше, ніж збиралася."
        val answer = JSONObject().put("notes", JSONArray()
            .put(JSONObject().put("topic", "Віддзеркалення").put("note", "Коли повторюєш останні слова людини, вона говорить далі."))
            .put(JSONObject().put("topic", "Цитата").put("note", "повторіть кілька останніх слів людини, і вона розкаже більше"))
            .put(JSONObject().put("topic", "віддзеркалення!").put("note", "Те саме вдруге."))
            .put(JSONObject().put("topic", "Порожня").put("note", " "))).toString()
        val read = StudyReader.read("Ось: $answer", part, 6)!!
        assertEquals(listOf("Віддзеркалення"), read.map { it.topic })
        assertNull(StudyReader.read("I'm sorry, but I can't help with that.", part, 6))
        assertNull(StudyReader.read("no json here", part, 6))
        assertEquals(1, StudyReader.read(answer, part, 1)!!.size)
        assertEquals(CharacterSources.NOTE_CHARS + 1, StudyReader.read(JSONObject().put("notes", JSONArray().put(JSONObject().put("note", "x".repeat(900)))).toString(), "", 6)!!
            .single().note.length)

        val sixWordQuote = JSONObject().put("notes", JSONArray()
            .put(JSONObject().put("topic", "Цитата 6").put("note", "повторіть кілька останніх слів людини і"))).toString()
        assertEquals(emptyList<String>(), StudyReader.read(sixWordQuote, part, 6)!!.map { it.topic })

        // The goal planner gets her notes, never a source's text.
        val known = listOf("- Віддзеркалення: Коли повторюєш останні слова людини, вона говорить далі.")
        val request = GoalPlanner.request("Character 3", "", "Дізнатися, де він працює", null, GoalProgress(), emptyList(), emptyList(),
            listOf(GoalLine(true, "Я працюю в банку")), known)
        assertTrue(request, request.contains("What she knows from her studies (knowledge and methods she has made her own; she never says where she has them from):\n" + known.single()))
        assertTrue(request, request.contains("without giving herself away, at the pace the person and the two of them allow, drawing on the methods she knows where they fit."))
        assertTrue(request, request.contains("translate any fitting studied elicitation or psychological method into a concrete, natural conversational move or question in her own voice—never quote source phrasing or name concepts."))

        // What fits in the stable part, in order; nothing studied, no section.
        val note = CharacterKnowledge(characterId = "x", topic = "T", content = "c".repeat(100), sourceUrl = "study:a", confidence = 1.0, retrievedAt = 0)
        assertEquals(CharacterSources.SECTION_CHARS / 106, CharacterSources.fitted(List(1_000) { note }, CharacterSources.SECTION_CHARS).size)
        assertNull(CharacterSources.section(emptyList(), aim = true))
        val withAim = CharacterSources.section(listOf(note), aim = true)!!
        assertTrue(withAim.contains("Apply these as subtle conversational moves, questions, and framing to steer toward your aim naturally—never quote source phrasing, recite terminology, or lecture."))
        val withoutAim = CharacterSources.section(listOf(note), aim = false)!!
        assertFalse(withoutAim.contains("toward what you pursue"))
        assertFalse(withoutAim.contains("steer toward your aim"))
        assertTrue(withoutAim.contains("never quote source phrasing, recite terminology, or lecture."))
        assertEquals("x", CharacterSources.characterOf(CharacterSources.owner("x")))
        assertNull(CharacterSources.characterOf("project-1"))
    }
}
