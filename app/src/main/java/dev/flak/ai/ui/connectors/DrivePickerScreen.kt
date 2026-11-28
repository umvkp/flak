@file:OptIn(ExperimentalMaterial3Api::class)

package dev.flak.ai.ui.connectors

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.R
import dev.flak.ai.domain.connectors.DriveFile
import dev.flak.ai.domain.connectors.GoogleApiClient
import dev.flak.ai.domain.connectors.GoogleAuth
import dev.flak.ai.ui.adaptive.adaptivePadding
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.Tokens
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface DrivePickerKind {
    val titleRes: Int
    val mimeQuery: String?

    data object Drive : DrivePickerKind {
        override val titleRes: Int = R.string.connectors_picker_drive_title
        override val mimeQuery: String? = null
    }

    data object Docs : DrivePickerKind {
        override val titleRes: Int = R.string.connectors_picker_docs_title
        override val mimeQuery: String? = GoogleApiClient.mimeIs("application/vnd.google-apps.document")
    }

    data object Sheets : DrivePickerKind {
        override val titleRes: Int = R.string.connectors_picker_sheets_title
        override val mimeQuery: String? = GoogleApiClient.mimeIs("application/vnd.google-apps.spreadsheet")
    }
}

@HiltViewModel
class DrivePickerViewModel @Inject constructor(
    private val api: GoogleApiClient,
    private val auth: GoogleAuth,
) : ViewModel() {
    private val _files = MutableStateFlow<List<DriveFile>>(emptyList())
    val files: StateFlow<List<DriveFile>> = _files.asStateFlow()

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _state = MutableStateFlow<PickerState>(PickerState.Loading)
    val state: StateFlow<PickerState> = _state.asStateFlow()
    private var fetchJob: kotlinx.coroutines.Job? = null

    fun load(kind: DrivePickerKind) = fetch(kind.mimeQuery, "Failed to load files")

    fun search(kind: DrivePickerKind) {
        val q = _query.value.trim()
        val combined = driveSearchQuery(kind.mimeQuery, q)
        fetch(combined, "Search failed")
    }

    private fun fetch(query: String?, fallbackError: String) {
        fetchJob?.cancel()
        _state.value = PickerState.Loading
        fetchJob = viewModelScope.launch {
            val result = api.listDriveFilesPage(query = query)
            result.fold(
                onSuccess = { page ->
                    this@launch.ensureActive()
                    _files.value = page.files
                    _state.value = if (page.files.isEmpty()) PickerState.Empty else PickerState.Loaded(hasMore = page.hasMore)
                },
                onFailure = { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    this@launch.ensureActive()
                    _state.value = PickerState.Error(error.message ?: fallbackError, recoverable = true)
                },
            )
        }
    }

    fun setQuery(value: String) {
        _query.value = value
    }
}

/** The Drive `q` for a picker search: the kind's filter and the typed name, escaped (a «'» broke the query). */
internal fun driveSearchQuery(base: String?, typed: String): String? =
    if (typed.isBlank()) base else listOfNotNull(base, "(" + GoogleApiClient.nameContains(typed.trim()) + ")").joinToString(" and ")

/** What an agent needs to use a picked file: its name, kind and ID (agents read Google files by ID). */
internal fun agentReference(file: DriveFile): String = "${file.name} (Google ${googleKind(file.mimeType)}, ID: ${file.id})"

private fun googleKind(mime: String) = when (mime) {
    "application/vnd.google-apps.document" -> "Docs"
    "application/vnd.google-apps.spreadsheet" -> "Sheets"
    else -> "Drive"
}

sealed interface PickerState {
    data object Loading : PickerState
    data class Loaded(val hasMore: Boolean = false) : PickerState
    data object Empty : PickerState
    data class Error(val reason: String, val recoverable: Boolean) : PickerState
}

@Composable
fun DrivePickerRoute(
    kind: DrivePickerKind,
    onBack: () -> Unit,
    vm: DrivePickerViewModel = hiltViewModel(),
) {
    var picked by remember { mutableStateOf<DriveFile?>(null) }
    picked?.let { file -> PickedFileDialog(file, onDismiss = { picked = null }) }
    val files by vm.files.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(kind) { vm.load(kind) }
    DrivePickerScreen(
        kind = kind,
        state = state,
        files = files,
        query = query,
        onBack = onBack,
        onQueryChange = vm::setQuery,
        onSubmit = { vm.search(kind) },
        onPick = { picked = it },
    )
}

