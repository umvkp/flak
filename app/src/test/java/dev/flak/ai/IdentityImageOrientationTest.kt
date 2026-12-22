package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.character.IdentityImage
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * IMG-140 (the user's «міняй як потрібно», 2026-11-15): a camera photo stored sideways with its turn in EXIF (orientation 6) is her
 * face reference as she stands. Android's detector finds only upright faces; shown the stored pixels on their side it found none
 * and the whole picture — her body and the room — went to the generator as «her face».
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class IdentityImageOrientationTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val detector = IdentityImage.detector
    private val check = IdentityImage.faceCheck

    @After fun restore() { IdentityImage.detector = detector; IdentityImage.faceCheck = check; IdentityImage.forgetFaces() }

    /** A portrait 600×800: red above (her face), blue below; stored turned a quarter left with EXIF «rotate 90° clockwise». */
    private fun sideways(): File {
        val upright = Bitmap.createBitmap(600, 800, Bitmap.Config.ARGB_8888)
        Canvas(upright).apply { drawColor(Color.BLUE); clipRect(0, 0, 600, 400); drawColor(Color.RED) }
        val stored = Bitmap.createBitmap(upright, 0, 0, 600, 800, Matrix().apply { postRotate(-90f) }, true)
        val file = File(context.cacheDir, "sideways.jpg")
        file.outputStream().use { stored.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        ExifInterface(file.absolutePath).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
        return file
    }

    @Test fun nativeHeadCropPreservesSinglePixelStrandsFromLargeSource() {
        val file = File(context.cacheDir, "fine-strands.png")
        val bitmap = Bitmap.createBitmap(4096, 1024, Bitmap.Config.ARGB_8888)
        val row = IntArray(4096) { if (it % 2 == 0) Color.WHITE else Color.BLACK }
        for (y in 0 until bitmap.height) bitmap.setPixels(row, 0, 4096, 0, y, 4096, 1)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        IdentityImage.detector = { b -> IdentityImage.Face(b.width / 2f, b.height / 2f, b.width / 32f) }
        val value = IdentityImage.forFace("image/png|${file.absolutePath}", context.cacheDir, head = true)
        val crop = BitmapFactory.decodeFile(value.substringAfter('|'))
        assertEquals(512, crop.width)
        assertTrue(kotlin.math.abs(Color.red(crop.getPixel(100, 100)) - Color.red(crop.getPixel(101, 100))) > 240)
        crop.recycle()
    }

    @Test fun separateFilesWithMatchingNameSizeAndTimestampNeverShareACrop() {
        val file = sideways()
        val second = File(context.cacheDir, "other/${file.name}").apply { parentFile!!.mkdirs() }
        file.copyTo(second, overwrite = true)
        second.setLastModified(file.lastModified())
        IdentityImage.detector = { b -> IdentityImage.Face(b.width / 2f, b.height * 0.2f, b.width * 0.12f) }
        fun prepared(f: File) = IdentityImage.forFace("image/jpeg|${f.absolutePath}", context.cacheDir)
        assertNotEquals(prepared(file), prepared(second))
        assertEquals(prepared(file), prepared(file))
    }

    @Test fun aSidewaysCameraPhotoIsCutToHerFaceAsSheStands() {
        val file = sideways()
        assertEquals(800, BitmapFactory.decodeFile(file.absolutePath).width) // stored on its side
        // Like Android's detector: a face only in an upright picture, the eyes in the red part.
        IdentityImage.detector = { b -> if (b.height > b.width) IdentityImage.Face(b.width / 2f, b.height * 0.2f, b.width * 0.12f) else null }
        val dir = File(context.cacheDir, "faces").apply { deleteRecursively() }
        val sent = IdentityImage.forFace("image/jpeg|${file.absolutePath}", dir)
        assertNotEquals("a face crop, never the whole picture", file.absolutePath, sent.substringAfter('|'))
        val crop = BitmapFactory.decodeFile(sent.substringAfter('|'))
        val centre = crop.getPixel(crop.width / 2, crop.height / 3)
        assertTrue("her face, as she stands: ${Integer.toHexString(centre)}", Color.red(centre) > 200 && Color.blue(centre) < 60)
    }

    @Test fun aSidewaysCameraPhotoIsSeenWithItsFace() {
        IdentityImage.faceCheck = { b -> b.height > b.width }
        assertEquals(true, IdentityImage.hasFace(sideways().absolutePath))
    }
}
