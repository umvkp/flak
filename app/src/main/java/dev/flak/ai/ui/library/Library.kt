@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)

package dev.flak.ai.ui.library

import dev.flak.ai.ui.components.FlakBottomSheet
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.*
import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.OfficeDocumentParser
import dev.flak.ai.domain.readBounded
import dev.flak.ai.ui.components.ConfirmDialog
import dev.flak.ai.ui.components.EmptyState
import dev.flak.ai.ui.components.ScreenTopBar
import dev.flak.ai.ui.components.shareFile
import dev.flak.ai.ui.theme.LocalMotion
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class LibraryFilter(@StringRes val labelRes: Int) {
    ALL(R.string.lib_filter_all),
    PHOTO(R.string.lib_filter_photo),
    VIDEO(R.string.lib_filter_video),
    FILES(R.string.lib_filter_files),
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
    /** Source chat when this item was imported or successfully generated there. */
    val conversationId: String? = null,
    /** The model that made it, for a [LibrarySource.GENERATED] entry's own details view. */
    val model: String = "",
    /** The row is a [GeneratedImage]. [source] does not say it: a generated video is a [LibraryItem]. */
    val generatedImage: Boolean = false,
) {
    companion object {
        fun of(g: GeneratedImage) = LibraryEntry(g.id, g.path, g.mime, LibraryKind.PHOTO, LibrarySource.GENERATED, g.prompt.ifBlank { File(g.path).name }, 0, g.created, model = g.model, generatedImage = true)

        fun of(i: LibraryItem) = LibraryEntry(i.id, i.path, i.mime, i.kind, i.source, i.displayName.ifBlank { File(i.path).name }, i.size, i.created, conversationId = i.conversationId)
    }
}

