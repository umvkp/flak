@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package dev.flak.ai.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.data.*
import dev.flak.ai.ui.components.ConfirmDialog
import dev.flak.ai.ui.components.EmptyState
import dev.flak.ai.ui.components.ScreenTopBar
import dev.flak.ai.ui.components.shareFile
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LibraryFilter(val label: String) {
    ALL("Усі"),
    PHOTO("Фото"),
    VIDEO("Відео"),
    FILES("Файли"),
}

/**
 * A single browsable item, merged from two real sources: [GeneratedImage] (AI-generated, existing
 * table, untouched) and [LibraryItem] (imported images/files, new — see [dev.flak.ai.ui.chat.ChatViewModel.attach]).
 * There is deliberately no video source yet (no video generation, no video attach path) — the
 * [LibraryFilter.VIDEO] tab is honest about that rather than fabricating entries.
 */
data class LibraryEntry(
    val id: String,
    val path: String,
    val mime: String,
    val kind: String,
    val source: String,
    val displayName: String,
    val size: Long,
    val created: Long,
) {
    companion object {
        fun of(g: GeneratedImage) = LibraryEntry(g.id, g.path, g.mime, LibraryKind.PHOTO, LibrarySource.GENERATED, g.prompt.ifBlank { File(g.path).name }, 0, g.created)

        fun of(i: LibraryItem) = LibraryEntry(i.id, i.path, i.mime, i.kind, i.source, i.displayName.ifBlank { File(i.path).name }, i.size, i.created)
    }
}

private fun LibraryEntry.matches(filter: LibraryFilter) =
    when (filter) {
        LibraryFilter.ALL -> true
        LibraryFilter.PHOTO -> kind == LibraryKind.PHOTO
        LibraryFilter.VIDEO -> kind == LibraryKind.VIDEO
        LibraryFilter.FILES -> kind == LibraryKind.FILE
    }

@HiltViewModel
class LibraryViewModel
@Inject
constructor(private val dao: LumaDao, private val notices: Notices) : ViewModel() {
    val entries =
        combine(dao.images(), dao.libraryItems()) { generated, imported -> (generated.map(LibraryEntry::of) + imported.map(LibraryEntry::of)).sortedByDescending { it.created } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filter = MutableStateFlow(LibraryFilter.ALL)
    val selection = MutableStateFlow<Set<String>>(emptySet())

    fun setFilter(f: LibraryFilter) {
        filter.value = f
    }

    fun toggle(id: String) = selection.update { if (id in it) it - id else it + id }

    fun clearSelection() {
        selection.value = emptySet()
    }

    fun deleteSelected() =
        viewModelScope.launch {
            val ids = selection.value
            val toDelete = entries.value.filter { it.id in ids }
            if (toDelete.isEmpty()) return@launch
            val generatedPaths = toDelete.filter { it.source == LibrarySource.GENERATED }.map { it.path }
            val importedIds = toDelete.filter { it.source != LibrarySource.GENERATED }.map { it.id }
            if (generatedPaths.isNotEmpty()) dao.deleteImagesAt(generatedPaths)
            if (importedIds.isNotEmpty()) dao.deleteLibraryItems(importedIds)
            withContext(Dispatchers.IO) { toDelete.forEach { runCatching { File(it.path).delete() } } }
            notices.post(if (toDelete.size == 1) "Видалено 1 елемент" else "Видалено ${toDelete.size} елементів")
            selection.value = emptySet()
        }
}

@Composable
fun LibraryRoute(onBack: () -> Unit, openImage: (String) -> Unit, vm: LibraryViewModel = hiltViewModel()) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val selecting = selection.isNotEmpty()
    val shown = remember(entries, filter) { entries.filter { it.matches(filter) } }
    var confirmDelete by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    BackHandler(enabled = selecting) { vm.clearSelection() }

    Scaffold(
        topBar = {
            if (selecting)
                TopAppBar(
                    title = { Text("Вибрано: ${selection.size}") },
                    navigationIcon = { IconButton({ vm.clearSelection() }) { Icon(Icons.Filled.Close, "Скасувати вибір") } },
                    actions = { IconButton({ confirmDelete = true }) { Icon(Icons.Outlined.Delete, "Видалити вибране") } },
                )
            else ScreenTopBar("Бібліотека", onBack)
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibraryFilter.entries.forEach { f -> FilterChip(filter == f, { vm.setFilter(f) }, label = { Text(f.label) }) }
            }
            Box(Modifier.weight(1f)) {
                if (shown.isEmpty()) EmptyState("Бібліотека порожня", emptyHint(filter), Modifier.align(Alignment.Center))
                else if (filter == LibraryFilter.FILES)
                    LazyColumn {
                        items(shown, key = { it.id }) { entry ->
                            FileRow(entry, selecting, entry.id in selection, onToggle = { vm.toggle(entry.id) }, onOpen = { scope.launch { shareFile(context, File(entry.path), entry.mime) } })
                        }
                    }
                else
                    LazyVerticalGrid(GridCells.Adaptive(120.dp), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(shown, key = { it.id }) { entry ->
                            LibraryTile(entry, selecting, entry.id in selection, onClick = { if (selecting) vm.toggle(entry.id) else openImage(entry.path) }, onLongClick = { vm.toggle(entry.id) })
                        }
                    }
            }
        }
    }
    if (confirmDelete)
        ConfirmDialog("Видалити ${selection.size} елемент(и)?", "Файли буде видалено з пристрою.", dismiss = { confirmDelete = false }) {
            vm.deleteSelected()
            confirmDelete = false
        }
}

private fun emptyHint(filter: LibraryFilter) =
    when (filter) {
        LibraryFilter.ALL -> "Згенеровані та додані в чатах фото зʼявляться тут."
        LibraryFilter.PHOTO -> "Згенеровані та додані в чатах фото зʼявляться тут."
        LibraryFilter.VIDEO -> "Відео зʼявляться тут, коли FlaK підтримуватиме генерацію або імпорт відео."
        LibraryFilter.FILES -> "Файли, додані в чатах, зʼявляться тут."
    }

@Composable
private fun LibraryTile(entry: LibraryEntry, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        if (entry.kind == LibraryKind.PHOTO) AsyncImage(File(entry.path), entry.displayName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                Icon(if (entry.kind == LibraryKind.VIDEO) Icons.Outlined.Videocam else Icons.Outlined.InsertDriveFile, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        if (selecting)
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                "Вибрано",
                tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)).padding(2.dp),
            )
        if (entry.source == LibrarySource.GENERATED)
            Surface(shape = CircleShape, color = Color.Black.copy(alpha = 0.45f), modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)) {
                Icon(Icons.Outlined.PermMedia, "Згенеровано FlaK", tint = Color.White, modifier = Modifier.padding(4.dp))
            }
    }
}

@Composable
private fun FileRow(entry: LibraryEntry, selecting: Boolean, selected: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    ListItem(
        headlineContent = { Text(entry.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(sizeLabel(entry.size)) },
        leadingContent = { Icon(Icons.Outlined.InsertDriveFile, null) },
        trailingContent = { if (selecting) Checkbox(selected, { onToggle() }) },
        modifier = Modifier.combinedClickable(onClick = { if (selecting) onToggle() else onOpen() }, onLongClick = onToggle),
    )
}

private fun sizeLabel(bytes: Long): String =
    when {
        bytes <= 0 -> ""
        bytes < 1024 * 1024 -> "${bytes / 1024} КБ"
        else -> "%.1f МБ".format(bytes / (1024.0 * 1024.0))
    }
