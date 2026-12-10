@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.flak.ai.ui.models

import dev.flak.ai.domain.visual.referenceInput
import kotlinx.coroutines.flow.filterNotNull
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Shield
import dev.flak.ai.domain.ContentPolicyStatus
import dev.flak.ai.domain.uncensored
import dev.flak.ai.domain.capabilityMatrix
import dev.flak.ai.domain.Capability
import dev.flak.ai.domain.Support

import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.data.*
import dev.flak.ai.domain.ModelApi
import dev.flak.ai.domain.ModelAvailability
import dev.flak.ai.domain.ModelAvailabilityService
import dev.flak.ai.domain.ModelInfo
import dev.flak.ai.domain.ProviderLocality
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.annotation.StringRes
import dev.flak.ai.R
import dev.flak.ai.domain.ParamSpec
import dev.flak.ai.domain.normalized
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.themedIcon
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

@HiltViewModel
class ModelsViewModel
@Inject
constructor(
    private val repository: ModelRepository,
    private val dao: LumaDao,
    private val prefs: Preferences,
    private val notices: Notices,
    private val availability: ModelAvailabilityService,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context,
) : ViewModel() {
    /** Null until Room has emitted once, so the picker never flashes an empty state and then jumps. */
    val catalog: StateFlow<List<CatalogEntry>?> = repository.catalog.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val providers = dao.providers().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val selections: StateFlow<Map<ModelSlot, String>?> =
        prefs.values.map { s -> ModelSlot.entries.associateWith { s[it.key].orEmpty() } }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val moduleSettings = prefs.values.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val health = availability.providers
    val runtime = availability.runtime
    val refreshing = MutableStateFlow(false)

    val videoPickerFilter: StateFlow<PickerFilter> =
        prefs.values.map { s ->
            if (s[KEY_VIDEO_FILTER] == PickerFilter.UNCENSORED.name) PickerFilter.UNCENSORED else PickerFilter.ALL
        }.stateIn(viewModelScope, SharingStarted.Eagerly, PickerFilter.ALL)

    val videoPickerSort: StateFlow<VideoPolicySort> =
        prefs.values.map { s ->
            if (s[KEY_VIDEO_SORT] == VideoPolicySort.POLICY.name) VideoPolicySort.POLICY else VideoPolicySort.DEFAULT
        }.stateIn(viewModelScope, SharingStarted.Eagerly, VideoPolicySort.DEFAULT)

    fun setVideoFilter(filter: PickerFilter) = viewModelScope.launch {
        prefs.set(KEY_VIDEO_FILTER, if (filter == PickerFilter.UNCENSORED) PickerFilter.UNCENSORED.name else PickerFilter.ALL.name)
    }

    fun setVideoSort(sort: VideoPolicySort) = viewModelScope.launch {
        prefs.set(KEY_VIDEO_SORT, sort.name)
    }

    companion object {
        const val KEY_VIDEO_FILTER = "videoPickerFilter"
        const val KEY_VIDEO_SORT = "videoPickerSort"
    }

    /** Bumped when the user refreshed the catalog: the only non-user-input event allowed to change list membership. */
    val catalogVersion = MutableStateFlow(0)

    /** Cached, asynchronous; never blocks opening the picker. */
    fun checkAvailability(force: Boolean = false) {
        availability.refresh(force)
    }

    fun status(e: CatalogEntry, health: Map<String, ModelAvailabilityService.ProviderHealth>, runtime: Map<String, Pair<ModelAvailability, Long>>) = availability.status(e, health, runtime)

    fun select(slot: ModelSlot, entry: CatalogEntry) = viewModelScope.launch { repository.select(slot, entry.entity) }

    fun clear(slot: ModelSlot) = viewModelScope.launch { repository.clear(slot) }

    fun favorite(entry: CatalogEntry) = viewModelScope.launch { repository.favorite(entry.entity, !entry.entity.favorite) }

    fun refresh() =
        viewModelScope.launch {
            refreshing.value = true
            try {
                var total = 0
                dao.providers().first().forEach { p ->
                    try {
                        total += repository.refresh(p)
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        val n = e.normalized(p.name)
                        notices.post("${p.name}: ${AppLanguageSettings.text(appContext, n.kind.titleRes())}", n.raw)
                    }
                }
                notices.post(AppLanguageSettings.plural(appContext, R.plurals.model_catalog_refreshed, total, total))
                availability.refresh(force = true)
            } finally {
                refreshing.value = false
                catalogVersion.update { it + 1 }
            }
        }

    /**
     * Once per app version: a catalog cached by an older FlaK is read again — one with no video models (before the video endpoint),
     * or with Venice entries older than [dev.flak.ai.network.VeniceCatalog] (VEN-01).
     */
    fun ensureVideoCatalog(slot: ModelSlot) = viewModelScope.launch {
        val version = dev.flak.ai.BuildConfig.VERSION_NAME
        // Each question has its own «asked in this version» mark: a text picker opened first must not skip the video one's.
        val keys = listOfNotNull("catalogChecked.$version", "videoCatalogChecked.$version".takeIf { slot == ModelSlot.VIDEO })
        val stored = prefs.values.first()
        if (keys.all { stored[it] == "true" }) return@launch
        // The list is null until the database has given it: an empty list read too early is no answer and marks nothing.
        val loaded = catalog.filterNotNull().first()
        if (catalogIsOlderThanTheApp(loaded, slot)) refresh().join()
        keys.forEach { prefs.set(it, "true") }
    }
}

