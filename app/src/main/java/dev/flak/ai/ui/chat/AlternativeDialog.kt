package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.flak.ai.R

/**
 * The alternative wording for an image the provider refused. The user edits it and confirms; only
 * the confirmation starts a new request (docs/CONTENT_POLICY.md).
 */
@Composable
fun AlternativeDialog(state: ChatViewModel.Alternative, onConfirm: (String) -> Unit, onDismiss: () -> Unit,
    /** No suggestion came: ask the text model again (its answer differs each time). */
    onRetry: (() -> Unit)? = null,
    /** No suggestion came: the same request to another generator (IMG-05 keeps it from the one that refused it only). */
    onOtherGenerator: (() -> Unit)? = null) {
    val initial = when (state) {
        is ChatViewModel.Alternative.Ready -> state.text
        is ChatViewModel.Alternative.Manual -> state.text
        else -> null
    }
    val manual = state as? ChatViewModel.Alternative.Manual
    val rejected = (state as? ChatViewModel.Alternative.Ready)?.rejected ?: manual?.rejected.orEmpty()
    var text by remember(state.messageId, initial) { mutableStateOf(initial.orEmpty()) }
    // The refused prompt (or, when nothing could be suggested, the unedited request) is never sent again.
    val changed = !dev.flak.ai.domain.visual.AlternativeText.same(text, rejected) &&
        (manual == null || !dev.flak.ai.domain.visual.AlternativeText.same(text, manual.text))
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("alternative-dialog"),
        title = { Text(stringResource(R.string.chat_alternative_title)) },
        text = { AlternativeContent(initial, text, manual?.reason, onRetry, onOtherGenerator) { text = it } },
        confirmButton = {
            TextButton({ onConfirm(text) }, enabled = initial != null && text.isNotBlank() && changed, modifier = Modifier.testTag("alternative-send")) {
                Text(stringResource(R.string.chat_alternative_send))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.chat_alternative_cancel)) } },
    )
}

/**
 * The dialog's text with, when no suggestion came ([manualReason] non-null), the ways on (the user, 2026-10-23: «Який сенс в
 * альтернативі якщо все одно треба дописувати там щось вручну»): another try, or the same request to another generator.
 */
@Composable
fun AlternativeContent(ready: String?, text: String, manualReason: String?, onRetry: (() -> Unit)?, onOtherGenerator: (() -> Unit)?, onText: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AlternativeBody(ready, text, manualReason, onText)
        // One under the other: side by side in a dialog «Інший генератор» broke into three lines (Pixel 10, 8.0.9, 11:34).
        if (ready != null && manualReason != null) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            onRetry?.let { androidx.compose.material3.OutlinedButton(it, Modifier.fillMaxWidth().testTag("alternative-retry")) { Text(stringResource(R.string.chat_alternative_retry), maxLines = 1) } }
            onOtherGenerator?.let { androidx.compose.material3.OutlinedButton(it, Modifier.fillMaxWidth().testTag("alternative-other-generator")) { Text(stringResource(R.string.chat_alternative_other_generator), maxLines = 1) } }
        }
    }
}

/**
 * The dialog's content: progress until the text is ready, then the editable wording. [manualReason]
 * non-null: no suggestion could be made; it says so, with the provider's reason, above the request.
 */
@Composable
fun AlternativeBody(ready: String?, text: String, manualReason: String? = null, onText: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (ready == null)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.chat_alternative_loading), style = MaterialTheme.typography.bodyMedium)
            }
        else {
            if (manualReason != null) {
                Text(stringResource(R.string.chat_alternative_manual), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("alternative-manual"))
                if (manualReason.isNotBlank())
                    Text(stringResource(R.string.chat_alternative_reason, manualReason), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else
                Text(stringResource(R.string.chat_alternative_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(text, onText, Modifier.fillMaxWidth().testTag("alternative-text"), minLines = 3, maxLines = 8)
        }
    }
}
