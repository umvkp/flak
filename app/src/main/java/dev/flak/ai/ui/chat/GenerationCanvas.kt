package dev.flak.ai.ui.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.LocalThemeVisualColors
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

private val panelRadius = 24.dp

/** The chat and image studio share one request-state-driven particle field. */
@Composable
fun GenerationCanvas(phase: GenerationPhase, side: Dp, modifier: Modifier = Modifier, settling: Boolean = false) =
    GenerationFlow(phase, modifier.size(side), settling)

/** A quiet, theme-colored particle field; phase changes only with the real request state. */
@Composable
fun GenerationFlow(phase: GenerationPhase, modifier: Modifier = Modifier, settling: Boolean = false) {
    val reduced = LocalMotion.current.reduced
    val scheme = MaterialTheme.colorScheme
    val visuals = LocalThemeVisualColors.current
    val background = visuals.generationBackground
    val accent = visuals.generationAccent
    val sparkColor = lerp(accent, scheme.onSurface, 0.35f)
    val centerWarmth = lerp(accent, scheme.tertiary, 0.55f)
    val time = remember { mutableFloatStateOf(0f) }
    val quiet = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(settling, reduced) {
        val target = if (settling) 1f else 0f
        if (reduced) quiet.snapTo(target) else quiet.animateTo(target, androidx.compose.animation.core.tween(500))
    }
    val richness by androidx.compose.animation.core.animateFloatAsState(
        when (phase) {
            GenerationPhase.START -> 0.06f
            GenerationPhase.CONNECTING -> 0.48f
            GenerationPhase.GENERATING -> 1f
            GenerationPhase.FINISHING -> 1f
            GenerationPhase.READY -> 0f
        },
        animationSpec = if (reduced) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(700),
        label = "organic-richness",
    )
    if (!reduced && phase != GenerationPhase.START && phase != GenerationPhase.READY)
        LaunchedEffect(phase) {
            val start = androidx.compose.animation.core.withInfiniteAnimationFrameNanos { it }
            while (true) androidx.compose.animation.core.withInfiniteAnimationFrameNanos { now -> time.floatValue = (now - start) / 1_000_000_000f }
        }
    Canvas(
        modifier
            .clip(RoundedCornerShape(panelRadius))
            .testTag("generation-canvas")
            .semantics { contentDescription = "Генерація зображення: ${phase.label}" }
    ) {
        val w = size.width
        val h = size.height
        drawRect(Brush.linearGradient(listOf(lerp(background, scheme.surfaceContainerLow, 0.35f), background), start = Offset(0f, 0f), end = Offset(w, h)))
        val t = if (reduced) 0f else time.floatValue
        val center = Offset(w * 0.5f, h * 0.5f)
        if (phase == GenerationPhase.START) {
            drawCircle(Brush.radialGradient(listOf(sparkColor.copy(alpha = 0.42f), Color.Transparent), center, w * 0.09f), w * 0.09f, center)
            repeat(18) { i ->
                val angle = i * 2.39996f
                val radius = kotlin.math.sqrt(i / 18f) * w * 0.027f
                drawCircle(if (i % 5 == 0) scheme.onSurface else sparkColor,
                    (0.55f + i % 3 * 0.15f).dp.toPx(),
                    Offset(center.x + kotlin.math.cos(angle) * radius,
                        center.y + kotlin.math.sin(angle) * radius * 0.32f))
            }
        } else if (phase != GenerationPhase.READY) {
            // The reference builds from one small spark into two crossing, dense waves.
            // This field never pretends to know the subject of the eventual image. The real,
            // decoded result is revealed by Messages.kt only after its bitmap loads.
            val expansion = richness.coerceIn(0f, 1f)
            val width = w * (0.18f + expansion * 0.84f)
            val amplitude = h * (0.025f + expansion * 0.16f) * (1f - quiet.value * 0.45f)
            drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.11f * expansion), Color.Transparent),
                center, w * 0.48f), w * 0.48f, center)
            repeat(1152) { i ->
                val u = ((i * 683 + 37) % 1153) / 1152f
                val scatter = ((i * 487 + 119) % 1151) / 1150f - 0.5f
                val lane = i % 2
                val x = center.x + (u - 0.5f) * width
                val crest = kotlin.math.sin(u * 9.4f - t * 0.40f + lane * 2.15f)
                val crossing = kotlin.math.sin(u * 17.2f + t * 0.18f + lane * 1.7f) * 0.16f
                val envelope = 0.45f + 0.55f * (1f - kotlin.math.abs(u - 0.5f) * 2f)
                val y = center.y + (crest + crossing) * amplitude * envelope + scatter * h *
                    (0.055f + expansion * 0.23f)
                val central = (1f - kotlin.math.abs(u - 0.5f) * 2f).coerceIn(0f, 1f)
                val highlight = kotlin.math.abs(scatter) < 0.11f
                val color = when {
                    central > 0.82f && i % 31 == 0 && phase != GenerationPhase.CONNECTING -> centerWarmth
                    highlight || i % 7 == 0 -> sparkColor
                    else -> accent
                }
                val alpha = (0.15f + central * 0.25f + if (highlight) 0.22f else 0f) *
                    (0.48f + expansion * 0.52f)
                drawCircle(color.copy(alpha = alpha.coerceAtMost(0.8f)),
                    (if (highlight) 0.82f else 0.55f).dp.toPx(), Offset(x, y))
            }
        }
        val stroke = 1.dp.toPx()
        drawRoundRect(
            accent.copy(alpha = 0.12f),
            topLeft = Offset(stroke / 2f, stroke / 2f),
            size = androidx.compose.ui.geometry.Size(w - stroke, h - stroke),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(panelRadius.toPx()),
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
