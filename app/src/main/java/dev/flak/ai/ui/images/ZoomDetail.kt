package dev.flak.ai.ui.images

import android.graphics.Bitmap
import coil.size.Size
import coil.transform.Transformation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

/** Small luminance correction on the decoded view only. Leave shadows, highlights and strong edges alone. */
internal object ZoomDetail : Transformation {
    override val cacheKey = "flak.zoomDetail.v1"

    internal fun adjust(pixel: Int, adjacentLumaSum: Int): Int {
        val y = luma(pixel)
        if (y !in 32..223 || pixel ushr 24 != 255) return pixel
        val edge = y * 4 - adjacentLumaSum
        if (abs(edge) < 12 || abs(edge) > 128) return pixel
        val delta = (edge / 10).coerceIn(-6, 6)
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        if (minOf(r, g, b) + delta < 0 || maxOf(r, g, b) + delta > 255) return pixel
        return pixel + delta * 0x010101
    }

    private fun luma(c: Int) = ((c ushr 16 and 255) * 77 + (c ushr 8 and 255) * 150 + (c and 255) * 29) ushr 8

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val w = input.width
        val h = input.height
        if (minOf(w, h) < 64 || maxOf(w, h) > 3072 || w.toLong() * h > 5_000_000 ||
            input.config != Bitmap.Config.ARGB_8888 || input.colorSpace?.isSrgb != true) return input
        val result = input.copy(Bitmap.Config.ARGB_8888, true) ?: return input
        val rows = Array(3) { IntArray(w) }
        val line = IntArray(w)
        val ctx = currentCoroutineContext()
        for (i in 0 until h) {
            ctx.ensureActive()
            input.getPixels(rows[i % 3], 0, w, 0, i, w, 1)
            if (i < 2) continue
            val top = rows[(i - 2) % 3]
            val mid = rows[(i - 1) % 3]
            val bottom = rows[i % 3]
            line[0] = mid[0]
            line[w - 1] = mid[w - 1]
            for (x in 1 until w - 1) {
                line[x] = adjust(mid[x], luma(mid[x - 1]) + luma(mid[x + 1]) + luma(top[x]) + luma(bottom[x]))
            }
            result.setPixels(line, 0, w, 0, i - 1, w, 1)
        }
        return result
    }
}
