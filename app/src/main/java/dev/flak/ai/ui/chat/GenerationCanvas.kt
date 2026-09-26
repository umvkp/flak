package dev.flak.ai.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.LocalMotion
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Real phases only (no invented percentages): what the request is actually doing. */
enum class GenerationPhase(val label: String) {
    PREPARING("Готую запит…"),
    GENERATING("Генерую зображення…"),
    WAITING_NETWORK("Очікую з’єднання…"),
}

/**
 * Side of the square image area in a chat message: large (the "canvas of generation"), but never
 * taller than ~42% of the screen, so on small phones the panel, its status and the composer fit.
 * The generated image uses the same width, so the loader → image transition does not jump.
 */
@Composable
fun rememberImagePanelSide(available: Dp): Dp {
    val height = LocalConfiguration.current.screenHeightDp.dp
    return min(min(available.value, 360f), height.value * 0.42f).dp
}

private val Deep = Color(0xFF03110D)
private val DeepTeal = Color(0xFF0A2A24)
private val Teal = Color(0xFF0F766E)
private val Mint = Color(0xFF5EEAD4)
private val Neon = Color(0xFF86EFAC)

/**
 * A living dot field that gathers into flowing shapes: a 15×15 matrix whose points are lit by three
 * slow attractors and a soft radial wave. Every brightness change here is local to a moving point —
 * nothing modulates the whole canvas's opacity at once, which is what reads as flashing/strobing on
 * a real screen. Drawn in one Canvas; the clock is read only in the draw phase, so frames never
 * recompose the chat.
 *
 * [settling] eases the field toward stillness (a calm, mostly-formed shape) without a hard cut, for
 * the brief window where a real result is already known and about to replace this canvas.
 */
@Composable
fun GenerationCanvas(phase: GenerationPhase, side: Dp, modifier: Modifier = Modifier, settling: Boolean = false) {
    val reduced = LocalMotion.current.reduced
    val time = remember { mutableFloatStateOf(0f) }
    // Energy eases between phases instead of switching abruptly.
    val energy = remember { androidx.compose.animation.core.Animatable(0.35f) }
    LaunchedEffect(phase, settling) {
        energy.animateTo(
            if (settling) 0.22f
            else
                when (phase) {
                    GenerationPhase.PREPARING -> 0.55f
                    GenerationPhase.GENERATING -> 1f
                    GenerationPhase.WAITING_NETWORK -> 0.3f
                },
            tween(if (settling) 500 else 900),
        )
    }
    // Scatter (the small "gather into shape" excursion) calms to zero together with energy, so the
    // field visibly settles into a quiet, mostly-still form just before the real image reveals.
    val calm = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(settling) { calm.animateTo(if (settling) 1f else 0f, tween(500)) }
    if (!reduced)
        LaunchedEffect(Unit) {
            // Infinite-animation frames: paused with the window, and test/idle aware.
            val start = androidx.compose.animation.core.withInfiniteAnimationFrameNanos { it }
            while (true) androidx.compose.animation.core.withInfiniteAnimationFrameNanos { now -> time.floatValue = (now - start) / 1_000_000_000f }
        }
    val seeds = remember { Seeds(GRID) }
    Canvas(
        modifier
            .size(side)
            .clip(RoundedCornerShape(24.dp))
            .testTag("generation-canvas")
            .semantics { contentDescription = "Генерація зображення: ${phase.label}" }
    ) {
        val t = if (reduced) 2.4f else time.floatValue
        drawField(t, energy.value, seeds, reduced, calm.value)
    }
}

private const val GRID = 15

private class Seeds(n: Int) {
    private val random = java.util.Random(7)
    val dx = FloatArray(n * n) { random.nextFloat() * 2f - 1f }
    val dy = FloatArray(n * n) { random.nextFloat() * 2f - 1f }
    val phase = FloatArray(n * n) { random.nextFloat() * 2f * PI.toFloat() }
}

