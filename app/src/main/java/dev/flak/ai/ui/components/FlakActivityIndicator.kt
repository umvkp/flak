package dev.flak.ai.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.Brand
import kotlin.math.cos
import kotlin.math.sin

/**
 * FlaK's own waiting mark, from FlaK Desktop (`FlaKActivityIndicator`, the «orbit» style): twelve diamonds on a ring,
 * teal and emerald by turns, turning once in 7.2 s around a rounded core that breathes over 1.8 s.
 *
 * The geometry is built once per size ([drawWithCache]); the motion is a layer rotation and a layer alpha read in the
 * draw phase, so a running indicator never recomposes or measures again. It keeps one fixed size: it stands where the
 * reply's first line will be and must not move the bubble when that line arrives.
 */
@Composable
fun FlakActivityIndicator(modifier: Modifier = Modifier, size: Dp = 20.dp) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    // FlaK's own colours, as on the desktop, whatever the theme's primary is (Pixel 10 rc.11: the default palette's grey
    // primary turned half the ring and the core grey).
    val accent = if (dark) Brand.Teal else Color(0xFF0D9488)
    val emerald = if (dark) Brand.Emerald else Color(0xFF059669)
    val motion = rememberInfiniteTransition(label = "flak-activity")
    val turn = motion.animateFloat(0f, 360f, infiniteRepeatable(tween(7_200, easing = LinearEasing)), label = "orbit")
    val breath = motion.animateFloat(0.4f, 1f, infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "core")
    Box(modifier.size(size).testTag("flak-activity")) {
        // The ring: twelve diamonds, every other one larger, as on the desktop.
        Box(Modifier.matchParentSize().graphicsLayer { rotationZ = turn.value }.drawWithCache {
            val side = this.size.minDimension
            val center = Offset(this.size.width / 2, this.size.height / 2)
            val diamonds = (0 until 12).map { index ->
                val angle = index * Math.PI / 6
                val x = center.x + (cos(angle) * side * 0.36).toFloat()
                val y = center.y + (sin(angle) * side * 0.36).toFloat()
                val edge = side * if (index % 2 == 0) 0.075f else 0.05f
                Path().apply { moveTo(x, y - edge); lineTo(x + edge, y); lineTo(x, y + edge); lineTo(x - edge, y); close() } to
                    (if (index % 2 == 0) accent else emerald)
            }
            onDrawBehind { diamonds.forEach { (path, color) -> drawPath(path, color) } }
        })
        // The core breathes on its own layer.
        Box(Modifier.matchParentSize().graphicsLayer { alpha = breath.value }.drawWithCache {
            val side = this.size.minDimension
            val core = side * 0.3f
            val corner = CornerRadius(side * 0.06f)
            val topLeft = Offset((this.size.width - core) / 2, (this.size.height - core) / 2)
            onDrawBehind { drawRoundRect(accent, topLeft, Size(core, core), corner) }
        })
    }
}
