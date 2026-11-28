package dev.flak.ai.domain.character

import android.graphics.Bitmap
import android.graphics.Color
import java.io.File

/**
 * VEN-07: Venice's multi-edit changes its first image and lays the rest over it. A new photo is drawn on an empty canvas of its own
 * shape — a flat mid-grey, so the model takes nothing of it but the frame — never on her face crop.
 */
object NewPhotoCanvas {
    internal const val LONG_SIDE = 2048

    /** «mime|path» of the canvas for [aspect] («3:4», «16:9»; anything else is 3:4), written once into [dir]. */
    fun of(aspect: String, dir: File): String {
        val (w, h) = sides(aspect)
        val file = File(dir, "new-photo-canvas-${w}x$h.png")
        if (!file.isFile || file.length() == 0L) {
            dir.mkdirs()
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(128, 128, 128)) }
            val tmp = File(dir, file.name + ".tmp")
            tmp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            tmp.renameTo(file)
        }
        return "image/png|${file.absolutePath}"
    }

    /** Width and height for [aspect], the long side [LONG_SIDE], both at least 256 (Venice asks for 65 536 pixels or more). */
    internal fun sides(aspect: String): Pair<Int, Int> {
        val parts = aspect.split(':').mapNotNull { it.trim().toDoubleOrNull() }.takeIf { it.size == 2 && it[0] > 0 && it[1] > 0 } ?: listOf(3.0, 4.0)
        val (a, b) = parts
        return if (a >= b) LONG_SIDE to maxOf(256, Math.round(LONG_SIDE * b / a).toInt()) else maxOf(256, Math.round(LONG_SIDE * a / b).toInt()) to LONG_SIDE
    }
}