private fun DrawScope.drawField(t: Float, energy: Float, seeds: Seeds, still: Boolean, calm: Float = 0f) {
    val w = size.width
    val h = size.height
    // Deep base with a teal undertone — a fixed surface. Nothing ever multiplies this rect's own
    // alpha over time: nothing here can read as the whole canvas brightening or dimming at once.
    drawRect(Brush.verticalGradient(listOf(DeepTeal, Deep)))

    // Three attractors on slow Lissajous paths: where they meet, the field "forms" a shape. As they
    // wander, brightness travels spatially with them instead of the canvas pulsing in place.
    val ax = floatArrayOf(0.42f * sin(t * 0.41f), 0.38f * sin(t * 0.33f + 2.1f), 0.30f * sin(t * 0.52f + 4.0f))
    val ay = floatArrayOf(0.36f * cos(t * 0.37f), 0.40f * cos(t * 0.45f + 1.3f), 0.34f * cos(t * 0.29f + 3.2f))
    // Scatter → drift → reassemble, once every 9 s (small amplitude; never chaotic). Settling toward
    // completion fades this to zero, so the shape visibly comes to rest before the reveal.
    val cycle = (1f - cos(2f * PI.toFloat() * t / 9f)) / 2f
    val scatter = if (still) 0f else cycle * cycle * 0.045f * (1f - calm)
    val step = w / (GRID + 1)
    val base = step * 0.16f
    for (j in 0 until GRID) {
        for (i in 0 until GRID) {
            val k = j * GRID + i
            val px = (i + 1) / (GRID + 1f) * 2f - 1f
            val py = (j + 1) / (GRID + 1f) * 2f - 1f
            val x = px + seeds.dx[k] * scatter
            val y = py + seeds.dy[k] * scatter
            var field = 0f
            for (a in 0 until 3) {
                val ddx = x - ax[a]
                val ddy = y - ay[a]
                field += exp(-(ddx * ddx + ddy * ddy) / 0.11f)
            }
            val r = sqrt(x * x + y * y)
            // A wave travelling outward from centre: local, moving brightness, not a global cycle.
            val wave = 0.5f + 0.5f * sin(r * 7f - t * 2.1f)
            // Each point's own twinkle phase is decorrelated from every other, so nothing lines up
            // into a synchronized whole-field flash.
            val twinkle = 0.5f + 0.5f * sin(t * 1.7f + seeds.phase[k])
            val intensity = ((field * 0.62f + wave * 0.30f * exp(-r * 1.3f)) * energy + twinkle * 0.05f * (1f - calm * 0.6f)).coerceIn(0f, 1f)
            val cx = (x + 1f) / 2f * w
            val cy = (y + 1f) / 2f * h
            val color = if (intensity < 0.6f) lerp(Teal, Mint, intensity / 0.6f) else lerp(Mint, Neon, (intensity - 0.6f) / 0.4f)
            // Soft bloom only on the brightest points (a faint gradient, not a hard disc).
            // (two faint concentric discs: soft, and no per-frame allocations)
            if (intensity > 0.6f) {
                val i2 = intensity * intensity
                drawCircle(color.copy(alpha = 0.05f * i2), base * 2.9f, Offset(cx, cy))
                drawCircle(color.copy(alpha = 0.09f * i2), base * 2.0f, Offset(cx, cy))
            }
            drawCircle(color.copy(alpha = 0.16f + 0.84f * intensity), base * (0.6f + 1.1f * intensity), Offset(cx, cy))
        }
    }
    // Hairline edge for a crisp, premium frame.
    drawRoundRectEdge()
}

private fun DrawScope.drawRoundRectEdge() {
    val stroke = 1.dp.toPx()
    drawRoundRect(
        Brush.linearGradient(listOf(Mint.copy(alpha = 0.28f), Teal.copy(alpha = 0.10f), Mint.copy(alpha = 0.18f))),
        topLeft = Offset(stroke / 2, stroke / 2),
        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(24.dp.toPx()),
        style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
    )
}

/** Width/height of a stored image from its header only (no pixels decoded); cached per path. */
object ImageBounds {
    private val cache = object : LinkedHashMap<String, Float>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?) = size > 256
    }

    /** width / height, or null when unknown. */
    fun ratio(path: String): Float? =
        synchronized(cache) { cache[path] }
            ?: runCatching {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, o)
                    if (o.outWidth > 0 && o.outHeight > 0) o.outWidth.toFloat() / o.outHeight else null
                }
                .getOrNull()
                ?.also { synchronized(cache) { cache[path] = it } }
}

/**
 * Box for an image of [ratio] inside [maxWidth] × [maxHeight] without cropping: the whole picture
 * is visible, aspect kept; unknown ratio → square (the same geometry as the loading canvas).
 */
fun fitBox(ratio: Float?, maxWidth: Dp, maxHeight: Dp): Pair<Dp, Dp> {
    val r = (ratio ?: 1f).coerceIn(0.25f, 4f)
    var w = maxWidth.value
    var h = w / r
    if (h > maxHeight.value) {
        h = maxHeight.value
        w = h * r
    }
    return max(w, 48f).dp to max(h, 48f).dp
}
