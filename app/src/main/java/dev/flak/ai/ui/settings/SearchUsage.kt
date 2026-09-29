@file:OptIn(ExperimentalMaterial3Api::class, FlowPreview::class)

package dev.flak.ai.ui.settings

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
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
                        placeholder = { Text("Чати, файли, проєкти, агенти, звіти") },
                        singleLine = true,
                        colors = TextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surface, unfocusedContainerColor = MaterialTheme.colorScheme.surface, focusedIndicatorColor = MaterialTheme.colorScheme.surface, unfocusedIndicatorColor = MaterialTheme.colorScheme.surface),
                    )
                },
                navigationIcon = { IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } },
                actions = { if (query.isNotEmpty()) IconButton({ vm.query.value = "" }) { Icon(Icons.Default.Close, "Очистити") } },
            )
        }
    ) { padding ->
        LazyColumn(Modifier.padding(padding).imePadding(), contentPadding = adaptivePadding(ContentWidth.Form, top = 0.dp, bottom = 32.dp, minSide = 0.dp)) {
            if (query.isNotBlank() && results.empty) item { EmptyState("Нічого не знайдено", "Спробуйте інше слово.") }
            group("Повідомлення", results.messages) { (m, title) ->
                ListItem(
                    headlineContent = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(snippet(m.text, query), maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(if (m.role == "user") Icons.Outlined.Person else Icons.Outlined.AutoAwesome, null) },
                    modifier = Modifier.clickable { openChat(m.conversationId) },
                )
            }
            group("Файли проєктів", results.files) { d ->
                ListItem(
                    headlineContent = { Text(d.source.ifBlank { d.name }) },
                    supportingContent = { Text(snippet(d.text, query), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Icon(Icons.Outlined.Description, null) },
                    modifier = Modifier.clickable { navigate("project/${d.projectId}") },
                )
            }
            group("Проєкти", results.projects) { p ->
                ListItem(headlineContent = { Text(p.name) }, supportingContent = { Text(p.description, maxLines = 1) }, leadingContent = { Icon(Icons.Outlined.Folder, null) }, modifier = Modifier.clickable { navigate("project/${p.id}") })
            }
            group("Агенти", results.agents) { a ->
                ListItem(headlineContent = { Text(a.name) }, supportingContent = { Text(a.description.ifBlank { a.instruction }, maxLines = 1) }, leadingContent = { Icon(Icons.Outlined.SmartToy, null) }, modifier = Modifier.clickable { navigate("agent/${a.id}") })
            }
            group("Дослідження", results.research) { r ->
                ListItem(headlineContent = { Text(r.question, maxLines = 2) }, supportingContent = { Text(snippet(r.report, query), maxLines = 2) }, leadingContent = { Icon(Icons.Outlined.TravelExplore, null) }, modifier = Modifier.clickable { navigate("research/${r.id}") })
            }
            group("Зображення", results.images) { i ->
                ListItem(headlineContent = { Text(i.prompt, maxLines = 2) }, supportingContent = { Text(i.model) }, leadingContent = { Icon(Icons.Outlined.Image, null) }, modifier = Modifier.clickable { navigate("image/${i.id}") })
            }
        }
    }
}

private fun <T> LazyListScope.group(title: String, items: List<T>, row: @Composable (T) -> Unit) {
    if (items.isEmpty()) return
    item(key = "h:$title") { SectionLabel("$title · ${items.size}") }
    items(items.size, key = { "$title:$it" }) { row(items[it]) }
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
)

fun summarize(rows: List<Usage>): UsageSummary {
    var input = 0L
    var output = 0L
    var reasoning = 0L
    var cost = 0.0
    var costKnown = false
    rows.forEach { u ->
        val o = runCatching { JSONObject(u.raw) }.getOrDefault(JSONObject())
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
        rows.size,
        input,
        output,
        reasoning,
        if (costKnown) cost else null,
        if (rows.isEmpty()) 0 else rows.sumOf { it.latencyMs } / rows.size,
        if (ttft.isEmpty()) 0 else ttft.sumOf { it.ttftMs } / ttft.size,
    )
}

@HiltViewModel
class UsageViewModel @Inject constructor(dao: LumaDao) : ViewModel() {
    val usage = dao.usage().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val projects = dao.projects().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

@Composable
fun UsageRoute(onBack: () -> Unit, vm: UsageViewModel = hiltViewModel()) {
    val usage by vm.usage.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    var period by remember { mutableStateOf(1) }
    var breakdown by remember { mutableStateOf(0) }
    val periods = listOf("Сьогодні" to 1, "7 днів" to 7, "30 днів" to 30, "Увесь час" to 0)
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
    val total = remember(rows) { summarize(rows) }
    val groups =
        remember(rows, breakdown, projects) {
            rows.groupBy {
                    when (breakdown) {
                        0 -> it.provider
                        1 -> it.model
                        else -> projects.find { p -> p.id == it.projectId }?.name ?: "Без проєкту"
                    }
                }
                .mapValues { summarize(it.value) }
                .toList()
                .sortedByDescending { it.second.input + it.second.output }
        }
    Scaffold(topBar = { ScreenTopBar("Використання", onBack) }) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Form, top = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { periods.forEachIndexed { i, (l, _) -> FilterChip(period == i, { period = i }, { Text(l) }) } }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile("Запити", total.requests.toString(), Modifier.weight(1f))
                    Tile("Вхід", formatTokens(total.input.toInt()), Modifier.weight(1f))
                    Tile("Вихід", formatTokens(total.output.toInt()), Modifier.weight(1f))
                }
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Tile("Вартість", total.cost?.let { "$" + "%.4f".format(it) } ?: "—", Modifier.weight(1f))
                    Tile("Сер. затримка", if (total.avgLatency > 0) "${total.avgLatency} мс" else "—", Modifier.weight(1f))
                    Tile("Сер. TTFT", if (total.avgTtft > 0) "${total.avgTtft} мс" else "—", Modifier.weight(1f))
                }
            }
            if (total.reasoning > 0) item { Text("Reasoning токени: ${formatTokens(total.reasoning.toInt())}", style = MaterialTheme.typography.bodyMedium) }
            item { Text("Вартість показується лише коли її повернув провайдер; застосунок ціни не вигадує.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("За провайдером", "За моделлю", "За проєктом").forEachIndexed { i, l -> FilterChip(breakdown == i, { breakdown = i }, { Text(l) }) }
                }
            }
            val max = groups.maxOfOrNull { it.second.input + it.second.output }?.coerceAtLeast(1) ?: 1
            items(groups, key = { it.first }) { (name, s) ->
                Column {
                    Row {
                        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text("${s.requests} · ${formatTokens((s.input + s.output).toInt())}" + (s.cost?.let { " · $" + "%.4f".format(it) } ?: ""), style = MaterialTheme.typography.labelMedium)
                    }
                    Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        Box(Modifier.fillMaxWidth(((s.input + s.output).toFloat() / max).coerceIn(0.02f, 1f)).fillMaxHeight().clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                    }
                }
            }
            if (rows.isEmpty()) item { EmptyState("Даних ще немає", "Тут з’являться токени, затримки й вартість, коли провайдер їх повертає.") }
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
