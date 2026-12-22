package dev.flak.ai.domain.photo

import android.graphics.BitmapFactory
import org.json.JSONObject
import kotlin.math.abs

/** Local telemetry only. A smooth scene or a sunset is not evidence of a failed photo. */
internal object FrameDetail {
    fun read(path: String): JSONObject? = runCatching {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (minOf(opts.outWidth, opts.outHeight) < 64) return null
        opts.inJustDecodeBounds = false
        while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize.coerceAtLeast(1) > 768)
            opts.inSampleSize = opts.inSampleSize.coerceAtLeast(1) * 2
        val b = BitmapFactory.decodeFile(path, opts) ?: return null
        try {
            val pixels = IntArray(b.width * b.height)
            b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
            measure(pixels, b.width, b.height)
        } finally {
            b.recycle()
        }
    }.getOrNull()

    fun measure(rgb: IntArray, w: Int, h: Int): JSONObject {
        require(w >= 6 && h >= 6 && w * h == rgb.size)
        fun y(i: Int): Int {
            val c = rgb[i]
            return ((c shr 16 and 255) * 3 + (c shr 8 and 255) * 6 + (c and 255)) / 10
        }
        var edges = 0L
        var redBlue = 0L
        var count = 0
        for (r in h / 6 until h - h / 6) for (c in w / 6 until w - w / 6) {
            val i = r * w + c
            edges += abs(4 * y(i) - y(i - 1) - y(i + 1) - y(i - w) - y(i + w))
            redBlue += (rgb[i] shr 16 and 255) - (rgb[i] and 255)
            count++
        }
        return JSONObject().put("sampleWidth", w).put("sampleHeight", h)
            .put("meanAbsLaplacian", edges.toDouble() / count).put("meanRedMinusBlue", redBlue.toDouble() / count)
    }
}
