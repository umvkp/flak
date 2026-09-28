package dev.flak.ai.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.LocalMotion
import kotlin.math.max
import kotlin.math.min

/** Real phases only (no invented percentages): what the request is actually doing. */
enum class GenerationPhase(val label: String) {
    START("Готую запит…"),
    CONNECTING("Підключення…"),
    GENERATING("Генерую зображення…"),
    FINISHING("Завершую…"),
    READY("Готово"),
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

private val Deep = Color(0xFF0A111B)
private val DeepBlue = Color(0xFF102235)
private val FlowBlue = Color(0xFF719BC9)
private val FlowWarm = Color(0xFFC9A6A2)
private val forms = arrayOf(
    floatArrayOf(0.17f, 0.23f, 0.19f, 0.12f, 0.09f, 0.14f, 0.3f),
    floatArrayOf(0.77f, 0.18f, 0.15f, 0.08f, 0.13f, 0.19f, 1.7f),
    floatArrayOf(0.39f, 0.63f, 0.25f, 0.11f, 0.07f, 0.11f, 2.8f),
    floatArrayOf(0.84f, 0.76f, 0.18f, 0.07f, 0.10f, 0.16f, 4.2f),
    floatArrayOf(0.14f, 0.86f, 0.09f, 0.06f, 0.07f, 0.21f, 5.1f),
)

/** Fixed-size chat surface; the studio uses the same flow in a ratio-shaped tile. */
@Composable
fun GenerationCanvas(phase: GenerationPhase, side: Dp, modifier: Modifier = Modifier, settling: Boolean = false) =
    GenerationFlow(phase, modifier.size(side), settling)

/** A quiet surface with independent organic drift. No rings or shared centre. */
@Composable
fun GenerationFlow(phase: GenerationPhase, modifier: Modifier = Modifier, settling: Boolean = false) {
    val reduced = LocalMotion.current.reduced
    val time = remember { mutableFloatStateOf(0f) }
    val quiet = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(settling, reduced) {
        val target = if (settling) 1f else 0f
        if (reduced) quiet.snapTo(target) else quiet.animateTo(target, androidx.compose.animation.core.tween(500))
    }
    val richness by androidx.compose.animation.core.animateFloatAsState(
        when (phase) {
            GenerationPhase.START -> 0.12f
            GenerationPhase.CONNECTING -> 0.55f
            GenerationPhase.GENERATING -> 1f
            GenerationPhase.FINISHING -> 0.7f
            GenerationPhase.READY -> 0f
        },
        animationSpec = if (reduced) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(700),
        label = "organic-richness",
    )
    if (!reduced)
        LaunchedEffect(Unit) {
            val start = androidx.compose.animation.core.withInfiniteAnimationFrameNanos { it }
            while (true) androidx.compose.animation.core.withInfiniteAnimationFrameNanos { now -> time.floatValue = (now - start) / 1_000_000_000f }
        }
    Canvas(
        modifier
            .clip(RoundedCornerShape(24.dp))
            .testTag("generation-canvas")
            .semantics { contentDescription = "Генерація зображення: ${phase.label}" }
    ) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(DeepBlue, Deep), start = Offset(0f, 0f), end = Offset(w, h)))
        val t = if (reduced) 0f else time.floatValue
        val drift = 1f - quiet.value * 0.35f
        forms.forEachIndexed { i, f ->
            val x = w * (f[0] + drift * f[3] * kotlin.math.sin(t * f[5] + f[6]))
            val y = h * (f[1] + drift * f[4] * kotlin.math.sin(t * (f[5] * 0.81f) + f[6] * 1.6f))
            val radius = kotlin.math.min(w, h) * f[2]
            val color = if (i % 2 == 0) FlowBlue else FlowWarm
            drawCircle(
                Brush.radialGradient(listOf(color.copy(alpha = 0.11f * richness), color.copy(alpha = 0.045f * richness), Color.Transparent), center = Offset(x, y), radius = radius),
                radius = radius,
                center = Offset(x, y),
            )
        }
        // The small points gradually collect into an off-centre, wandering ribbon. Each has its
        // own phase and velocity. Nothing radiates from a shared centre, and phase changes never
        // reset a seed or flash the entire panel.
        repeat(72) { i ->
            val seedX = ((i * 73 + 19) % 101) / 101f
            val seedY = ((i * 47 + 37) % 103) / 103f
            val speed = 0.08f + (i % 9) * 0.012f
            val ribbon = 0.47f + 0.20f * kotlin.math.sin(seedX * 8.2f + t * 0.18f) + 0.07f * kotlin.math.sin(seedX * 17f - t * 0.11f)
            val collect = (richness * 0.76f).coerceIn(0f, 0.76f)
            val x = w * (seedX + 0.018f * kotlin.math.sin(t * speed + i * 1.7f)).coerceIn(0.03f, 0.97f)
            val y = h * ((seedY * (1f - collect) + (ribbon + ((i * 11) % 17 - 8) * 0.009f) * collect) + 0.012f * kotlin.math.sin(t * speed * 0.8f + i * 2.3f)).coerceIn(0.03f, 0.97f)
            val color = if (i % 5 == 0) FlowWarm else FlowBlue
            drawCircle(color.copy(alpha = richness * (0.13f + (i % 4) * 0.025f)), radius = (0.45f + (i % 3) * 0.21f).dp.toPx(), center = Offset(x, y))
        }
        val stroke = 1.dp.toPx()
        drawRoundRect(
            FlowBlue.copy(alpha = 0.13f),
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = androidx.compose.ui.geometry.Size(w - stroke, h - stroke),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(24.dp.toPx()),
            style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
        )
    }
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
