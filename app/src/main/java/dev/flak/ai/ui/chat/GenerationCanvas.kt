package dev.flak.ai.ui.chat

import android.graphics.BitmapFactory
import androidx.annotation.StringRes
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.flak.ai.R
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.LocalThemeVisualColors
import kotlin.math.max
import kotlin.math.min

/** Real phases only (no invented percentages): what the request is actually doing. */
enum class GenerationPhase(@StringRes val labelRes: Int) {
    START(R.string.chat_phase_preparing),
    CONNECTING(R.string.chat_phase_connecting),
    GENERATING(R.string.chat_phase_generating),
    FINISHING(R.string.chat_phase_finishing),
    READY(R.string.chat_done),
}

/**
 * Side of the square image area in a chat message: large (the "canvas of generation"), but never
 * taller than ~42% of the screen, so on small phones the panel, its status and the composer fit.
 * The generated image uses the same width, so the loader → image transition does not jump.
 */
// The screen's height on purpose: the panel's size is the one measured on Pixel 10 and must not change with the window's
// insets; moving it to the window's size needs a device pass.
@android.annotation.SuppressLint("ConfigurationScreenWidthHeight")
@Composable
fun rememberImagePanelSide(available: Dp): Dp {
    val height = LocalConfiguration.current.screenHeightDp.dp
    return (min(min(available.value, 360f), height.value * 0.42f) * CHAT_PHOTO_SCALE).dp
}

/**
 * UI-77 (9.3.16): balanced chat photo width (80% of the 360 dp ceiling -> 288 dp wide, 288x384 dp for 3:4 portrait)
 * sized immediately from the target portrait/aspect box so completion produces zero height or width jump.
 */
internal const val CHAT_PHOTO_SCALE = 0.8f

private val panelRadius = 24.dp

/** The chat and image studio share one request-state-driven canvas. */
@Composable
fun GenerationCanvas(
    phase: GenerationPhase,
    side: Dp,
    modifier: Modifier = Modifier,
    settling: Boolean = false,
    aspectRatio: Float? = null,
    maxHeight: Dp = side * 2f,
) {
    val (w, h) = fitBox(aspectRatio ?: 0.75f, side, maxHeight)
    GenerationFlow(phase, modifier.size(w, h), settling)
}

/**
 * Restored quiet teal flow from the pre-radar chat canvas: five independent soft forms drift
 * through the panel. There are no concentric rings, dotted field, or full-panel opacity pulses.
 *
 * [settling] slows their drift while the real image replaces the canvas.
 *
 * Theme-aware: uses the active theme's [LocalThemeVisualColors.generationBackground] and
 * [LocalThemeVisualColors.generationAccent] as the base, with the current Material color scheme
 * providing on-surface highlights so dark/light/sepia themes all read with the same depth.
 */
@Composable
fun GenerationFlow(phase: GenerationPhase, modifier: Modifier = Modifier, settling: Boolean = false) {
    val reduced = LocalMotion.current.reduced
    val scheme = MaterialTheme.colorScheme
    val visuals = LocalThemeVisualColors.current
    val baseColor = visuals.generationBackground
    val deep = lerp(baseColor, Color.Black, 0.18f)
    val teal = visuals.generationAccent
    val mint = lerp(teal, scheme.onSurface, 0.25f)
    val time = remember { mutableFloatStateOf(0f) }
    val calm = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(settling, reduced) {
        val target = if (settling) 1f else 0f
        if (reduced) calm.snapTo(target) else calm.animateTo(target, androidx.compose.animation.core.tween(500))
    }
    val energy by androidx.compose.animation.core.animateFloatAsState(
        when (phase) {
            GenerationPhase.START -> 0.45f
            GenerationPhase.CONNECTING -> 0.75f
            GenerationPhase.GENERATING -> 1f
            GenerationPhase.FINISHING -> 0.85f
            GenerationPhase.READY -> 0.55f
        },
        animationSpec = if (reduced) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(700),
        label = "organic-energy",
    )
    val active = !reduced && phase != GenerationPhase.START && phase != GenerationPhase.READY
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var prev = androidx.compose.animation.core.withInfiniteAnimationFrameNanos { it }
        while (true) {
            androidx.compose.animation.core.withInfiniteAnimationFrameNanos { now ->
                val dt = ((now - prev).coerceIn(0L, 100_000_000L)) / 1_000_000_000f
                prev = now
                time.floatValue += dt
            }
        }
    }
    val description = stringResource(R.string.chat_image_generation_description, stringResource(phase.labelRes))
    Box(modifier) {
        Canvas(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(panelRadius))
                .testTag("generation-canvas")
                .semantics { contentDescription = description }
        ) {
            val t = if (reduced) 2.4f else time.floatValue
            drawField(t, energy, deep, teal, mint, calm.value, panelRadius.toPx())
        }
    }
}

private val forms = arrayOf(
    floatArrayOf(0.17f, 0.23f, 0.19f, 0.12f, 0.09f, 0.14f, 0.3f),
    floatArrayOf(0.77f, 0.18f, 0.15f, 0.08f, 0.13f, 0.19f, 1.7f),
    floatArrayOf(0.39f, 0.63f, 0.25f, 0.11f, 0.07f, 0.11f, 2.8f),
    floatArrayOf(0.84f, 0.76f, 0.18f, 0.07f, 0.10f, 0.16f, 4.2f),
    floatArrayOf(0.14f, 0.86f, 0.09f, 0.06f, 0.07f, 0.21f, 5.1f),
)

/**
 * Historical free-form drift, with the current theme palette and request phase intensity.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawField(
    t: Float,
    energy: Float,
    deep: Color,
    teal: Color,
    mint: Color,
    calm: Float,
    cornerRadiusPx: Float,
) {
    val w = size.width
    val h = size.height
    drawRect(Brush.linearGradient(listOf(lerp(deep, teal, 0.38f), deep), start = Offset.Zero, end = Offset(w, h)))
    val drift = 1f - calm * 0.35f
    forms.forEachIndexed { i, f ->
        val x = w * (f[0] + drift * f[3] * kotlin.math.sin(t * f[5] + f[6]))
        val y = h * (f[1] + drift * f[4] * kotlin.math.sin(t * f[5] * 0.81f + f[6] * 1.6f))
        val radius = min(w, h) * f[2]
        val color = if (i % 2 == 0) mint else teal
        drawCircle(
            Brush.radialGradient(
                listOf(color.copy(alpha = 0.28f * energy), color.copy(alpha = 0.10f * energy), Color.Transparent),
                center = Offset(x, y), radius = radius,
            ), radius = radius, center = Offset(x, y),
        )
    }
    drawRoundRectEdge(teal, cornerRadiusPx)
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawRoundRectEdge(color: Color, radius: Float) {
    val stroke = 1.dp.toPx()
    drawRoundRect(
        color = color.copy(alpha = 0.12f),
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
        cornerRadius = androidx.compose.ui.geometry.CornerRadius(radius),
        style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
    )
}

/** Width/height of a stored image from its header only (no pixels decoded); backed by [dev.flak.ai.domain.visual.MediaBoundsCache]. */
object ImageBounds {
    fun cachedRatio(path: String): Float? = dev.flak.ai.domain.visual.MediaBoundsCache.cachedRatio(path)

    /** width / height, or null when unknown. */
    fun ratio(path: String): Float? = dev.flak.ai.domain.visual.MediaBoundsCache.measureAndCache(path)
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
