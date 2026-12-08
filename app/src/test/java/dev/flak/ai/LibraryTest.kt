package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.testing.FakeCredentials
import dev.flak.ai.domain.IncognitoChats
import dev.flak.ai.ui.library.LibraryEntry
import dev.flak.ai.ui.library.LibraryFilter
import dev.flak.ai.ui.library.LibrarySort
import dev.flak.ai.ui.library.LibraryViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The Library (dev.23 section AD) merges two real, existing-schema sources — [GeneratedImage]
 * (AI-generated, untouched) and [LibraryItem] (imported images/files, new) — into one browsable,
 * filterable, deletable list. No video source exists yet (see [Library.kt]'s own doc comment); the
 * VIDEO filter must stay empty rather than fabricate anything.
 */
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class LibraryTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var visual: VisualDao
    @Inject lateinit var session: Session
    @Inject lateinit var incognito: IncognitoChats

    private lateinit var vm: LibraryViewModel
    private lateinit var dir: File
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        hilt.inject()
        vm = LibraryViewModel(ApplicationProvider.getApplicationContext(), dao, visual, Notices(ApplicationProvider.getApplicationContext()), session, ConversationCreator(session, dao))
        dir = File.createTempFile("lib", "").apply {
            delete()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        // entries is stateIn'd with WhileSubscribed(5000): without cancelling it, its sharing
        // coroutine survives past this test method's own end (for up to 5s of real time) and can
        // then race a LATER test class's own Dispatchers.setMain(), which kotlinx-coroutines-test
        // reports as "Dispatchers.Main is used concurrently with setting it". ViewModel.clear()
        // (what the real ViewModelStore calls on teardown) is internal, so cancel the same scope
        // it would have closed directly — viewModelScope is a public CoroutineScope.
        vm.viewModelScope.cancel()
        Dispatchers.resetMain()
    }

    private fun file(name: String) = File(dir, name).apply { writeBytes(byteArrayOf(1, 2, 3)) }

    @Test
    fun mergesGeneratedAndImportedSortedByNewestFirstAndFiltersByKind() =
        runBlocking {
            dao.save(GeneratedImage(id = "g1", path = file("g1.png").absolutePath, prompt = "a cat", model = "m", metadata = "{}", created = 1))
            dao.save(LibraryItem(id = "i1", path = file("i1.png").absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, displayName = "i1.png", created = 2))
            dao.save(LibraryItem(id = "f1", path = file("f1.pdf").absolutePath, mime = "application/pdf", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = "doc.pdf", created = 3))

            val all = vm.entries.first { it.size == 3 }
            assertEquals(listOf("f1", "i1", "g1"), all.map { it.id })
            assertEquals(setOf("g1", "i1"), all.filter { it.kind == LibraryKind.PHOTO }.map { it.id }.toSet())
            assertEquals(listOf("f1"), all.filter { it.kind == LibraryKind.FILE }.map { it.id })
            assertTrue(all.none { it.kind == LibraryKind.VIDEO })
        }

    @Test
    fun incognitoGeneratedImagesAreExcludedJustLikeTheExistingGallery() =
        runBlocking {
            dao.save(GeneratedImage(id = "g1", path = file("g1.png").absolutePath, prompt = "p", model = "m", metadata = "{\"incognito\":true}", created = 1))
            dao.save(GeneratedImage(id = "g2", path = file("g2.png").absolutePath, prompt = "p", model = "m", metadata = "{}", created = 2))
            val all = vm.entries.first { it.isNotEmpty() }
            assertEquals(listOf("g2"), all.map { it.id })
        }

    @Test
    fun deletingASingleGeneratedEntryRemovesItsRowAndFile() =
        runBlocking {
            val f = file("g1.png")
            dao.save(GeneratedImage(id = "g1", path = f.absolutePath, prompt = "p", model = "m", metadata = "{}"))
            vm.entries.first { it.isNotEmpty() }
            vm.toggle("g1")
            vm.deleteSelected().join()
            assertNull(dao.image("g1"))
            assertFalse(f.exists())
            assertTrue(vm.selection.value.isEmpty())
        }

    @Test
    fun bulkDeleteAcrossMixedSourcesRemovesEveryRowAndFile() =
        runBlocking {
            val fg = file("g1.png")
            val fi = file("i1.png")
            val ff = file("f1.pdf")
            dao.save(GeneratedImage(id = "g1", path = fg.absolutePath, prompt = "p", model = "m", metadata = "{}"))
            dao.save(LibraryItem(id = "i1", path = fi.absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, displayName = "i1.png"))
            dao.save(LibraryItem(id = "f1", path = ff.absolutePath, mime = "application/pdf", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = "doc.pdf"))
            val all = vm.entries.first { it.size == 3 }
            all.forEach { vm.toggle(it.id) }
            vm.deleteSelected().join()

            assertNull(dao.image("g1"))
            assertTrue(dao.libraryItems().first().isEmpty())
            assertFalse(fg.exists())
            assertFalse(fi.exists())
            assertFalse(ff.exists())
        }

    @Test
    fun toggleSortFlipsBetweenNewestAndOldestFirst() =
        runBlocking {
            dao.save(GeneratedImage(id = "g1", path = file("g1.png").absolutePath, prompt = "p", model = "m", metadata = "{}", created = 1))
            dao.save(GeneratedImage(id = "g2", path = file("g2.png").absolutePath, prompt = "p", model = "m", metadata = "{}", created = 2))
            val newestFirst = vm.entries.first { it.size == 2 }
            assertEquals(listOf("g2", "g1"), newestFirst.map { it.id })
            assertEquals(LibrarySort.NEWEST, vm.sort.value)
            vm.toggleSort()
            assertEquals(LibrarySort.OLDEST, vm.sort.value)
            val oldestFirst = vm.entries.first { it.map { e -> e.id } == listOf("g1", "g2") }
            assertEquals(listOf("g1", "g2"), oldestFirst.map { it.id })
        }

    /** Origin metadata (section 15/§new-scope): a Library entry must carry where it can be traced
     * back to, so "open originating conversation" and details (model, provider-attributed source)
     * have real data to show, not just the raw path/mime the grid needs to render a tile. */
    @Test
    fun entriesCarryOriginMetadataForDetailsAndOpeningTheSourceConversation() =
        runBlocking {
            dao.save(GeneratedImage(id = "g1", path = file("g1.png").absolutePath, prompt = "a cat", model = "anthropic/claude-opus-5.5", metadata = "{}", created = 1))
            dao.save(LibraryItem(id = "i1", path = file("i1.png").absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, displayName = "i1.png", conversationId = "conv-42", created = 2))
            val all = vm.entries.first { it.size == 2 }
            val generated = all.single { it.id == "g1" }
            val imported = all.single { it.id == "i1" }
            assertEquals("anthropic/claude-opus-5.5", generated.model)
            assertNull("a generated image has no originating conversation to trace back to yet", generated.conversationId)
            assertEquals("conv-42", imported.conversationId)
        }

    /** "Reuse / attach again" (section 15/§new-scope): a Library entry can be attached to the
     * currently open chat's draft again, the same mechanism the Images studio's own "Надіслати в
     * чат" already uses — reusing one attachment contract instead of a second, Library-only one. */
    @Test
    fun attachToChatAddsTheEntryToTheOpenConversationsDraftAttachments() =
        runBlocking {
            val c = Conversation(title = "Чат")
            dao.save(c)
            session.open(c.id)
            val f = file("g1.png")
            dao.save(GeneratedImage(id = "g1", path = f.absolutePath, prompt = "a cat", model = "m", metadata = "{}"))
            val entry = vm.entries.first { it.isNotEmpty() }.single()
            vm.attachToChat(entry).join()
            val fresh = dao.conversation(c.id)!!
            val attachments = org.json.JSONArray(fresh.draftAttachments)
            assertEquals(1, attachments.length())
            val copied = File(attachments.getJSONObject(0).getString("value").substringAfter('|'))
            assertNotEquals(f.absolutePath, copied.absolutePath)
            assertArrayEquals(f.readBytes(), copied.readBytes())
        }

    @Test
    fun temporaryChatLibraryFilesStayPrivateAndArePurgedWithoutDeletingTheSource() = runBlocking {
        val normal = Conversation(title = "Normal")
        val temporary = Conversation(title = "Private", incognito = true)
        dao.save(normal)
        dao.save(temporary)
        val source = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/shared-${System.nanoTime()}.png").apply {
            parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3))
        }
        dao.save(LibraryItem(id = "normal-file", path = source.absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, conversationId = normal.id))
        val privateOriginal = File(ApplicationProvider.getApplicationContext<android.content.Context>().filesDir, "media/private-original.pdf").apply {
            parentFile!!.mkdirs(); writeText("private original")
        }
        dao.save(LibraryItem(id = "private-file", path = privateOriginal.absolutePath, mime = "application/pdf", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, conversationId = temporary.id))
        assertEquals(listOf("normal-file"), vm.entries.first { it.isNotEmpty() }.map { it.id })

        session.opened(temporary)
        vm.attachToChat(LibraryEntry.of(dao.libraryItems().first().single())).join()
        val reused = org.json.JSONArray(dao.conversation(temporary.id)!!.draftAttachments).getJSONObject(0).getString("value").substringAfter('|')
        assertNotEquals(source.absolutePath, reused)
        assertTrue(File(reused).exists())
        incognito.purge(temporary.id)
        assertTrue(source.exists())
        assertFalse(File(reused).exists())
        assertFalse(privateOriginal.exists())
        assertTrue(dao.libraryItemsForConversation(temporary.id).isEmpty())
    }

    @Test
    fun generatedLibraryItemLinksOnlyToItsSuccessfulSourceChat() = runBlocking {
        val source = Conversation(title = "Source")
        val failed = Conversation(title = "Failed")
        dao.save(source); dao.save(failed)
        val image = GeneratedImage(id = "linked-image", path = file("linked.png").absolutePath, prompt = "a room", model = "m", metadata = "{}")
        dao.save(image)
        val delivered = Message(conversationId = source.id, role = "assistant", status = "Completed", images = org.json.JSONArray().put("image/png|${image.path}").toString())
        val undelivered = Message(conversationId = failed.id, role = "assistant", status = "Failed", images = "[]")
        dao.save(delivered); dao.save(undelivered)
        visual.save(VisualSnapshot(conversationId = failed.id, messageId = undelivered.id, intent = "GENERATE_IMAGE", images = org.json.JSONArray().put(image.id).toString()))
        visual.save(VisualSnapshot(conversationId = source.id, messageId = delivered.id, intent = "GENERATE_IMAGE", images = org.json.JSONArray().put(image.id).toString()))
        assertEquals(source.id, vm.entries.first { list -> list.any { it.id == image.id && it.conversationId == source.id } }.first { it.id == image.id }.conversationId)
    }

    @Test
    fun reusingDocumentExtractsTextIntoADraftFile() = runBlocking {
        val chat = Conversation(title = "Documents")
        dao.save(chat)
        session.open(chat.id)
        val source = File(dir, "notes.docx")
        java.util.zip.ZipOutputStream(source.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("word/document.xml"))
            zip.write("<document><p>Readable document</p></document>".toByteArray())
            zip.closeEntry()
        }
        dao.save(LibraryItem(id = "notes", path = source.absolutePath, mime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document", kind = LibraryKind.FILE, source = LibrarySource.IMPORTED, displayName = "notes.docx", conversationId = chat.id))
        vm.attachToChat(LibraryEntry.of(dao.libraryItems().first().single())).join()
        val value = org.json.JSONArray(dao.conversation(chat.id)!!.draftAttachments).getJSONObject(0).getString("value")
        assertTrue(value.startsWith("text/plain|"))
        assertNotEquals(source.absolutePath, value.substringAfter('|'))
        assertTrue(File(value.substringAfter('|')).readText().contains("Readable document"))
        val attachment = org.json.JSONArray(dao.conversation(chat.id)!!.draftAttachments).getJSONObject(0)
        assertEquals(source.absolutePath, attachment.getString("originalPath"))
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", attachment.getString("mime"))
        assertEquals(source.length(), attachment.getLong("size"))
    }

    /**
     * Concurrency audit №5: the Library created a chat of its own beside the composer's serialized path,
     * so a temporary chat the user had chosen became a permanent one and its settings were dropped; and it
     * wrote back the draft it read before the (slow) copy, losing an attachment added meanwhile.
     */
    @Test
    fun addingToAChatNotCreatedYetKeepsTheTemporaryChoiceAndItsSettings() = runBlocking {
        session.openIncognito()
        session.updatePending { it.copy(config = it.config.copy(temperature = 0.3)) }
        dao.save(LibraryItem(id = "pending-file", path = file("p.png").absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED))
        vm.attachToChat(LibraryEntry.of(dao.libraryItems().first().single())).join()
        val chat = dao.conversation(session.current.value!!)!!
        assertTrue("the chosen temporary chat, not a permanent one", chat.incognito)
        assertEquals(0.3, chat.config.temperature!!, 1e-9)
        assertEquals(1, org.json.JSONArray(chat.draftAttachments).length())
        incognito.purge(chat.id)
    }

    @Test
    fun attachmentsAddedTogetherAreAllKept() = runBlocking {
        val c = Conversation(title = "Together")
        dao.save(c)
        session.open(c.id)
        val entries = (1..4).map { i -> LibraryItem(id = "t$i", path = file("t$i.png").absolutePath, mime = "image/png", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED).also { dao.save(it) } }
            .map { LibraryEntry.of(it) }
        // One added from elsewhere (the chat) while the Library copies its files.
        val jobs = entries.map { vm.attachToChat(it) } + launch(Dispatchers.IO) {
            dao.editDraftAttachments(c.id) { org.json.JSONArray(it).put(org.json.JSONObject().put("name", "chat").put("value", "text/plain|/x")).toString() }
        }
        jobs.forEach { it.join() }
        assertEquals("every addition is in the draft", 5, org.json.JSONArray(dao.conversation(c.id)!!.draftAttachments).length())
    }

    /** SCR-03: a generated video is a LibraryItem; its file was deleted and its row stayed as a tile that opened nothing. */
    @Test
    fun deletingAGeneratedVideoRemovesItsRowAndFile() =
        runBlocking {
            val f = file("v1.mp4")
            dao.save(LibraryItem(id = "v1", path = f.absolutePath, mime = "video/mp4", kind = LibraryKind.VIDEO, source = LibrarySource.GENERATED, displayName = "clip"))
            vm.entries.first { it.isNotEmpty() }
            vm.toggle("v1")
            vm.deleteSelected().join()
            assertTrue(dao.libraryItems().first().isEmpty())
            assertFalse(f.exists())
        }
}