/** Whether the cached catalog was written by an older FlaK and should be read again (see [ModelsViewModel.ensureVideoCatalog]). */
internal fun catalogIsOlderThanTheApp(catalog: List<CatalogEntry>, slot: ModelSlot): Boolean =
    (slot == ModelSlot.VIDEO && catalog.none { ModelSlot.VIDEO.accepts(it.info) }) || catalog.any { dev.flak.ai.network.VeniceCatalog.isStale(it.info.raw) }

/** Quick filters; single choice. IMAGE means image generation, never vision. */
enum class PickerFilter(@StringRes val labelRes: Int) {
    ALL(R.string.model_filter_all),
    AVAILABLE(R.string.model_filter_available),
    IMAGE(R.string.model_filter_image),
    VIDEO(R.string.model_filter_video),
    AUDIO(R.string.model_filter_audio),
    LOCAL(R.string.model_filter_local),
    FAVORITES(R.string.model_filter_favorites),
    /** VEN-02: models a provider or FlaK's overrides confirm uncensored ([dev.flak.ai.domain.Uncensored]). */
    UNCENSORED(R.string.model_filter_uncensored),
}

enum class VideoPolicySort {
    DEFAULT,
    POLICY,
}

internal fun ContentPolicyStatus.policySortRank(): Int = when (this) {
    ContentPolicyStatus.UNCENSORED -> 0
    ContentPolicyStatus.UNKNOWN -> 1
    ContentPolicyStatus.PROVIDER_FILTERED -> 2
}

/** Order and membership of the open list. Built only from user input, never from async updates. */
internal data class PickerSnapshot(val key: List<Any>, val sections: List<Pair<String, List<String>>>, val entries: Map<String, CatalogEntry>) {
    val isEmpty
        get() = sections.all { it.second.isEmpty() }
}

internal fun matches(e: CatalogEntry, query: String) =
    query.isBlank() || e.info.name.contains(query, true) || e.entity.id.contains(query, true) || e.providerName.contains(query, true)

/** One provider tab of the picker: its models for this slot that match the search. */
internal data class ProviderTab(val id: String?, val name: String, val count: Int)

/**
 * «Усі моделі» first (every provider; the search is global there), then each provider with the
 * number of its models for [slot] that match [query]. Providers without a match are left out,
 * except the [selected] one, so the open tab never disappears under the finger.
 */
internal fun providerTabs(catalog: List<CatalogEntry>, slot: ModelSlot, query: String, allLabel: String, selected: String? = null): List<ProviderTab> {
    val visible = catalog.filter { slot.accepts(it.info) && matches(it, query) }
    val names = catalog.associate { it.entity.providerId to it.providerName }
    val counts = visible.groupingBy { it.entity.providerId }.eachCount()
    val ids = (counts.keys + listOfNotNull(selected)).distinct()
    return listOf(ProviderTab(null, allLabel, visible.size)) +
        ids.map { ProviderTab(it, names[it] ?: it, counts[it] ?: 0) }.sortedBy { it.name.lowercase() }
}

internal fun buildSnapshot(
    key: List<Any>,
    catalog: List<CatalogEntry>,
    slot: ModelSlot,
    query: String,
    filter: PickerFilter,
    local: Set<String>,
    favoritesTitle: String,
    recentTitle: String,
    status: (CatalogEntry) -> ModelAvailability,
    provider: String? = null,
    /** The model checked on this page: shown once, at the top, when the top sections are (the user, 2026-10-23: «Два вибора одна модель»). */
    selectedRef: String = "",
    sort: VideoPolicySort = VideoPolicySort.DEFAULT,
    policySectionTitle: String = "",
): PickerSnapshot {
    val visible =
        catalog.filter { e ->
            slot.accepts(e.info) && matches(e, query) && (provider == null || e.entity.providerId == provider) &&
                when (filter) {
                    PickerFilter.ALL -> true
                    PickerFilter.AVAILABLE -> status(e) == ModelAvailability.Available
                    PickerFilter.IMAGE -> e.info.capabilities.supportsImageGeneration
                    PickerFilter.VIDEO -> e.info.capabilityMatrix()[Capability.VIDEO_GENERATION] == Support.SUPPORTED
                    PickerFilter.AUDIO -> e.info.capabilityMatrix()[Capability.AUDIO_OUTPUT] == Support.SUPPORTED
                    PickerFilter.LOCAL -> e.entity.providerId in local
                    PickerFilter.FAVORITES -> e.entity.favorite
                    PickerFilter.UNCENSORED -> e.info.uncensored
                }
        }
    val sections =
        if (sort == VideoPolicySort.POLICY && visible.isNotEmpty()) {
            val ordered = visible.sortedWith(
                compareBy<CatalogEntry> { it.info.contentPolicyStatus.policySortRank() }
                    .thenBy { it.info.name.lowercase() }
                    .thenBy { it.ref }
            )
            listOf(policySectionTitle to ordered.map { it.ref })
        } else buildList {
            // The checked model stands once: first in Favourites when it is one, else first in Recent; not again in its group.
            val selected = visible.firstOrNull { it.ref == selectedRef }
            val top = query.isBlank() && filter == PickerFilter.ALL
            if (top) {
                val favorites = visible.filter { it.entity.favorite }.sortedBy { it.info.name.lowercase() }
                    .let { list -> if (selected != null && selected in list) listOf(selected) + (list - selected) else list }
                if (favorites.isNotEmpty()) add(favoritesTitle to favorites.map { it.ref })
                val recent = visible.filter { it.entity.lastUsed > 0 && !it.entity.favorite && it != selected }.sortedByDescending { it.entity.lastUsed }
                    .let { list -> if (selected != null && !selected.entity.favorite) listOf(selected) + list else list }.take(5)
                if (recent.isNotEmpty()) add(recentTitle to recent.map { it.ref })
            }
            visible.filter { !top || it != selected }
                // SCR-23 (audit 9.5.0): «Qwen» and «qwen» are one group — sorted case-blind, the second list replaced the first.
                .groupBy { (it.providerName + (it.info.vendor.takeIf { v -> v.isNotBlank() }?.let { v -> " · $v" } ?: "")).lowercase() }
                .values.map { entries -> (entries.first().providerName + (entries.first().info.vendor.takeIf { v -> v.isNotBlank() }?.let { v -> " · $v" } ?: "")) to entries }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.first })
                .forEach { (group, entries) -> add(group to entries.sortedWith(compareBy({ it.info.name.lowercase() }, { it.ref })).map { it.ref }) }
        }
    return PickerSnapshot(key, sections, visible.associateBy { it.ref })
}

