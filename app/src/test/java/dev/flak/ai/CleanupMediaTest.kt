package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.CleanupRepository
import dev.flak.ai.testing.FakeCredentials
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, sdk = [36])
class CleanupMediaTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao
    @Inject lateinit var cleanup: CleanupRepository

    private val context get() = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val mediaDir get() = File(context.filesDir, "media").apply { mkdirs() }

    @Before
    fun setUp() {
        hilt.inject()
        mediaDir.listFiles()?.forEach { it.delete() }
    }

    @After
    fun tearDown() {
        mediaDir.listFiles()?.forEach { it.delete() }
    }

    private fun file(name: String, size: Int, ageMs: Long = 60 * 60_000L) =
        File(mediaDir, name).apply { writeBytes(ByteArray(size) { 7 }); setLastModified(System.currentTimeMillis() - ageMs) }

    private fun turn(id: String) = org.json.JSONObject().put("turnId", id).put("imageRequestId", "req-$id").toString()

    /**
     * 9.3.8 deleted every picture no message named — the Images studio's whole gallery with it — and took her photos
     * without saying so. Only what a deleted chat left and files nothing names go; the confirmation counts her photos.
     */
    @Test
    fun clearsOnlyWhatDeletedChatsLeftAndFilesNothingUses() = runBlocking {
        val inChat = file("in_chat.png", 1200)
        val reference = file("reference.png", 800)
        val avatar = file("avatar.png", 600)
        val studio = file("studio.png", 900)
        val liveTurnUnshown = file("live_turn.png", 700)
        val deletedChatPhoto = file("deleted_chat.png", 2048)
        val sharedWithKept = file("shared.png", 300)
        val detachedLibrary = file("detached_lib.jpg", 1024)
        val liveLibrary = file("live_lib.jpg", 400)
        val oldOrphan = file("old_orphan.png", 512)
        val youngOrphan = file("young_orphan.png", 256, ageMs = 0)

        val ch = Character(id = "an", name = "Character 1", avatar = avatar.absolutePath)
        characters.save(ch)
        characters.save(CharacterReference(id = "ref1", characterId = ch.id, path = reference.absolutePath))
        val conv = Conversation.character(ch).also { dao.save(it) }
        val shown = Message(conversationId = conv.id, role = "assistant", text = "Фото",
            images = org.json.JSONArray().put("image/png|${inChat.absolutePath}").toString(), status = "Completed")
        dao.save(shown)
        val quiet = Message(conversationId = conv.id, role = "assistant", text = "Без фото", status = "Completed").also { dao.save(it) }

        dao.save(GeneratedImage(id = "gen_shown", path = inChat.absolutePath, prompt = "p", model = "m", metadata = turn(shown.id)))
        // The studio makes a picture with no chat turn: the user's gallery, never «unused».
        dao.save(GeneratedImage(id = "gen_studio", path = studio.absolutePath, prompt = "p", model = "m", metadata = "{}"))
        // A chat picture whose turn is still here stays in the gallery even when no message shows it now.
        dao.save(GeneratedImage(id = "gen_live", path = liveTurnUnshown.absolutePath, prompt = "p", model = "m", metadata = turn(quiet.id)))
        dao.save(GeneratedImage(id = "gen_gone", path = deletedChatPhoto.absolutePath, prompt = "p", model = "m", metadata = turn("deleted-turn")))
        characters.save(CharacterPhoto(imageId = "gen_gone", characterId = ch.id, conversationId = "", photoType = "SELFIE"))
        // Two rows, one file: the kept studio row keeps it.
        dao.save(GeneratedImage(id = "gen_gone_shared", path = sharedWithKept.absolutePath, prompt = "p", model = "m", metadata = turn("deleted-turn-2")))
        dao.save(GeneratedImage(id = "gen_studio_shared", path = sharedWithKept.absolutePath, prompt = "p", model = "m", metadata = "{}"))
        dao.save(LibraryItem(id = "lib_detached", path = detachedLibrary.absolutePath, mime = "image/jpeg", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, conversationId = null))
        dao.save(LibraryItem(id = "lib_live", path = liveLibrary.absolutePath, mime = "image/jpeg", kind = LibraryKind.PHOTO, source = LibrarySource.IMPORTED, conversationId = conv.id))

        val before = cleanup.counts()
        // gen_gone, gen_gone_shared, lib_detached and the old orphan; the shared file stays.
        assertEquals(4, before.unusedMedia)
        assertEquals(2048L + 1024L + 512L, before.unusedMediaBytes)
        assertEquals(1, before.unusedCharacterPhotos)

        val (removed, freed) = cleanup.clearUnusedMedia()
        assertEquals(4, removed)
        assertEquals(2048L + 1024L + 512L, freed)

        listOf(inChat, reference, avatar, studio, liveTurnUnshown, sharedWithKept, liveLibrary, youngOrphan).forEach {
            assertTrue("${it.name} kept", it.isFile)
        }
        listOf(deletedChatPhoto, detachedLibrary, oldOrphan).forEach { assertFalse("${it.name} deleted", it.exists()) }
        listOf("gen_shown", "gen_studio", "gen_live", "gen_studio_shared").forEach { assertNotNull("$it kept", dao.image(it)) }
        assertNull(dao.image("gen_gone"))
        assertNull(dao.image("gen_gone_shared"))
        assertTrue(characters.recentPhotos(ch.id, 10).none { it.imageId == "gen_gone" })
        val library = dao.libraryItems().first().map { it.id }
        assertTrue("lib_live" in library)
        assertFalse("lib_detached" in library)

        val after = cleanup.counts()
        assertEquals(0, after.unusedMedia)
        assertEquals(0L, after.unusedMediaBytes)
        assertEquals(0, after.unusedCharacterPhotos)
    }
}
