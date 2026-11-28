package dev.flak.ai.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.flak.ai.R

/**
 * The alternative wording for an image the provider refused. The user edits it and confirms; only
 * the confirmation starts a new request (docs/CONTENT_POLICY.md). The text shows as the model writes it, and «Створити» works
 * without an edit (ALT-01, the user, 2026-10-27: «Не потрібні кнопки … Просто альтернативний текст, який можна редагувати»).
 */
@Composable
fun AlternativeDialog(state: ChatViewModel.Alternative, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val sending = state as? ChatViewModel.Alternative.Sending
    val initial = when (state) {
        is ChatViewModel.Alternative.Ready -> state.text
        is ChatViewModel.Alternative.Manual -> state.text
        is ChatViewModel.Alternative.Sending -> state.text
        else -> null
    }
    // While sending, the dialog keeps what it showed before (its reason, its notes).
    val shown = sending?.previous ?: state
    val manual = shown as? ChatViewModel.Alternative.Manual
    val error = (shown as? ChatViewModel.Alternative.Ready)?.error ?: manual?.error.orEmpty()
    // Keyed on the text the dialog was opened with, so the user's edit survives «Створити» → sending → an error back.
    val source = when (shown) {
        is ChatViewModel.Alternative.Ready -> shown.text
        is ChatViewModel.Alternative.Manual -> shown.text
        else -> null
    }
    var text by remember(state.messageId, source) { mutableStateOf(initial.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("alternative-dialog"),
        title = { Text(stringResource(R.string.chat_alternative_title)) },
        text = { AlternativeBody(initial, text, manual?.reason, (state as? ChatViewModel.Alternative.Loading)?.partial.orEmpty(),
            again = manual?.again == true, error = if (sending != null) "" else error) { text = it } },
        confirmButton = { AlternativeCreateButton(sending != null, canCreateAlternative(initial, text)) { onConfirm(text) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.chat_alternative_cancel)) } },
    )
}

/** IMG-160: «Створити» shows progress while the request is handed over, and cannot be tapped again meanwhile. */
@Composable
fun AlternativeCreateButton(sending: Boolean, ready: Boolean, onClick: () -> Unit) {
    TextButton(onClick, enabled = !sending && ready, modifier = Modifier.testTag("alternative-send")) {
        if (sending) {
            val busy = stringResource(R.string.chat_alternative_sending)
            CircularProgressIndicator(Modifier.size(16.dp).semantics { contentDescription = busy }.testTag("alternative-send-progress"), strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(stringResource(R.string.chat_alternative_send))
    }
}

/** «Створити» works once the text is written, edited or not (ALT-01): the refused prompt itself is never sent again (IMG-05). */
fun canCreateAlternative(ready: String?, text: String) = ready != null && text.isNotBlank()

/**
 * The dialog's content: while the text is being written, a progress row and the text so far ([partial]); then the editable
 * wording. [manualReason] non-null: no suggestion could be made; it says so, with the provider's reason, above the request.
 */
@Composable
fun AlternativeBody(ready: String?, text: String, manualReason: String? = null, partial: String = "", again: Boolean = false, error: String = "",
    onText: (String) -> Unit) {
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (ready == null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.chat_alternative_loading), style = MaterialTheme.typography.bodyMedium)
            }
            if (partial.isNotBlank())
                Text(partial, style = MaterialTheme.typography.bodyMedium, maxLines = 8, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().testTag("alternative-partial"))
        } else {
            if (manualReason != null) {
                Text(stringResource(R.string.chat_alternative_manual), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("alternative-manual"))
                if (again) Text(stringResource(R.string.chat_alternative_manual_again), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("alternative-manual-again"))
                if (manualReason.isNotBlank())
                    Text(stringResource(R.string.chat_alternative_reason, manualReason), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else
                Text(stringResource(R.string.chat_alternative_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(text, onText, Modifier.fillMaxWidth().testTag("alternative-text"), minLines = 3, maxLines = 8)
            if (error.isNotBlank()) Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("alternative-error"))
        }
    }
}