enum class LibrarySort(@StringRes val labelRes: Int) {
    NEWEST(R.string.lib_sort_newest),
    OLDEST(R.string.lib_sort_oldest),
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
constructor(@ApplicationContext private val context: Context, private val dao: LumaDao, private val visual: VisualDao, private val notices: Notices, private val session: Session, private val creator: ConversationCreator) : ViewModel() {
    private val raw =
        combine(dao.images(), dao.libraryItems(), visual.deliveredSnapshots()) { generated, imported, snapshots ->
            val owners = buildMap {
                snapshots.forEach { snapshot ->
                    val ids = runCatching { JSONArray(snapshot.images) }.getOrDefault(JSONArray())
                    repeat(ids.length()) { index -> putIfAbsent(ids.optString(index), snapshot.conversationId) }
                }
            }
            generated.map { LibraryEntry.of(it).copy(conversationId = owners[it.id]) } + imported.map(LibraryEntry::of)
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val filter = MutableStateFlow(LibraryFilter.ALL)
    val sort = MutableStateFlow(LibrarySort.NEWEST)
    val selection = MutableStateFlow<Set<String>>(emptySet())

    val entries =
        combine(raw, sort) { list, s -> if (s == LibrarySort.NEWEST) list.sortedByDescending { it.created } else list.sortedBy { it.created } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setFilter(f: LibraryFilter) {
        filter.value = f
    }

    fun toggleSort() {
        sort.value = if (sort.value == LibrarySort.NEWEST) LibrarySort.OLDEST else LibrarySort.NEWEST
    }

    fun toggle(id: String) = selection.update { if (id in it) it - id else it + id }

    fun clearSelection() {
        selection.value = emptySet()
    }

    /** SCR-24 (audit 9.5.0): how many of the chosen files a chat still shows — deleting them takes them from the chat too. */
    val inChats = MutableStateFlow(0)
    fun countInChats() = viewModelScope.launch {
        val ids = selection.value
        inChats.value = raw.value.filter { it.id in ids }.count { dao.fileInChats(it.path) }
    }

    fun deleteSelected() =
        viewModelScope.launch {
            val ids = selection.value
            val toDelete = raw.value.filter { it.id in ids }
            if (toDelete.isEmpty()) return@launch
            val generatedPaths = toDelete.filter { it.generatedImage }.map { it.path }
            val importedIds = toDelete.filterNot { it.generatedImage }.map { it.id }
            if (generatedPaths.isNotEmpty()) generatedPaths.chunked(500).forEach { dao.deleteImagesAt(it) }
            if (importedIds.isNotEmpty()) importedIds.chunked(500).forEach { dao.deleteLibraryItems(it) }
            withContext(Dispatchers.IO) { toDelete.forEach { runCatching { File(it.path).delete() } } }
            notices.post(AppLanguageSettings.plural(context, R.plurals.lib_deleted_items, toDelete.size, toDelete.size))
            selection.value = emptySet()
        }

    /** Attaches [entry] to the currently open chat's draft (a new one if none is open) — the same
     * mechanism the Images studio's own "Надіслати в чат" already uses, reused here so a Library item
     * can be reused/attached again without leaving the app's one attachment contract. */
    fun attachToChat(entry: LibraryEntry) =
        viewModelScope.launch {
            // The chat is fixed before the (slow) copy or parse; the draft is then changed in one transaction,
            // so an attachment added to it meanwhile, from here or the chat, is kept.
            val id = runCatching { creator.ensure().conversation.id }.getOrElse { notices.post(it.message.orEmpty()); return@launch }
            val value = try {
                withContext(Dispatchers.IO) {
                    val source = File(entry.path)
                    require(source.isFile) { AppLanguageSettings.text(context, R.string.lib_file_unavailable) }
                    val media = File(context.filesDir, "media").apply { mkdirs() }
                    if (entry.kind == LibraryKind.FILE && !entry.mime.startsWith("audio/")) {
                        val name = entry.displayName.ifBlank { source.name }
                        val text = OfficeDocumentParser(context).parse(name, source.inputStream().use { it.readBounded(MAX_ATTACHMENT_FILE_BYTES) })
                        val target = File(media, "${uid()}.txt")
                        target.writeText(text)
                        "text/plain|${target.absolutePath}"
                    } else {
                        val target = File(media, "${uid()}-${source.name.takeLast(40)}")
                        source.copyTo(target)
                        "${entry.mime}|${target.absolutePath}"
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                notices.post(e.message ?: AppLanguageSettings.text(context, R.string.lib_attach_failed))
                return@launch
            }
            dao.editDraftAttachments(id) { raw ->
                JSONArray(raw).put(JSONObject().put("name", entry.displayName.ifBlank { File(entry.path).name }).put("value", value).apply {
                    // A document goes to the model as its text; the Library's own file stays the original to open (not a copy).
                    if (entry.kind == LibraryKind.FILE) put("originalPath", entry.path).put("mime", entry.mime).put("size", File(entry.path).length())
                }).toString()
            } ?: return@launch
            notices.post(AppLanguageSettings.text(context, R.string.lib_added_to_draft))
        }
}

@Composable
fun LibraryRoute(onBack: () -> Unit, openImage: (String) -> Unit, openChat: (String) -> Unit = {}, vm: LibraryViewModel = hiltViewModel()) {
    val entries by vm.entries.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val sort by vm.sort.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    val selecting = selection.isNotEmpty()
    val pager = rememberPagerState(initialPage = filter.ordinal, pageCount = { LibraryFilter.entries.size })
    val reducedMotion = LocalMotion.current.reduced
    LaunchedEffect(filter, reducedMotion) {
        if (pager.currentPage != filter.ordinal) {
            if (reducedMotion) pager.scrollToPage(filter.ordinal) else pager.animateScrollToPage(filter.ordinal)
        }
    }
    LaunchedEffect(pager) {
        snapshotFlow { pager.settledPage }.distinctUntilChanged().collect { page ->
            if (vm.filter.value.ordinal != page) vm.setFilter(LibraryFilter.entries[page])
        }
    }
    var confirmDelete by remember { mutableStateOf(false) }
    // Z7-10 (audit 9.5.0): an item ticked only to delete it from its details is unticked again on Cancel.
    var tickedForDelete by remember { mutableStateOf<String?>(null) }
    var details by remember { mutableStateOf<LibraryEntry?>(null) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    BackHandler(enabled = selecting) { vm.clearSelection() }

    Scaffold(
        topBar = {
            if (selecting)
                TopAppBar(
                    title = { Text(stringResource(R.string.lib_selected_count, selection.size)) },
                    navigationIcon = { IconButton({ vm.clearSelection() }) { Icon(Icons.Outlined.Close, stringResource(R.string.lib_clear_selection)) } },
                    actions = { IconButton({ confirmDelete = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.lib_delete_selected)) } },
                )
            else
                ScreenTopBar(
                    stringResource(R.string.lib_title),
                    onBack,
                    actions = { IconButton(vm::toggleSort) { Icon(Icons.Outlined.SwapVert, stringResource(sort.labelRes)) } },
                )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LibraryFilter.entries.forEach { f -> FilterChip(filter == f, { vm.setFilter(f) }, label = { Text(stringResource(f.labelRes)) }) }
            }
            // Pager follows the finger and settles with its velocity. Filters and the full-screen
            // media viewer stay outside it and keep their own horizontal gestures.
            HorizontalPager(pager, Modifier.weight(1f)) { page ->
                val pageFilter = LibraryFilter.entries[page]
                val shown = remember(entries, pageFilter) { entries.filter { it.matches(pageFilter) } }
                Box(Modifier.fillMaxSize()) {
                if (shown.isEmpty()) EmptyState(stringResource(R.string.lib_empty_title), emptyHint(pageFilter), Modifier.align(Alignment.Center))
                else if (pageFilter == LibraryFilter.FILES)
                    LazyColumn {
                        items(shown, key = { it.id }) { entry ->
                            FileRow(
                                entry,
                                selecting,
                                entry.id in selection,
                                onToggle = { vm.toggle(entry.id) },
                                onOpen = { scope.launch { shareFile(context, File(entry.path), entry.mime) } },
                                onDetails = { details = entry },
                            )
                        }
                    }
                else
                    LazyVerticalGrid(GridCells.Adaptive(120.dp), contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(shown, key = { it.id }) { entry ->
                            LibraryTile(
                                entry,
                                selecting,
                                entry.id in selection,
                                onClick = {
                                    if (selecting) vm.toggle(entry.id)
                                    else when (libraryOpenAction(entry.kind)) {
                                        LibraryOpen.SHARE -> scope.launch { shareFile(context, File(entry.path), entry.mime) }
                                        // A video used to open in the image viewer: a black screen with photo actions.
                                        LibraryOpen.PLAY -> dev.flak.ai.ui.components.openVideo(context, File(entry.path), entry.mime)
                                        LibraryOpen.VIEW -> openImage(entry.path)
                                    }
                                },
                                onLongClick = { vm.toggle(entry.id) },
                                onDetails = { details = entry },
                            )
                        }
                    }
                }
            }
        }
    }
    val inChats by vm.inChats.collectAsStateWithLifecycle()
    LaunchedEffect(confirmDelete) { if (confirmDelete) vm.countInChats() }
    if (confirmDelete)
        ConfirmDialog(pluralStringResource(R.plurals.lib_delete_items_title, selection.size, selection.size),
            stringResource(R.string.lib_delete_items_body) + if (inChats > 0) "\n\n" + pluralStringResource(R.plurals.lib_delete_in_chats, inChats, inChats) else "", dismiss = { confirmDelete = false; tickedForDelete?.let { vm.toggle(it) }; tickedForDelete = null }) {
            tickedForDelete = null
            vm.deleteSelected()
            confirmDelete = false
        }
    details?.let { entry ->
        LibraryDetailsSheet(
            entry,
            dismiss = { details = null },
            onOpenChat = { id -> details = null; openChat(id) },
            onReuse = { vm.attachToChat(entry); details = null },
            onShare = { scope.launch { shareFile(context, File(entry.path), entry.mime) } },
            onDelete = {
                details = null
                if (entry.id !in selection) { vm.toggle(entry.id); tickedForDelete = entry.id }
                confirmDelete = true
            },
        )
    }
}

@Composable
private fun LibraryDetailsSheet(entry: LibraryEntry, dismiss: () -> Unit, onOpenChat: (String) -> Unit, onReuse: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    FlakBottomSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(entry.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                if (entry.source == LibrarySource.GENERATED) stringResource(R.string.lib_generated_by_flak) + entry.model.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty() else stringResource(R.string.lib_added_in_chat),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val locale = LocalLocale.current.platformLocale
            val formattedDate = remember(entry.created, locale) { SimpleDateFormat("dd.MM.yyyy HH:mm", locale).format(Date(entry.created)) }
            Text(
                listOf(formattedDate, sizeLabel(entry.size).takeIf { it.isNotBlank() }, entry.mime.ifBlank { null }).filterNotNull().joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            if (entry.kind != LibraryKind.FILE)
                TextButton(onReuse, Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start)) { Text(stringResource(R.string.lib_reuse_in_chat)) }
            else TextButton(onReuse, Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start)) { Text(stringResource(R.string.lib_attach_again)) }
            TextButton(onShare, Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start)) { Text(stringResource(R.string.common_share)) }
            entry.conversationId?.let { id -> TextButton({ onOpenChat(id) }, Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start)) { Text(stringResource(R.string.lib_open_source_chat)) } }
            TextButton(onDelete, Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start), colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Text(stringResource(R.string.common_delete)) }
        }
    }
}

