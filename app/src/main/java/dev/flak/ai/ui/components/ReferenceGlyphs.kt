package dev.flak.ai.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Simple 24-unit outline glyphs matched to the supplied drawer/action icon references. */
object ReferenceGlyphs {
    private val ink = SolidColor(Color.Black)

    val images: ImageVector by lazy {
        ImageVector.Builder("ImagesStack", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = null, stroke = ink, strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 7.5f); lineTo(4.5f, 5.2f); quadTo(4.5f, 3.5f, 6.2f, 3.5f)
                lineTo(17.2f, 3.5f); quadTo(19f, 3.5f, 19f, 5.3f); lineTo(19f, 7f)
                moveTo(5.2f, 8f); lineTo(17.8f, 6.5f); quadTo(19.5f, 6.3f, 19.7f, 8f)
                lineTo(21f, 18.3f); quadTo(21.2f, 20f, 19.5f, 20.2f); lineTo(8f, 21.2f)
                quadTo(6.2f, 21.4f, 6f, 19.7f); close()
                moveTo(3.8f, 10.5f); lineTo(14.5f, 9.3f); quadTo(16.3f, 9.1f, 16.5f, 10.9f)
                lineTo(17.5f, 18.2f); quadTo(17.7f, 20f, 16f, 20.2f); lineTo(5f, 21.5f)
                quadTo(3.3f, 21.6f, 3.1f, 19.9f); lineTo(2.2f, 12.4f); quadTo(2f, 10.7f, 3.8f, 10.5f); close()
                moveTo(4.2f, 17f); lineTo(8f, 13.6f); lineTo(11f, 15.8f); lineTo(12.7f, 14.1f); lineTo(16.9f, 18f)
            }
        }.build()
    }

    val library: ImageVector by lazy {
        ImageVector.Builder("LibraryVolumes", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = null, stroke = ink, strokeLineWidth = 2.1f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(3.3f, 5.1f); quadTo(3.3f, 3.8f, 4.6f, 3.8f); lineTo(6.5f, 3.8f)
                quadTo(7.8f, 3.8f, 7.8f, 5.1f); lineTo(7.8f, 18.9f)
                quadTo(7.8f, 20.2f, 6.5f, 20.2f); lineTo(4.6f, 20.2f)
                quadTo(3.3f, 20.2f, 3.3f, 18.9f); close()
                moveTo(9.5f, 5.1f); quadTo(9.5f, 3.8f, 10.8f, 3.8f); lineTo(12.7f, 3.8f)
                quadTo(14f, 3.8f, 14f, 5.1f); lineTo(14f, 18.9f)
                quadTo(14f, 20.2f, 12.7f, 20.2f); lineTo(10.8f, 20.2f)
                quadTo(9.5f, 20.2f, 9.5f, 18.9f); close()
                moveTo(15.6f, 4.6f); lineTo(17.5f, 4.2f); quadTo(18.8f, 3.9f, 19.1f, 5.2f)
                lineTo(21.4f, 18.3f); quadTo(21.7f, 19.6f, 20.4f, 19.9f)
                lineTo(18.5f, 20.2f); quadTo(17.2f, 20.5f, 16.9f, 19.2f); close()
            }
        }.build()
    }

    val sources: ImageVector by lazy {
        ImageVector.Builder("SourcesBook", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = null, stroke = ink, strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 6f); quadTo(8.5f, 3.5f, 3f, 4.5f); lineTo(3f, 18f)
                quadTo(8.5f, 17f, 12f, 20f); quadTo(15.5f, 17f, 21f, 18f)
                lineTo(21f, 4.5f); quadTo(15.5f, 3.5f, 12f, 6f); close()
                moveTo(12f, 6f); lineTo(12f, 20f)
            }
        }.build()
    }
}
