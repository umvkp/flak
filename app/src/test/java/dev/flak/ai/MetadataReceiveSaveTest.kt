package dev.flak.ai

import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.character.SameBytes
import dev.flak.ai.domain.privacy.MetadataPolicy
import dev.flak.ai.domain.privacy.MetadataSanitizer
import dev.flak.ai.ui.components.MediaSaver
import dev.flak.ai.ui.components.SavedMedia
import dev.flak.ai.ui.components.saveImageToGallery
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The user, 2026-11-11: «метадані мають чиститися і при отриманні і збереженні фото». A generator's picture is kept with its pixels
 * as sent and without its metadata; a picture or a video saved to the gallery goes as a cleaned copy, FlaK's own file unchanged;
 * a picture kept before this still matches its clean copy (SameBytes) — her own photo attached back is still hers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MetadataReceiveSaveTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun bytes(name: String) = javaClass.getResourceAsStream("/fixtures/metadata/$name")!!.readBytes()
    private fun fixture(name: String, dir: File = File(context.filesDir, "media")) = File(dir, name).apply { parentFile!!.mkdirs(); writeBytes(bytes(name)) }
    private fun latin(b: ByteArray) = String(b, Charsets.ISO_8859_1)

    @Before @After fun defaults() = MetadataPolicy.apply(emptyMap())

    @Test fun aGeneratorsPictureIsKeptWithoutItsMetadata() = runBlocking {
        val sent = bytes("photo_gps.jpg")
        assertTrue(latin(sent).contains("GPS"))
        val url = "data:image/jpeg;base64," + android.util.Base64.encodeToString(sent, android.util.Base64.NO_WRAP)
        val (_, kept) = dev.flak.ai.domain.MediaStore(context).store(url)
        val stored = kept.readBytes()
        assertFalse(latin(stored).contains("GPS"))
        assertFalse(latin(stored).contains("Pixel 10"))
        // Its pixels are the ones sent: the same picture, not re-encoded, and cleaning it again changes nothing.
        assertEquals(240, android.graphics.BitmapFactory.decodeByteArray(stored, 0, stored.size).height)
        assertArrayEquals(stored, MetadataSanitizer.cleanBytes(stored, "again.jpg", record = false).bytes)
        // «Очищати фотографії» off: kept as sent.
        MetadataPolicy.apply(mapOf(MetadataPolicy.PHOTOS to "false"))
        assertArrayEquals(sent, dev.flak.ai.domain.MediaStore(context).store(url).second.readBytes())
    }

    @Test fun aPictureSavedToTheGalleryIsACleanedCopy() = runBlocking {
        val own = fixture("photo_gps.jpg")
        val before = own.readBytes()
        val uri = saveImageToGallery(context, own, "image/jpeg")
        val saved = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertFalse(latin(saved).contains("GPS"))
        assertFalse(latin(saved).contains("Pixel 10"))
        assertArrayEquals("FlaK's own file stays as it was", before, own.readBytes())
        // The cleaned copy is gone from the cache once the gallery has it.
        assertTrue(File(context.cacheDir, "exports/clean").listFiles().orEmpty().none { it.walk().any { f -> f.isFile } })
        // «Очищати експортовані файли» off: the bytes as they are.
        MetadataPolicy.apply(mapOf(MetadataPolicy.EXPORTED to "false"))
        val asIs = context.contentResolver.openInputStream(saveImageToGallery(context, own, "image/jpeg"))!!.use { it.readBytes() }
        assertArrayEquals(before, asIs)
    }

    @Test fun aVideoSavedToTheGalleryIsACleanedCopy() = runBlocking {
        val video = fixture("video_apple.mov")
        val before = video.readBytes()
        val result = MediaSaver.save(context, video, "video/quicktime", SavedMedia.VIDEO)
        assertTrue(result.toString(), result is MediaSaver.Result.Saved)
        val saved = context.contentResolver.openInputStream((result as MediaSaver.Result.Saved).uri)!!.use { it.readBytes() }
        assertFalse(latin(saved).contains("Ivan Petrenko"))
        assertArrayEquals(before, video.readBytes())
    }

    @Test fun aPictureKeptBeforeCleaningStillMatchesItsCleanCopy() {
        val kept = fixture("photo_gps.jpg")
        val clean = File(context.filesDir, "attached/clean.jpg").apply { parentFile!!.mkdirs(); writeBytes(MetadataSanitizer.cleanBytes(kept.readBytes(), "x.jpg", record = false).bytes) }
        assertTrue(clean.length() < kept.length())
        assertEquals(kept.absolutePath, SameBytes(listOf(kept.absolutePath)) { it }.of(clean.absolutePath))
        // The file itself, as before.
        assertEquals(kept.absolutePath, SameBytes(listOf(kept.absolutePath)) { it }.of(kept.absolutePath))
        // Another picture is another picture.
        val other = fixture("image_meta.png", File(context.filesDir, "attached"))
        assertNull(SameBytes(listOf(kept.absolutePath)) { it }.of(other.absolutePath))
        // Each known file is cleaned once per process for its size and time, never again on every turn (the verify of 8.5.3).
        assertTrue(SameBytes.CLEAN_DIGESTS.keys.any { it.startsWith(kept.absolutePath + "|" + kept.length() + "|") })
    }

    /** A file with metadata of its own is no cleaned copy of anything FlaK kept: only a clean file is looked for by its pixels. */
    @Test fun aFileWithItsOwnMetadataIsNoCleanCopy() {
        val kept = fixture("photo_gps.jpg")
        val raw = kept.readBytes()
        val at = latin(raw).indexOf("Pixel 10")
        assertTrue(at > 0)
        val camera = raw.copyOf().also { it[at + 7] = '1'.code.toByte() }
        val other = File(context.filesDir, "attached/camera.jpg").apply { parentFile!!.mkdirs(); writeBytes(camera) }
        assertTrue(latin(other.readBytes()).contains("GPS"))
        assertNull(SameBytes(listOf(kept.absolutePath)) { it }.of(other.absolutePath))
    }
}
