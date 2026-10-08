package dev.flak.ai.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

/** One original 24-unit, 1.8-unit outline family for Tools and attachments. */
enum class ToolGlyph { CAMERA, GALLERY, FILES, CLIPBOARD, RESEARCH, IMAGE, VIDEO, WEB, REASONING, MODEL, AUDIO }

@Composable
fun ToolGlyphIcon(glyph: ToolGlyph, modifier: Modifier = Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier.size(24.dp)) {
        val unit = size.minDimension / 24f
        val stroke = Stroke(width = 1.8f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun at(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun path(vararg xy: Float) {
            val p = Path().apply {
                moveTo(xy[0] * unit, xy[1] * unit)
                for (i in 2 until xy.size step 2) lineTo(xy[i] * unit, xy[i + 1] * unit)
            }
            drawPath(p, color, style = stroke)
        }
        fun circle(x: Float, y: Float, radius: Float) = drawCircle(color, radius * unit, at(x, y), style = stroke)
        fun box(x: Float, y: Float, width: Float, height: Float, radius: Float = 2f) = drawRoundRect(
            color, at(x, y), Size(width * unit, height * unit), CornerRadius(radius * unit), style = stroke,
        )
        when (glyph) {
            ToolGlyph.CAMERA -> {
                box(3f, 7f, 18f, 13f, 2.5f)
                path(7f, 7f, 9f, 4f, 15f, 4f, 17f, 7f)
                circle(12f, 13.5f, 3.2f)
            }
            ToolGlyph.GALLERY -> {
                box(3f, 4f, 18f, 16f, 2.5f)
                circle(8.5f, 9f, 1.5f)
                path(4f, 17f, 9f, 12f, 12.5f, 15.5f, 16f, 11f, 20f, 15f)
            }
            ToolGlyph.FILES -> {
                path(5f, 3f, 14f, 3f, 19f, 8f, 19f, 21f, 5f, 21f, 5f, 3f)
                path(14f, 3f, 14f, 8f, 19f, 8f)
                path(8f, 12f, 16f, 12f)
                path(8f, 16f, 15f, 16f)
            }
            ToolGlyph.CLIPBOARD -> {
                box(5f, 5f, 14f, 16f, 2f)
                box(9f, 3f, 6f, 4f, 1f)
                path(8f, 12f, 16f, 12f)
                path(8f, 16f, 15f, 16f)
            }
            ToolGlyph.RESEARCH -> {
                path(12f, 6f, 9f, 4f, 4f, 4f, 4f, 18f, 9f, 18f, 12f, 20f)
                path(12f, 6f, 15f, 4f, 20f, 4f, 20f, 11f)
                path(12f, 6f, 12f, 20f)
                circle(17f, 16f, 2.8f)
                path(19f, 18f, 21f, 20f)
            }
            ToolGlyph.IMAGE -> {
                box(3f, 3f, 18f, 18f, 2.5f)
                circle(8.5f, 8.5f, 1.5f)
                path(4f, 18f, 9f, 13f, 12f, 16f, 16f, 11f, 20f, 15f)
            }
            ToolGlyph.VIDEO -> {
                // A simple videocam glyph: a rectangle with a triangular lens flap.
                box(3f, 6f, 14f, 12f, 2.5f)
                path(17f, 9f, 21f, 7f, 21f, 17f, 17f, 15f)
            }
            ToolGlyph.WEB -> {
                circle(12f, 12f, 9f)
                path(3f, 12f, 21f, 12f)
                path(12f, 3f, 9f, 7f, 8f, 12f, 9f, 17f, 12f, 21f)
                path(12f, 3f, 15f, 7f, 16f, 12f, 15f, 17f, 12f, 21f)
            }
            ToolGlyph.REASONING -> {
                circle(7f, 7f, 2f)
                circle(17f, 7f, 2f)
                circle(12f, 17f, 2f)
                path(8.8f, 8f, 11f, 15f)
                path(15.2f, 8f, 13f, 15f)
                path(9f, 7f, 15f, 7f)
            }
            ToolGlyph.AUDIO -> {
                // A speaker with two sound waves.
                path(4f, 9f, 8f, 9f, 13f, 5f, 13f, 19f, 8f, 15f, 4f, 15f, 4f, 9f)
                path(16f, 9.5f, 17f, 11f, 17f, 13f, 16f, 14.5f)
                path(18.5f, 7f, 20.5f, 10f, 20.5f, 14f, 18.5f, 17f)
            }
            ToolGlyph.MODEL -> {
                box(4f, 4f, 16f, 16f, 3f)
                box(8f, 8f, 8f, 8f, 1.5f)
                path(8f, 1.5f, 8f, 4f)
                path(16f, 1.5f, 16f, 4f)
                path(8f, 20f, 8f, 22.5f)
                path(16f, 20f, 16f, 22.5f)
            }
        }
    }
}
