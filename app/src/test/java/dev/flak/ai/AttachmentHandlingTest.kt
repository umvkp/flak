package dev.flak.ai

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.testing.Fixtures
import dev.flak.ai.testing.TestServer
import dev.flak.ai.ui.chat.ChatViewModel
import dev.flak.ai.ui.chat.ComposerMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The composer's attach path (ChatViewModel.attach): the real format comes from the bytes, not the
 * name; documents become text and archives/binaries are refused; corrupt and over-limit files are
 * refused with a notice and leave no attachment or stray file; and what is attached reaches the
 * provider only in the form it accepts (an image as an image part, a document as its text).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36], qualifiers = "uk")
class AttachmentHandlingTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var prefs: Preferences
    @Inject lateinit var session: Session
    @Inject lateinit var engine: ChatEngine
    @Inject lateinit var notices: Notices
    @Inject lateinit var models: ModelRepository
    @Inject lateinit var images: ImageService
    @Inject lateinit var memory: MemoryDao
    @Inject lateinit var resolver: ConversationResolver
    @Inject lateinit var modelResolver: ModelResolver
    @Inject lateinit var research: dev.flak.ai.domain.research.ResearchService
    @Inject lateinit var visual: dev.flak.ai.domain.visual.VisualEngine
    @Inject lateinit var jobDao: GenerationJobDao
    @Inject lateinit var deviceActions: dev.flak.ai.domain.android.AndroidActionExecutor
    @Inject lateinit var continuity: dev.flak.ai.domain.character.ContinuityEngine
    @Inject lateinit var speech: dev.flak.ai.domain.ChatSpeech

    private val app get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val inbox by lazy { File(app.cacheDir, "picked").apply { mkdirs() } }
    private val media get() = File(app.filesDir, "media")
    private val posted = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val noticeScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private lateinit var chat: Conversation
    private lateinit var vm: ChatViewModel

    @Before
    fun setUp() {
        hilt.inject()
        // Notices are checked in Ukrainian; CI machines run in English.
        dev.flak.ai.data.AppLanguageSettings.set(androidx.test.core.app.ApplicationProvider.getApplicationContext(), dev.flak.ai.data.AppLanguage.UKRAINIAN)
        TestServer.reset()
        Dispatchers.setMain(UnconfinedTestDispatcher())
        TestServer.handler = { r -> if (r.path!!.endsWith("/chat/completions")) TestServer.sse(Fixtures.chunk("Готово."), Fixtures.finish(), "[DONE]") else MockResponse().setResponseCode(404) }
        noticeScope.launch { notices.events.collect { posted += it.text } }
        runBlocking {
            Fixtures.seedProvider(dao, prefs)
            session.awaitRestored()
            chat = Conversation(title = "Вкладення").also { dao.save(it) }
            session.open(chat.id)
        }
        vm = ChatViewModel(dao, prefs, models, engine, session, notices, images, credentials, characters, memory, resolver,
            modelResolver, research, visual, jobDao, deviceActions, continuity, app, speech, ConversationCreator(session, dao))
    }

    @After
    fun tearDown() {
        noticeScope.cancel()
        Dispatchers.resetMain()
        runBlocking { session.open(null) }
    }

    private fun picked(name: String, bytes: ByteArray) = File(inbox, name).apply { writeBytes(bytes) }

    private fun png(w: Int = 6, h: Int = 4): ByteArray = ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun jpeg(): ByteArray = ByteArrayOutputStream().also {
        android.graphics.Bitmap.createBitmap(6, 4, android.graphics.Bitmap.Config.RGB_565).compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)
    }.toByteArray()

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (name, text) -> z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    private fun docx(text: String) = zip(
        "[Content_Types].xml" to "<Types/>",
        "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:body></w:document>""",
    )

    /** Attaches [file] as the picker would hand it over and waits for the attach to finish. */
    private fun attach(file: File) = runBlocking { withTimeout(30_000) { vm.attach(Uri.fromFile(file)).join() } }

    private fun draft(): List<JSONObject> = runBlocking {
        JSONArray(dao.conversation(chat.id)!!.draftAttachments.ifBlank { "[]" }).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    }

    private fun mediaFiles(): Set<String> = media.listFiles()?.map { it.name }?.toSet().orEmpty()

    private fun assertRefused(file: File, expected: String) {
        val before = mediaFiles()
        posted.clear()
        attach(file)
        // The notice is collected asynchronously; a slower machine (CI) sees it a moment later.
        runBlocking { kotlinx.coroutines.withTimeoutOrNull(5_000) { while (posted.none { it.contains(expected) }) kotlinx.coroutines.delay(20) } }
        assertTrue("a notice explains it: $posted", posted.any { it.contains(expected) })
        assertTrue("nothing attached: ${draft()}", draft().none { it.getString("name") == file.name })
        assertEquals("no stray file in media", before, mediaFiles())
    }

    @Test
    fun imageFormatComesFromTheBytesNotTheName() {
        attach(picked("screenshot.txt", png()))
        attach(picked("photo.png", jpeg()))
        val (first, second) = draft()
        assertEquals("image/png", first.getString("value").substringBefore('|'))
        assertEquals("image/jpeg", second.getString("value").substringBefore('|'))
        // The stored copy carries the real extension.
        assertTrue(second.getString("value").endsWith(".jpg") || second.getString("value").endsWith(".jpeg"))
    }

    @Test
    fun aFileNamedAsAnImageThatIsNotOneIsRefused() {
        assertRefused(picked("broken.png", "not an image at all".toByteArray()), "не схоже на зображення")
        // A file cut before its signature is the same.
        assertRefused(picked("cut.jpg", png().copyOf(3)), "не схоже на зображення")
    }

    @Test
    fun documentsBecomeTextAndArchivesOrBinariesAreRefused() {
        attach(picked("notes.md", "# Нотатки\nРядок з емодзі 🙂 і עברית".toByteArray()))
        val document = docx("Квартальний звіт: дохід зріс")
        attach(picked("Звіт.docx", document))
        val (md, report) = draft()
        assertEquals("text/plain", md.getString("value").substringBefore('|'))
        assertEquals("# Нотатки\nРядок з емодзі 🙂 і עברית", File(md.getString("value").substringAfter('|')).readText())
        assertTrue(File(report.getString("value").substringAfter('|')).readText().contains("Квартальний звіт: дохід зріс"))
        val original = File(report.getString("originalPath"))
        assertNotEquals(report.getString("value").substringAfter('|'), original.path)
        assertArrayEquals("the user's original, byte for byte", document, original.readBytes())
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", report.getString("mime"))
        assertEquals("reuse the one durable original", original.path,
            runBlocking { dao.libraryItems().first().single { it.displayName == "Звіт.docx" }.path })

        assertRefused(picked("backup.zip", zip("a.txt" to "секрет")), "Цей файл не текстовий")
        assertRefused(picked("tool.bin", byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0, 0, 1)), "Цей файл не текстовий")
    }

    /** CVM-13 (audit 9.5.0): an old Cyrillic file in windows-1251, and UTF-16 with its BOM, reach the model as their text. */
    @Test
    fun oldCyrillicAndUtf16TextFilesAreReadInTheirOwnEncoding() {
        val text = "Привіт, це старий файл: їжак, ґанок, Єва"
        attach(picked("old.txt", text.toByteArray(charset("windows-1251"))))
        attach(picked("wide.txt", byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)))
        val files = draft().filter { it.getString("name") in setOf("old.txt", "wide.txt") }
        assertEquals(2, files.size)
        files.forEach { assertEquals(it.getString("name"), text, File(it.getString("value").substringAfter('|')).readText()) }
    }

    @Test
    fun aTruncatedOfficeDocumentIsRefusedWithoutAPartialAttachment() {
        val whole = docx("Повний текст документа ".repeat(200))
        assertRefused(picked("cut.docx", whole.copyOf(whole.size / 2)), "")
        assertRefused(picked("empty.docx", zip("[Content_Types].xml" to "<Types/>")), "немає тексту")
    }

    /**
     * MIME detection: a document whose name has no extension (shared from another app, a
     * download without one) was parsed by its name only and refused as «Binary document», though
     * its bytes say what it is.
     */
    @Test
    fun anOfficeDocumentWithoutAnExtensionIsReadByItsContent() {
        attach(picked("Договір", docx("Сторони домовились про оренду")))
        val doc = draft().single()
        assertEquals("text/plain", doc.getString("value").substringBefore('|'))
        assertTrue(File(doc.getString("value").substringAfter('|')).readText().contains("Сторони домовились про оренду"))
    }

    @Test
    fun aFileOverTheComposerLimitIsRefusedWithTheLimitInTheNotice() {
        val big = File(inbox, "video-export.mp4")
        java.io.RandomAccessFile(big, "rw").use { it.setLength(MAX_ATTACHMENT_FILE_BYTES + 1L) }
        try {
            assertRefused(big, "максимум 100 МБ")
        } finally { big.delete() }
    }

    /** CVM-04 (audit 9.5.0): research with a document attached says it cannot take it and keeps the draft; nothing paid starts. */
    @Test
    fun aModeThatCannotTakeTheAttachmentSaysSoAndKeepsTheDraft() {
        attach(picked("Звіт.docx", docx("ТЕКСТ_ДОКУМЕНТА")))
        posted.clear()
        val before = TestServer.requests.size
        runBlocking {
            vm.setMode(ComposerMode.RESEARCH)
            vm.updateDraft("Проаналізуй документ")
            withTimeout(20_000) { vm.send().join() }
            kotlinx.coroutines.withTimeoutOrNull(5_000) { while (posted.none { it.contains("не приймає") }) kotlinx.coroutines.delay(20) }
        }
        assertTrue("told: $posted", posted.any { it.contains("не приймає") })
        assertTrue("the document stays in the draft", draft().any { it.getString("name") == "Звіт.docx" })
        assertEquals("no request", before, TestServer.requests.size)
        vm.setMode(ComposerMode.CHAT)
    }

    @Test
    fun anAttachedDocumentReachesTheProviderOnlyAsItsTextAndAnImageAsAnImagePart() {
        // Made once: a ZIP stamps each entry with the time, so a second one made two seconds later is other bytes.
        val document = docx("ТЕКСТ_ДОКУМЕНТА")
        attach(picked("Звіт.docx", document))
        attach(picked("photo.png", png()))
        runBlocking {
            vm.updateDraft("Підсумуй")
            withTimeout(20_000) { vm.send().join() }
            withTimeout(20_000) { while (chat.id in engine.active.value || dao.history(chat.id).none { it.role == "assistant" }) kotlinx.coroutines.delay(20); engine.background.first { it == 0 } }
        }
        val body = JSONObject(TestServer.requests.last { it.path!!.endsWith("/chat/completions") }.body.readUtf8())
        val messages = body.getJSONArray("messages")
        val parts = messages.getJSONObject(messages.length() - 1).getJSONArray("content")
        val types = (0 until parts.length()).map { parts.getJSONObject(it).getString("type") }
        assertEquals(listOf("image_url", "text", "text"), types)
        assertTrue(parts.getJSONObject(1).getString("text").contains("ТЕКСТ_ДОКУМЕНТА"))
        assertEquals("Підсумуй", parts.getJSONObject(2).getString("text"))
        // The original document's bytes (a ZIP) never travel.
        assertFalse(body.toString().contains("UEsDB"))
        val file = runBlocking { JSONObject(dao.history(chat.id).single { it.role == "user" }.meta).getJSONArray("files").getJSONObject(0) }
        assertArrayEquals(document, File(file.getString("originalPath")).readBytes())
        assertFalse("local original path is UI metadata only", body.toString().contains(file.getString("originalPath")))
    }

    /**
     * Picking several files at once (ChatScreen: uris.forEach(vm::attach)) ran the attaches together:
     * the Room collector put an older draft back into memory while a later attach was suspended, and
     * that attach then saved the older list — a picked file silently disappeared.
     */
    @Test
    fun severalFilesPickedAtOnceAreAllKept() {
        val files = (1..5).map { picked("photo-$it.png", png(6 + it, 4)) }
        runBlocking { withTimeout(30_000) { files.map { vm.attach(Uri.fromFile(it)) }.forEach { it.join() } } }
        assertEquals("every picked file is in the saved draft", 5, draft().size)
        assertEquals("and in the composer", 5, runBlocking { withTimeout(5_000) { vm.state.first { it.attachments.size >= 5 }.attachments.size } })
    }

    /** An attach that finishes after the user switched chats goes to the chat it was started in. */
    @Test
    fun anAttachFinishingAfterAChatSwitchStaysWithItsChat() {
        val other = Conversation(title = "Інший").also { runBlocking { dao.save(it) } }
        val job = vm.attach(Uri.fromFile(picked("late.png", png())))
        runBlocking { session.open(other.id) }
        runBlocking { withTimeout(30_000) { job.join() } }
        assertEquals("the file is in the chat it was attached in", 1, draft().size)
        assertEquals("never in the chat opened meanwhile", "[]", runBlocking { dao.conversation(other.id)!!.draftAttachments.ifBlank { "[]" } })
    }
}