@Composable
private fun emptyHint(filter: LibraryFilter) =
    stringResource(
        when (filter) {
            LibraryFilter.ALL -> R.string.lib_empty_hint_photo
            LibraryFilter.PHOTO -> R.string.lib_empty_hint_photo
            LibraryFilter.VIDEO -> R.string.lib_empty_hint_video
            LibraryFilter.FILES -> R.string.lib_empty_hint_files
        }
    )

@Composable
private fun LibraryTile(entry: LibraryEntry, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit, onDetails: () -> Unit) {
    val media = dev.flak.ai.ui.theme.LocalThemeVisualColors.current
    Box(
        Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.media)).combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        if (entry.kind == LibraryKind.PHOTO) AsyncImage(File(entry.path), entry.displayName, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
                Icon(if (entry.kind == LibraryKind.VIDEO) Icons.Outlined.Videocam else Icons.Outlined.InsertDriveFile, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        if (selecting)
            Icon(
                if (selected) Icons.Filled.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                // Only a selected tile is announced as selected; every tile used to say "Вибрано".
                if (selected) stringResource(R.string.common_selected) else null,
                tint = if (selected) MaterialTheme.colorScheme.primary else media.mediaText,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(media.mediaChrome).padding(2.dp),
            )
        else
            Icon(
                Icons.Outlined.Info,
                stringResource(R.string.common_details),
                tint = media.mediaText,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).clip(CircleShape).background(media.mediaChrome).padding(4.dp).clickable(onClick = onDetails),
            )
        if (entry.source == LibrarySource.GENERATED)
            Surface(shape = CircleShape, color = media.mediaChrome, modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)) {
                Icon(Icons.Outlined.PermMedia, stringResource(R.string.lib_generated_by_flak), tint = media.mediaText, modifier = Modifier.padding(4.dp))
            }
    }
}

