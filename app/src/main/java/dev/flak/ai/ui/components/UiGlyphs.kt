package dev.flak.ai.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** FlaK's own 24-unit outline family for the shared navigation and message controls. */
object UiGlyphs {
    private val ink = SolidColor(Color.Black)

    private fun PathBuilder.oval(cx: Float, cy: Float, rx: Float, ry: Float) {
        val k = 0.5523f
        moveTo(cx + rx, cy)
        curveTo(cx + rx, cy + ry * k, cx + rx * k, cy + ry, cx, cy + ry)
        curveTo(cx - rx * k, cy + ry, cx - rx, cy + ry * k, cx - rx, cy)
        curveTo(cx - rx, cy - ry * k, cx - rx * k, cy - ry, cx, cy - ry)
        curveTo(cx + rx * k, cy - ry, cx + rx, cy - ry * k, cx + rx, cy)
        close()
    }

    private fun glyph(name: String, draw: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
            path(
                fill = null,
                stroke = ink,
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
                pathBuilder = draw,
            )
        }.build()

    val menu by lazy { glyph("FlaKMenu") {
        moveTo(4f, 8f); lineTo(20f, 8f)
        moveTo(4f, 16f); lineTo(14f, 16f)
    } }
    val back by lazy { glyph("FlaKBack") {
        moveTo(19f, 12f); lineTo(5f, 12f)
        moveTo(12f, 5f); lineTo(5f, 12f); lineTo(12f, 19f)
    } }
    val search by lazy { glyph("FlaKSearch") {
        moveTo(18f, 18f); lineTo(21f, 21f)
        moveTo(19f, 10.5f); curveTo(19f, 15.2f, 15.2f, 19f, 10.5f, 19f)
        curveTo(5.8f, 19f, 2f, 15.2f, 2f, 10.5f)
        curveTo(2f, 5.8f, 5.8f, 2f, 10.5f, 2f)
        curveTo(15.2f, 2f, 19f, 5.8f, 19f, 10.5f)
    } }
    val compose by lazy { glyph("FlaKCompose") {
        moveTo(13f, 4f); lineTo(6f, 4f); quadTo(4f, 4f, 4f, 6f)
        lineTo(4f, 18f); quadTo(4f, 20f, 6f, 20f)
        lineTo(18f, 20f); quadTo(20f, 20f, 20f, 18f); lineTo(20f, 12f)
        moveTo(10f, 14f); lineTo(10.8f, 10.8f); lineTo(18.6f, 3f)
        quadTo(19.5f, 2.1f, 20.4f, 3f); lineTo(21f, 3.6f)
        quadTo(21.9f, 4.5f, 21f, 5.4f); lineTo(13.2f, 13.2f)
        close()
    } }
    val more by lazy { glyph("FlaKMore") {
        moveTo(12f, 5f); lineTo(12f, 5.1f)
        moveTo(12f, 12f); lineTo(12f, 12.1f)
        moveTo(12f, 19f); lineTo(12f, 19.1f)
    } }
    val copy by lazy { glyph("FlaKCopy") {
        moveTo(8f, 7f); lineTo(18f, 7f); quadTo(20f, 7f, 20f, 9f)
        lineTo(20f, 19f); quadTo(20f, 21f, 18f, 21f)
        lineTo(8f, 21f); quadTo(6f, 21f, 6f, 19f)
        lineTo(6f, 9f); quadTo(6f, 7f, 8f, 7f); close()
        moveTo(16f, 7f); lineTo(16f, 5f); quadTo(16f, 3f, 14f, 3f)
        lineTo(5f, 3f); quadTo(3f, 3f, 3f, 5f)
        lineTo(3f, 15f); quadTo(3f, 17f, 6f, 17f)
    } }
    val share by lazy { glyph("FlaKShare") {
        moveTo(7.2f, 11f); lineTo(16.8f, 6f)
        moveTo(7.2f, 13f); lineTo(16.8f, 18f)
        moveTo(7.5f, 12f); curveTo(7.5f, 15.3f, 2.5f, 15.3f, 2.5f, 12f)
        curveTo(2.5f, 8.7f, 7.5f, 8.7f, 7.5f, 12f)
        moveTo(21.5f, 5f); curveTo(21.5f, 8.3f, 16.5f, 8.3f, 16.5f, 5f)
        curveTo(16.5f, 1.7f, 21.5f, 1.7f, 21.5f, 5f)
        moveTo(21.5f, 19f); curveTo(21.5f, 22.3f, 16.5f, 22.3f, 16.5f, 19f)
        curveTo(16.5f, 15.7f, 21.5f, 15.7f, 21.5f, 19f)
    } }
    val regenerate by lazy { glyph("FlaKRegenerate") {
        moveTo(20f, 9f); curveTo(18.8f, 5.5f, 15.9f, 3.5f, 12f, 3.5f)
        curveTo(8.7f, 3.5f, 5.9f, 5.3f, 4.5f, 8f)
        moveTo(4.5f, 5f); lineTo(4.5f, 8.5f); lineTo(8f, 8.5f)
        moveTo(4f, 15f); curveTo(5.2f, 18.5f, 8.1f, 20.5f, 12f, 20.5f)
        curveTo(15.3f, 20.5f, 18.1f, 18.7f, 19.5f, 16f)
        moveTo(19.5f, 19f); lineTo(19.5f, 15.5f); lineTo(16f, 15.5f)
    } }
    val folder by lazy { glyph("FlaKFolder") {
        moveTo(3f, 8f); lineTo(3f, 18f); quadTo(3f, 20f, 5f, 20f)
        lineTo(19f, 20f); quadTo(21f, 20f, 21f, 18f)
        lineTo(21f, 7f); quadTo(21f, 5f, 19f, 5f)
        lineTo(10f, 5f); lineTo(8f, 3.5f); lineTo(5f, 3.5f)
        quadTo(3f, 3.5f, 3f, 5.5f); close()
        moveTo(3f, 9f); lineTo(21f, 9f)
    } }
    val image by lazy { glyph("FlaKImage") {
        moveTo(5f, 4f); lineTo(19f, 4f); quadTo(21f, 4f, 21f, 6f)
        lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f)
        lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f)
        lineTo(3f, 6f); quadTo(3f, 4f, 5f, 4f); close()
        oval(16.5f, 8.5f, 1.5f, 1.5f)
        moveTo(4f, 17f); lineTo(9f, 12f); lineTo(12f, 15f)
        lineTo(15f, 12f); lineTo(20f, 17f)
    } }
    val library by lazy { glyph("FlaKLibrary") {
        moveTo(4f, 4f); lineTo(7f, 4f); quadTo(8f, 4f, 8f, 5f)
        lineTo(8f, 19f); quadTo(8f, 20f, 7f, 20f); lineTo(4f, 20f)
        quadTo(3f, 20f, 3f, 19f); lineTo(3f, 5f); quadTo(3f, 4f, 4f, 4f); close()
        moveTo(11f, 4f); lineTo(14f, 4f); quadTo(15f, 4f, 15f, 5f)
        lineTo(15f, 19f); quadTo(15f, 20f, 14f, 20f); lineTo(11f, 20f)
        quadTo(10f, 20f, 10f, 19f); lineTo(10f, 5f); quadTo(10f, 4f, 11f, 4f); close()
        moveTo(17f, 5f); lineTo(20f, 4f); lineTo(22f, 19f); lineTo(19f, 20f); close()
    } }
    val agent by lazy { glyph("FlaKAgent") {
        moveTo(5f, 8f); lineTo(19f, 8f); quadTo(21f, 8f, 21f, 10f)
        lineTo(21f, 18f); quadTo(21f, 20f, 19f, 20f)
        lineTo(5f, 20f); quadTo(3f, 20f, 3f, 18f)
        lineTo(3f, 10f); quadTo(3f, 8f, 5f, 8f); close()
        moveTo(12f, 8f); lineTo(12f, 4f); oval(12f, 3f, 1f, 1f)
        oval(8f, 13f, 0.6f, 0.6f); oval(16f, 13f, 0.6f, 0.6f)
        moveTo(9f, 17f); lineTo(15f, 17f)
    } }
    val character by lazy { glyph("FlaKCharacter") {
        oval(12f, 8f, 4f, 4f)
        moveTo(3.5f, 20f); curveTo(3.5f, 16f, 7f, 14f, 12f, 14f)
        curveTo(17f, 14f, 20.5f, 16f, 20.5f, 20f)
        quadTo(20.5f, 21f, 19.5f, 21f); lineTo(4.5f, 21f)
        quadTo(3.5f, 21f, 3.5f, 20f)
    } }
    val research by lazy { glyph("FlaKResearch") {
        moveTo(3f, 5f); quadTo(7f, 3f, 11f, 5f); lineTo(11f, 19f)
        quadTo(7f, 17f, 3f, 19f); close()
        moveTo(11f, 5f); quadTo(15f, 3f, 19f, 5f); lineTo(19f, 12f)
        moveTo(11f, 19f); quadTo(14f, 17f, 17f, 18f)
        oval(18f, 17f, 3f, 3f); moveTo(20.3f, 19.3f); lineTo(22f, 21f)
    } }
    val chat by lazy { glyph("FlaKChat") {
        moveTo(5f, 4f); lineTo(19f, 4f); quadTo(21f, 4f, 21f, 6f)
        lineTo(21f, 16f); quadTo(21f, 18f, 19f, 18f)
        lineTo(9f, 18f); lineTo(4f, 21f); lineTo(4f, 18f)
        quadTo(3f, 17.5f, 3f, 16f); lineTo(3f, 6f)
        quadTo(3f, 4f, 5f, 4f); close()
    } }
    val sliders by lazy { glyph("FlaKSliders") {
        moveTo(3f, 6f); lineTo(21f, 6f)
        moveTo(3f, 12f); lineTo(21f, 12f)
        moveTo(3f, 18f); lineTo(21f, 18f)
        moveTo(8f, 3.5f); lineTo(8f, 8.5f)
        moveTo(16f, 9.5f); lineTo(16f, 14.5f)
        moveTo(10f, 15.5f); lineTo(10f, 20.5f)
    } }
    val appearance by lazy { glyph("FlaKAppearance") {
        oval(12f, 12f, 4f, 4f)
        moveTo(12f, 2f); lineTo(12f, 4f)
        moveTo(12f, 20f); lineTo(12f, 22f)
        moveTo(2f, 12f); lineTo(4f, 12f)
        moveTo(20f, 12f); lineTo(22f, 12f)
        moveTo(4.9f, 4.9f); lineTo(6.4f, 6.4f)
        moveTo(17.6f, 17.6f); lineTo(19.1f, 19.1f)
        moveTo(19.1f, 4.9f); lineTo(17.6f, 6.4f)
        moveTo(6.4f, 17.6f); lineTo(4.9f, 19.1f)
    } }
    val key by lazy { glyph("FlaKKey") {
        oval(8f, 9f, 4f, 4f)
        moveTo(11f, 12f); lineTo(20f, 21f)
        moveTo(16f, 17f); lineTo(18f, 15f)
        moveTo(18f, 19f); lineTo(20f, 17f)
    } }
    val models by lazy { glyph("FlaKModels") {
        for (x in listOf(4f, 13f)) for (y in listOf(4f, 13f)) {
            moveTo(x, y); lineTo(x + 6f, y); lineTo(x + 6f, y + 6f)
            lineTo(x, y + 6f); close()
        }
    } }
    val storage by lazy { glyph("FlaKStorage") {
        moveTo(4f, 4f); lineTo(20f, 4f); lineTo(20f, 9f)
        lineTo(4f, 9f); close()
        moveTo(5f, 9f); lineTo(5f, 19f); quadTo(5f, 21f, 7f, 21f)
        lineTo(17f, 21f); quadTo(19f, 21f, 19f, 19f); lineTo(19f, 9f)
        moveTo(9f, 14f); lineTo(15f, 14f)
    } }
    val shield by lazy { glyph("FlaKShield") {
        moveTo(12f, 2f); lineTo(20f, 5f); lineTo(20f, 12f)
        curveTo(20f, 17f, 17f, 20f, 12f, 22f)
        curveTo(7f, 20f, 4f, 17f, 4f, 12f)
        lineTo(4f, 5f); close()
        moveTo(9f, 12f); lineTo(11f, 14f); lineTo(15f, 10f)
    } }
    val trash by lazy { glyph("FlaKTrash") {
        moveTo(4f, 6f); lineTo(20f, 6f)
        moveTo(9f, 6f); lineTo(9f, 4f); lineTo(15f, 4f); lineTo(15f, 6f)
        moveTo(6f, 6f); lineTo(7f, 20f); quadTo(7f, 21f, 8f, 21f)
        lineTo(16f, 21f); quadTo(17f, 21f, 17f, 20f); lineTo(18f, 6f)
        moveTo(10f, 10f); lineTo(10f, 17f)
        moveTo(14f, 10f); lineTo(14f, 17f)
    } }
    val phone by lazy { glyph("FlaKPhone") {
        moveTo(8f, 2f); lineTo(16f, 2f); quadTo(18f, 2f, 18f, 4f)
        lineTo(18f, 20f); quadTo(18f, 22f, 16f, 22f)
        lineTo(8f, 22f); quadTo(6f, 22f, 6f, 20f)
        lineTo(6f, 4f); quadTo(6f, 2f, 8f, 2f); close()
        moveTo(10f, 18f); lineTo(14f, 18f)
    } }
    val code by lazy { glyph("FlaKCode") {
        moveTo(9f, 7f); lineTo(4f, 12f); lineTo(9f, 17f)
        moveTo(15f, 7f); lineTo(20f, 12f); lineTo(15f, 17f)
        moveTo(13.5f, 4f); lineTo(10.5f, 20f)
    } }
    val info by lazy { glyph("FlaKInfo") {
        oval(12f, 12f, 9f, 9f)
        moveTo(12f, 11f); lineTo(12f, 17f)
        moveTo(12f, 7f); lineTo(12f, 7.1f)
    } }
    val settings by lazy { glyph("FlaKSettings") {
        oval(12f, 12f, 6f, 6f)
        oval(12f, 12f, 2f, 2f)
        moveTo(12f, 2f); lineTo(12f, 5f)
        moveTo(12f, 19f); lineTo(12f, 22f)
        moveTo(2f, 12f); lineTo(5f, 12f)
        moveTo(19f, 12f); lineTo(22f, 12f)
        moveTo(4.9f, 4.9f); lineTo(7f, 7f)
        moveTo(17f, 17f); lineTo(19.1f, 19.1f)
        moveTo(19.1f, 4.9f); lineTo(17f, 7f)
        moveTo(7f, 17f); lineTo(4.9f, 19.1f)
    } }
}
