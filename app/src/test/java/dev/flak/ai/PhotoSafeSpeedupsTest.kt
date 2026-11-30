package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.network.ImageInput
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class PhotoSafeSpeedupsTest {
    private val originalDetector = IdentityImage.detector
    private val dir = File(System.getProperty("java.io.tmpdir"), "photo-speedups-" + System.nanoTime()).apply { mkdirs() }

    @Before
    fun setUp() {
        IdentityImage.forgetFaces()
    }

    @After
    fun tearDown() {
        IdentityImage.detector = originalDetector
        IdentityImage.forgetFaces()
        dir.deleteRecursively()
    }

    private fun pngDataUrl(size: Int = 768): String {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(190, 145, 120))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun pngBytes(size: Int = 256): ByteArray {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(180, 150, 130))
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        bmp.recycle()
        return out.toByteArray()
    }

    @Test
    fun asJpegCachesByContentSha256AndMeasuresSpeedup() {
        val url = pngDataUrl()
        val coldStart = System.nanoTime()
        val first = ImageInput.asJpeg(url)
        val coldNs = (System.nanoTime() - coldStart).coerceAtLeast(1L)
        assertTrue(first.startsWith("data:image/jpeg;base64,"))

        val warmStart = System.nanoTime()
        repeat(8) {
            val copy = String(url.toCharArray())
            assertEquals(first, ImageInput.asJpeg(copy))
        }
        val warmTotalNs = System.nanoTime() - warmStart
        println("[bench] asJpeg coldMs=${coldNs / 1_000_000.0} warm8TotalMs=${warmTotalNs / 1_000_000.0}")
        assertTrue(
            "Expected 8 cached asJpeg calls (${warmTotalNs / 1_000_000.0} ms) to be well under 2x single cold encode (${coldNs / 1_000_000.0} ms)",
            warmTotalNs < coldNs * 2,
        )
    }

    @Test
    fun identityImageFaceScoreCachesByFileSha256AcrossCopiedPaths() {
        val bytes = pngBytes()
        val fileA = File(dir, "face_a.png").apply { writeBytes(bytes) }
        val fileB = File(dir, "face_b.png").apply {
            writeBytes(bytes)
            setLastModified(fileA.lastModified() + 10_000L)
        }
        val calls = AtomicInteger(0)
        IdentityImage.detector = {
            Thread.sleep(45L)
            calls.incrementAndGet()
            IdentityImage.Face(128f, 128f, 40f)
        }
        val coldStart = System.nanoTime()
        val scoreA = IdentityImage.faceScore(fileA.absolutePath)
        val coldMs = (System.nanoTime() - coldStart) / 1_000_000.0

        val warmStart = System.nanoTime()
        val scoreB = IdentityImage.faceScore(fileB.absolutePath)
        val warmMs = (System.nanoTime() - warmStart) / 1_000_000.0

        println("[bench] faceScore coldMs=$coldMs cachedCopyMs=$warmMs detectorCalls=${calls.get()}")
        assertTrue("Detected face score should be positive", scoreA > 0)
        assertEquals(scoreA, scoreB)
        assertEquals("Identical file bytes at a copied path must hit SHA-256 face cache", 1, calls.get())
    }
}