@Composable
fun ModelPickerSheet(
    vm: ModelsViewModel,
    initial: ModelSlot,
    onPicked: ((CatalogEntry) -> Unit)? = null,
    /**
     * MODEL-01: the model the place that opened the picker actually uses («providerId|modelId», "" for none), checked in place of
     * the app's default. A chat, a character, an agent or a project picks its own model; the default only gets its label. Null:
     * Settings → Моделі, where the check is the default itself.
     */
    selectedRef: String? = null,
    onManageProviders: () -> Unit,
    dismiss: () -> Unit,
) {
    val liveSelections by vm.selections.collectAsStateWithLifecycle()
    val refreshing by vm.refreshing.collectAsStateWithLifecycle()
    val health by vm.health.collectAsStateWithLifecycle()
    val runtime by vm.runtime.collectAsStateWithLifecycle()
    val providers by vm.providers.collectAsStateWithLifecycle()
    val catalogVersion by vm.catalogVersion.collectAsStateWithLifecycle()
    val moduleSettings by vm.moduleSettings.collectAsStateWithLifecycle()
    // Wait for the persisted gates so disabled categories never flash during sheet opening.
    val enabledSlots = moduleSettings?.let { values -> ModelSlot.entries.filter { it.enabled(values) } } ?: return
    if (initial !in enabledSlots) {
        LaunchedEffect(initial) { dismiss() }
        return
    }
    val slots = if (onPicked == null) enabledSlots else listOf(initial)
    var slot by remember { mutableStateOf(initial) }
    val pager = rememberPagerState(initialPage = slots.indexOf(initial), pageCount = { slots.size })
    val reducedMotion = LocalMotion.current.reduced
    LaunchedEffect(pager, slots) { snapshotFlow { pager.settledPage }.distinctUntilChanged().collect { slot = slots.getOrElse(it) { slots.first() } } }
    LaunchedEffect(slots) { if (slot !in slots) pager.scrollToPage(0) }
    var query by remember { mutableStateOf("") }
    // Provider tab: null is «Усі моделі».
    var providerTab by remember { mutableStateOf<String?>(null) }
    val videoFilter by vm.videoPickerFilter.collectAsStateWithLifecycle()
    val videoSort by vm.videoPickerSort.collectAsStateWithLifecycle()
    val filter = if (slot == ModelSlot.VIDEO) videoFilter else PickerFilter.ALL
    val sort = if (slot == ModelSlot.VIDEO) videoSort else VideoPolicySort.DEFAULT
    var details by remember { mutableStateOf<CatalogEntry?>(null) }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var closing by remember { mutableStateOf(false) }
    LaunchedEffect(sheet) {
        snapshotFlow { sheet.currentValue }.first { it == SheetValue.Expanded }
        vm.checkAvailability()
    }
    // VEN-06: whichever slot opens the picker, a catalog an older FlaK stored is read again once per version; the video picker also
    // reads one with no video models (before the video endpoint).
    LaunchedEffect(slot, sheet) {
        snapshotFlow { sheet.currentValue }.first { it == SheetValue.Expanded }
        vm.ensureVideoCatalog(slot)
    }
    // While closing, catalog and selection stay frozen so nothing changes under the finger.
    val liveCatalog by vm.catalog.collectAsStateWithLifecycle()
    var frozen by remember { mutableStateOf<Pair<List<CatalogEntry>?, Map<ModelSlot, String>?>?>(null) }
    val catalog = if (frozen != null) frozen!!.first else liveCatalog
    val selections = if (frozen != null) frozen!!.second else liveSelections
    val local = remember(providers) { providers.filter { ProviderLocality.isLocal(it) }.map { it.id }.toSet() }
    val loaded = catalog != null && selections != null
    val byRef = remember(catalog) { catalog?.associateBy { it.ref }.orEmpty() }
    // The app's default of this slot (Settings → Моделі): what «Скинути» clears.
    val globalRef = selections?.get(slot).orEmpty()
    // Leftover scroll/fling at the end of the list must not reach the sheet: that made the whole
    // sheet bounce ("jump") when the user reached the last rows.
    val keepInList = remember {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = if (available.y < 0f) available else Offset.Zero

            override suspend fun onPostFling(consumed: Velocity, available: Velocity) = if (available.y < 0f) available else Velocity.Zero
        }
    }
    FlakBottomSheet(dismiss, sheetState = sheet) {
        // Dialog constraints already account for the safe area / IME exactly once.
        // Activity configuration must not feed another height into the sheet anchor.
        Column(Modifier.fillMaxHeight(0.92f)) {
            Row(Modifier.padding(start = 20.dp, end = 8.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.model_picker_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                // Lives in the header (not as a list row) so it never shifts the list.
                if (globalRef.isNotBlank() && onPicked == null) TextButton({ vm.clear(slot) }) { Text(stringResource(R.string.model_picker_reset)) }
                val motion = LocalMotion.current
                val angle =
                    if (refreshing && !motion.reduced) rememberInfiniteTransition(label = "r").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "a").value else 0f
                IconButton(vm::refresh, enabled = !refreshing) { Icon(Icons.Outlined.Refresh, stringResource(R.string.model_picker_refresh), Modifier.rotate(angle)) }
            }
            if (onPicked == null)
                SecondaryScrollableTabRow(selectedTabIndex = slots.indexOf(slot).coerceAtLeast(0), edgePadding = 16.dp, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                    slots.forEachIndexed { index, s -> Tab(s == slot, { scope.launch { if (reducedMotion) pager.scrollToPage(index) else pager.animateScrollToPage(index) } }, text = { Text(stringResource(s.labelRes())) }) }
                }
            dev.flak.ai.ui.components.FlakSearchBar(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.model_search_placeholder),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                clearContentDescription = stringResource(R.string.model_search_clear),
                fieldTestTag = "model-search",
            )
            val allLabel = stringResource(R.string.model_picker_all_models)
            val tabs = remember(catalog, slot, query, providerTab) { catalog?.let { providerTabs(it, slot, query, allLabel, providerTab) }.orEmpty() }
            if (tabs.size > 2)
                androidx.compose.foundation.lazy.LazyRow(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("provider-tabs"),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(tabs, key = { it.id ?: "all" }) { tab ->
                        FilterChip(
                            selected = tab.id == providerTab,
                            onClick = { providerTab = tab.id },
                            label = { Text(tab.name + " · " + tab.count, maxLines = 1) },
                            modifier = Modifier.testTag("provider-tab-${tab.id ?: "all"}"),
                        )
                    }
                }
            if (slot == ModelSlot.VIDEO) {
                androidx.compose.foundation.lazy.LazyRow(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp).testTag("video-policy-controls"),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "all") {
                        FilterChip(
                            selected = videoFilter == PickerFilter.ALL,
                            onClick = { vm.setVideoFilter(PickerFilter.ALL) },
                            label = { Text(stringResource(R.string.model_filter_all), maxLines = 1) },
                            modifier = Modifier.testTag("model-filter-all"),
                        )
                    }
                    item(key = "uncensored") {
                        FilterChip(
                            selected = videoFilter == PickerFilter.UNCENSORED,
                            onClick = {
                                val next = if (videoFilter == PickerFilter.UNCENSORED) PickerFilter.ALL else PickerFilter.UNCENSORED
                                vm.setVideoFilter(next)
                            },
                            label = { Text(stringResource(R.string.model_filter_uncensored_only), maxLines = 1) },
                            modifier = Modifier.testTag("model-filter-uncensored"),
                        )
                    }
                    item(key = "sort_policy") {
                        FilterChip(
                            selected = videoSort == VideoPolicySort.POLICY,
                            onClick = {
                                val next = if (videoSort == VideoPolicySort.POLICY) VideoPolicySort.DEFAULT else VideoPolicySort.POLICY
                                vm.setVideoSort(next)
                            },
                            label = { Text(stringResource(R.string.model_sort_policy), maxLines = 1) },
                            modifier = Modifier.testTag("model-sort-policy"),
                        )
                    }
                }
            }
            HorizontalPager(pager, Modifier.weight(1f)) { page ->
                val pageSlot = slots[page]
                val pageFilter = if (pageSlot == ModelSlot.VIDEO) videoFilter else PickerFilter.ALL
                val pageSort = if (pageSlot == ModelSlot.VIDEO) videoSort else VideoPolicySort.DEFAULT
                // Membership is frozen across background status changes; only a user-driven
                // query/filter/slot change or explicit catalog refresh rebuilds this page.
                val pageSelectedRef = if (selectedRef != null && onPicked != null) selectedRef else selections?.get(pageSlot).orEmpty()
                // The list keeps the model checked when it opened while it closes: a pick never reshuffles the rows under the hiding sheet.
                val listedSelected = remember(pageSlot) { mutableStateOf(pageSelectedRef) }
                if (!closing) listedSelected.value = pageSelectedRef
                val snapshotKey = listOf(pageSlot, query, pageFilter, pageSort, catalogVersion, loaded, providerTab ?: "", listedSelected.value)
                val favoritesTitle = stringResource(R.string.model_favorites_title)
                val recentTitle = stringResource(R.string.model_recent_title)
                val policyTitle = stringResource(R.string.model_sort_policy)
                val snapshot = remember(snapshotKey) {
                     if (catalog == null) null else buildSnapshot(snapshotKey, catalog, pageSlot, query, pageFilter, local, favoritesTitle, recentTitle, { vm.status(it, health, runtime) }, providerTab, listedSelected.value, pageSort, policyTitle)
                }
                // The app's default, labelled where something else may be checked: two marks, two meanings.
                val pageDefaultRef = if (onPicked != null) selections?.get(pageSlot).orEmpty() else ""
                val list = rememberLazyListState()
                LaunchedEffect(query, pageFilter, pageSort) { list.scrollToItem(0) }
            when {
                !loaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) { LinearProgressIndicator(Modifier.padding(top = 24.dp).width(120.dp)) }
                catalog!!.isEmpty() ->
                    Box(Modifier.fillMaxSize()) {
                        EmptyState(stringResource(R.string.model_picker_empty), stringResource(R.string.model_picker_no_providers_hint), action = { Button(onManageProviders) { Text(stringResource(R.string.model_picker_providers)) } })
                    }
                snapshot == null || snapshot.isEmpty -> Box(Modifier.fillMaxSize()) {
                    EmptyState(
                        stringResource(R.string.model_picker_empty),
                        stringResource(R.string.model_picker_empty_hint),
                        action = if (pageFilter == PickerFilter.UNCENSORED) {
                            { TextButton({ vm.setVideoFilter(PickerFilter.ALL) }) { Text(stringResource(R.string.model_filter_reset)) } }
                        } else null,
                    )
                }
                else ->
                    LazyColumn(Modifier.fillMaxSize().nestedScroll(keepInList).testTag("model-list"), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
                        // Explicit "unselected" is its own row with its own checkmark (not just the
                        // header's reset button), so the invariant "exactly one active selection, ✓
                        // shown on whichever it is" holds even when nothing is chosen. Only for the
                        // slot-based picker: the ad-hoc onPicked variant (e.g. "retry with a different
                        // model") always needs a real model, never None.
                        if (onPicked == null)
                            item(key = "none", contentType = "none") {
                                NoneRow(selected = pageSelectedRef.isBlank()) {
                                    if (!closing) {
                                        frozen = liveCatalog to liveSelections
                                        closing = true
                                        scope.launch {
                                            sheet.hide()
                                            keyboard?.hide()
                                            vm.clear(pageSlot)
                                            dismiss()
                                        }
                                    }
                                }
                            }
                        snapshot.sections.forEach { (title, refs) ->
                            stickyHeader(key = "h:$title", contentType = "header") {
                                // Long provider names wrap instead of being cut.
                                Text(
                                    title,
                                    Modifier.fillMaxWidth().heightIn(min = 36.dp).background(MaterialTheme.colorScheme.surfaceContainerLow).padding(horizontal = 20.dp, vertical = 8.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            items(refs, key = { "$title:$it" }, contentType = { "model" }) { ref ->
                                // Live data for the row's own content; the snapshot entry if the model disappeared.
                                val e = byRef[ref] ?: snapshot.entries.getValue(ref)
                                ModelRow(
                                    e,
                                    status = vm.status(e, health, runtime),
                                    local = e.entity.providerId in local,
                                    selected = e.ref == pageSelectedRef,
                                    isDefault = pageDefaultRef.isNotBlank() && e.ref == pageDefaultRef,
                                    onClick = {
                                        // Hide first, then apply (the selection moves "recent" and the check mark).
                                        if (!closing) {
                                            frozen = liveCatalog to liveSelections
                                            closing = true
                                            scope.launch {
                                                sheet.hide()
                                                keyboard?.hide()
                                                if (onPicked != null) onPicked(e) else vm.select(pageSlot, e)
                                                dismiss()
                                            }
                                        }
                                    },
                                    onFavorite = { vm.favorite(e) },
                                    onInfo = { details = e },
                                )
                            }
                        }
                    }
            }
            }
        }
    }
    details?.let { ModelDetailsSheet(it, vm.status(it, health, runtime)) { details = null } }
}

