@file:OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)

package dev.flak.ai.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.adaptivePadding

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import dev.flak.ai.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.data.*
import dev.flak.ai.domain.CallCost
import dev.flak.ai.domain.UsageReport
import dev.flak.ai.ui.components.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import org.json.JSONObject

data class SearchResults(
    val messages: List<Pair<Message, String>> = emptyList(),
    /** SCR-16: chats whose own title matches. */
    val chats: List<Conversation> = emptyList(),
    val files: List<Document> = emptyList(),
    val projects: List<Project> = emptyList(),
    val agents: List<Agent> = emptyList(),
    val research: List<Research> = emptyList(),
    val images: List<GeneratedImage> = emptyList(),
) {
    val empty
        get() = messages.isEmpty() && chats.isEmpty() && files.isEmpty() && projects.isEmpty() && agents.isEmpty() && research.isEmpty() && images.isEmpty()
}

/** Turns free text into a safe FTS4 prefix query ("word1* word2*"). */
fun ftsQuery(text: String): String =
    Regex("[\\p{L}\\p{N}]+").findAll(text).take(8).joinToString(" ") { "${it.value}*" }

@HiltViewModel
class SearchViewModel @Inject constructor(private val dao: LumaDao) : ViewModel() {
    val query = MutableStateFlow("")
    val results: StateFlow<SearchResults> =
        query
            .debounce(200)
            .map { q -> q.trim() }
            .distinctUntilChanged()
            .combine(combine(dao.conversations(), dao.projects(), dao.agents(), dao.research(), dao.images()) { c, p, a, r, i -> Snapshot(c, p, a, r, i) }) { q, s ->
                if (q.isBlank()) SearchResults()
                else {
                    val fts = ftsQuery(q)
                    // Temporary chats are never searchable (nor what they produced).
                    val temporary = s.conversations.filter { it.incognito }.map { it.id }.toSet()
                    val titles = s.conversations.filterNot { it.incognito }.associate { it.id to it.title }
                    SearchResults(
                        // SCR-16 (audit 9.5.0): a chat found by its own title, not only by its messages.
                        chats = s.conversations.filter { !it.incognito && it.title.contains(q, true) }.take(30),
                        messages = (if (fts.isBlank()) emptyList() else runCatching { dao.searchMessages(fts) }.getOrDefault(emptyList())).map { it to (titles[it.conversationId] ?: "") }.filter { it.second.isNotEmpty() },
                        files = dao.searchDocuments(q).distinctBy { it.source.ifBlank { it.name } },
                        projects = s.projects.filter { it.name.contains(q, true) || it.description.contains(q, true) || it.instructions.contains(q, true) },
                        agents = s.agents.filter { it.name.contains(q, true) || it.instruction.contains(q, true) || it.description.contains(q, true) },
                        research = s.research.filter { it.conversationId !in temporary && (it.question.contains(q, true) || it.report.contains(q, true)) },
                        images = s.images.filter { it.prompt.contains(q, true) }.take(20),
                    )
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SearchResults())

    private data class Snapshot(val conversations: List<Conversation>, val projects: List<Project>, val agents: List<Agent>, val research: List<Research>, val images: List<GeneratedImage>)
}

@Composable
fun SearchRoute(onBack: () -> Unit, openChat: (String) -> Unit, navigate: (String) -> Unit, vm: SearchViewModel = hiltViewModel(),
    openMessage: (String, String) -> Unit = { chat, _ -> openChat(chat) }) {
    val query by vm.query.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    TextField(
                        query,
                        { vm.query.value = it },
                        Modifier.fillMaxWidth().focusRequester(focus),
                        placeholder = { val placeholderText = stringResource(R.string.search_placeholder); Text(placeholderText) },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface, focusedIndicatorColor = MaterialTheme.colorScheme.surface, unfocusedIndicatorColor = MaterialTheme.colorScheme.surface),
                    )
                },
                navigationIcon = { val backLabel = stringResource(R.string.search_back); IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, backLabel) } },
                actions = { if (query.isNotEmpty()) { val clearLabel = stringResource(R.string.search_clear); IconButton({ vm.query.value = "" }) { Icon(Icons.Outlined.Close, clearLabel, tint = dev.flak.ai.ui.theme.ClearIconColor) } } },
            )
        }
    ) { padding ->
         val messagesGroup = stringResource(R.string.search_group_messages)
         val filesGroup = stringResource(R.string.search_group_files)
         val projectsGroup = stringResource(R.string.search_group_projects)
         val agentsGroup = stringResource(R.string.search_group_agents)
         val researchGroup = stringResource(R.string.search_group_research)
         val imagesGroup = stringResource(R.string.search_group_images)
         LazyColumn(Modifier.padding(padding).imePadding(), contentPadding = adaptivePadding(ContentWidth.Form, top = 0.dp, bottom = 32.dp, minSide = 0.dp)) {
if (query.isNotBlank() && results.empty) item { EmptyState(stringResource(R.string.search_empty_title), stringResource(R.string.search_empty_hint)) }
              if (results.messages.isNotEmpty()) {
                  item(key = "h:$messagesGroup") { SectionLabel("$messagesGroup · ${results.messages.size}") }
                  items(results.messages.size, key = { "$messagesGroup:$it" }) { idx ->
                      val (m, title) = results.messages[idx]
                      ListItem(
                          headlineContent = { Text(shownChatTitle(title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                          supportingContent = { Text(snippet(m.text, query), maxLines = 3, overflow = TextOverflow.Ellipsis) },
                          leadingContent = { Icon(if (m.role == "user") Icons.Outlined.Person else Icons.Outlined.AutoAwesome, null) },
                          // SCR-16: opens at the message found, not at the end of a long chat.
                          modifier = Modifier.clickable { openMessage(m.conversationId, m.id) },
                      )
                  }
              }
              if (results.chats.isNotEmpty()) {
                  item(key = "h:chats") { SectionLabel("${stringResource(R.string.search_group_chats)} · ${results.chats.size}") }
                  items(results.chats.size, key = { "chat:${results.chats[it].id}" }) { idx ->
                      val c = results.chats[idx]
                      ListItem(headlineContent = { Text(shownChatTitle(c.title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                          leadingContent = { Icon(Icons.Outlined.ChatBubbleOutline, null) }, modifier = Modifier.clickable { openChat(c.id) })
                  }
              }
              if (results.files.isNotEmpty()) {
                  item(key = "h:$filesGroup") { SectionLabel("$filesGroup · ${results.files.size}") }
                  items(results.files.size, key = { "$filesGroup:$it" }) { idx ->
                      val d = results.files[idx]
                      ListItem(
                          headlineContent = { Text(d.source.ifBlank { d.name }) },
                          supportingContent = { Text(snippet(d.text, query), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                          leadingContent = { Icon(Icons.Outlined.Description, null) },
                          modifier = Modifier.clickable { navigate("project/${d.projectId}") },
                      )
                  }
              }
if (results.projects.isNotEmpty()) {
                  item(key = "h:$projectsGroup") { SectionLabel("$projectsGroup · ${results.projects.size}") }
                  items(results.projects.size, key = { "$projectsGroup:$it" }) { idx ->
                      val p = results.projects[idx]
                      ListItem(headlineContent = { Text(p.name) }, supportingContent = { Text(p.description, maxLines = 1) }, leadingContent = { Icon(Icons.Outlined.Folder, null) }, modifier = Modifier.clickable { navigate("project/${p.id}") })
                  }
              }
              if (results.agents.isNotEmpty()) {
                  item(key = "h:$agentsGroup") { SectionLabel("$agentsGroup · ${results.agents.size}") }
                  items(results.agents.size, key = { "$agentsGroup:$it" }) { idx ->
                      val a = results.agents[idx]
                      ListItem(headlineContent = { Text(a.name) }, supportingContent = { Text(a.description.ifBlank { a.instruction }, maxLines = 1) }, leadingContent = { Icon(Icons.Outlined.SmartToy, null) }, modifier = Modifier.clickable { navigate("agent/${a.id}") })
                  }
              }
              if (results.research.isNotEmpty()) {
                  item(key = "h:$researchGroup") { SectionLabel("$researchGroup · ${results.research.size}") }
                  items(results.research.size, key = { "$researchGroup:$it" }) { idx ->
                      val r = results.research[idx]
                      ListItem(headlineContent = { Text(r.question, maxLines = 2) }, supportingContent = { Text(snippet(r.report, query), maxLines = 2) }, leadingContent = { Icon(Icons.Outlined.TravelExplore, null) }, modifier = Modifier.clickable { navigate("research/${r.id}") })
                  }
              }
              if (results.images.isNotEmpty()) {
                  item(key = "h:$imagesGroup") { SectionLabel("$imagesGroup · ${results.images.size}") }
                  items(results.images.size, key = { "$imagesGroup:$it" }) { idx ->
                      val i = results.images[idx]
                      ListItem(headlineContent = { Text(i.prompt, maxLines = 2) }, supportingContent = { Text(i.model) }, leadingContent = { Icon(Icons.Outlined.Image, null) }, modifier = Modifier.clickable { navigate("image/${i.id}") })
                  }
              }
        }
    }
}



fun snippet(text: String, query: String): String {
    val i = text.indexOf(query.trim(), ignoreCase = true)
    if (i < 0) return text.take(160).replace('\n', ' ')
    val start = (i - 60).coerceAtLeast(0)
    return (if (start > 0) "…" else "") + text.substring(start, (i + 120).coerceAtMost(text.length)).replace('\n', ' ')
}

@Immutable
data class UsageSummary(
    val requests: Int,
    val input: Long,
    val output: Long,
    val reasoning: Long,
    val cost: Double?,
    val avgLatency: Long,
    val avgTtft: Long,
    val cached: Long = 0,
    /** FlaK's catalog-price estimate for requests without a provider-reported cost ([UsageReport]). */
    val estimated: Double = 0.0,
    val estimatedRequests: Int = 0,
    /** Requests with neither a reported cost nor a catalog price. */
    val unknownRequests: Int = 0,
)

/** A usage row's purpose ([Usage.kind]) in the interface language. */
@Composable
fun usagePurposeLabel(kind: String): String = when (kind) {
    "chat", CallCost.PURPOSE_TURN -> stringResource(R.string.usage_purpose_turn)
    CallCost.DECISION -> stringResource(R.string.usage_purpose_decision)
    CallCost.TRUTH_CHECK -> stringResource(R.string.usage_purpose_truth_check)
    CallCost.WEB_LOOKUP -> stringResource(R.string.usage_purpose_web_lookup)
    CallCost.REFERENCE_BRIEF -> stringResource(R.string.usage_purpose_reference_brief)
    CallCost.IMAGE_HELPER -> stringResource(R.string.usage_purpose_image_helper)
    CallCost.EXTRACTION -> stringResource(R.string.usage_purpose_extraction)
    CallCost.SUMMARY -> stringResource(R.string.usage_purpose_summary)
    CallCost.VOICE_DECISION -> stringResource(R.string.usage_purpose_voice_decision)
    CallCost.WEB_LEARNING -> stringResource(R.string.usage_purpose_web_learning)
    CallCost.GOAL -> stringResource(R.string.usage_purpose_goal)
    CallCost.STUDY -> stringResource(R.string.usage_purpose_study)
    CallCost.PROACTIVE -> stringResource(R.string.usage_purpose_proactive)
    CallCost.ROOM_LEARNING -> stringResource(R.string.usage_purpose_room_learning)
    CallCost.AGENT_VERIFY -> stringResource(R.string.usage_purpose_agent_verify)
    UsageReport.DELEGATION -> stringResource(R.string.usage_purpose_delegation)
    "image" -> stringResource(R.string.usage_purpose_image)
    "video" -> stringResource(R.string.usage_purpose_video)
    "research" -> stringResource(R.string.usage_purpose_research)
    CallCost.EMBEDDING -> stringResource(R.string.usage_purpose_embedding)
    CallCost.TTS -> stringResource(R.string.usage_purpose_tts)
    CallCost.ALTERNATIVE -> stringResource(R.string.usage_purpose_alternative)
    else -> kind
}

fun summarize(rows: List<Usage>, price: (Usage) -> UsageReport.Price? = { null }): UsageSummary {
    var requests = 0
    var input = 0L
    var output = 0L
    var reasoning = 0L
    var cached = 0L
    var reportedCost = 0.0
    var reportedRequests = 0
    var estimatedCost = 0.0
    var estimatedRequests = 0
    var unknownRequests = 0
    var latencySum = 0L
    var ttftSum = 0L
    var ttftCount = 0
    rows.forEach { u ->
        val p = UsageReport.parse(u)
        val t = UsageReport.totals(p, price(u))
        requests += t.requests
        input += t.input
        output += t.output
        cached += t.cached
        reasoning += p.reasoning
        reportedCost += t.reportedCost
        reportedRequests += t.reportedRequests
        estimatedCost += t.estimatedCost
        estimatedRequests += t.estimatedRequests
        unknownRequests += t.unpricedRequests
        latencySum += u.latencyMs.coerceAtLeast(0L)
        if (u.ttftMs > 0L) {
            ttftSum += u.ttftMs
            ttftCount++
        }
    }
    return UsageSummary(
        requests = requests,
        input = input,
        output = output,
        reasoning = reasoning,
        cost = if (reportedRequests > 0) reportedCost else null,
        avgLatency = if (requests > 0) latencySum / requests else 0L,
        avgTtft = if (ttftCount > 0) ttftSum / ttftCount else 0L,
        cached = cached,
        estimated = estimatedCost,
        estimatedRequests = estimatedRequests,
        unknownRequests = unknownRequests,
    )
}

@Immutable
sealed interface UsageLabel {
    data class Literal(val value: String) : UsageLabel
    data class Purpose(val kind: String) : UsageLabel
    data object NoProject : UsageLabel
    data object DeletedChat : UsageLabel
    data object UntitledChat : UsageLabel
    data object NoCharacter : UsageLabel
    data object ScopeResearch : UsageLabel
    data object ScopeImageStudio : UsageLabel
    data object ScopeStudy : UsageLabel
    data object ScopeEmbedding : UsageLabel
    data object ScopeTts : UsageLabel
    data object ScopeProactive : UsageLabel
}

@Composable
private fun UsageLabel.resolve(): String = when (this) {
    is UsageLabel.Literal -> value
    is UsageLabel.Purpose -> usagePurposeLabel(kind)
    UsageLabel.NoProject -> stringResource(R.string.char_no_project)
    UsageLabel.DeletedChat -> stringResource(R.string.usage_deleted_chat)
    UsageLabel.UntitledChat -> stringResource(R.string.usage_untitled_chat)
    UsageLabel.NoCharacter -> stringResource(R.string.usage_no_character)
    UsageLabel.ScopeResearch -> stringResource(R.string.usage_scope_research)
    UsageLabel.ScopeImageStudio -> stringResource(R.string.usage_scope_image_studio)
    UsageLabel.ScopeStudy -> stringResource(R.string.usage_scope_study)
    UsageLabel.ScopeEmbedding -> stringResource(R.string.usage_scope_embedding)
    UsageLabel.ScopeTts -> stringResource(R.string.usage_scope_tts)
    UsageLabel.ScopeProactive -> stringResource(R.string.usage_scope_proactive)
}

@Immutable
data class UsageGroupItem(val key: String, val label: UsageLabel, val summary: UsageSummary)

@Immutable
data class UsageTrendBucket(val label: String, val tokens: Long, val reportedCost: Double, val estimatedCost: Double, val requests: Int)

@Immutable
data class UsageOperationItem(
    val id: String,
    val scope: UsageLabel,
    val model: String,
    val provider: String,
    val kind: String,
    val status: String,
    val tokens: Long,
    val reportedCost: Double?,
    val estimatedCost: Double?,
    val latencyMs: Long,
    val created: Long,
)

@Immutable
sealed interface UsageUiState {
    data object Loading : UsageUiState

    @Immutable
    data class Ready(
        val periodIndex: Int,
        val breakdownIndex: Int,
        val providerFilter: String?,
        val modelFilter: String?,
        val providersAvailable: List<String>,
        val modelsAvailable: List<String>,
        val rowsCount: Int,
        val total: UsageSummary,
        val perMessage: UsageReport.PerMessage,
        val trendBuckets: List<UsageTrendBucket>,
        val groups: List<UsageGroupItem>,
        val recent: List<UsageOperationItem>,
        val totalOperationsCount: Int,
    ) : UsageUiState
}

private fun periodDays(index: Int): Int = when (index) {
    0 -> 1
    1 -> 7
    2 -> 30
    else -> 0
}

private fun periodStartMillis(index: Int): Long {
    val days = periodDays(index)
    if (days <= 0) return 0L
    return if (days == 1) {
        LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    } else {
        System.currentTimeMillis() - days * 86_400_000L
    }
}

private fun resolveScopeLabel(row: Usage, chats: Map<String, UsageReport.ChatLabel>): UsageLabel = when {
    row.kind == CallCost.STUDY && row.conversationId.isBlank() -> UsageLabel.ScopeStudy
    row.conversationId in chats -> {
        val title = chats.getValue(row.conversationId).title
        if (title.isBlank()) UsageLabel.UntitledChat else UsageLabel.Literal(title)
    }
    row.kind == "research" -> UsageLabel.ScopeResearch
    row.kind == "image" -> UsageLabel.ScopeImageStudio
    row.kind == CallCost.STUDY -> UsageLabel.ScopeStudy
    row.kind == CallCost.EMBEDDING -> UsageLabel.ScopeEmbedding
    row.kind == CallCost.TTS -> UsageLabel.ScopeTts
    row.kind == CallCost.PROACTIVE -> UsageLabel.ScopeProactive
    else -> UsageLabel.DeletedChat
}

private data class UsageMetaSnapshot(
    val projects: Map<String, String>,
    val chats: Map<String, UsageReport.ChatLabel>,
    val prices: UsageReport.PriceLookup,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class UsageViewModel @Inject constructor(
    dao: LumaDao,
    characterDao: CharacterDao,
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val periodIndex = savedStateHandle.getStateFlow("period", 1)
    val breakdownIndex = savedStateHandle.getStateFlow("breakdown", 0)
    val providerFilter = savedStateHandle.getStateFlow<String?>("provider", null)
    val modelFilter = savedStateHandle.getStateFlow<String?>("model", null)
    private val recentLimit = MutableStateFlow(20)

    fun setPeriod(index: Int) {
        savedStateHandle["period"] = index.coerceIn(0, 3)
    }

    fun setBreakdown(index: Int) {
        savedStateHandle["breakdown"] = index.coerceIn(0, 5)
    }

    fun toggleProviderFilter(provider: String?) {
        val next = if (providerFilter.value == provider) null else provider
        savedStateHandle["provider"] = next
        if (next != null) savedStateHandle["model"] = null
    }

    fun toggleModelFilter(model: String?) {
        savedStateHandle["model"] = if (modelFilter.value == model) null else model
    }

    fun showMoreOperations() {
        recentLimit.update { it + 30 }
    }

    private val metaFlow: Flow<UsageMetaSnapshot> = combine(
        dao.projectNames(),
        dao.conversationLabels(),
        characterDao.characterNames(),
        dao.providerNames(),
        dao.modelPrices(),
    ) { projects, conversations, characters, providers, modelPrices ->
        val projectMap = projects.associate { it.id to it.name }
        val charMap = characters.associate { it.id to it.name }
        val chatMap = conversations.associate { c ->
            val cleanTitle = c.title.takeUnless(ConversationTitle::isUntitled).orEmpty()
            val characterName = c.ownerId?.takeIf { c.type == ConversationType.CHARACTER.name }?.let(charMap::get)
            c.id to UsageReport.ChatLabel(cleanTitle, characterName)
        }
        val providerNames = providers.associate { it.id to it.name }
        val priceMap = modelPrices.mapNotNull { m ->
            val pName = providerNames[m.providerId] ?: return@mapNotNull null
            UsageReport.Price.of(m.raw)?.let { (pName to m.id) to it }
        }.toMap()
        UsageMetaSnapshot(projectMap, chatMap, UsageReport.PriceLookup(priceMap))
    }

    private val usageRowsFlow: Flow<List<Usage>> = periodIndex.flatMapLatest { idx ->
        dao.usageSinceFlow(periodStartMillis(idx))
    }

    private data class FilterState(
        val period: Int,
        val breakdown: Int,
        val provider: String?,
        val model: String?,
        val recentLimit: Int,
    )

    private val filtersFlow = combine(periodIndex, breakdownIndex, providerFilter, modelFilter, recentLimit) { p, b, pr, m, lim ->
        FilterState(p, b, pr, m, lim)
    }

    val state: StateFlow<UsageUiState> = combine(usageRowsFlow, metaFlow, filtersFlow) { periodRows, meta, f ->
        val providersAvailable = periodRows.map { it.provider }.distinct().sorted()
        val activeProvider = f.provider?.takeIf { it in providersAvailable }
        val providerFiltered = if (activeProvider == null) periodRows else periodRows.filter { it.provider == activeProvider }
        val modelsAvailable = providerFiltered.map { it.model }.distinct().sorted()
        val activeModel = f.model?.takeIf { it in modelsAvailable }
        val rows = if (activeModel == null) providerFiltered else providerFiltered.filter { it.model == activeModel }

        val priceFn: (Usage) -> UsageReport.Price? = { meta.prices.resolve(it) }
        val parsedList = rows.map { row ->
            val p = UsageReport.parse(row)
            val t = UsageReport.totals(p, priceFn(row))
            Triple(row, p, t)
        }
        val total = summarizeFromParsed(parsedList)
        val perMessage = UsageReport.perMessage(rows, priceFn)

        val zone = ZoneId.systemDefault()
        val trendBuckets = buildTrendBuckets(parsedList, f.period, zone)

        val grouped = parsedList.groupBy { (row, _, _) ->
            when (f.breakdown) {
                0 -> UsageLabel.Literal(row.provider)
                1 -> UsageLabel.Literal(row.model)
                2 -> row.projectId?.let { meta.projects[it] }?.let(UsageLabel::Literal) ?: UsageLabel.NoProject
                3 -> UsageLabel.Purpose(row.kind)
                4 -> meta.chats[row.conversationId]?.character?.let(UsageLabel::Literal) ?: UsageLabel.NoCharacter
                else -> resolveScopeLabel(row, meta.chats)
            }
        }
        val groupItems = grouped.map { (label, entries) ->
            val key = when (label) {
                is UsageLabel.Literal -> "lit:${label.value}"
                is UsageLabel.Purpose -> "pur:${label.kind}"
                else -> "const:${label::class.simpleName}"
            }
            UsageGroupItem(key, label, summarizeFromParsed(entries))
        }.sortedByDescending { it.summary.input + it.summary.output }

        val recentItems = parsedList.take(f.recentLimit).map { (row, p, t) ->
            UsageOperationItem(
                id = row.id,
                scope = resolveScopeLabel(row, meta.chats),
                model = row.model,
                provider = row.provider,
                kind = row.kind,
                status = p.status,
                tokens = t.input + t.output,
                reportedCost = t.reportedCost.takeIf { t.reportedRequests > 0 },
                estimatedCost = t.estimatedCost.takeIf { t.estimatedRequests > 0 },
                latencyMs = row.latencyMs,
                created = row.created,
            )
        }

        UsageUiState.Ready(
            periodIndex = f.period,
            breakdownIndex = f.breakdown,
            providerFilter = activeProvider,
            modelFilter = activeModel,
            providersAvailable = providersAvailable,
            modelsAvailable = modelsAvailable,
            rowsCount = rows.size,
            total = total,
            perMessage = perMessage,
            trendBuckets = trendBuckets,
            groups = groupItems,
            recent = recentItems,
            totalOperationsCount = rows.size,
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UsageUiState.Loading)

    private fun summarizeFromParsed(entries: List<Triple<Usage, UsageReport.ParsedUsage, UsageReport.Totals>>): UsageSummary {
        var requests = 0
        var input = 0L
        var output = 0L
        var reasoning = 0L
        var cached = 0L
        var reportedCost = 0.0
        var reportedRequests = 0
        var estimatedCost = 0.0
        var estimatedRequests = 0
        var unknownRequests = 0
        var latencySum = 0L
        var ttftSum = 0L
        var ttftCount = 0
        entries.forEach { (u, p, t) ->
            requests += t.requests
            input += t.input
            output += t.output
            cached += t.cached
            reasoning += p.reasoning
            reportedCost += t.reportedCost
            reportedRequests += t.reportedRequests
            estimatedCost += t.estimatedCost
            estimatedRequests += t.estimatedRequests
            unknownRequests += t.unpricedRequests
            latencySum += u.latencyMs.coerceAtLeast(0L)
            if (u.ttftMs > 0L) {
                ttftSum += u.ttftMs
                ttftCount++
            }
        }
        return UsageSummary(
            requests = requests,
            input = input,
            output = output,
            reasoning = reasoning,
            cost = if (reportedRequests > 0) reportedCost else null,
            avgLatency = if (requests > 0) latencySum / requests else 0L,
            avgTtft = if (ttftCount > 0) ttftSum / ttftCount else 0L,
            cached = cached,
            estimated = estimatedCost,
            estimatedRequests = estimatedRequests,
            unknownRequests = unknownRequests,
        )
    }

    private fun buildTrendBuckets(
        entries: List<Triple<Usage, UsageReport.ParsedUsage, UsageReport.Totals>>,
        periodIndex: Int,
        zone: ZoneId,
    ): List<UsageTrendBucket> {
        if (entries.isEmpty()) return emptyList()
        if (periodIndex == 0) {
            // Today: group in 4-hour intervals (00, 04, 08, 12, 16, 20)
            val buckets = Array(6) { 0 to Triple(0L, 0.0, 0.0) }
            val counts = IntArray(6)
            entries.forEach { (u, _, t) ->
                val hour = Instant.ofEpochMilli(u.created).atZone(zone).hour
                val slot = (hour / 4).coerceIn(0, 5)
                val prev = buckets[slot].second
                buckets[slot] = slot to Triple(prev.first + t.input + t.output, prev.second + t.reportedCost, prev.third + t.estimatedCost)
                counts[slot] += t.requests
            }
            return (0..5).map { slot ->
                val v = buckets[slot].second
                UsageTrendBucket("%02d".format(Locale.US, slot * 4), v.first, v.second, v.third, counts[slot])
            }
        }
        val dayFmt = DateTimeFormatter.ofPattern("dd.MM")
        val targetDays = if (periodIndex == 1) 7 else 10
        val today = LocalDate.now(zone)
        val startDate = if (periodIndex == 1) today.minusDays(6) else Instant.ofEpochMilli(entries.minOf { it.first.created }).atZone(zone).toLocalDate()
        val byDate = entries.groupBy { Instant.ofEpochMilli(it.first.created).atZone(zone).toLocalDate() }
        val dates = if (periodIndex == 1) {
            (0L..6L).map { startDate.plusDays(it) }
        } else {
            byDate.keys.sorted().takeLast(targetDays)
        }
        return dates.map { d ->
            val list = byDate[d].orEmpty()
            UsageTrendBucket(
                label = d.format(dayFmt),
                tokens = list.sumOf { it.third.input + it.third.output },
                reportedCost = list.sumOf { it.third.reportedCost },
                estimatedCost = list.sumOf { it.third.estimatedCost },
                requests = list.sumOf { it.third.requests },
            )
        }
    }
}

@Composable
fun UsageRoute(onBack: () -> Unit, vm: UsageViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val periodLabels = listOf(
        stringResource(R.string.usage_period_today),
        stringResource(R.string.usage_period_7_days),
        stringResource(R.string.usage_period_30_days),
        stringResource(R.string.usage_period_all_time),
    )
    val breakdownLabels = listOf(
        stringResource(R.string.usage_by_provider),
        stringResource(R.string.usage_by_model),
        stringResource(R.string.usage_by_project),
        stringResource(R.string.usage_by_purpose),
        stringResource(R.string.usage_by_character),
        stringResource(R.string.usage_by_chat),
    )
    val timeFormatter = remember { DateTimeFormatter.ofPattern("dd.MM HH:mm") }
    Scaffold(topBar = { ScreenTopBar(stringResource(R.string.usage_title), onBack) }) { padding ->
        when (val ready = state) {
            UsageUiState.Loading -> {
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.testTag("usage-loading"))
                }
            }
            is UsageUiState.Ready -> {
                val total = ready.total
                val denseLayout = LocalDensity.current.fontScale >= 1.4f
                BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
                    val useTwoColumns = denseLayout || maxWidth < 380.dp
                    val maxTokens = remember(ready.groups) {
                        ready.groups.maxOfOrNull { it.summary.input + it.summary.output }?.coerceAtLeast(1L) ?: 1L
                    }
                    LazyColumn(
                        Modifier.fillMaxSize().navigationBarsPadding().testTag("usage-list"),
                        contentPadding = adaptivePadding(ContentWidth.Form, top = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        item(key = "periods") {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                periodLabels.forEachIndexed { i, label ->
                                    FilterChip(
                                        selected = ready.periodIndex == i,
                                        onClick = { vm.setPeriod(i) },
                                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    )
                                }
                            }
                        }
                        if (ready.providersAvailable.size > 1 || ready.providerFilter != null) {
                            item(key = "provider-filter") {
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = ready.providerFilter == null,
                                        onClick = { vm.toggleProviderFilter(null) },
                                        label = { Text(stringResource(R.string.usage_filter_provider_all), maxLines = 1) },
                                    )
                                    ready.providersAvailable.forEach { p ->
                                        FilterChip(
                                            selected = ready.providerFilter == p,
                                            onClick = { vm.toggleProviderFilter(p) },
                                            label = { Text(p, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            modifier = Modifier.testTag("usage-provider-filter-$p"),
                                        )
                                    }
                                }
                            }
                        }
                        if (ready.modelsAvailable.size > 1 || ready.modelFilter != null) {
                            item(key = "model-filter") {
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = ready.modelFilter == null,
                                        onClick = { vm.toggleModelFilter(null) },
                                        label = { Text(stringResource(R.string.usage_filter_model_all), maxLines = 1) },
                                    )
                                    ready.modelsAvailable.forEach { m ->
                                        FilterChip(
                                            selected = ready.modelFilter == m,
                                            onClick = { vm.toggleModelFilter(m) },
                                            label = { Text(m.substringAfterLast('/'), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                            modifier = Modifier.testTag("usage-model-filter-$m"),
                                        )
                                    }
                                }
                            }
                        }
                        item(key = "kpis") {
                            val reqValue = total.requests.toString()
                            val inValue = formatTokens(total.input)
                            val outValue = formatTokens(total.output)
                            val actualCostValue = total.cost?.let { "$" + "%.4f".format(it) } ?: "—"
                            val estCostValue = if (total.estimatedRequests > 0) "≈$" + "%.4f".format(total.estimated) else "—"
                            val latValue = if (total.avgLatency > 0) stringResource(R.string.e9_settings_ms_format, total.avgLatency) else "—"
                            val ttftValue = if (total.avgTtft > 0) stringResource(R.string.e9_settings_ms_format, total.avgTtft) else "—"
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (useTwoColumns) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Tile(stringResource(R.string.e9_settings_usage_requests), reqValue, Modifier.weight(1f))
                                        Tile(stringResource(R.string.agent_input), inValue, Modifier.weight(1f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Tile(stringResource(R.string.agent_output), outValue, Modifier.weight(1f))
                                        Tile(stringResource(R.string.usage_cost_actual), actualCostValue, Modifier.weight(1f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Tile(stringResource(R.string.usage_cost_estimated), estCostValue, Modifier.weight(1f))
                                        Tile(stringResource(R.string.e9_settings_usage_avg_latency), latValue, Modifier.weight(1f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Tile(stringResource(R.string.e9_settings_usage_avg_ttft), ttftValue, Modifier.weight(1f))
                                        Spacer(Modifier.weight(1f))
                                    }
                                } else {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Tile(stringResource(R.string.e9_settings_usage_requests), reqValue, Modifier.weight(1f))
                                        Tile(stringResource(R.string.agent_input), inValue, Modifier.weight(1f))
                                        Tile(stringResource(R.string.agent_output), outValue, Modifier.weight(1f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Tile(stringResource(R.string.usage_cost_actual), actualCostValue, Modifier.weight(1f))
                                        Tile(stringResource(R.string.usage_cost_estimated), estCostValue, Modifier.weight(1f))
                                        Tile(stringResource(R.string.e9_settings_usage_avg_latency), latValue, Modifier.weight(1f))
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Tile(stringResource(R.string.e9_settings_usage_avg_ttft), ttftValue, Modifier.weight(1f))
                                        Spacer(Modifier.weight(1f))
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                        if (total.estimatedRequests > 0) {
                            item(key = "estimate-note") {
                                Text(
                                    stringResource(R.string.usage_estimated_cost, "%.4f".format(total.estimated), total.estimatedRequests),
                                    Modifier.testTag("usage-estimate"),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        if (total.unknownRequests > 0) {
                            item(key = "unpriced-note") {
                                Text(
                                    stringResource(R.string.usage_unpriced_count, total.unknownRequests),
                                    Modifier.testTag("usage-unpriced"),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (total.cached > 0) {
                            item(key = "cached") {
                                Text(stringResource(R.string.usage_cached_tokens, formatTokens(total.cached)), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (total.reasoning > 0) {
                            item(key = "reasoning") {
                                Text(stringResource(R.string.e9_settings_usage_reasoning_tokens, formatTokens(total.reasoning)), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        ready.perMessage.takeIf { it.messages > 0 }?.let { m ->
                            item(key = "per-message") {
                                val t = m.total
                                val cost = listOfNotNull(
                                    t.reportedCost.takeIf { t.reportedRequests > 0 }?.let { "$" + "%.4f".format(m.average(it)) },
                                    t.estimatedCost.takeIf { t.estimatedRequests > 0 }?.let { "≈$" + "%.4f".format(m.average(it)) },
                                ).joinToString(" · ").ifBlank { "—" }
                                Text(
                                    stringResource(
                                        R.string.usage_per_message,
                                        m.messages,
                                        "%.1f".format(m.average(t.requests)),
                                        formatTokens(m.average(t.input).toLong()),
                                        formatTokens(m.average(t.output).toLong()),
                                        cost,
                                    ),
                                    Modifier.testTag("usage-per-message"),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        item(key = "cost-hint") {
                            Text(stringResource(R.string.e9_settings_usage_cost_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (ready.trendBuckets.any { it.requests > 0 }) {
                            item(key = "trend") {
                                UsageTrendCard(ready.trendBuckets)
                            }
                        }
                        item(key = "breakdowns") {
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                breakdownLabels.forEachIndexed { i, label ->
                                    FilterChip(
                                        selected = ready.breakdownIndex == i,
                                        onClick = { vm.setBreakdown(i) },
                                        label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    )
                                }
                            }
                        }
                        items(ready.groups, key = { it.key }) { item ->
                            val s = item.summary
                            val label = item.label.resolve()
                            val costParts = buildList {
                                add("${s.requests} · ${formatTokens(s.input + s.output)}")
                                s.cost?.let { add("$" + "%.4f".format(it)) }
                                if (s.estimatedRequests > 0) add("≈$" + "%.4f".format(s.estimated))
                                if (s.cost == null && s.estimatedRequests == 0 && s.unknownRequests > 0) add(stringResource(R.string.usage_unknown_cost_short))
                            }.joinToString(" · ")
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                    Text(costParts, style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"), maxLines = 1)
                                }
                                Box(Modifier.fillMaxWidth().height(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                                    Box(Modifier.fillMaxWidth(((s.input + s.output).toFloat() / maxTokens).coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                                }
                            }
                        }
                        if (ready.recent.isNotEmpty()) {
                            item(key = "recent-header") {
                                Spacer(Modifier.height(4.dp))
                                Text(stringResource(R.string.usage_recent_title), style = MaterialTheme.typography.titleMedium)
                            }
                            items(ready.recent, key = { "op-${it.id}" }) { op ->
                                val scopeText = op.scope.resolve()
                                val purposeText = usagePurposeLabel(op.kind)
                                val timeText = remember(op.created) {
                                    Instant.ofEpochMilli(op.created).atZone(ZoneId.systemDefault()).format(timeFormatter)
                                }
                                val statusText = when (op.status) {
                                    "refused" -> stringResource(R.string.usage_status_refused)
                                    "cancelled" -> stringResource(R.string.usage_status_cancelled)
                                    "failed" -> stringResource(R.string.usage_status_failed)
                                    else -> ""
                                }
                                val priceText = when {
                                    op.reportedCost != null -> "$" + "%.4f".format(op.reportedCost)
                                    op.estimatedCost != null -> "≈$" + "%.4f".format(op.estimatedCost)
                                    else -> stringResource(R.string.usage_unknown_cost_short)
                                }
                                Surface(
                                    shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row),
                                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                "$scopeText · $purposeText",
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                listOfNotNull(
                                                    op.model.substringAfterLast('/'),
                                                    statusText.takeIf { it.isNotBlank() },
                                                    timeText,
                                                ).joinToString(" · "),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = if (statusText.isNotBlank()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text(
                                                priceText,
                                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                                maxLines = 1,
                                            )
                                            if (op.tokens > 0L) {
                                                Text(
                                                    formatTokens(op.tokens),
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (ready.recent.size < ready.totalOperationsCount) {
                                item(key = "recent-more") {
                                    OutlinedButton(
                                        onClick = vm::showMoreOperations,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    ) {
                                        Text(stringResource(R.string.usage_show_all_operations, ready.totalOperationsCount - ready.recent.size))
                                    }
                                }
                            }
                        }
                        if (ready.rowsCount == 0) {
                            item(key = "empty") {
                                EmptyState(stringResource(R.string.e9_settings_usage_empty_title), stringResource(R.string.e9_settings_usage_empty_hint))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UsageTrendCard(buckets: List<UsageTrendBucket>) {
    val barColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceContainerHighest
    val maxTokens = remember(buckets) { buckets.maxOfOrNull { it.tokens.coerceAtLeast(it.requests.toLong()) }?.coerceAtLeast(1L) ?: 1L }
    Surface(
        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.usage_trend_title), style = MaterialTheme.typography.titleSmall)
            Canvas(Modifier.fillMaxWidth().height(72.dp).testTag("usage-trend-chart")) {
                val count = buckets.size.coerceAtLeast(1)
                val gap = 6.dp.toPx()
                val slotWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(4.dp.toPx())
                val radius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                buckets.forEachIndexed { index, bucket ->
                    val x = index * (slotWidth + gap)
                    drawRoundRect(trackColor, Offset(x, 0f), Size(slotWidth, size.height), radius)
                    val value = if (bucket.tokens > 0L) bucket.tokens else bucket.requests.toLong()
                    if (value > 0L) {
                        val h = (size.height * (value.toFloat() / maxTokens)).coerceIn(4.dp.toPx(), size.height)
                        drawRoundRect(barColor, Offset(x, size.height - h), Size(slotWidth, h), radius)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                buckets.forEach { bucket ->
                    Text(bucket.label, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun Tile(label: String, value: String, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                value,
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
