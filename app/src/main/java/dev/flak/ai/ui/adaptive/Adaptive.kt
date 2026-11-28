package dev.flak.ai.ui.adaptive

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Window size classes (Material breakpoints). The only input for layout decisions. */
enum class SizeClass { COMPACT, MEDIUM, EXPANDED }

/** A separating fold/hinge in window coordinates (dp). Content must not sit under it. */
@Immutable data class Fold(val left: Dp, val top: Dp, val right: Dp, val bottom: Dp, val vertical: Boolean)

@Immutable
data class WindowLayout(
    val width: SizeClass,
    val height: SizeClass,
    val widthDp: Dp,
    val heightDp: Dp,
    val fold: Fold? = null,
    val tabletop: Boolean = false,
) {
    /** Persistent navigation pane instead of a modal drawer. */
    val persistentNavigation: Boolean
        get() = width == SizeClass.EXPANDED

    /** Side-by-side panes (list + detail, sources + report). */
    val twoPane: Boolean
        get() = width == SizeClass.EXPANDED || (fold?.vertical == true && width != SizeClass.COMPACT)

    /** Short windows (landscape phones, split screen): compact vertical spacing. */
    val shortHeight: Boolean
        get() = height == SizeClass.COMPACT

    companion object {
        fun classify(width: Dp, height: Dp, fold: Fold? = null, tabletop: Boolean = false) =
            WindowLayout(
                width = when {
                    width < 600.dp -> SizeClass.COMPACT
                    width < 840.dp -> SizeClass.MEDIUM
                    else -> SizeClass.EXPANDED
                },
                height = when {
                    height < 480.dp -> SizeClass.COMPACT
                    height < 900.dp -> SizeClass.MEDIUM
                    else -> SizeClass.EXPANDED
                },
                widthDp = width,
                heightDp = height,
                fold = fold,
                tabletop = tabletop,
            )
    }
}

val LocalWindowLayout = staticCompositionLocalOf { WindowLayout.classify(411.dp, 891.dp) }

/**
 * Computes the layout from the *current* window (not the screen): reacts to rotation, split screen,
 * freeform resizing and fold/unfold without restarting the Activity.
 */
@Composable
fun ProvideWindowLayout(content: @Composable () -> Unit) {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val posture = currentWindowAdaptiveInfo().windowPosture
    val layout =
        remember(size, density, posture) {
            with(density) {
                val hinge = posture.hingeList?.firstOrNull { it.isSeparating || it.isOccluding }
                val fold = hinge?.bounds?.let { Fold(it.left.toDp(), it.top.toDp(), it.right.toDp(), it.bottom.toDp(), hinge.isVertical) }
                WindowLayout.classify(size.width.toDp(), size.height.toDp(), fold, posture.isTabletop)
            }
        }
    CompositionLocalProvider(LocalWindowLayout provides layout, content = content)
}

/** Readable maximum widths per content type (design tokens, not per-screen magic numbers). */
object ContentWidth {
    val Chat = 760.dp
    val Form = 640.dp
    val Editor = 720.dp
    val Report = 840.dp
    val Dialog = 560.dp
    val Picker = 640.dp
    val NavigationPane = 320.dp
    val ListPane = 380.dp

    /** The chat header's model selector on wide windows (on phones it takes all the room the bar has). */
    val HeaderSelector = 480.dp
}

/** Outer gutters grow with the window; spacing between semantic elements does not. */
object Gutter {
    fun horizontal(layout: WindowLayout): Dp =
        when (layout.width) {
            SizeClass.COMPACT -> if (layout.widthDp < 360.dp) 12.dp else 16.dp
            SizeClass.MEDIUM -> 24.dp
            SizeClass.EXPANDED -> 32.dp
        }
}

/** Centers content and caps its width; on compact windows this is simply fillMaxWidth. */
fun Modifier.readableWidth(max: Dp): Modifier = fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max).fillMaxWidth()

/**
 * Content padding for scrollable screens: the list stays full-width (scrollable anywhere) while
 * its content is kept within [max] and centered in the content area.
 */
@androidx.compose.runtime.Composable
fun adaptivePadding(max: Dp, top: Dp = 8.dp, bottom: Dp = 48.dp, minSide: Dp? = null): androidx.compose.foundation.layout.PaddingValues {
    val l = LocalWindowLayout.current
    val area = l.widthDp - if (l.persistentNavigation) ContentWidth.NavigationPane else 0.dp
    val side = maxOf(minSide ?: Gutter.horizontal(l), (area - max) / 2)
    return androidx.compose.foundation.layout.PaddingValues(start = side, end = side, top = top, bottom = bottom)
}