/** Capability icons shown in a row: image generation is its own icon, distinct from vision. */
internal fun capabilityIconKeys(info: ModelInfo): List<Pair<androidx.compose.ui.graphics.vector.ImageVector, Int>> =
    buildList {
        val c = info.capabilities
        val matrix = info.capabilityMatrix()
        if (matrix[Capability.VIDEO_GENERATION] == Support.SUPPORTED) add(Icons.Outlined.Videocam to R.string.model_capability_video_generation)
        if (c.supportsImageGeneration) add(Icons.Outlined.Image to R.string.model_capability_image_generation)
        if (c.supportsVision) add(Icons.Outlined.Visibility to R.string.model_capability_vision)
        if (matrix[Capability.AUDIO_OUTPUT] == Support.SUPPORTED) add(Icons.Outlined.VolumeUp to R.string.model_capability_audio_generation)
        if (c.supportsTools) add(Icons.Outlined.Build to R.string.model_capability_tools)
        if (info.reasoning.supported) add(Icons.Outlined.Psychology to R.string.model_capability_reasoning)
        if (c.supportsFiles) add(Icons.Outlined.Description to R.string.model_capability_files)
    }

@Composable
internal fun capabilityIcons(info: ModelInfo): List<Pair<androidx.compose.ui.graphics.vector.ImageVector, String>> =
    capabilityIconKeys(info).map { it.first to stringResource(it.second) }

