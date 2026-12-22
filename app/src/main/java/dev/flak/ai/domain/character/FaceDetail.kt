package dev.flak.ai.domain.character

import kotlin.math.abs

/** Compare edge strength around the eyes at a common scale. No biometric templates or stored pixels. */
internal object FaceDetail {
    fun score(nativeEyes: Int, x: Float, y: Float, distance: Float, width: Int, height: Int, pixel: (Int, Int) -> Int): Int {
        if (distance < 12 || nativeEyes <= 0) return nativeEyes
        var detail = 0
        var count = 0
        fun luma(rgb: Int) = ((rgb shr 16 and 255) * 3 + (rgb shr 8 and 255) * 6 + (rgb and 255)) / 10
        val step = (distance / 40).toInt().coerceAtLeast(1)
        for (row in -12..24) for (col in -32..32) {
            val px = (x + col * distance / 40).toInt()
            val py = (y + row * distance / 40).toInt()
            if (px !in step until width - step || py !in step until height - step) continue
            val dx = abs(luma(pixel(px + step, py)) - luma(pixel(px - step, py)))
            val dy = abs(luma(pixel(px, py + step)) - luma(pixel(px, py - step)))
            detail += maxOf(dx, dy).coerceAtMost(48)
            count++
        }
        if (count < 1200) return nativeEyes
        // Bounded influence so sharpening or noise cannot promote a tiny face over a clear close portrait.
        val quality = (detail.toFloat() / count / 18f).coerceIn(0f, 1f)
        return (nativeEyes * (0.70f + 0.30f * quality)).toInt().coerceAtLeast(1)
    }
}
