package dev.flak.ai.domain.visual

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe decoded aspect ratio (`width / height`) cache keyed by path, file size, and mtime.
 * Pre-warmed on Dispatchers.IO when persisting provider outputs or loading chat history so Compose
 * containers measure to the exact aspect ratio synchronously without zero-to-actual size jumps.
 */
object MediaBoundsCache {
    private val ratios = ConcurrentHashMap<String, Float>()

    private fun keyOf(file: File): String? =
        if (file.isFile) "${file.absolutePath}:${file.length()}:${file.lastModified()}" else null

    /** Returns an already-cached ratio without touching the filesystem beyond stat metadata. */
    fun cachedRatio(path: String): Float? {
        val k = keyOf(File(path)) ?: return null
        return ratios[k]
    }

    /** Stores known positive pixel dimensions in the cache using EXIF-adjusted bounds when invoked with upright sizes. */
    fun putRatio(path: String, width: Int, height: Int): Float? {
        if (width <= 0 || height <= 0) return null
        val k = keyOf(File(path)) ?: return null
        val ratio = (width.toFloat() / height).coerceIn(0.25f, 4f)
        ratios[k] = ratio
        return ratio
    }

    /** Decodes image header bounds + EXIF orientation on caller's background thread and caches the ratio. */
    fun measureAndCache(path: String): Float? {
        val file = File(path)
        val k = keyOf(file) ?: return null
        ratios[k]?.let { return it }
        return runCatching {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, opts)
            if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
            val orient = ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            val rotated = orient == ExifInterface.ORIENTATION_ROTATE_90 ||
                orient == ExifInterface.ORIENTATION_ROTATE_270 ||
                orient == ExifInterface.ORIENTATION_TRANSPOSE ||
                orient == ExifInterface.ORIENTATION_TRANSVERSE
            val w = if (rotated) opts.outHeight else opts.outWidth
            val h = if (rotated) opts.outWidth else opts.outHeight
            val r = (w.toFloat() / h).coerceIn(0.25f, 4f)
            ratios[k] = r
            r
        }.getOrNull()
    }

    private val ratioTokenRx = Regex("(?iu)(?<![0-9.])(16:9|9:16|4:3|3:4|3:2|2:3|4:5|5:4|1:1)(?![0-9.])")
    private val landscapeHintRx = Regex("(?iu)(?<![\\p{L}])(landscape|wide[- ]?shot|panoram\\p{L}*|widescreen|горизонтальн\\p{L}*|альбомн\\p{L}*|панорам\\p{L}*)(?![\\p{L}])")
    private val squareHintRx = Regex("(?iu)(?<![\\p{L}])(square|квадрат\\p{L}*)(?![\\p{L}])")

    /** Parses a literal `"W:H"` ratio string (or numeric ratio) to float width/height. */
    fun parseAspectRatio(raw: String?, default: Float = 0.75f): Float {
        val text = raw?.trim().orEmpty()
        if (text.isBlank()) return default
        val token = ratioTokenRx.find(text)?.groupValues?.get(1) ?: text
        if (':' in token) {
            val parts = token.split(':')
            val w = parts.getOrNull(0)?.trim()?.toFloatOrNull()
            val h = parts.getOrNull(1)?.trim()?.toFloatOrNull()
            if (w != null && h != null && w > 0f && h > 0f) return (w / h).coerceIn(0.25f, 4f)
        }
        return text.toFloatOrNull()?.takeIf { it > 0f }?.coerceIn(0.25f, 4f) ?: default
    }

    /** Resolves expected frame aspect ratio before provider delivery so the loading canvas matches the target shape. */
    fun expectedAspectRatio(userText: String?, explicitRatio: String? = null, intentName: String? = null): Float {
        if (!explicitRatio.isNullOrBlank()) return parseAspectRatio(explicitRatio)
        val asked = userText.orEmpty()
        if (ratioTokenRx.containsMatchIn(asked)) return parseAspectRatio(asked)
        if (squareHintRx.containsMatchIn(asked)) return 1f
        if (landscapeHintRx.containsMatchIn(asked) || intentName == "ENVIRONMENT") return 4f / 3f
        return 0.75f
    }

    fun clear() = ratios.clear()
}
