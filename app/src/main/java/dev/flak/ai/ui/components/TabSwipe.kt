package dev.flak.ai.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** A horizontal tab gesture for vertical lists that contain no horizontal media controls. */
object TabSwipe {
    fun target(current: Int, count: Int, dx: Float, dy: Float, threshold: Float): Int = when {
        count < 2 || abs(dx) < threshold || abs(dx) <= abs(dy) * 1.5f -> current
        dx < 0f -> (current + 1).coerceAtMost(count - 1)
        else -> (current - 1).coerceAtLeast(0)
    }
}

@Composable
fun Modifier.tabSwipe(current: Int, count: Int, onSelect: (Int) -> Unit): Modifier {
    val threshold = with(LocalDensity.current) { 64.dp.toPx() }
    val axisLock = with(LocalDensity.current) { 16.dp.toPx() }
    return pointerInput(current, count) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dx = 0f
            var dy = 0f
            var horizontal = false
            var pressed = true
            while (pressed) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                val delta = change.positionChange()
                dx += delta.x
                dy += delta.y
                if (!horizontal && abs(dx) > axisLock && abs(dx) > abs(dy) * 1.5f) horizontal = true
                if (horizontal) change.consume()
                pressed = change.pressed
            }
            if (horizontal) TabSwipe.target(current, count, dx, dy, threshold).takeIf { it != current }?.let(onSelect)
        }
    }
}