/** A picked file: open it in Google, or copy the reference an agent reads it by. */
@Composable
private fun PickedFileDialog(file: DriveFile, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val notices = LocalNotices.current
    val copiedMsg = stringResource(R.string.connectors_picker_copied)
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Text(
                stringResource(R.string.connectors_picker_pick_body, file.id),
                Modifier.verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            TextButton(onClick = {
                copyToClipboard(context, agentReference(file), "Google")
                if (notices != null) notices.post(copiedMsg)
                else android.widget.Toast.makeText(context, copiedMsg, android.widget.Toast.LENGTH_SHORT).show()
                onDismiss()
            }) { Text(stringResource(R.string.connectors_picker_copy_for_agent)) }
        },
        dismissButton = {
            file.webViewLink?.takeIf { it.startsWith("https://") }?.let { link ->
                TextButton(onClick = { runCatching { uri.openUri(link) }; onDismiss() }) { Text(stringResource(R.string.connectors_picker_open)) }
            } ?: TextButton(onClick = onDismiss) { Text(stringResource(R.string.connectors_picker_close)) }
        },
    )
}

@Composable
fun DrivePickerScreen(
    kind: DrivePickerKind,
    state: PickerState,
    files: List<DriveFile>,
    query: String,
    onBack: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onPick: (DriveFile) -> Unit,
) {
    Scaffold(
        topBar = { ScreenTopBar(title = stringResource(kind.titleRes), onBack = onBack) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            FlakSearchBar(
                query = query,
                onQueryChange = onQueryChange,
                placeholder = stringResource(R.string.connectors_picker_search_placeholder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Tokens.Spacing.lg, vertical = Tokens.Spacing.sm),
                onSubmit = onSubmit,
            )
            when (state) {
                PickerState.Loading -> LoadingState(label = stringResource(R.string.connectors_picker_loading))
                PickerState.Empty -> EmptyStateView(
                    title = stringResource(R.string.connectors_picker_empty_title),
                    body = stringResource(R.string.connectors_picker_empty_body),
                )
                is PickerState.Error -> ErrorState(
                    title = stringResource(R.string.connectors_picker_error_title),
                    body = state.reason,
                    onRetry = onSubmit,
                )
                is PickerState.Loaded -> FilesList(files, state.hasMore, onPick)
            }
        }
    }
}

@Composable
private fun FilesList(files: List<DriveFile>, hasMore: Boolean, onPick: (DriveFile) -> Unit) {
    LazyColumn(contentPadding = adaptivePadding(max = 640.dp, top = Tokens.Spacing.sm, bottom = Tokens.Spacing.block)) {
        items(files, key = { it.id }, contentType = { "file" }) { f -> FileRow(f, onPick) }
        if (hasMore) {
            item(key = "drive-more-hint", contentType = "hint") {
                Text(
                    text = stringResource(R.string.connectors_picker_more_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .padding(horizontal = Tokens.Spacing.lg, vertical = Tokens.Spacing.md)
                        .testTag("drive-picker-more-hint"),
                )
            }
        }
    }
}

@Composable
private fun FileRow(f: DriveFile, onPick: (DriveFile) -> Unit) {
    SettingsGroup(modifier = Modifier.padding(horizontal = Tokens.Spacing.lg, vertical = Tokens.Spacing.xs)) {
        SettingsRow(
            title = f.name,
            subtitle = f.subtitle().takeIf { it.isNotBlank() },
            onClick = { onPick(f) },
        )
    }
}

private fun DriveFile.subtitle(): String {
    val parts = mutableListOf<String>()
    if (modifiedTime != null) parts += modifiedTime.take(10)
    if (size > 0) parts += humanBytes(size)
    return parts.joinToString(" • ")
}

private fun humanBytes(n: Long): String = when {
    n >= 1_000_000 -> "${n / 1_000_000} MB"
    n >= 1_000 -> "${n / 1_000} KB"
    else -> "$n B"
}
