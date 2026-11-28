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
 * Universal API-cost gates (every provider and model). Each test counts what the mock provider
 * actually receives: paid helper requests, project chunks and re-sent image parts. The measured
 * figures are printed as `COST_GATES …` before the assertions.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ApiCostGatesTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine

    private lateinit var provider: ProviderEntity
    private lateinit var model: ModelEntity
    private val bodies = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String>>()
    @Volatile private var reply = "Добре."
    @Volatile private var uploadDecision = JSONObject().put("kind", "NONE")
    private val media by lazy { File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media").apply { mkdirs() } }

    private fun png(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(4, 4, android.graphics.Bitmap.Config.ARGB_8888)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun plain(content: String) = MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
        .put("message", JSONObject().put("role", "assistant").put("content", content)))).toString())

    private fun kind(body: String) = when {
        body.contains("CHARACTER_TURN_DECISION") -> "decision"
        body.contains("RUNTIME_TRUTH_CHECK") -> "truth"
        body.contains("CHARACTER_SCENE_BRIEF") -> "scene"
        body.contains("CONVERSATIONAL_USER_PHOTO_REFERENCE_DECISION") -> "upload"
        body.contains("You maintain long-term memory") -> "extraction"
        body.contains("Update the earlier-conversation summary") -> "summary"
        body.contains("REFERENCE_BRIEF") || body.contains("VISUAL_BRIEF") || body.contains("WEB_LOOKUP_DECISION") -> "helper"
        else -> "main"
    }

    @Before
    fun setUp() {
        hilt.inject()
        TestServer.reset()
        reply = "Добре."
        uploadDecision = JSONObject().put("kind", "NONE")
        val b64 = java.util.Base64.getEncoder().encodeToString(png())
        TestServer.handler = { r ->
            val body = r.body.clone().readUtf8()
            bodies += r.path!! to body
            when {
                r.path!!.contains("/images") -> MockResponse().setBody(JSONObject().put("data", JSONArray().put(JSONObject().put("b64_json", b64))).toString())
                !r.path!!.endsWith("/chat/completions") -> MockResponse().setResponseCode(404)
                else -> when (kind(body)) {
                    "decision" -> plain(Fixtures.characterDecision(body).toString())
                    "truth" -> plain("{\"unsupported_spans\":[]}")
                    "scene" -> plain(JSONObject().put("photo_type", "PORTRAIT").toString())
                    "upload" -> plain(uploadDecision.toString())
                    "extraction" -> plain("{\"memories\":[]}")
                    "summary" -> plain("Коротко.")
                    "helper" -> plain("{}")
                    else -> TestServer.sse(Fixtures.chunk(reply), Fixtures.finish(), "[DONE]")
                }
            }
        }
        runBlocking {
            provider = Fixtures.seedProvider(dao, prefs)
            model = dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }
            characters.save(Character(id = "A", name = "Ann", memoryMode = "OFF"))
            characters.save(CharacterReference(id = "ra", characterId = "A", path = File(media, "refA.png").apply { writeBytes(png()) }.absolutePath, role = "PRIMARY"))
        }
    }

    /** Sends like the chat screen and returns the kinds of chat requests this turn made, with bodies. */
    private fun send(c: Conversation, text: String, force: Boolean = false, attachments: List<String> = emptyList()): List<Pair<String, String>> = runBlocking {
        val before = bodies.size
        dao.save(Message(conversationId = c.id, role = "user", text = text, images = JSONArray(attachments).toString()))
        withTimeout(20_000) {
            engine.generate(dao.conversation(c.id)!!, provider, model, ChatSettings(forceImage = force))!!.join()
            engine.background.first { it == 0 }
        }
        bodies.drop(before).filter { it.first.endsWith("/chat/completions") }.map { kind(it.second) to it.second }
    }

    private fun chat(c: Conversation): Conversation = runBlocking { dao.save(c); c }
    private fun character() = chat(Conversation.character(runBlocking { characters.character("A")!! }))

    /** Item 1: ordinary character lines buy no CHARACTER_TURN_DECISION; real visual or world turns still do. */
    @Test
    fun ordinaryCharacterLinesBuyNoTurnDecision() {
        val ordinary = listOf("Ти в порядку", "Давай поговоримо про вихідні", "Тепер моя черга розповідати", "Я в шоці від цього дня",
            "Спробуй вгадати мій настрій", "I am in love with this song")
        val c = character()
        val decisions = ordinary.associateWith { line -> send(c, line).count { it.first == "decision" } }
        println("COST_GATES decision ordinary=${decisions.values.sum()}/${ordinary.size} $decisions")
        val kept = listOf("Я біля дверей", "Хочу тебе побачити", "Покажись")
        val keptDecisions = kept.associateWith { line -> send(character(), line).count { it.first == "decision" } }
        println("COST_GATES decision kept=$keptDecisions")
        assertEquals("ordinary lines without a recent photo buy no action decision: $decisions", 0, decisions.values.sum())
        keptDecisions.forEach { (line, n) -> assertEquals("$line still gets the semantic decision", 1, n) }
    }

    /** Item 2: a turn with no topic word gets no project chunk; a real question still gets its file. */
    @Test
    fun projectFilesAreRetrievedOnlyForTopicWords() {
        val project = Project(id = "kb", name = "Довідка")
        runBlocking {
            dao.save(project)
            (1..8).forEach { i -> dao.saveDocument(Document(projectId = project.id, name = "note$i.md", source = "note$i.md",
                text = "Нотатка $i: зустріч і план, а потім звіт. NOTE_MARK_$i")) }
            dao.saveDocument(Document(projectId = project.id, name = "backup.md", source = "backup.md",
                text = "Резервне копіювання: увімкніть автоматичне копіювання в налаштуваннях. BACKUP_GUIDE_42"))
        }
        val c = chat(Conversation.project(project.id))
        fun chunks(text: String): Set<String> {
            val main = JSONObject(send(c, text).last { it.first == "main" }.second).getJSONArray("messages")
            val system = (0 until main.length()).map { main.getJSONObject(it) }.filter { it.optString("role") == "system" }.joinToString("\n") { it.optString("content") }
            return Regex("NOTE_MARK_\\d|BACKUP_GUIDE_42").findAll(system).map { it.value }.toSet()
        }
        val thanks = chunks("Ок, і дякую")
        val question = chunks("Як увімкнути резервне копіювання?")
        println("COST_GATES knowledge thanksChunks=${thanks.size} questionChunks=${question.size} $question")
        assertEquals("«Ок, і дякую» names no topic: no file is sent", emptySet<String>(), thanks)
        assertTrue("a matching question still gets its file", "BACKUP_GUIDE_42" in question)
    }

    /** Item 3: «Я люблю тебе» is not a memorable fact; extraction keeps its regular cadence. */
    @Test
    fun affectionDoesNotMakeExtractionDueEveryTurn() {
        val ch = Character(id = "M", name = "Mia")
        runBlocking { characters.save(ch) }
        val c = chat(Conversation.character(ch))
        val lines = listOf("Я люблю тебе", "I love you", "Я люблю тебе, сонце", "Я тебе люблю", "Я люблю тебе")
        val perTurn = lines.map { line -> send(c, line).count { it.first == "extraction" } }
        val fact = send(c, "Я люблю гори і каву з корицею").count { it.first == "extraction" }
        println("COST_GATES extraction affection=$perTurn fact=$fact")
        assertTrue("affection alone does not make every turn's extraction due: $perTurn", perTurn.sum() <= 2)
        assertEquals("a stated liking is still memorable", 1, fact)
    }

    /** Item 4: an earlier photo is not re-sent on every later turn; it comes back when the turn refers to it. */
    @Test
    fun anEarlierPhotoIsResentOnlyWhileRecentOrReferredTo() {
        val c = chat(Conversation())
        val photo = File(media, "earlier.png").apply { writeBytes(png()) }
        fun imageParts(sent: List<Pair<String, String>>): Int {
            val messages = JSONObject(sent.last { it.first == "main" }.second).getJSONArray("messages")
            return (0 until messages.length()).sumOf { i ->
                (messages.getJSONObject(i).opt("content") as? JSONArray)?.let { a -> (0 until a.length()).count { a.getJSONObject(it).optString("type") == "image_url" } } ?: 0
            }
        }
        val first = imageParts(send(c, "Подивись на цей скріншот", attachments = listOf("image/png|${photo.absolutePath}")))
        val later = listOf("Дякую", "Розкажи про London", "А про Львів", "А про Одесу", "А про Харків").map { imageParts(send(c, it)) }
        val referred = imageParts(send(c, "А що було на тому фото?"))
        println("COST_GATES images first=$first later=$later referred=$referred")
        assertEquals(1, first)
        assertEquals("re-sent while within the last few messages", listOf(1, 1, 1), later.take(3))
        assertEquals("not re-sent on unrelated later turns", listOf(0, 0), later.drop(3))
        assertEquals("re-sent when the turn refers to the photo", 1, referred)
    }

    /** Item 5: a bare «скинь фото» compiles no scene brief just because the character spoke before. */
    @Test
    fun aBarePhotoRequestBuysNoSceneBrief() {
        val c = character()
        runBlocking {
            dao.save(Message(conversationId = c.id, role = "user", text = "Як день?", created = 1_000))
            dao.save(Message(conversationId = c.id, role = "assistant", text = "Чудово, дякую.", status = "Completed", created = 1_001))
        }
        val briefs = send(c, "скинь фото").count { it.first == "scene" }
        val images = bodies.count { it.first.contains("/images") }
        println("COST_GATES scene bare=$briefs images=$images")
        assertEquals("the photo is still made", 1, images)
        assertEquals("a bare request after talk with no visual detail needs no scene brief", 0, briefs)
        // After talk with one (the park she walked in, the dress she bought), the photo follows it: one brief.
        runBlocking { dao.save(Message(conversationId = c.id, role = "assistant", text = "Гуляла парком у новій сукні.", status = "Completed")) }
        assertEquals("the exchange since the photo gives the scene", 1, send(c, "скинь фото").count { it.first == "scene" })
        val described = send(c, "скинь фото на кухні з кавою").count { it.first == "scene" }
        println("COST_GATES scene described=$described")
        assertEquals("a described scene still gets its brief", 1, described)
    }

    /** Item 6: a reply that names no photo is not truth-checked; one that claims a sent photo is. */
    @Test
    fun theTruthCheckRunsOnlyForMediaClaims() {
        val c = character()
        reply = "Я створила для тебе плейлист на вечір. І зберегла місце в кафе."
        val plainClaims = send(c, "Що ти робила сьогодні").count { it.first == "truth" }
        reply = "Я надіслала тобі фото з парку."
        val photoClaim = send(c, "Що нового").count { it.first == "truth" }
        reply = "Так, я зберегла його собі."
        val answerToAsk = send(c, "Пам'ятаєш те фото з моря").count { it.first == "truth" }
        println("COST_GATES truth plain=$plainClaims photo=$photoClaim answerToAsk=$answerToAsk")
        assertEquals("no photo, no truth check", 0, plainClaims)
        assertEquals("a claimed photo is still checked", 1, photoClaim)
        assertEquals("a claim about the photo the user named is checked though the reply names none", 1, answerToAsk)
    }

    /** Item 7: a self-contained image request does not ask whether it meant an earlier upload. */
    @Test
    fun aSelfContainedImageRequestBuysNoUploadDecision() {
        val c = chat(Conversation())
        val photo = File(media, "upload.png").apply { writeBytes(png()) }
        send(c, "Ось мій кіт Барсик", attachments = listOf("image/png|${photo.absolutePath}"))
        val selfContained = send(c, "Намалюй маяк на скелі під час шторму", force = true).count { it.first == "upload" }
        val firstPerson = send(c, "Намалюй мене на маяку під час шторму", force = true).count { it.first == "upload" }
        val named = send(c, "Намалюй Барсика в космічному шоломі", force = true).count { it.first == "upload" }
        val pointer = send(c, "Намалюй його в космічному шоломі", force = true).count { it.first == "upload" }
        println("COST_GATES upload selfContained=$selfContained firstPerson=$firstPerson named=$named pointer=$pointer")
        assertEquals("a self-contained request needs no upload decision", 0, selfContained)
        assertEquals(1, firstPerson)
        assertEquals("a word from the upload's caption keeps the decision", 1, named)
        assertEquals("a pointer keeps the decision", 1, pointer)
    }
}
