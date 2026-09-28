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
}
