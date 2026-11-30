package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dev.flak.ai.data.*
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.domain.character.SameBytes
import dev.flak.ai.domain.character.runPreflightInParallel
import dev.flak.ai.network.ImageInput
import dev.flak.ai.testing.FakeCredentials
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = HiltTestApplication::class, sdk = [36])
class PhotoSafeSpeedupsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    @BindValue @JvmField val credentials: Credentials = FakeCredentials(ApplicationProvider.getApplicationContext())

    @Inject lateinit var dao: LumaDao
    @Inject lateinit var characters: CharacterDao

    private val originalDetector = IdentityImage.detector
    private val dir = File(System.getProperty("java.io.tmpdir"), "photo-speedups-" + System.nanoTime()).apply { mkdirs() }

    @Before
    fun setUp() {
        hilt.inject()
        ImageInput.clearJpegCache()
        IdentityImage.forgetFaces()
    }

    @After
    fun tearDown() {
        IdentityImage.detector = originalDetector
        IdentityImage.forgetFaces()
        ImageInput.clearJpegCache()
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
        println("[bench] asJpeg coldMs=${coldNs / 1_000_000.0} warm8TotalMs=${warmTotalNs / 1_000_000.0} encodeCalls=${ImageInput.jpegEncodeCount.get()}")
        assertEquals("Identical PNG payload must only encode once", 1, ImageInput.jpegEncodeCount.get())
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

    @Test
    fun sameBytesScopesToCurrentCharacterPhotosOnly() = runBlocking {
        val charA = Character(id = "char-a", name = "A")
        val charB = Character(id = "char-b", name = "B")
        characters.save(charA)
        characters.save(charB)

        val sharedBytes = pngBytes(64)
        val refA = File(dir, "ref_a.png").apply { writeBytes(sharedBytes) }

        suspend fun seedImage(id: String, charId: String, bytes: ByteArray) {
            val f = File(dir, "$id.png").apply { writeBytes(bytes) }
            dao.save(GeneratedImage(id = id, path = f.absolutePath, prompt = "p", model = "m", metadata = "{}"))
            characters.save(CharacterPhoto(imageId = id, characterId = charId, photoType = "PORTRAIT"))
        }

        seedImage("img-a1", charA.id, sharedBytes)
        seedImage("img-a2", charA.id, sharedBytes.copyOf().also { it[10] = (it[10] + 1).toByte() })
        repeat(150) { idx ->
            seedImage("img-b-$idx", charB.id, byteArrayOf(idx.toByte(), 1, 2, 3) + sharedBytes.copyOfRange(0, 32))
        }

        val allStart = System.nanoTime()
        val allPaths = dao.generatedImagePaths()
        val matchAll = SameBytes(allPaths) { it }.of(refA.absolutePath)
        val allMs = (System.nanoTime() - allStart) / 1_000_000.0

        val scopedStart = System.nanoTime()
        val scopedPaths = dao.generatedImagePathsForCharacter(charA.id)
        val matchScoped = SameBytes(scopedPaths) { it }.of(refA.absolutePath)
        val scopedMs = (System.nanoTime() - scopedStart) / 1_000_000.0

        println("[bench] sameBytes allPaths=${allPaths.size} allMs=$allMs scopedPaths=${scopedPaths.size} scopedMs=$scopedMs")
        assertEquals(2, scopedPaths.size)
        assertTrue(allPaths.size >= 152)
        assertNotNull(matchAll)
        assertNotNull(matchScoped)
    }

    @Test
    fun englishLookRunsInParallelWithFaceAndSameBytes() = runBlocking {
        val started = System.nanoTime()
        val (a, b, c) = runPreflightInParallel(
            first = { delay(150L); "english-look" },
            second = { delay(150L); "faces-checked" },
            third = { delay(150L); "same-bytes-checked" },
        )
        val parallelMs = (System.nanoTime() - started) / 1_000_000.0
        println("[bench] preflight sequentialEstMs=450 parallelMs=$parallelMs")
        assertEquals("english-look", a)
        assertEquals("faces-checked", b)
        assertEquals("same-bytes-checked", c)
        assertTrue("Expected parallel preflight (${parallelMs}ms) well below 350ms sequential time (450ms)", parallelMs < 350.0)
    }
}
