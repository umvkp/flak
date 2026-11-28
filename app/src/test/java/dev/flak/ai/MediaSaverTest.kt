package dev.flak.ai

import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.components.MediaSaver
import dev.flak.ai.ui.components.SavedMedia
import java.io.File
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Download of a video or voice message: the ORIGINAL bytes go to MediaStore (Movies/FlaK,
 * Music/FlaK) through pending → copy → finalize; a failure leaves no half entry; a second tap
 * while one save runs does nothing. Robolectric's FakeMediaProvider stores the files for real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaSaverTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val statements get() = shadowOf(context.contentResolver)

    private fun original(name: String, size: Int = 300_000) =
        File(context.filesDir, "media/$name").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size) { (it % 251).toByte() }) }

    @Test
    fun theOriginalVideoIsWrittenToMoviesAndFinalized() = runBlocking {
        val file = original("clip.mp4")

        val result = MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO, "FlaK_test.mp4")

        val uri = (result as MediaSaver.Result.Saved).uri
        assertTrue(uri.toString().startsWith(MediaStore.Video.Media.EXTERNAL_CONTENT_URI.toString()))
        val stored = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertArrayEquals("the same bytes, not re-encoded", file.readBytes(), stored)
        val inserted = statements.insertStatements.single().contentValues
        assertEquals("Movies/FlaK", inserted.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("video/mp4", inserted.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        assertEquals("FlaK_test.mp4", inserted.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals(1, inserted.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        val finalized = statements.updateStatements.single()
        assertEquals(uri, finalized.uri)
        assertEquals("visible to other apps only when complete", 0, finalized.contentValues.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertTrue(statements.deleteStatements.isEmpty())
        assertTrue(MediaSaver.progress.isEmpty())
    }

    @Test
    fun aVoiceMessageGoesToMusic() = runBlocking {
        val file = original("voice.mp3", 4_000)
        val result = MediaSaver.save(context, file, "audio/mpeg", SavedMedia.AUDIO)
        val uri = (result as MediaSaver.Result.Saved).uri
        assertTrue(uri.toString().startsWith(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI.toString()))
        assertArrayEquals(file.readBytes(), context.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        assertEquals("Music/FlaK", statements.insertStatements.single().contentValues.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
    }

    @Test
    fun aFailedWriteRemovesTheHalfEntry() = runBlocking {
        val file = original("broken.mp4")
        val failing = object : OutputStream() {
            override fun write(b: Int) { throw java.io.IOException("disk full") }
            override fun write(b: ByteArray, off: Int, len: Int) { throw java.io.IOException("disk full") }
        }
        assertTrue(MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO, open = { failing }) is MediaSaver.Result.Failed)
        assertEquals("the pending entry is removed", statements.insertStatements.size, statements.deleteStatements.size)
        assertTrue("never finalized", statements.updateStatements.isEmpty())
        assertTrue(MediaSaver.progress.isEmpty())
    }

    @Test
    fun aMissingFileIsAFailureNotACrash() = runBlocking {
        assertTrue(MediaSaver.save(context, File(context.filesDir, "media/none.mp4"), "video/mp4", SavedMedia.VIDEO) is MediaSaver.Result.Failed)
        assertTrue(statements.insertStatements.isEmpty())
    }

    @Test
    fun aSecondTapWhileSavingDoesNothing() {
        val file = original("twice.mp4")
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val blocking = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) { writing.countDown(); release.await(10, TimeUnit.SECONDS) }
        }
        var first: MediaSaver.Result? = null
        val saving = thread { first = runBlocking { MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO, open = { blocking }) } }
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        assertNotNull("progress is shown while it runs", MediaSaver.progress[file.absolutePath])
        assertEquals(MediaSaver.Result.AlreadyRunning, runBlocking { MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO) })
        release.countDown()
        saving.join(10_000)
        assertTrue(first is MediaSaver.Result.Saved)
        assertEquals("one entry, not two", 1, statements.insertStatements.size)
    }
}