@Composable
private fun FileRow(entry: LibraryEntry, selecting: Boolean, selected: Boolean, onToggle: () -> Unit, onOpen: () -> Unit, onDetails: () -> Unit) {
    ListItem(
        headlineContent = { Text(entry.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(sizeLabel(entry.size)) },
        leadingContent = { Icon(Icons.Outlined.InsertDriveFile, null) },
        trailingContent = {
            if (selecting) Checkbox(selected, null)
            else IconButton(onDetails) { Icon(Icons.Outlined.Info, stringResource(R.string.common_details)) }
        },
        modifier = Modifier.combinedClickable(onClick = { if (selecting) onToggle() else onOpen() }, onLongClick = onToggle),
    )
}

@Composable
private fun sizeLabel(bytes: Long): String =
    when {
        bytes <= 0 -> ""
        bytes < 1024 * 1024 -> stringResource(R.string.lib_size_kb, bytes / 1024)
        else -> stringResource(R.string.lib_size_mb, bytes / (1024.0 * 1024.0))
    }

internal enum class LibraryOpen { VIEW, PLAY, SHARE }

/** How a tapped library tile opens: photos in FlaK's viewer, videos in a player, files via the system. */
internal fun libraryOpenAction(kind: String): LibraryOpen = when (kind) {
    LibraryKind.VIDEO -> LibraryOpen.PLAY
    LibraryKind.FILE -> LibraryOpen.SHARE
    else -> LibraryOpen.VIEW
}
