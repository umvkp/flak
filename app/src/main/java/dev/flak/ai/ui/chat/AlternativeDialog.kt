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
fun AlternativeDialog(state: ChatViewModel.Alternative, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    val ready = state as? ChatViewModel.Alternative.Ready
    var text by remember(ready?.messageId, ready?.text) { mutableStateOf(ready?.text.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("alternative-dialog"),
        title = { Text(stringResource(R.string.chat_alternative_title)) },
        text = { AlternativeBody(ready?.text, text) { text = it } },
        confirmButton = {
            TextButton({ onConfirm(text) }, enabled = ready != null && text.isNotBlank(), modifier = Modifier.testTag("alternative-send")) {
                Text(stringResource(R.string.chat_alternative_send))
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.chat_alternative_cancel)) } },
    )
}

/** The dialog's content: progress until the text is ready, then the editable wording. */
@Composable
fun AlternativeBody(ready: String?, text: String, onText: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (ready == null)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.chat_alternative_loading), style = MaterialTheme.typography.bodyMedium)
            }
        else {
            Text(stringResource(R.string.chat_alternative_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(text, onText, Modifier.fillMaxWidth().testTag("alternative-text"), minLines = 3, maxLines = 8)
        }
    }
}
