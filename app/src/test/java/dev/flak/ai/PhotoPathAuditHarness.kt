package dev.flak.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.domain.character.IdentityImage
import dev.flak.ai.network.ImageInput
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs
import kotlin.math.log10

/**
 * A measuring tool, not a regression test: runs FlaK's own reference preparation and Coil's display decode on real pictures
 * under `FLAK_PHOTO_AUDIT` (a private folder with `refs/`, `gen/` and `faces.tsv`) and writes `report.tsv` there. Skipped
 * without the folder. The pictures never enter the repository.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoPathAuditHarness {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val dir = System.getenv("FLAK_PHOTO_AUDIT")?.let(::File)

    private fun pixels(b: Bitmap): IntArray = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private fun psnr(a: Bitmap, b: Bitmap): Double {
        require(a.width == b.width && a.height == b.height) { "${a.width}x${a.height} vs ${b.width}x${b.height}" }
        val pa = pixels(a); val pb = pixels(b); var se = 0.0
        for (i in pa.indices) for (s in intArrayOf(16, 8, 0)) { val d = ((pa[i] shr s) and 255) - ((pb[i] shr s) and 255); se += d * d }
        val mse = se / (pa.size * 3.0)
        return if (mse == 0.0) 99.0 else 10 * log10(255.0 * 255.0 / mse)
    }

    /** Mean absolute Laplacian of luma: fine detail, and also the false detail aliasing adds. */
    private fun detail(b: Bitmap): Double {
        val p = pixels(b); val w = b.width; val h = b.height
        fun y(i: Int) = 0.299 * ((p[i] shr 16) and 255) + 0.587 * ((p[i] shr 8) and 255) + 0.114 * (p[i] and 255)
        var sum = 0.0; var n = 0
        for (yy in 1 until h - 1) for (xx in 1 until w - 1) { val i = yy * w + xx; sum += abs(4 * y(i) - y(i - 1) - y(i + 1) - y(i - w) - y(i + w)); n++ }
        return sum / n
    }

    /** The ideal downscale: every output pixel the average of the source area it covers (box filter with fractional edges). */
    private fun area(src: Bitmap, w: Int, h: Int): Bitmap {
        val p = pixels(src); val sw = src.width; val sh = src.height
        val out = IntArray(w * h); val fx = sw.toDouble() / w; val fy = sh.toDouble() / h
        for (oy in 0 until h) {
            val y0 = oy * fy; val y1 = y0 + fy
            for (ox in 0 until w) {
                val x0 = ox * fx; val x1 = x0 + fx
                var r = 0.0; var g = 0.0; var bl = 0.0; var wt = 0.0
                var sy = y0.toInt()
                while (sy < y1 && sy < sh) {
                    val wy = minOf(y1, sy + 1.0) - maxOf(y0, sy.toDouble())
                    var sx = x0.toInt()
                    while (sx < x1 && sx < sw) {
                        val wx = minOf(x1, sx + 1.0) - maxOf(x0, sx.toDouble()); val c = p[sy * sw + sx]; val k = wx * wy
                        r += ((c shr 16) and 255) * k; g += ((c shr 8) and 255) * k; bl += (c and 255) * k; wt += k; sx++
                    }
                    sy++
                }
                out[oy * w + ox] = (0xFF shl 24) or ((r / wt).toInt() shl 16) or ((g / wt).toInt() shl 8) or (bl / wt).toInt()
            }
        }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun decode(f: File) = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })!!

    @Test
    fun measure() {
        assumeTrue(dir?.isDirectory == true)
        val report = StringBuilder("kind\tfile\tstage\tvalue\n")
        fun row(vararg v: Any) { report.append(v.joinToString("\t")).append('\n') }
        val faces = File(dir, "faces.tsv").readLines().mapNotNull { l -> l.split('\t').takeIf { it.size >= 5 && it[2].toIntOrNull() != null }?.let { it[0] to IdentityImage.Face(it[2].toFloat(), it[3].toFloat(), it[4].toFloat()) } }.toMap()

        // 1. References: what ImageInput.prepare sends, and the face crop FlaK makes.
        File(dir, "refs").listFiles()!!.sorted().forEach { f ->
            val original = f.readBytes()
            val p = ImageInput.prepare(f)
            row("ref", f.name, "original", "${original.size} B")
            row("ref", f.name, "sent", "${p.mime} ${p.width}x${p.height} ${p.bytes.size} B reencoded=${p.reencoded} bytesIdentical=${p.bytes.contentEquals(original)}")
            val a = decode(f); val b = BitmapFactory.decodeByteArray(p.bytes, 0, p.bytes.size)
            if (a.width == b.width && a.height == b.height) row("ref", f.name, "sentPixelsPSNR", "%.2f".format(psnr(a, b)))
            else row("ref", f.name, "sentPixelsPSNR", "resized ${a.width}x${a.height}->${b.width}x${b.height} PSNR-vs-area %.2f".format(psnr(area(a, b.width, b.height), b)))
            val face = faces["refs/${f.name}"] ?: return@forEach
            val small = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply {
                inSampleSize = Integer.highestOneBit((maxOf(a.width, a.height) / 1024).coerceAtLeast(1)) })!!
            val k = small.width.toFloat() / a.width
            IdentityImage.detector = { IdentityImage.Face(face.midX * k, face.midY * k, face.eyesDistance * k) }
            val cache = File(context.cacheDir, "audit").apply { deleteRecursively(); mkdirs() }
            val value = IdentityImage.forFace("image/x|${f.absolutePath}", cache)
            val cropFile = File(value.substringAfter('|'))
            if (cropFile == f) { row("face", f.name, "crop", "none (whole picture sent)"); return@forEach }
            val rect = IdentityImage.region(a.width, a.height, face)!!
            val exact = IdentityImage.atLeastMinSide(Bitmap.createBitmap(a, rect.left, rect.top, rect.width(), rect.height()))
            val sentCrop = decode(cropFile)
            row("face", f.name, "crop", "${rect.width()}x${rect.height()} -> ${sentCrop.width}x${sentCrop.height} upscale=%.2f jpeg=${cropFile.length()} B".format(sentCrop.width.toFloat() / rect.width()))
            row("face", f.name, "cropJpegPSNR", "%.2f".format(psnr(exact, sentCrop)))
            val again = ImageInput.prepare(cropFile)
            row("face", f.name, "cropSent", "reencoded=${again.reencoded} bytesIdentical=${again.bytes.contentEquals(cropFile.readBytes())}")
        }

        // 2. Display: Coil 2.7's BitmapFactoryDecoder, as it decides for a FIT box — inSampleSize = the larger power of two that keeps
        // the decoded side ≥ the box (DecodeUtils.calculateInSampleSize), then a filtered scale to the box (inDensity) — for the chat
        // card (945 px square on Pixel 10) and the full-screen viewer (1080x2424). Coil itself hangs under runBlocking here.
        File(dir, "gen").listFiles()!!.sorted().forEach { f ->
            val full = decode(f)
            row("gen", f.name, "file", "${full.width}x${full.height} ${f.length()} B detail=%.2f".format(detail(full)))
            for ((label, box) in listOf("card" to (945 to 945), "viewer" to (1080 to 2424))) {
                val sw = Integer.highestOneBit((full.width / box.first).coerceAtLeast(1))
                val sh = Integer.highestOneBit((full.height / box.second).coerceAtLeast(1))
                val sample = maxOf(sw, sh)
                val sampled = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 })!!
                val s = minOf(box.first.toFloat() / full.width, box.second.toFloat() / full.height).coerceAtMost(1f)
                val w = Math.round(full.width * s); val h = Math.round(full.height * s)
                val onScreen = if (sampled.width == w && sampled.height == h) sampled else Bitmap.createScaledBitmap(sampled, w, h, true)
                val ideal = area(full, w, h)
                val bilinearFromFull = Bitmap.createScaledBitmap(full, w, h, true)
                row("gen", f.name, label, "inSampleSize $sample -> ${sampled.width}x${sampled.height} shown ${w}x$h PSNR-vs-area %.2f detail %.2f (area %.2f; bilinear-from-full PSNR %.2f detail %.2f)".format(
                    psnr(ideal, onScreen), detail(onScreen), detail(ideal), psnr(ideal, bilinearFromFull), detail(bilinearFromFull)))
            }
        }
        File(dir, "report.tsv").writeText(report.toString())
    }
}
