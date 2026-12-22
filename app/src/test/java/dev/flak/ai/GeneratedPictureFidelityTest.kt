package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.privacy.MetadataPolicy
import dev.flak.ai.network.ImageInput
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * IMG-139 (the user, 2026-11-15: «генератор повертає якісне фото, але FlaK погіршує його під час декодування, масштабування або
 * збереження» — check both ways). Measured on the user's 25 references and 20 delivered photos (docs/PHOTO_PIPELINE_TRACE.md):
 * a picture within the limits reaches the generator with its own pixels, and a generator's picture is kept with the pixels it
 * sent. Decoded with the real Android codecs (NATIVE graphics), never by comparing sizes alone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GeneratedPictureFidelityTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private fun bytes(name: String) = javaClass.getResourceAsStream("/fixtures/metadata/$name")!!.readBytes()

    private fun pixels(b: ByteArray): Pair<IntArray, Int> {
        val bitmap = BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })!!
        return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) } to bitmap.width
    }

    @Before @After fun defaults() = MetadataPolicy.apply(emptyMap())

    @Test fun aGeneratorsPictureIsStoredWithTheVeryPixelsItSent() = runBlocking {
        for ((name, mime) in listOf("photo_gps.jpg" to "image/jpeg", "image_meta.png" to "image/png", "image_meta.webp" to "image/webp")) {
            val sent = bytes(name)
            val url = "data:$mime;base64," + android.util.Base64.encodeToString(sent, android.util.Base64.NO_WRAP)
            val (_, file) = dev.flak.ai.domain.MediaStore(context).store(url)
            val (want, w) = pixels(sent)
            val (got, gw) = pixels(file.readBytes())
            assertEquals(name, w, gw)
            assertArrayEquals("$name: the stored picture is the one the generator sent, pixel for pixel", want, got)
            assertTrue("$name: no larger than sent — nothing re-encoded", file.length() <= sent.size)
        }
    }

    @Test fun downscaledOpaquePngStaysLosslessAfterResizingAndCaching() {
        val source = Bitmap.createBitmap(2304, 1152, Bitmap.Config.ARGB_8888)
        source.setHasAlpha(false)
        val row = IntArray(source.width) { if (it % 4 < 2) 0xff916153.toInt() else 0xff47362f.toInt() }
        for (y in 0 until source.height) source.setPixels(row, 0, row.size, 0, y, row.size, 1)
        val file = File(context.cacheDir, "opaque-wide.png")
        file.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        val expected = Bitmap.createScaledBitmap(source, 2048, 1024, true)
        val url = ImageInput.dataUrl("image/png|${file.path}")
        assertTrue(url.startsWith("data:image/png;base64,"))
        val sent = android.util.Base64.decode(url.substringAfter(','), android.util.Base64.DEFAULT)
        assertTrue(expected.sameAs(BitmapFactory.decodeByteArray(sent, 0, sent.size)))
        assertEquals(url, ImageInput.dataUrl("image/png|${file.path}"))
        assertTrue(source.sameAs(BitmapFactory.decodeFile(file.path)))
        ImageInput.evict(file)
    }

    @Test fun aReferenceWithinTheLimitsReachesTheGeneratorWithItsOwnPixels() {
        for (name in listOf("photo_gps.jpg", "image_meta.png", "image_meta.webp")) {
            val file = File(context.cacheDir, name).apply { writeBytes(bytes(name)) }
            val sent = ImageInput.prepare(file)
            assertFalse("$name is not re-encoded", sent.reencoded)
            assertArrayEquals("$name: the generator gets the reference's own pixels", pixels(file.readBytes()).first, pixels(sent.bytes).first)
        }
    }
}