/** Capability icons shown on a model row before «+N». */
internal const val MAX_CAPABILITY_ICONS = 4

/** Minimum row height; rows with long names or ids grow (their content never changes while open). */
private val ROW_HEIGHT = 64.dp

@Composable
private fun StatusDot(status: ModelAvailability) {
    val available = dev.flak.ai.ui.theme.LocalThemeSemanticColors.current.success
    val color =
        when (status) {
            ModelAvailability.Available -> available
            is ModelAvailability.Unavailable -> MaterialTheme.colorScheme.error
            else -> MaterialTheme.colorScheme.outline
        }
    // "Checking" pulses its alpha only; the dot's size never changes, so rows never change height.
    val alpha =
        if (status == ModelAvailability.Checking && !LocalMotion.current.reduced)
            rememberInfiniteTransition(label = "check").animateFloat(0.3f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a").value
        else 1f
    Box(Modifier.size(10.dp).graphicsLayer { this.alpha = alpha }.clip(CircleShape).background(color))
}

/** The explicit "no model chosen" row: its own selectable item, not just a header reset button. */
@Composable
private fun NoneRow(selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClickLabel = stringResource(R.string.model_picker_none), onClick = onClick)
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)
            .testTag("model-row-none"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Outlined.Check, stringResource(R.string.model_picker_selected), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(12.dp))
        Text(stringResource(R.string.model_picker_none), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
}

