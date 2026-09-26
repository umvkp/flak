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
import androidx.compose.ui.graphics.PathEffect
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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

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
 * A calm field of a few soft, moving light blobs and thin flowing contour arcs orbiting a centre
 * glow — never a grid of discrete points. Every brightness/position change here is local to one
 * blob or arc; nothing modulates the whole canvas's opacity at once, which is what reads as
 * flashing/strobing on a real screen. Drawn in one Canvas; the clock is read only in the draw
 * phase, so frames never recompose the chat.
 *
 * [settling] gathers the blobs toward the centre and tightens the contours into one calm,
 * mostly-formed shape without a hard cut, for the brief window where a real result is already
 * known and about to replace this canvas with a soft reveal.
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
    val seeds = remember { Seeds(BLOBS, ARCS) }
    Canvas(
        modifier
            .size(side)
            .clip(RoundedCornerShape(24.dp))
            .testTag("generation-canvas")
            .semantics { contentDescription = "Генерація зображення: ${phase.label}" }
    ) {
        val t = if (reduced) 2.4f else time.floatValue
        drawField(t, energy.value, seeds, calm.value)
    }
}

private const val BLOBS = 4
private const val ARCS = 3

private class Seeds(blobs: Int, arcs: Int) {
    private val random = java.util.Random(7)
    val orbitR = FloatArray(blobs) { 0.30f + random.nextFloat() * 0.22f }
    val speed = FloatArray(blobs) { 0.16f + random.nextFloat() * 0.22f }
    val phase = FloatArray(blobs) { random.nextFloat() * 2f * PI.toFloat() }
    val hue = FloatArray(blobs) { random.nextFloat() }
    val arcRadius = FloatArray(arcs) { i -> 0.34f + i * 0.16f }
    val arcSpeed = FloatArray(arcs) { i -> (0.12f + random.nextFloat() * 0.14f) * (if (i % 2 == 0) 1f else -1f) }
    val arcPhase = FloatArray(arcs) { random.nextFloat() * 2f * PI.toFloat() }
}

/**
 * Soft moving light blobs orbiting a centre glow, plus a few thin flowing dashed contour arcs —
 * calm start, local flowing motion, and a gradual gathering into one still, formed shape as
 * [calm] rises toward the reveal. No discrete grid of points anywhere.
 */
private fun DrawScope.drawField(t: Float, energy: Float, seeds: Seeds, calm: Float = 0f) {
    val w = size.width
    val h = size.height
    // Deep base with a teal undertone — a fixed surface. Nothing ever multiplies this rect's own
    // alpha over time: nothing here can read as the whole canvas brightening or dimming at once.
    drawRect(Brush.verticalGradient(listOf(DeepTeal, Deep)))

    val cx0 = w / 2f
    val cy0 = h / 2f
    val minSide = min(w, h)

    // Blobs gather toward the centre as `calm` rises (a real result is already known and about to
    // replace this canvas) — orbit radius shrinks smoothly rather than cutting to stillness.
    val gather = 1f - calm * 0.85f
    for (b in 0 until BLOBS) {
        val ang = t * seeds.speed[b] + seeds.phase[b]
        val orbit = seeds.orbitR[b] * minSide * 0.5f * gather
        val bx = cx0 + cos(ang) * orbit
        val by = cy0 + sin(ang * 0.8f + seeds.phase[b]) * orbit
        // Each blob's own pulse phase is decorrelated from the others, so nothing lines up into a
        // synchronized whole-field flash — only ever one small moving light brightening locally.
        val pulse = 0.55f + 0.45f * sin(t * 0.9f + seeds.phase[b] * 1.7f)
        val radius = minSide * (0.20f + 0.10f * pulse) * (0.6f + 0.4f * energy)
        val color = lerp(Teal, Mint, seeds.hue[b] * 0.5f + 0.5f * pulse)
        val alpha = (0.20f + 0.22f * energy) * (0.5f + 0.5f * pulse)
        drawCircle(
            Brush.radialGradient(listOf(color.copy(alpha = alpha), Color.Transparent), center = Offset(bx, by), radius = radius),
            radius = radius,
            center = Offset(bx, by),
        )
    }

    // Flowing contour arcs: thin dashed rings whose dash phase drifts, reading as motion along the
    // contour (particles travelling a path) rather than a static ring; they tighten toward one
    // calm shape as the field settles, just before the reveal.
    for (a in 0 until ARCS) {
        val radius = minSide * (seeds.arcRadius[a] * (1f - calm * 0.3f)) * 0.5f
        val sweep = 210f + 60f * sin(t * 0.5f + seeds.arcPhase[a])
        val start = (t * seeds.arcSpeed[a] * 40f + seeds.arcPhase[a] * 40f).mod(360f)
        val strokeW = minSide * 0.006f
        val dash = minSide * 0.05f
        val alpha = (0.14f + 0.18f * energy) * (1f - calm * 0.3f)
        drawArc(
            color = Mint.copy(alpha = alpha),
            startAngle = start,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = Offset(cx0 - radius, cy0 - radius),
            size = androidx.compose.ui.geometry.Size(radius * 2, radius * 2),
            style =
                androidx.compose.ui.graphics.drawscope.Stroke(
                    width = strokeW,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash * 0.7f), (t * 30f + a * 17f).mod(dash * 1.7f)),
                ),
        )
    }

    // Soft core glow at the centre, brightening with energy and tightening with calm — the
    // "gradual formation → soft preview" shape right before the real image replaces this canvas.
    val coreRadius = minSide * (0.16f + 0.05f * (0.5f + 0.5f * sin(t * 1.1f))) * (0.7f + 0.3f * calm)
    val coreAlpha = 0.10f + 0.30f * energy + 0.15f * calm
    drawCircle(
        Brush.radialGradient(listOf(Neon.copy(alpha = coreAlpha), Mint.copy(alpha = coreAlpha * 0.5f), Color.Transparent), center = Offset(cx0, cy0), radius = coreRadius),
        radius = coreRadius,
        center = Offset(cx0, cy0),
    )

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
