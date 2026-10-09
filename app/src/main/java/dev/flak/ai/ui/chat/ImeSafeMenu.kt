package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The keyboard's height in the chat, as a State read only where it is needed (never during
 * composition of a message), so the list does not recompose on every IME animation frame.
 */
val LocalImeBottom = staticCompositionLocalOf<State<Int>> { mutableIntStateOf(0) }

@Composable
internal fun rememberImeBottom(): State<Int> {
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    return remember(ime, density) { derivedStateOf { ime.getBottom(density) } }
}

/** How long a menu waits for the keyboard to close before it opens anyway. */
internal const val IME_CLOSE_WAIT_MS = 600L

/**
 * Opens a message menu without the keyboard bounce seen on Pixel 10: a menu is a focusable popup,
 * so it took focus from the composer (the keyboard closed and the list moved), and on dismiss the
 * focus went back to the composer (the keyboard opened and the list moved again). With the
 * keyboard open, the composer's focus is cleared for good and the menu opens once the keyboard is
 * down, so the list moves once and the menu appears where it stays.
 */
@Composable
fun rememberImeSafeOpener(open: () -> Unit): () -> Unit {
    val ime = LocalImeBottom.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val latest = rememberUpdatedState(open)
    val scope = rememberCoroutineScope()
    return remember(ime, focus, keyboard, scope) {
        {
            if (ime.value <= 0) latest.value()
            else {
                focus.clearFocus(force = true)
                keyboard?.hide()
                scope.launch {
                    withTimeoutOrNull(IME_CLOSE_WAIT_MS) { snapshotFlow { ime.value }.first { it <= 0 } }
                    latest.value()
                }
            }
        }
    }
}
