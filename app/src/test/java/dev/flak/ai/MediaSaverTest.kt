package dev.flak.ai

import android.content.ContentUris
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.ui.components.MediaSaver
import dev.flak.ai.ui.components.SavedMedia
import java.io.ByteArrayOutputStream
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
 * while one save runs does nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MediaSaverTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val resolver get() = shadowOf(context.contentResolver)
    // Robolectric returns `++next` as the inserted id: set N-1 to get N.

    private fun original(name: String, size: Int = 300_000) =
        File(context.filesDir, "media/$name").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(size) { (it % 251).toByte() }) }

    @Test
    fun theOriginalVideoIsWrittenToMoviesAndFinalized() = runBlocking {
        val file = original("clip.mp4")
        resolver.setNextDatabaseIdForInserts(40)
        val target = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 41)
        val out = ByteArrayOutputStream()
        resolver.registerOutputStream(target, out)

        val result = MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO, "FlaK_test.mp4")

        assertEquals(MediaSaver.Result.Saved(target), result)
        assertArrayEquals("the same bytes, not re-encoded", file.readBytes(), out.toByteArray())
        val inserted = resolver.insertStatements.single().contentValues
        assertEquals("Movies/FlaK", inserted.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
        assertEquals("video/mp4", inserted.getAsString(MediaStore.MediaColumns.MIME_TYPE))
        assertEquals("FlaK_test.mp4", inserted.getAsString(MediaStore.MediaColumns.DISPLAY_NAME))
        assertEquals(1, inserted.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertEquals("visible to other apps only when complete", 0,
            resolver.updateStatements.single().contentValues.getAsInteger(MediaStore.MediaColumns.IS_PENDING))
        assertTrue(resolver.deleteStatements.isEmpty())
        assertTrue(MediaSaver.progress.isEmpty())
    }

    @Test
    fun aVoiceMessageGoesToMusic() = runBlocking {
        val file = original("voice.mp3", 4_000)
        resolver.setNextDatabaseIdForInserts(6)
        resolver.registerOutputStream(ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, 7), ByteArrayOutputStream())
        assertTrue(MediaSaver.save(context, file, "audio/mpeg", SavedMedia.AUDIO) is MediaSaver.Result.Saved)
        assertEquals("Music/FlaK", resolver.insertStatements.single().contentValues.getAsString(MediaStore.MediaColumns.RELATIVE_PATH))
    }

    @Test
    fun aFailedWriteRemovesTheHalfEntry() = runBlocking {
        val file = original("broken.mp4")
        resolver.setNextDatabaseIdForInserts(8)
        resolver.registerOutputStream(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 9), object : OutputStream() {
            override fun write(b: Int) { throw java.io.IOException("disk full") }
            override fun write(b: ByteArray, off: Int, len: Int) { throw java.io.IOException("disk full") }
        })
        assertTrue(MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO) is MediaSaver.Result.Failed)
        assertEquals(1, resolver.deleteStatements.size)
        assertTrue(resolver.updateStatements.isEmpty())
        assertTrue(MediaSaver.progress.isEmpty())
    }

    @Test
    fun aMissingFileIsAFailureNotACrash() = runBlocking {
        assertTrue(MediaSaver.save(context, File(context.filesDir, "media/none.mp4"), "video/mp4", SavedMedia.VIDEO) is MediaSaver.Result.Failed)
        assertTrue(resolver.insertStatements.isEmpty())
    }

    @Test
    fun aSecondTapWhileSavingDoesNothing() {
        val file = original("twice.mp4")
        resolver.setNextDatabaseIdForInserts(10)
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        resolver.registerOutputStream(ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, 11), object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun write(b: ByteArray, off: Int, len: Int) { writing.countDown(); release.await(10, TimeUnit.SECONDS) }
        })
        var first: MediaSaver.Result? = null
        val saving = thread { first = runBlocking { MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO) } }
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        assertNotNull("progress is shown while it runs", MediaSaver.progress[file.absolutePath])
        assertEquals(MediaSaver.Result.AlreadyRunning, runBlocking { MediaSaver.save(context, file, "video/mp4", SavedMedia.VIDEO) })
        release.countDown()
        saving.join(10_000)
        assertTrue(first is MediaSaver.Result.Saved)
        assertEquals("one entry, not two", 1, resolver.insertStatements.size)
    }
}
