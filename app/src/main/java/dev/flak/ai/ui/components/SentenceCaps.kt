package dev.flak.ai.ui.components

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * KEY-01 (the user, 2026-11-13: «не вводиться автоматично з великої літери … правила клавіатури гбоард не перейшли сюди»):
 * Compose 1.11 asks for sentence capitals in `inputType` but never fills [EditorInfo.initialCapsMode], which an
 * `EditText` sets from the text before the cursor (logcat on Pixel 10: `inputType=0x2c001 initialCapsMode=0`). Gboard
 * reads it when a field starts, so an empty composer opened in lower case. Every text field FlaK draws starts with the
 * capitals its own connection reports, as an `EditText` would; a field that asks for none gets none.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SentenceCapsInput(content: @Composable () -> Unit) =
    InterceptPlatformTextInput(
        interceptor = { request, next ->
            next.startInputMethod(
                object : PlatformTextInputMethodRequest {
                    override fun createInputConnection(outAttrs: EditorInfo): InputConnection {
                        val connection = request.createInputConnection(outAttrs)
                        outAttrs.initialCapsMode = initialCaps(outAttrs.inputType) { connection.getCursorCapsMode(it) }
                        return connection
                    }
                },
            )
        },
        content = content,
    )

/** What an `EditText` reports at start: the caps the field asks for that apply at its cursor, none for other kinds of input. */
internal fun initialCaps(inputType: Int, cursorCaps: (Int) -> Int): Int {
    val asked = inputType and (EditorInfo.TYPE_TEXT_FLAG_CAP_CHARACTERS or EditorInfo.TYPE_TEXT_FLAG_CAP_WORDS or EditorInfo.TYPE_TEXT_FLAG_CAP_SENTENCES)
    if (inputType and EditorInfo.TYPE_MASK_CLASS != EditorInfo.TYPE_CLASS_TEXT || asked == 0) return 0
    return runCatching { cursorCaps(asked) }.getOrDefault(0)
}
