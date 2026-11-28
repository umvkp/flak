package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.files.FileFormat
import dev.flak.ai.domain.history.ArchiveExport
import dev.flak.ai.domain.history.ConversationArchive
import dev.flak.ai.domain.history.ConversationFiles
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import javax.inject.Inject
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
 * HIST-01/02, OR-01 (the user, 2026-10-26): Gemini 4 Argon said the start of a long chat was «beyond the horizon» and asked
 * for old messages to be pasted; a TXT of the whole conversation was refused or came out with part of it; «OpenRouter не
 * повернув відповіді». The request still carries only the newest turns — the archive is read through `chat_history`, the
 * file is made by `export_conversation`, and an empty upstream turn says the upstream's own reason.
 *
 * The provider here is a scripted mock (independent of FlaK's routing); what is checked is the serialized requests and
 * the rows and files FlaK wrote.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class ConversationHistoryToolsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())
    @Inject lateinit var dao: LumaDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var files: ConversationFiles

    private val bodies = java.util.concurrent.CopyOnWriteArrayList<JSONObject>()
    private lateinit var provider: ProviderEntity

    @Before fun setUp(): Unit = runBlocking {
        hilt.inject()
        TestServer.reset()
        provider = Fixtures.seedProvider(dao, prefs, TestServer.namedBaseUrl(TestServer.OPENROUTER_HOST))
    }

    private fun toolCall(id: String, name: String, arguments: String) = TestServer.sse(
        JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject().put("tool_calls", JSONArray().put(
            JSONObject().put("index", 0).put("id", id).put("function", JSONObject().put("name", name).put("arguments", arguments))))))).toString(),
        Fixtures.finish("tool_calls"), "[DONE]")

    private fun JSONObject.messages() = getJSONArray("messages").let { m -> (0 until m.length()).map { m.getJSONObject(it) } }
    private fun JSONObject.toolResults() = messages().filter { it.optString("role") == "tool" }.map { it.optString("content") }
    private fun JSONObject.offers(tool: String) = optJSONArray("tools")?.toString()?.contains("\"$tool\"") == true

    /** A chat of [n] exchanges, a minute apart, the first one naming «PASSWORD-OF-DAY-ONE». */
    private fun longChat(n: Int, conversation: Conversation): Unit = runBlocking {
        dao.save(conversation)
        val start = 1_700_000_000_000L
        (0 until n).forEach { i ->
            dao.save(Message(conversationId = conversation.id, role = "user", created = start + i * 120_000L,
                text = if (i == 0) "Запам'ятай: наш пароль дня — PASSWORD-OF-DAY-ONE. Їжак, ґанок, Євгенія." else "Повідомлення номер ${i + 1}: " + "текст ".repeat(60)))
            dao.save(Message(conversationId = conversation.id, role = "assistant", created = start + i * 120_000L + 60_000L, model = "anthropic/claude-opus-5.5",
                text = "Відповідь ${i + 1}: " + "слово ".repeat(60)))
        }
    }

    @Test fun aModelReadsTheFirstMessageOfALongChatAndExportsAllOfItAsTxt() {
        val chat = Conversation(title = "Підготовка промту FlaK")
        longChat(400, chat)
        TestServer.handler = { r ->
            val b = JSONObject(r.body.clone().readUtf8())
            // Only the reply's own steps: a long chat also asks for its summary (no tools, not streamed).
            if (!b.optBoolean("stream") || !b.toString().contains("Який пароль дня")) MockResponse().setBody(JSONObject().put("choices", JSONArray().put(JSONObject()
                .put("message", JSONObject().put("role", "assistant").put("content", "Підсумок.")))).toString())
            else when (b.also { bodies += it }.toolResults().size) {
                0 -> toolCall("h1", "chat_history", """{"action":"search","query":"пароль дня"}""")
                1 -> toolCall("h2", "chat_history", """{"action":"read","from":1,"count":2}""")
                2 -> toolCall("e1", "export_conversation", """{"format":"txt"}""")
                else -> TestServer.sse(Fixtures.chunk("Пароль був PASSWORD-OF-DAY-ONE; файл із усією розмовою вище."), Fixtures.finish(), "[DONE]")
            }
        }
        runBlocking {
            dao.save(Message(conversationId = chat.id, role = "user", text = "Який пароль дня я назвав на самому початку? І зроби TXT усієї розмови."))
            withTimeout(60_000) { engine.generate(dao.conversation(chat.id)!!, provider, dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }, ChatSettings())!!.join() }
        }
        val first = bodies.first()
        assertTrue("the main chat offers its history", first.offers("chat_history"))
        assertTrue(first.offers("export_conversation"))
        assertTrue(first.offers("create_file"))
        assertFalse("the first message is not in the request itself (only the newest turns are)", first.toString().contains("PASSWORD-OF-DAY-ONE"))
        val search = JSONObject(bodies[1].toolResults()[0])
        assertEquals("the first message and the question itself", 2, search.getInt("matches"))
        assertEquals(1, search.getJSONArray("results").getJSONObject(0).getInt("index"))
        val read = JSONObject(bodies[2].toolResults()[1])
        val m1 = read.getJSONArray("messages").getJSONObject(0)
        assertEquals("verbatim", "Запам'ятай: наш пароль дня — PASSWORD-OF-DAY-ONE. Їжак, ґанок, Євгенія.", m1.getString("text"))
        assertEquals("Ви", m1.getString("author").let { if (it == "You") "Ви" else it })
        assertEquals(3, read.getInt("next_from"))
        val export = JSONObject(bodies[3].toolResults()[2])
        assertEquals("every message: 400 exchanges and the question", 801, export.getInt("messages_exported"))
        assertFalse("the model never sees a device path", export.toString().contains("/media/"))
        val reply = runBlocking { dao.history(chat.id).last { it.role == "assistant" } }
        val card = JSONObject(reply.meta).getJSONArray("files").getJSONObject(0)
        assertEquals("named by the chat's title", "Підготовка промту FlaK.txt", card.getString("name"))
        assertEquals("text/plain", card.getString("mime"))
        val text = java.io.File(card.getString("path")).readText()
        assertTrue(text.contains("PASSWORD-OF-DAY-ONE"))
        assertTrue(text.contains("Відповідь 400: "))
        assertEquals("one header line per message", 801, Regex("(?m)^\\[\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}] ").findAll(text).count())
        assertTrue(reply.text.contains("PASSWORD-OF-DAY-ONE"))
    }

    @Test fun aCharacterChatExportsUnderHerNameWithClearsAndAttachmentsMarked() = runBlocking {
        val character1 = Character(id = "k", name = "Character 1", instructions = "Ти Character 1.")
        characters.save(character1)
        val chat = Conversation.character(character1).copy(title = "Вечір")
        dao.save(chat)
        dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт 🦔", created = 1000))
        dao.save(Message(conversationId = chat.id, role = "assistant", text = "Привіт!", created = 2000, images = """["image/png|/x/photo1.png"]"""))
        dao.save(Message(conversationId = chat.id, role = Message.CONTEXT_RESET, created = 3000))
        dao.save(Message(conversationId = chat.id, role = "tool", text = "{}", created = 3500))
        dao.save(Message(conversationId = chat.id, role = "user", text = "Ось файл", created = 4000,
            meta = JSONObject().put("files", JSONArray().put(JSONObject().put("name", "план.docx"))).toString()))
        val (artifact, count) = files.export(chat.id, FileFormat.MD)
        assertEquals(3, count)
        assertEquals("Вечір.md", artifact.name)
        val md = java.io.File(artifact.path).readText()
        assertTrue("her name, not «FlaK»", md.contains("### Character 1 · "))
        assertTrue(md.contains("photo1.png"))
        assertTrue(md.contains("план.docx"))
        assertTrue("the /clear boundary is marked", md.contains("---"))
        val json = JSONObject(java.io.File(files.export(chat.id, FileFormat.JSON).first.path).readText())
        assertEquals(3, json.getInt("message_count"))
        assertEquals("tool rows are no messages; the clear is a mark", 4, json.getJSONArray("messages").length())
    }

    @Test fun anUntitledChatIsNotNamedByAnId() = runBlocking {
        val chat = Conversation()
        dao.save(chat)
        dao.save(Message(conversationId = chat.id, role = "user", text = "x"))
        val name = files.export(chat.id, FileFormat.TXT).first.name
        assertFalse(name.contains(chat.id))
        assertTrue(name == "Untitled chat.txt" || name == "Чат без назви.txt" || name.endsWith(".txt"))
    }

    @Test fun aLongMessageIsReadInPartsAndNothingIsLost() {
        val long = (1..3000).joinToString(" ") { "слово$it" }
        val entries = ConversationArchive.entries(listOf(
            Message(conversationId = "c", role = "user", text = "коротке", created = 1),
            Message(conversationId = "c", role = "assistant", text = long, created = 2),
            Message(conversationId = "c", role = "user", text = "останнє", created = 3)), ConversationArchive.Names("Ви", "FlaK"))
        val collected = StringBuilder()
        var from = 2
        var offset = 0
        var guard = 0
        while (guard++ < 20) {
            val r = ConversationArchive.read(entries, from, 1, offset)
            collected.append(r.getJSONArray("messages").getJSONObject(0).getString("text"))
            val more = r.optJSONObject("message_continues") ?: break
            from = more.getInt("from"); offset = more.getInt("offset")
        }
        assertEquals(long, collected.toString())
        // The archive's own export counts what it wrote.
        val labels = ArchiveExport.Labels("e", "m", "c", "i", "f", "v", "vo", "n")
        val txt = ArchiveExport.render(FileFormat.TXT, "t", entries, labels)
        assertEquals(3, txt.messages)
        assertTrue(txt.text.contains(long))
        assertTrue("a search finds a case ending", ConversationArchive.search(entries, "останнього", 5).getInt("matches") == 1)
        assertTrue(ConversationArchive.sameWord("києві", "london"))
        assertTrue(ConversationArchive.sameWord("пароля", "пароль"))
        assertFalse("a word that only starts the same is another word", ConversationArchive.sameWord("мама", "мамонта"))
        assertEquals(0, ConversationArchive.search(entries, "коротший", 5).getInt("matches").let { if (it == 1) 0 else it })
    }

    @Test fun aChatsHistoryIsItsOwn() = runBlocking {
        val a = Conversation(title = "A"); val b = Conversation(title = "B")
        dao.save(a); dao.save(b)
        dao.save(Message(conversationId = a.id, role = "user", text = "секрет-A"))
        dao.save(Message(conversationId = b.id, role = "user", text = "секрет-B"))
        val archive = files.archive(b.id)
        assertEquals(listOf("секрет-B"), archive.entries.map { it.text })
    }

    /**
     * OR-01: an empty upstream turn stays one paid request (the spend guard: `CharacterBehaviorRegressionTest`,
     * `ProviderErrorOwnershipTest`) and its failure names both reasons OpenRouter gave — finish_reason and the upstream's own.
     */
    @Test fun anEmptyTurnFailsWithTheUpstreamsOwnReasonAndNoSecondRequest() {
        val chat = Conversation(title = "Порожнє")
        runBlocking { dao.save(chat); dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт")) }
        var calls = 0
        TestServer.handler = { r ->
            val b = JSONObject(r.body.clone().readUtf8())
            if (b.optBoolean("stream") && b.toString().contains("Привіт")) {
                calls++
                TestServer.sse(JSONObject().put("choices", JSONArray().put(JSONObject().put("index", 0).put("delta", JSONObject())
                    .put("finish_reason", "stop").put("native_finish_reason", "MALFORMED_FUNCTION_CALL"))).toString(), "[DONE]")
            } else MockResponse().setBody("{}")
        }
        runBlocking { withTimeout(30_000) { engine.generate(dao.conversation(chat.id)!!, provider, dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }, ChatSettings())!!.join() } }
        val reply = runBlocking { dao.history(chat.id).last { it.role == "assistant" } }
        assertEquals(1, calls)
        assertEquals("Failed", reply.status)
        assertTrue(reply.diagnostics, reply.diagnostics.contains("MALFORMED_FUNCTION_CALL"))
        assertTrue(JSONObject(reply.meta).getJSONObject("error").toString().contains("native=MALFORMED_FUNCTION_CALL"))
    }

    @Test fun aCutForLengthIsNotAskedAgain() {
        val chat = Conversation(title = "Довжина")
        runBlocking { dao.save(chat); dao.save(Message(conversationId = chat.id, role = "user", text = "Привіт")) }
        var calls = 0
        TestServer.handler = { r ->
            val b = JSONObject(r.body.clone().readUtf8())
            if (b.optBoolean("stream") && b.toString().contains("Привіт")) {
                calls++
                TestServer.sse(Fixtures.finish("length"), "[DONE]")
            } else MockResponse().setBody("{}")
        }
        runBlocking { withTimeout(30_000) { engine.generate(dao.conversation(chat.id)!!, provider, dao.catalog(provider.id).first { it.id == "anthropic/claude-opus-5.5" }, ChatSettings())!!.join() } }
        assertEquals(1, calls)
    }
}
