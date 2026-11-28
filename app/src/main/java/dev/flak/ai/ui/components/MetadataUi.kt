package dev.flak.ai.ui.components

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.domain.privacy.ExportGate
import dev.flak.ai.domain.privacy.MetaCategory
import dev.flak.ai.domain.privacy.MetadataNotRemoved
import dev.flak.ai.domain.privacy.MetadataReport

@StringRes fun MetaCategory.labelRes(): Int = when (this) {
    MetaCategory.LOCATION -> R.string.meta_cat_location
    MetaCategory.DEVICE -> R.string.meta_cat_device
    MetaCategory.PEOPLE -> R.string.meta_cat_people
    MetaCategory.DATES -> R.string.meta_cat_dates
    MetaCategory.SOFTWARE -> R.string.meta_cat_software
    MetaCategory.DESCRIPTION -> R.string.meta_cat_description
    MetaCategory.IDS -> R.string.meta_cat_ids
    MetaCategory.CUSTOM -> R.string.meta_cat_custom
    MetaCategory.THUMBNAIL -> R.string.meta_cat_thumbnail
    MetaCategory.PATHS -> R.string.meta_cat_paths
    MetaCategory.PROVENANCE -> R.string.meta_cat_provenance
    MetaCategory.APPENDED -> R.string.meta_cat_appended
    MetaCategory.TRACKS -> R.string.meta_cat_tracks
}

@StringRes fun MetadataNotRemoved.Reason.labelRes(): Int = when (this) {
    MetadataNotRemoved.Reason.UNSUPPORTED -> R.string.meta_reason_unsupported
    MetadataNotRemoved.Reason.MALFORMED -> R.string.meta_reason_malformed
    MetadataNotRemoved.Reason.SIGNED -> R.string.meta_reason_signed
    MetadataNotRemoved.Reason.ENCRYPTED -> R.string.meta_reason_encrypted
    MetadataNotRemoved.Reason.TOO_LARGE -> R.string.meta_reason_too_large
    MetadataNotRemoved.Reason.VERIFY_FAILED -> R.string.meta_reason_verify_failed
}

object MetadataLabels {
    /** The reason a failure keeps by name (NormalizedError.message) as its string. */
    @StringRes fun metadataReason(name: String): Int =
        (MetadataNotRemoved.Reason.entries.find { it.name == name } ?: MetadataNotRemoved.Reason.UNSUPPORTED).labelRes()
}

/** «Геолокація, Пристрій, Дати» in the order of [MetaCategory], or «Метаданих не знайдено». */
fun removedText(context: Context, report: MetadataReport): String {
    val removed = MetaCategory.entries.filter { it in report.removed }.map { AppLanguageSettings.text(context, it.labelRes()) }
    val text = removed.joinToString(", ").ifEmpty { AppLanguageSettings.text(context, R.string.meta_removed_nothing) }
    return if (report.partial) text + ". " + AppLanguageSettings.text(context, R.string.meta_partial) else text
}

/**
 * The shell's host for [ExportGate]: the question when a file could not be cleaned (its original leaves only on the user's
 * «Поділитися без очищення»), and the short result notice when «Показувати результат очищення» is on.
 */
@Composable
fun MetadataExportHost() {
    val context = LocalContext.current
    val notices = LocalNotices.current
    LaunchedEffect(Unit) {
        ExportGate.results.collect { r ->
            val text = if (r.removed.isEmpty()) AppLanguageSettings.text(context, R.string.meta_result_none, r.name)
                else AppLanguageSettings.text(context, R.string.meta_result, r.name, removedText(context, r))
            if (notices != null) notices.post(text)
            else android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    val ask by ExportGate.asks.collectAsStateWithLifecycle()
    val current = ask ?: return
    AlertDialog(
        onDismissRequest = { current.cancel() },
        modifier = Modifier.testTag("metadata-export-dialog"),
        title = { Text(stringResource(R.string.meta_export_title)) },
        text = {
            Text(
                stringResource(if (current.save) R.string.meta_save_body else R.string.meta_export_body, current.name, stringResource(current.reason.labelRes())),
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton({ current.cancel() }) { Text(stringResource(if (current.save) R.string.meta_save_cancel else R.string.meta_export_cancel)) } },
        dismissButton = { TextButton({ current.share() }, Modifier.testTag("metadata-share-original")) { Text(stringResource(if (current.save) R.string.meta_save_original else R.string.meta_export_original)) } },
    )
}