@Composable
internal fun ModelRow(e: CatalogEntry, status: ModelAvailability, local: Boolean, selected: Boolean, onClick: () -> Unit, onFavorite: () -> Unit, onInfo: () -> Unit, isDefault: Boolean = false) {
    val info = e.info
    val identity = remember(e) { ModelIdentity.of(e) }
    val caps = capabilityIcons(info)
    var menu by remember { mutableStateOf(false) }
    val policy = info.contentPolicyStatus
    val uncensoredMeaning = if (info.uncensored) stringResource(R.string.model_badge_uncensored) + ": " + stringResource(R.string.model_badge_uncensored_hint) else null
    val filteredMeaning = if (info.api == ModelApi.VIDEOS && policy == ContentPolicyStatus.PROVIDER_FILTERED) stringResource(R.string.model_badge_provider_filtered) + ": " + stringResource(R.string.model_badge_provider_filtered_hint) else null
    val noReferences = takesNoReferences(e)
    val noReferencesMeaning = if (noReferences) stringResource(R.string.model_badge_no_references) + ": " + stringResource(R.string.model_badge_no_references_hint) else null
    val tooltip = (caps.map { it.second } + listOfNotNull(uncensoredMeaning, filteredMeaning, noReferencesMeaning) + status.text()).joinToString(" · ")
    // Name / provider (+ status) / exact id, all wrapping: the whole identity is readable before
    // choosing, and near-identical models stay distinguishable by the ends of their ids. Status and
    // capability icons sit on the provider line (not in a right-hand column) so the text keeps the
    // row's width on narrow screens and at large font sizes.
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f) else MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable(onClickLabel = stringResource(R.string.model_pick_action, identity.title), onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
            .testTag("model-row"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            if (selected) Icon(Icons.Outlined.Check, stringResource(R.string.model_picker_selected), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
            else Text(e.providerName.take(1).uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            ModelTitleText(identity, style = MaterialTheme.typography.bodyLarge)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    e.providerName + (if (local) " · " + stringResource(R.string.model_local) else "") +
                        (if (isDefault) " · " + stringResource(R.string.model_picker_default) else ""),
                    Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TooltipBox(
                    positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                    tooltip = { PlainTooltip { Text(tooltip) } },
                    state = rememberTooltipState(),
                ) {
                    Row(
                        Modifier.padding(start = 8.dp).semantics(mergeDescendants = true) { contentDescription = tooltip },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        StatusDot(status)
                        if (e.entity.favorite) Icon(Icons.Filled.Star, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f))
                        // Up to four capability icons; the rest is counted, never silently dropped
                        // (all of them are in the tooltip and the model details).
                        caps.take(MAX_CAPABILITY_ICONS).forEach { (icon, _) -> Icon(icon, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)) }
                        if (caps.size > MAX_CAPABILITY_ICONS)
                            Text("+${caps.size - MAX_CAPABILITY_ICONS}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.testTag("model-capabilities-more"))
                        if (info.uncensored) UncensoredBadge()
                        if (info.api == ModelApi.VIDEOS && policy == ContentPolicyStatus.PROVIDER_FILTERED) ProviderFilteredBadge()
                        if (noReferences) NoReferencesBadge()
                        if (info.declaresAdultContent()) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.padding(start = 2.dp).testTag("model-adult-badge")
                            ) {
                                Text(
                                    "18+",
                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
            if (identity.hasDisplayName) ModelIdText(identity.id, Modifier.testTag("model-id"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (info.api == ModelApi.VIDEOS) {
                val videoMeta = buildList {
                    add(info.videoModelType)
                    val durs = info.supportedVideoDurations
                    if (durs.isNotEmpty()) add(if (durs.size == 1) "${durs.first()}s" else "${durs.min()}–${durs.max()}s")
                    val res = info.supportedVideoResolutions
                    if (res.isNotEmpty()) add(res.joinToString("/"))
                    if (info.supportsVideoAudio) add("Audio")
                }.joinToString(" · ")
                if (videoMeta.isNotBlank()) {
                    Text(
                        videoMeta,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("video-model-capabilities"),
                    )
                }
            }
        }
        Box {
            IconButton({ menu = true }) { Icon(themedIcon("more", Icons.Outlined.MoreVert), stringResource(R.string.model_actions)) }
            dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.model_details), { menu = false; onInfo() }, Icons.Outlined.Info)
                dev.flak.ai.ui.components.FlakMenuItem(if (e.entity.favorite) stringResource(R.string.model_remove_favorite) else stringResource(R.string.model_add_favorite), { menu = false; onFavorite() }, if (e.entity.favorite) Icons.Filled.Star else Icons.Outlined.StarBorder)
            }
        }
    }
}

/** The model's kinds and capabilities as short badges, in the app's language (the same words as the picker). */
@Composable
fun capabilityBadges(info: ModelInfo): List<String> {
    val api = when (info.api) {
        ModelApi.IMAGES -> stringResource(R.string.model_filter_image)
        ModelApi.EMBEDDINGS -> stringResource(R.string.model_slot_embeddings)
        ModelApi.SPEECH -> stringResource(R.string.model_badge_speech)
        ModelApi.VIDEOS -> stringResource(R.string.model_filter_video)
        ModelApi.CHAT -> if (info.capabilities.images) stringResource(R.string.model_capability_image_generation) else null
        else -> null
    }
    val vision = stringResource(R.string.model_capability_vision)
    val tools = stringResource(R.string.model_capability_tools)
    val reasoning = stringResource(R.string.model_capability_reasoning)
    val web = stringResource(R.string.agent_tool_web_search)
    val manual = stringResource(R.string.model_badge_manual)
    val code = stringResource(R.string.model_badge_code)
    val uncensored = "🔓 " + stringResource(R.string.model_badge_uncensored)
    val noReferences = info.takesNoReferences()
    val noReferencesLabel = stringResource(R.string.model_badge_no_references)
    return buildList {
        api?.let(::add)
        if (info.capabilities.vision) add(vision)
        if (info.capabilities.tools) add(tools)
        if (info.reasoning.supported) add(reasoning)
        if (info.capabilities.webSearch) add(web)
        if (info.capabilities.structuredOutput) add("JSON")
        // What only Venice says of a model (VEN-01): made for code, a private enclave, end-to-end encryption.
        info.raw.optJSONObject(dev.flak.ai.network.VeniceCatalog.BLOCK)?.let { v ->
            if (v.optBoolean("code")) add(code)
            if (v.optBoolean("tee")) add("TEE")
            if (v.optBoolean("e2ee")) add("E2EE")
        }
        if (info.uncensored) add(uncensored)
        if (noReferences) add(noReferencesLabel)
        if (info.userConfigured) add(manual)
    }
}

/**
 * VEN-02: a confirmed uncensored model ([dev.flak.ai.domain.Uncensored]) — an open lock and «Uncensored», quiet next to the other
 * marks. What it means is said once, by the row's tooltip (TalkBack reads it with the row and its other marks), never twice.
 */
@Composable
internal fun UncensoredBadge() {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.padding(start = 2.dp).testTag("model-uncensored-badge"),
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(Icons.Outlined.LockOpen, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.model_badge_uncensored), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun ProviderFilteredBadge() {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.padding(start = 2.dp).testTag("model-provider-filtered-badge"),
    ) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Icon(Icons.Outlined.Shield, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
            Text(stringResource(R.string.model_badge_provider_filtered), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
        }
    }
}

/**
 * IMG-135: an image model whose catalog says it takes no picture (Venice's lustify-v8, chroma, krea-2-turbo, wai-Illustrious; OpenRouter
 * models without image input). Her photo there is made from her saved look, not her face reference: marked before it is chosen.
 * A model that publishes nothing (UNKNOWN) is not marked: the reference is still sent to it.
 */
internal fun ModelInfo.takesNoReferences(): Boolean =
    (api == ModelApi.IMAGES || capabilities.images) && referenceInput() == dev.flak.ai.domain.Support.UNSUPPORTED

internal fun takesNoReferences(e: CatalogEntry): Boolean = e.entity.image && e.info.takesNoReferences()

/** IMG-135: «Без референсів», quiet like the uncensored mark; what it means is said once, by the row's tooltip. */
@Composable
internal fun NoReferencesBadge() {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.padding(start = 2.dp).testTag("model-no-references-badge"),
    ) {
        Text(stringResource(R.string.model_badge_no_references), Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** An age hint is shown only when the provider explicitly declares the model category. */
internal fun ModelInfo.declaresAdultContent(): Boolean {
    val labels = raw.optJSONArray("tags")?.let { tags -> (0 until tags.length()).map { tags.optString(it).lowercase() } }.orEmpty()
    val rating = raw.optString("content_rating").lowercase()
    return raw.optBoolean("adult", false) || raw.optBoolean("nsfw", false) || raw.optBoolean("is_nsfw", false) ||
        rating in setOf("adult", "18+", "nsfw") || labels.any { it in setOf("adult", "18+", "nsfw") }
}

@Composable
fun priceLine(info: ModelInfo): String? {
    val p = info.pricing
    if (!p.known) return null
    val input = formatPrice(p.prompt)
    val output = formatPrice(p.completion)
    return when {
        input != null && output != null -> if (input == "0" && output == "0") stringResource(R.string.price_free) else stringResource(R.string.price_per_million, input, output)
        p.image != null -> stringResource(R.string.price_image_per_million, formatPrice(p.image).orEmpty())
        p.request != null -> stringResource(R.string.price_per_request, p.request.toString())
        else -> null
    }
}

@Composable
fun ModelDetailsSheet(e: CatalogEntry, status: ModelAvailability = ModelAvailability.Unknown, dismiss: () -> Unit) {
    val info = e.info
    // Fully expanded from the start: the details (capabilities, parameters…) run long, and a
    // partially expanded sheet would hide most of them until the person happens to drag it open.
    FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(info.name, style = MaterialTheme.typography.headlineSmall)
            Text(e.providerName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            // The exact API id, whole, with a copy action.
            ModelIdText(e.entity.id, Modifier.testTag("model-details-id"), color = MaterialTheme.colorScheme.onSurfaceVariant)
            CopyModelIdButton(e.entity.id)
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusDot(status)
                Spacer(Modifier.width(8.dp))
                Text(status.text(), style = MaterialTheme.typography.bodyMedium)
            }
            // Wraps: seven badges do not fit a narrow screen in one row.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) { capabilityBadges(info).forEach { Badge(it) } }
            if (info.description.isNotBlank()) Text(info.description, style = MaterialTheme.typography.bodyMedium)
            HorizontalDivider()
            DetailRow(stringResource(R.string.model_detail_context), info.context.takeIf { it > 0 }?.let { stringResource(R.string.model_detail_tokens, formatTokens(it)) } ?: stringResource(R.string.model_detail_not_stated))
            if (info.maxOutput > 0) DetailRow(stringResource(R.string.model_detail_max_output), stringResource(R.string.model_detail_tokens, formatTokens(info.maxOutput)))
            DetailRow(stringResource(R.string.model_detail_input), info.inputModalities.joinToString().ifBlank { stringResource(R.string.model_detail_unknown) })
            DetailRow(stringResource(R.string.model_detail_output), info.outputModalities.joinToString().ifBlank { stringResource(R.string.model_detail_unknown) })
            val policyStatus = info.contentPolicyStatus
            val policyLabel = when (policyStatus) {
                ContentPolicyStatus.UNCENSORED -> stringResource(R.string.model_detail_policy_uncensored)
                ContentPolicyStatus.PROVIDER_FILTERED -> stringResource(R.string.model_detail_policy_provider_filtered)
                ContentPolicyStatus.UNKNOWN -> stringResource(R.string.model_detail_policy_unknown)
            }
            DetailRow(stringResource(R.string.model_detail_content_policy), policyLabel, modifier = Modifier.testTag("model-detail-content-policy"))
            Text(
                stringResource(R.string.model_detail_policy_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("model-detail-policy-note"),
            )
            if (info.api == ModelApi.VIDEOS) {
                DetailRow(stringResource(R.string.model_detail_video_mode), info.videoModelType)
                if (info.supportedVideoDurations.isNotEmpty()) {
                    DetailRow(stringResource(R.string.model_detail_video_durations), info.supportedVideoDurations.joinToString { "${it}s" })
                }
                if (info.supportedVideoResolutions.isNotEmpty()) {
                    DetailRow(stringResource(R.string.model_detail_video_resolutions), info.supportedVideoResolutions.joinToString())
                }
                DetailRow(
                    stringResource(R.string.model_detail_video_audio),
                    if (info.supportsVideoAudio) stringResource(R.string.model_detail_yes_no).substringBefore('/') else stringResource(R.string.model_detail_not_stated),
                )
            }
            DetailRow(stringResource(R.string.model_detail_price), priceLine(info) ?: stringResource(R.string.model_detail_no_price))
            CapabilityList(info)
            if (info.reasoning.supported)
                DetailRow(stringResource(R.string.model_capability_reasoning), (if (info.reasoning.mandatory) stringResource(R.string.model_detail_mandatory) + " · " else "") + info.reasoning.efforts.joinToString())
            if (info.params.isNotEmpty()) {
                Text(stringResource(R.string.model_detail_parameters), style = MaterialTheme.typography.titleSmall)
                val yesNo = stringResource(R.string.model_detail_yes_no)
                Text(
                    info.params.joinToString { p ->
                        when (p) {
                            is ParamSpec.Choice -> "${p.name} (${p.values.joinToString("/")})"
                            is ParamSpec.Range -> "${p.name} ${p.min.clean()}–${p.max.clean()}"
                            is ParamSpec.Toggle -> "${p.name} ($yesNo)"
                            is ParamSpec.Free -> p.name
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else Text(stringResource(R.string.model_detail_no_parameters), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun Double.clean() = if (this == Math.floor(this)) toLong().toString() else toString()

/**
 * Capabilities FlaK knows reliably (from the provider's published data) with their status; the
 * unknown ones are listed separately and never shown as "unsupported".
 */
@Composable
private fun CapabilityList(info: ModelInfo) {
    val matrix = remember(info) { info.capabilityMatrix() }
    val known = matrix.filterValues { it != dev.flak.ai.domain.Support.UNKNOWN }
    val unknown = matrix.filterValues { it == dev.flak.ai.domain.Support.UNKNOWN }.keys
    Text(stringResource(R.string.model_detail_capabilities), style = MaterialTheme.typography.titleSmall)
    known.forEach { (capability, support) ->
        Row(Modifier.fillMaxWidth().testTag("capability-${capability.name}"), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(capability.labelRes()), Modifier.weight(1.4f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                stringResource(support.labelRes()),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = if (support == dev.flak.ai.domain.Support.SUPPORTED) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
    if (unknown.isNotEmpty())
        Text(
            stringResource(R.string.model_detail_unknown_capabilities, unknown.map { stringResource(it.labelRes()) }.joinToString { it.replaceFirstChar { c -> c.lowercase() } }),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("capability-unknown"),
        )
    if (info.modalitySource == "hint")
        Text(stringResource(R.string.model_detail_modality_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun DetailRow(label: String, value: String, modifier: Modifier = Modifier) {
    // Proportional columns: the label never squeezes the value (or the reverse) at any width/font size.
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f).padding(end = 12.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, modifier.weight(1.6f), style = MaterialTheme.typography.bodyMedium)
    }
}
