package dev.flak.ai.ui.chat

import androidx.compose.runtime.staticCompositionLocalOf

/** Selection belongs to a stable message/block ID, not to a recyclable Android TextView. */
internal class ChatSelectionState {
    private var selectedKey: String? = null
    private var start = -1
    private var end = -1

    fun activate(key: String) {
        if (selectedKey != key) {
            selectedKey = key
            start = -1
            end = -1
        }
    }

    fun capture(key: String, selectionStart: Int, selectionEnd: Int) {
        if (selectionEnd > selectionStart && selectionStart >= 0) {
            activate(key)
            start = selectionStart
            end = selectionEnd
        }
    }

    fun range(key: String, textLength: Int): IntRange? =
        if (selectedKey == key && start >= 0 && end > start && end <= textLength) start until end else null
}

internal val LocalChatSelectionState = staticCompositionLocalOf<ChatSelectionState?> { null }
