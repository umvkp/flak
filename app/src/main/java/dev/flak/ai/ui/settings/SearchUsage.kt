@file:OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)

package dev.flak.ai.ui.settings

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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import dev.flak.ai.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.flak.ai.data.*
import dev.flak.ai.ui.components.*
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import org.json.JSONObject

data class SearchResults(
    val messages: List<Pair<Message, String>> = emptyList(),
    val files: List<Document> = emptyList(),
    val projects: List<Project> = emptyList(),
    val agents: List<Agent> = emptyList(),
    val research: List<Research> = emptyList(),
    val images: List<GeneratedImage> = emptyList(),
) {
    val empty
        get() = messages.isEmpty() && files.isEmpty() && projects.isEmpty() && agents.isEmpty() && research.isEmpty() && images.isEmpty()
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
fun SearchRoute(onBack: () -> Unit, openChat: (String) -> Unit, navigate: (String) -> Unit, vm: SearchViewModel = hiltViewModel()) {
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
                          modifier = Modifier.clickable { openChat(m.conversationId) },
                      )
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

data class UsageSummary(
    val requests: Int,
    val input: Long,
    val output: Long,
    val reasoning: Long,
    val cost: Double?,
    val avgLatency: Long,
    val avgTtft: Long,
    val cached: Long = 0,
    /** FlaK's catalog-price estimate for requests the provider reported no cost for ([dev.flak.ai.domain.UsageReport]). */
    val estimated: Double = 0.0,
    val estimatedRequests: Int = 0,
)

/** A usage row's purpose ([Usage.kind]) in the interface language. */
@Composable
fun usagePurposeLabel(kind: String): String = when (kind) {
    "chat", dev.flak.ai.domain.CallCost.PURPOSE_TURN -> stringResource(R.string.usage_purpose_turn)
    dev.flak.ai.domain.CallCost.DECISION -> stringResource(R.string.usage_purpose_decision)
    dev.flak.ai.domain.CallCost.TRUTH_CHECK -> stringResource(R.string.usage_purpose_truth_check)
    dev.flak.ai.domain.CallCost.WEB_LOOKUP -> stringResource(R.string.usage_purpose_web_lookup)
    dev.flak.ai.domain.CallCost.REFERENCE_BRIEF -> stringResource(R.string.usage_purpose_reference_brief)
    dev.flak.ai.domain.CallCost.IMAGE_HELPER -> stringResource(R.string.usage_purpose_image_helper)
    dev.flak.ai.domain.CallCost.EXTRACTION -> stringResource(R.string.usage_purpose_extraction)
    dev.flak.ai.domain.CallCost.SUMMARY -> stringResource(R.string.usage_purpose_summary)
    dev.flak.ai.domain.CallCost.VOICE_DECISION -> stringResource(R.string.usage_purpose_voice_decision)
    dev.flak.ai.domain.CallCost.WEB_LEARNING -> stringResource(R.string.usage_purpose_web_learning)
    dev.flak.ai.domain.CallCost.PROACTIVE -> stringResource(R.string.usage_purpose_proactive)
    dev.flak.ai.domain.CallCost.ROOM_LEARNING -> stringResource(R.string.usage_purpose_room_learning)
    dev.flak.ai.domain.CallCost.AGENT_VERIFY -> stringResource(R.string.usage_purpose_agent_verify)
    dev.flak.ai.domain.UsageReport.DELEGATION -> stringResource(R.string.usage_purpose_delegation)
    "image" -> stringResource(R.string.usage_purpose_image)
    "research" -> stringResource(R.string.usage_purpose_research)
    "embedding" -> stringResource(R.string.usage_purpose_embedding)
    else -> kind
}

fun summarize(rows: List<Usage>, price: (Usage) -> dev.flak.ai.domain.UsageReport.Price? = { null }): UsageSummary {
    val report = dev.flak.ai.domain.UsageReport.total(rows, price)
    var input = 0L
    var output = 0L
    var reasoning = 0L
    var cost = 0.0
    var costKnown = false
    var requests = 0
    var cached = 0L
    rows.forEach { u ->
        val o = runCatching { JSONObject(u.raw) }.getOrDefault(JSONObject())
        // A reply's steps are summed into one row; it counts as the requests it stands for.
        requests += dev.flak.ai.domain.UsageMath.requests(o)
        cached += dev.flak.ai.domain.UsageMath.cached(o)
        input += o.optLong("prompt_tokens", o.optLong("input_tokens"))
        output += o.optLong("completion_tokens", o.optLong("output_tokens"))
        reasoning += o.optJSONObject("completion_tokens_details")?.optLong("reasoning_tokens") ?: 0
        if (o.has("cost")) {
            costKnown = true
            cost += o.optDouble("cost", 0.0)
        }
    }
    val ttft = rows.filter { it.ttftMs > 0 }
    return UsageSummary(
        requests,
        input,
        output,
        reasoning,
        if (costKnown) cost else null,
        if (rows.isEmpty()) 0 else rows.sumOf { it.latencyMs } / rows.size,
        if (ttft.isEmpty()) 0 else ttft.sumOf { it.ttftMs } / ttft.size,
        cached,
        report.estimatedCost,
        report.estimatedRequests,
    )
}

@HiltViewModel
class UsageViewModel @Inject constructor(dao: LumaDao, characterDao: CharacterDao) : ViewModel() {
    val usage = dao.usage().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Chat title and character name per chat, for the «За чатом» / «За персонажем» breakdowns. */
    val chats = combine(dao.conversations(), characterDao.characters()) { conversations, characters ->
        val names = characters.associate { it.id to it.name }
        conversations.associate { it.id to dev.flak.ai.domain.UsageReport.ChatLabel(it.title.takeUnless(dev.flak.ai.data.ConversationTitle::isUntitled).orEmpty(), it.characterId?.let(names::get)) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    /** Catalog prices by (provider name, model id): the estimate for requests without a reported cost. */
    val prices = combine(dao.providers(), dao.models()) { providers, models ->
        val names = providers.associate { it.id to it.name }
        models.mapNotNull { m -> names[m.providerId]?.let { (it to m.id) to dev.flak.ai.domain.UsageReport.Price.of(m.raw) } }.toMap()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
}

@Composable
fun UsageRoute(onBack: () -> Unit, vm: UsageViewModel = hiltViewModel()) {
    val usage by vm.usage.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val chats by vm.chats.collectAsStateWithLifecycle()
    val prices by vm.prices.collectAsStateWithLifecycle()
    val price: (Usage) -> dev.flak.ai.domain.UsageReport.Price? = remember(prices) { { u -> prices[u.provider to u.model] } }
    var period by remember { mutableStateOf(1) }
    var breakdown by remember { mutableStateOf(0) }
    val todayLabel = stringResource(R.string.usage_period_today)
    val weekLabel = stringResource(R.string.usage_period_7_days)
    val monthLabel = stringResource(R.string.usage_period_30_days)
    val allTimeLabel = stringResource(R.string.usage_period_all_time)
    val periods = remember {
        listOf(todayLabel to 1, weekLabel to 7, monthLabel to 30, allTimeLabel to 0)
    }
    val rows =
        remember(usage, period) {
            val days = periods[period].second
            if (days == 0) usage
            else {
                val start =
                    if (days == 1) java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    else System.currentTimeMillis() - days * 86_400_000L
                usage.filter { it.created >= start }
            }
        }
    val total = remember(rows, price) { summarize(rows, price) }
    val perMessage = remember(rows, price) { dev.flak.ai.domain.UsageReport.perMessage(rows, price) }
    val noProjectLabel = stringResource(R.string.char_no_project)
    val usageLabels = dev.flak.ai.domain.UsageReport.Labels(stringResource(R.string.usage_deleted_chat), stringResource(R.string.usage_untitled_chat), stringResource(R.string.usage_no_character))
    val kinds = remember(rows) { rows.map { it.kind }.distinct().sorted() }
    val purposeLabels = kinds.associateWith { usagePurposeLabel(it) }
    val groups =
        remember(rows, breakdown, projects, purposeLabels, chats, price, usageLabels) {
            rows.groupBy {
                    when (breakdown) {
                        0 -> it.provider
                        1 -> it.model
                        2 -> projects.find { p -> p.id == it.projectId }?.name ?: noProjectLabel
                        3 -> purposeLabels[it.kind] ?: it.kind
                        4 -> dev.flak.ai.domain.UsageReport.key(it, dev.flak.ai.domain.UsageReport.Group.CHARACTER, chats, usageLabels)
                        else -> dev.flak.ai.domain.UsageReport.key(it, dev.flak.ai.domain.UsageReport.Group.CHAT, chats, usageLabels)
                    }
                }
                .mapValues { summarize(it.value, price) }
                .toList()
                .sortedByDescending { it.second.input + it.second.output }
        }
    Scaffold(topBar = { ScreenTopBar(stringResource(R.string.usage_title), onBack) }) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Form, top = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) { periods.forEachIndexed { i, (l, _) -> FilterChip(period == i, { period = i }, { Text(l, maxLines = 1) }) } }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(stringResource(R.string.e9_settings_usage_requests), total.requests.toString(), Modifier.weight(1f))
                    Tile(stringResource(R.string.agent_input), formatTokens(total.input.toInt()), Modifier.weight(1f))
                    Tile(stringResource(R.string.agent_output), formatTokens(total.output.toInt()), Modifier.weight(1f))
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile(stringResource(R.string.chat_cost), total.cost?.let { "$" + "%.4f".format(it) } ?: "—", Modifier.weight(1f))
                    Tile(stringResource(R.string.e9_settings_usage_avg_latency), if (total.avgLatency > 0) stringResource(R.string.e9_settings_ms_format, total.avgLatency) else "—", Modifier.weight(1f))
                    Tile(stringResource(R.string.e9_settings_usage_avg_ttft), if (total.avgTtft > 0) stringResource(R.string.e9_settings_ms_format, total.avgTtft) else "—", Modifier.weight(1f))
                }
            }
            if (total.estimatedRequests > 0) item {
                Text(stringResource(R.string.usage_estimated_cost, "%.4f".format(total.estimated), total.estimatedRequests), Modifier.testTag("usage-estimate"), style = MaterialTheme.typography.bodyMedium)
            }
            if (total.cached > 0) item { Text(stringResource(R.string.usage_cached_tokens, formatTokens(total.cached.toInt())), style = MaterialTheme.typography.bodyMedium) }
            if (total.reasoning > 0) item { Text(stringResource(R.string.e9_settings_usage_reasoning_tokens, formatTokens(total.reasoning.toInt())), style = MaterialTheme.typography.bodyMedium) }
            // What one message costs on average: every request made for it (reply, helpers, background, delegated runs).
            perMessage.takeIf { it.messages > 0 }?.let { m ->
                item {
                    val t = m.total
                    val cost = listOfNotNull(
                        t.reportedCost.takeIf { t.reportedRequests > 0 }?.let { "$" + "%.4f".format(m.average(it)) },
                        t.estimatedCost.takeIf { t.estimatedRequests > 0 }?.let { "≈$" + "%.4f".format(m.average(it)) },
                    ).joinToString(" · ").ifBlank { "—" }
                    Text(stringResource(R.string.usage_per_message, m.messages, "%.1f".format(m.average(t.requests)),
                        formatTokens(m.average(t.input).toInt()), formatTokens(m.average(t.output).toInt()), cost),
                        Modifier.testTag("usage-per-message"), style = MaterialTheme.typography.bodyMedium)
                }
            }
            item { Text(stringResource(R.string.e9_settings_usage_cost_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item {
val breakdownByProvider = stringResource(R.string.usage_by_provider)
                 val breakdownByModel = stringResource(R.string.usage_by_model)
                 val breakdownByProject = stringResource(R.string.usage_by_project)
                 val breakdownByPurpose = stringResource(R.string.usage_by_purpose)
                 val breakdownByCharacter = stringResource(R.string.usage_by_character)
                 val breakdownByChat = stringResource(R.string.usage_by_chat)
                 val breakdownLabels = remember {
                     listOf(breakdownByProvider, breakdownByModel, breakdownByProject, breakdownByPurpose, breakdownByCharacter, breakdownByChat)
                 }
                 // A plain Row squeezed the last chip on a 411dp phone until «За проєктом» wrapped to two lines.
                 Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                     breakdownLabels.forEachIndexed { i, l -> FilterChip(breakdown == i, { breakdown = i }, { Text(l, maxLines = 1) }) }
                 }
            }
            val max = groups.maxOfOrNull { it.second.input + it.second.output }?.coerceAtLeast(1) ?: 1
            items(groups, key = { it.first }) { (name, s) ->
                Column {
                    Row {
                        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text("${s.requests} · ${formatTokens((s.input + s.output).toInt())}" + (s.cost?.let { " · $" + "%.4f".format(it) } ?: "") +
                            (if (s.estimatedRequests > 0) " · ≈$" + "%.4f".format(s.estimated) else ""), style = MaterialTheme.typography.labelMedium)
                    }
                    Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        Box(Modifier.fillMaxWidth(((s.input + s.output).toFloat() / max).coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                    }
                }
            }
            if (rows.isEmpty()) item { EmptyState(stringResource(R.string.e9_settings_usage_empty_title), stringResource(R.string.e9_settings_usage_empty_hint)) }
        }
    }
}

@Composable
private fun Tile(label: String, value: String, modifier: Modifier) {
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = modifier) {
        Column(Modifier.padding(14.dp)) {
            Text(value, style = MaterialTheme.typography.titleLarge, maxLines = 1)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
