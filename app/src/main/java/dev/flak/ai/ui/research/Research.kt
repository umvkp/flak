@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package dev.flak.ai.ui.research

import android.content.Context
import androidx.compose.animation.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Article
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import dev.flak.ai.domain.Citation
import dev.flak.ai.domain.research.*
import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.LocalWindowLayout
import dev.flak.ai.ui.adaptive.adaptivePadding
import dev.flak.ai.ui.chat.Markdown
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.LocalMotion
import java.text.DateFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import dev.flak.ai.R

@HiltViewModel
class ResearchViewModel
@Inject
constructor(
    private val dao: LumaDao,
    private val rdao: ResearchDao,
    private val service: ResearchService,
    private val models: ModelRepository,
    private val prefs: Preferences,
    private val notices: Notices,
    private val credentials: Credentials,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    val all = dao.research().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val settings = prefs.values.stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())
    val model =
        combine(models.catalog, prefs.values) { catalog, s ->
            (s[ModelSlot.RESEARCH.key]?.takeIf { it.isNotBlank() } ?: s[ModelSlot.TEXT.key])?.let { ref -> catalog.find { it.ref == ref } }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    /** The explicitly chosen API backend that has no key (a configuration error to show), or null. DuckDuckGo needs none. */
    val keylessBackend = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            prefs.values.collect { s ->
                val hasKey = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { credentials.get("search").isNotBlank() }
                keylessBackend.value = dev.flak.ai.domain.research.keylessApiBackend(s["searchBackend"], hasKey)
            }
        }
    }

    fun research(id: String) = dao.researchFlow(id)

    fun sources(id: String, limit: Int = 500) = rdao.sourcesFlow(id, limit)

    fun counts(id: String) = rdao.sourceCounts(id)

    fun claims(id: String) = rdao.claimsFlow(id)

    fun queries(id: String) = rdao.queriesFlow(id)

    fun contradictions(id: String) = rdao.contradictionsFlow(id)

    fun citationChecks(id: String) = rdao.citationsFlow(id)

    private fun act(block: suspend () -> Unit) =
        viewModelScope.launch {
            try {
                block()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                notices.post(e.message ?: "Помилка")
            }
        }

    fun create(question: String, depth: ResearchDepth, autoStart: Boolean, instructions: String, open: (String) -> Unit) =
        act {
            val (provider, model) = models.selected(ModelSlot.RESEARCH) ?: models.selected(ModelSlot.TEXT) ?: error("Оберіть модель дослідження")
            // Research started from this screen has no project, so only the web is searched.
            val config = ResearchConfig.preset(depth).copy(autoStart = autoStart, useProjectFiles = false, instructions = instructions.trim())
            open(service.create(question.trim(), provider, model, config, null).id)
        }

    fun start(id: String, plan: ResearchPlan? = null, depth: ResearchDepth? = null) =
        act {
            if (depth != null) dao.research(id)?.let { r -> dao.save(r.copy(config = ResearchConfig.preset(depth, ResearchConfig.parse(r.config)).toJson().toString())) }
            service.start(id, plan)
        }

    fun pause(id: String) = act { service.pause(id) }

    fun resume(id: String) = act { service.resume(id) }

    fun cancel(id: String) = act { service.cancel(id) }

    fun addInstruction(id: String, text: String) = act { service.addInstruction(id, text); notices.post("Вказівку додано як нову задачу дослідження") }

    fun addSource(id: String, url: String) = act { if (service.addSource(id, url)) notices.post("Джерело додано") else notices.post("Некоректне або вже додане посилання") }

    fun excludeSource(sourceId: String) = act { service.excludeSource(sourceId) }

    fun excludeDomain(id: String, domain: String) = act { service.excludeDomain(id, domain); notices.post("Домен $domain виключено з цього дослідження") }

    fun followUp(id: String, question: String, open: (String) -> Unit) = act { service.followUp(id, question)?.let { open(it.id) } }

    fun delete(id: String, done: () -> Unit) = act { service.delete(id); done() }

    fun addToProject(id: String) = act { notices.post(if (service.addToProject(id)) "Звіт додано до знань проєкту" else "Дослідження не належить проєкту") }

    fun share(r: Research, json: Boolean) =
        act {
            val text = if (json) service.json(r.id) else service.markdown(r, rdao.sources(r.id))
            shareText(context, text, if (json) "research.json" else "research.md")
        }

    /** "Копіювати контент": the same faithful markdown export share() sends, on the clipboard instead. */
    fun copy(r: Research) =
        act {
            copyToClipboard(context, service.markdown(r, rdao.sources(r.id)), "Дослідження")
            notices.post("Скопійовано")
        }

    suspend fun evidenceFor(sourceId: String) = rdao.sourceEvidence(sourceId)

    fun setDefaultDepth(depth: ResearchDepth) = act { prefs.set("researchDepth", depth.name) }
}

// ---------------------------------------------------------------- labels

fun statusLabel(state: String) =
    when (ResearchStatus.of(state)) {
        ResearchStatus.DRAFT -> "У черзі"
        ResearchStatus.PLANNING -> "Складаю план"
        ResearchStatus.PLAN_READY -> "План готовий"
        ResearchStatus.SEARCHING -> "Шукаю"
        ResearchStatus.READING -> "Читаю джерела"
        ResearchStatus.ANALYZING -> "Аналізую докази"
        ResearchStatus.VERIFYING -> "Перевіряю суперечності"
        ResearchStatus.SYNTHESIZING -> "Пишу звіт"
        ResearchStatus.VALIDATING -> "Перевіряю цитати"
        ResearchStatus.COMPLETED -> "Готово"
        ResearchStatus.PAUSED -> "Призупинено"
        ResearchStatus.CANCELLED -> "Скасовано"
        ResearchStatus.FAILED -> "Помилка"
    }

private val depthLabels = mapOf(ResearchDepth.QUICK to "Швидко", ResearchDepth.STANDARD to "Стандартно", ResearchDepth.DEEP to "Глибоко", ResearchDepth.EXHAUSTIVE to "Вичерпно")

private val typeLabels =
    mapOf(
        "PRIMARY" to "Першоджерело", "OFFICIAL_DOCUMENT" to "Офіційний документ", "GOVERNMENT" to "Держорган", "ACADEMIC" to "Наукове",
        "PREPRINT" to "Препринт", "DOCUMENTATION" to "Документація", "REPOSITORY" to "Репозиторій", "NEWS" to "Новини", "COMPANY" to "Компанія",
        "BLOG" to "Блог", "FORUM" to "Форум", "SOCIAL" to "Соцмережі", "DATABASE" to "База даних", "PROJECT_FILE" to "Файл проєкту", "OTHER" to "Веб",
    )

private val claimLabels =
    mapOf("SUPPORTED" to "Підтверджено", "PARTIALLY_SUPPORTED" to "Частково", "DISPUTED" to "Спірне", "CONTRADICTED" to "Спростовано", "INSUFFICIENT_EVIDENCE" to "Бракує доказів", "UNVERIFIED" to "Не перевірено")

private fun date(ms: Long?) = ms?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }

// ---------------------------------------------------------------- chat card

/**
 * Gemini-style research card inside a chat: plan → live progress → summary with "Open report".
 * All state comes from Room, so the card is correct after rotation or process death.
 */
@Composable
fun ResearchCard(researchId: String, openReport: (String) -> Unit, vm: ResearchViewModel = hiltViewModel()) {
    val research by remember(researchId) { vm.research(researchId) }.collectAsStateWithLifecycle(null)
    val r = research ?: return
    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card), color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().animateContentSize(LocalMotion.current.spring())) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.TravelExplore, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.research_deep_research), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                Text(statusLabel(r.state), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ResearchBody(r, vm, openReport, compact = true)
        }
    }
}

/** Shared by the chat card and the full screen: plan, progress or result, depending on status. */
@Composable
private fun ResearchBody(r: Research, vm: ResearchViewModel, openReport: (String) -> Unit, compact: Boolean) {
    val status = ResearchStatus.of(r.state)
    var editing by remember { mutableStateOf(false) }
    var instruction by remember { mutableStateOf(false) }
    when {
        status == ResearchStatus.PLANNING || status == ResearchStatus.DRAFT -> ShimmerText(stringResource(R.string.research_planning))
        status == ResearchStatus.PLAN_READY -> {
            val plan = remember(r.plan) { ResearchPlan.parse(r.plan, r.question) }
            val config = remember(r.config) { ResearchConfig.parse(r.config) }
            Text(r.question, style = MaterialTheme.typography.titleMedium)
            plan?.let { p ->
                if (p.scope.isNotBlank()) Text(p.scope, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                p.subQuestions.forEachIndexed { i, q ->
                    Row {
                        Text("${i + 1}.", Modifier.width(24.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        Text(q.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (p.ambiguities.isNotEmpty()) Text(stringResource(R.string.research_clarify, p.ambiguities.joinToString("; ")), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Badge(depthLabels[config.depth] ?: config.depth.name)
                if (config.useWeb) Badge("Веб")
                if (config.useProjectFiles) Badge("Файли проєкту")
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ editing = true }) { Text(stringResource(R.string.research_edit_plan)) }
                Button({ vm.start(r.id) }) { Text(stringResource(R.string.research_start)) }
            }
        }
        status.active -> {
            Progress(r, vm)
            // Scrollable: three buttons at once can overflow a narrow chat bubble on a phone, which
            // would silently push "Додати вказівку" (or "Скасувати") past the edge instead of just
            // wrapping — it must stay reachable while research is running, not merely present in the tree.
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ vm.pause(r.id) }) { Text(stringResource(R.string.research_pause)) }
                TextButton({ instruction = true }) { Text(stringResource(R.string.research_add_instruction)) }
                TextButton({ vm.cancel(r.id) }) { Text(stringResource(R.string.research_cancel)) }
            }
        }
        status == ResearchStatus.COMPLETED -> {
            Text(r.question, style = MaterialTheme.typography.titleMedium)
            if (r.summary.isNotBlank()) Markdown(r.summary)
            val counts by remember(r.id) { vm.counts(r.id) }.collectAsStateWithLifecycle(emptyList())
            Surface(onClick = { openReport(r.id) }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.AutoMirrored.Outlined.Article, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.research_open_full_report), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                        Text("Прочитано джерел: ${counts.find { it.status == "READ" }?.count ?: 0}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            if (compact) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ instruction = true }) { Text("Дослідити глибше") }
                TextButton({ vm.share(r, false) }) { Text("Поділитися") }
            }
        }
        else -> {
            Text(r.progress.ifBlank { statusLabel(r.state) }, style = MaterialTheme.typography.bodyMedium, color = if (status == ResearchStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ vm.resume(r.id) }) { Text(if (status == ResearchStatus.FAILED) "Повторити" else "Продовжити") }
                if (r.report.isNotBlank()) TextButton({ openReport(r.id) }) { Text("Відкрити звіт") }
            }
        }
    }
    if (editing) PlanEditorSheet(r, dismiss = { editing = false }) { plan, depth -> vm.start(r.id, plan, depth); editing = false }
    if (instruction)
        EditTextDialog(if (status == ResearchStatus.COMPLETED) "Що дослідити глибше?" else "Додаткова вказівка", "", singleLine = false, dismiss = { instruction = false }) {
            if (it.isNotBlank()) vm.addInstruction(r.id, it)
            instruction = false
        }
}

/** Operational steps only — never hidden reasoning. Counts are real database counts. */
@Composable
private fun Progress(r: Research, vm: ResearchViewModel) {
    val counts by remember(r.id) { vm.counts(r.id) }.collectAsStateWithLifecycle(emptyList())
    val claims by remember(r.id) { vm.claims(r.id) }.collectAsStateWithLifecycle(emptyList())
    val contradictions by remember(r.id) { vm.contradictions(r.id) }.collectAsStateWithLifecycle(emptyList())
    val status = ResearchStatus.of(r.state)
    val found = counts.sumOf { it.count }
    val read = counts.find { it.status == "READ" }?.count ?: 0
    val wave = runCatching { JSONObject(r.checkpoint).optInt("wave", 1) }.getOrDefault(1)
    val order = listOf(ResearchStatus.SEARCHING, ResearchStatus.READING, ResearchStatus.ANALYZING, ResearchStatus.VERIFYING, ResearchStatus.SYNTHESIZING, ResearchStatus.VALIDATING)
    val current = order.indexOf(status)
    val steps =
        listOf(
            "План" to "✓",
            "Пошук у вебі · хвиля $wave" to "знайдено $found",
            "Читання джерел" to "$read прочитано",
            "Аналіз доказів" to "${claims.size} тверджень",
            "Перевірка суперечностей" to "${contradictions.size}",
            "Звіт" to "",
            "Перевірка цитат" to "",
        )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        steps.forEachIndexed { i, (label, detail) ->
            val stepIndex = i - 1
            val done = i == 0 || (current >= 0 && stepIndex < current && !(stepIndex in 0..3 && current <= 3))
            val active = stepIndex == current || (i in 1..4 && current in 0..3 && stepIndex <= current && stepIndex == current)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    when {
                        active -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        done -> Icon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                        else -> Box(Modifier.size(6.dp).clip(CircleShape).then(Modifier))
                    }
                }
                Spacer(Modifier.width(10.dp))
                if (active) ShimmerText(label, MaterialTheme.typography.bodyMedium, Modifier.weight(1f)) else Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = if (done) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                if (detail.isNotBlank() && (done || active)) Text(detail, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (r.progress.isNotBlank()) Text(r.progress, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PlanEditorSheet(r: Research, dismiss: () -> Unit, start: (ResearchPlan, ResearchDepth) -> Unit) {
    val initial = remember(r.plan) { ResearchPlan.parse(r.plan, r.question) ?: ResearchPlan(r.question, subQuestions = listOf(ResearchPlan.SubQuestion("q1", r.question))) }
    var scope by remember { mutableStateOf(initial.scope) }
    val questions = remember { mutableStateListOf(*initial.subQuestions.map { it.text }.toTypedArray()) }
    var depth by remember { mutableStateOf(ResearchConfig.parse(r.config).depth.takeIf { it != ResearchDepth.CUSTOM } ?: ResearchDepth.STANDARD) }
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.imePadding(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Text("План дослідження", style = MaterialTheme.typography.titleLarge) }
            item { OutlinedTextField(scope, { scope = it }, Modifier.fillMaxWidth(), label = { Text("Межі дослідження") }, minLines = 2) }
            itemsIndexed(questions) { i, q ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(q, { questions[i] = it }, Modifier.weight(1f), label = { Text("Підпитання ${i + 1}") })
                    IconButton({ questions.removeAt(i) }, enabled = questions.size > 1) { Icon(Icons.Outlined.Delete, "Прибрати підпитання") }
                }
            }
            item { TextButton({ questions.add("") }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text("Додати підпитання") } }
            item {
                Text("Глибина", style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    depthLabels.forEach { (d, l) -> FilterChip(depth == d, { depth = d }, { Text(l) }) }
                }
            }
            item {
                Button(
                    {
                        start(initial.copy(scope = scope, subQuestions = questions.filter { it.isNotBlank() }.mapIndexed { i, t -> ResearchPlan.SubQuestion("q${i + 1}", t.trim(), initial.subQuestions.getOrNull(i)?.takeIf { it.text == t }?.evidence.orEmpty()) }), depth)
                    },
                    Modifier.fillMaxWidth(),
                    enabled = questions.any { it.isNotBlank() },
                ) { Text("Почати дослідження") }
            }
        }
    }
}

// ---------------------------------------------------------------- list

@Composable
fun ResearchListRoute(onBack: () -> Unit, open: (String) -> Unit, pickModel: () -> Unit, vm: ResearchViewModel = hiltViewModel()) {
    val all by vm.all.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    val keyless by vm.keylessBackend.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var composing by remember { mutableStateOf(false) }
    var modelDetails by remember { mutableStateOf(false) }
    val identity = model?.let { dev.flak.ai.ui.models.ModelIdentity.of(it) }
    if (modelDetails && identity != null) dev.flak.ai.ui.models.ModelIdentitySheet(identity) { modelDetails = false }
    Scaffold(
        topBar = {
            ScreenTopBar(
                "Deep Research",
                onBack,
                subtitle = identity?.let { "Модель: ${it.title}" },
                onSubtitleClick = { modelDetails = true },
                subtitleClickLabel = "Деталі моделі",
                actions = { IconButton(pickModel) { Icon(Icons.Outlined.Tune, "Модель дослідження") } },
            )
        },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { composing = true }, icon = { Icon(Icons.Outlined.TravelExplore, null) }, text = { Text("Нове дослідження") }) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Form, top = 8.dp, bottom = 96.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            keyless?.let { name ->
                item {
                    Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row), color = MaterialTheme.colorScheme.errorContainer) {
                        Text(dev.flak.ai.domain.research.keylessBackendMessage(name), Modifier.padding(14.dp).testTag("search-config-error"), color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
            if (all.isEmpty())
                item { EmptyState("Досліджень ще немає", "Deep Research складає план, шукає й читає джерела, звіряє твердження між незалежними джерелами і пише звіт із перевіреними цитатами.") }
            items(all, key = { it.id }) { r ->
                val status = ResearchStatus.of(r.state)
                ListItem(
                    headlineContent = { Text(r.question, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text(statusLabel(r.state) + " · " + (date(r.created) ?: ""), color = if (status == ResearchStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                    leadingContent = {
                        if (status.active) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else Icon(if (status == ResearchStatus.COMPLETED) Icons.AutoMirrored.Outlined.Article else Icons.Outlined.TravelExplore, null, tint = MaterialTheme.colorScheme.primary)
                    },
                    modifier = Modifier.clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row)).clickable { open(r.id) }.animateItem(),
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                )
            }
        }
    }
    if (composing) NewResearchSheet(settings, dismiss = { composing = false }) { q, depth, autoStart, instructions ->
        composing = false
        vm.setDefaultDepth(depth)
        vm.create(q, depth, autoStart, instructions, open)
    }
}

@Composable
private fun NewResearchSheet(settings: Map<String, String>, dismiss: () -> Unit, create: (String, ResearchDepth, Boolean, String) -> Unit) {
    var question by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf("") }
    var depth by remember { mutableStateOf(runCatching { ResearchDepth.valueOf(settings["researchDepth"] ?: "STANDARD") }.getOrDefault(ResearchDepth.STANDARD)) }
    var autoStart by remember { mutableStateOf(settings["researchAutoStart"] == "true") }
    var advanced by remember { mutableStateOf(false) }
    val dismissKeyboard = dev.flak.ai.ui.components.rememberDismissKeyboard()
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        // Simple by default (question → depth → start); everything else sits under "Розширені".
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Що дослідити?", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(question, { question = it }, Modifier.fillMaxWidth(), placeholder = { Text("Питання для дослідження") }, minLines = 3)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val simple = listOf(ResearchDepth.STANDARD to "Стандартне", ResearchDepth.DEEP to "Глибоке")
                simple.forEachIndexed { i, (d, l) ->
                    SegmentedButton(depth == d, { depth = d }, SegmentedButtonDefaults.itemShape(i, simple.size)) { Text(l) }
                }
            }
            Text("Джерела: вебпошук. У чаті проєкту — також файли проєкту.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ advanced = !advanced }) {
                Icon(if (advanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                Spacer(Modifier.width(6.dp))
                Text("Розширені налаштування")
            }
            if (advanced) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    depthLabels.forEach { (d, l) -> FilterChip(depth == d, { depth = d }, { Text(l) }) }
                }
                OutlinedTextField(instructions, { instructions = it }, Modifier.fillMaxWidth(), label = { Text("Вказівки (необов’язково)") }, placeholder = { Text("Напр.: лише першоджерела; шукай і німецькою") }, minLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { autoStart = !autoStart }) {
                    Text("Почати одразу після плану", Modifier.weight(1f))
                    Switch(autoStart, { autoStart = it })
                }
                Text("Моделі, пошуковий backend, бюджет і паралельність — у Налаштування → Дослідження.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button({
                dismissKeyboard()
                create(question, depth, autoStart, instructions)
            }, Modifier.fillMaxWidth(), enabled = question.isNotBlank()) { Text(if (autoStart) "Почати дослідження" else "Скласти план") }
        }
    }
}

// ---------------------------------------------------------------- full report

private enum class Pane(val label: String) { REPORT("Звіт"), SOURCES("Джерела"), PROCESS("Процес") }

@Composable
fun ResearchDetailRoute(id: String, onBack: () -> Unit, open: (String) -> Unit = {}, vm: ResearchViewModel = hiltViewModel()) {
    val research by remember(id) { vm.research(id) }.collectAsStateWithLifecycle(null)
    val r = research ?: return
    val sources by remember(id) { vm.sources(id) }.collectAsStateWithLifecycle(emptyList())
    val layout = LocalWindowLayout.current
    val pager = rememberPagerState(pageCount = { Pane.entries.size })
    val tabScope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var addingSource by remember { mutableStateOf(false) }
    var followUp by remember { mutableStateOf(false) }
    var citation by remember { mutableStateOf<ResearchSource?>(null) }
    val status = ResearchStatus.of(r.state)
    val legacy = sources.isEmpty() && r.sources != "[]"
    Scaffold(
        topBar = {
            Column {
                ScreenTopBar(r.question, onBack, subtitle = statusLabel(r.state), actions = {
                    if (status == ResearchStatus.COMPLETED) IconButton({ vm.share(r, false) }) { Icon(Icons.Outlined.Share, "Поділитися звітом") }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "Ще") }
                        dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Копіювати контент") }, { menu = false; vm.copy(r) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) })
                            DropdownMenuItem({ Text("Експорт Markdown") }, { menu = false; vm.share(r, false) }, leadingIcon = { Icon(Icons.Outlined.Description, null) })
                            DropdownMenuItem({ Text("Експорт JSON-архіву") }, { menu = false; vm.share(r, true) }, leadingIcon = { Icon(Icons.Outlined.DataObject, null) })
                            if (r.projectId != null) DropdownMenuItem({ Text("Додати до знань проєкту") }, { menu = false; vm.addToProject(r.id) }, leadingIcon = { Icon(Icons.Outlined.LibraryAdd, null) })
                            DropdownMenuItem({ Text("Додати джерело") }, { menu = false; addingSource = true }, leadingIcon = { Icon(Icons.Outlined.AddLink, null) })
                            if (status == ResearchStatus.COMPLETED) DropdownMenuItem({ Text("Поглибити (нове дослідження)") }, { menu = false; followUp = true }, leadingIcon = { Icon(Icons.Outlined.ZoomIn, null) })
                            HorizontalDivider()
                            DropdownMenuItem({ Text("Видалити", color = MaterialTheme.colorScheme.error) }, { menu = false; deleting = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                        }
                    }
                })
                if (!layout.twoPane && (status == ResearchStatus.COMPLETED || r.report.isNotBlank() || sources.isNotEmpty()))
                    PrimaryTabRow(pager.currentPage) { Pane.entries.forEachIndexed { index, p -> Tab(pager.currentPage == index, { tabScope.launch { pager.animateScrollToPage(index) } }, text = { Text(p.label) }) } }
            }
        }
    ) { padding ->
        val showResult = status == ResearchStatus.COMPLETED || r.report.isNotBlank()
        if (!showResult) {
            // Plan / progress view before the report exists.
            LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Report, top = 12.dp)) {
                item { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { ResearchBody(r, vm, open, compact = false) } }
                if (sources.isNotEmpty()) {
                    item { SectionLabel("Знайдені джерела", Modifier.padding(0.dp)) }
                    items(sources.take(100), key = { it.id }) { s -> SourceRow(s, vm, onCite = { citation = s }) }
                }
            }
        } else if (layout.twoPane) {
            // Report + sources side by side; the list pane never overlaps the fold.
            Row(Modifier.padding(padding).fillMaxSize()) {
                Box(Modifier.weight(1f)) { ReportPane(r, sources, vm, legacy) { citation = it } }
                VerticalDivider()
                Box(Modifier.width(ContentWidth.ListPane)) { SourcesPane(r, sources, vm, legacy) { citation = it } }
            }
        } else
            HorizontalPager(pager, Modifier.padding(padding).fillMaxSize()) { page ->
                when (Pane.entries[page]) {
                    Pane.REPORT -> ReportPane(r, sources, vm, legacy) { citation = it }
                    Pane.SOURCES -> SourcesPane(r, sources, vm, legacy) { citation = it }
                    Pane.PROCESS -> ProcessPane(r, vm)
                }
            }
    }
    citation?.let { s -> SourceDetailSheet(s, vm) { citation = null } }
    if (deleting) ConfirmDialog("Видалити дослідження?", "Звіт, джерела й докази буде видалено з пристрою.", dismiss = { deleting = false }) { vm.delete(r.id, onBack) }
    if (addingSource) EditTextDialog("Додати джерело (URL)", "", dismiss = { addingSource = false }) { vm.addSource(r.id, it); addingSource = false }
    if (followUp) EditTextDialog("Що дослідити глибше?", "", singleLine = false, dismiss = { followUp = false }) { q -> if (q.isNotBlank()) vm.followUp(r.id, q, open); followUp = false }
}

@Composable
private fun ReportPane(r: Research, sources: List<ResearchSource>, vm: ResearchViewModel, legacy: Boolean, cite: (ResearchSource) -> Unit) {
    val numbered = remember(sources) { sources.filter { it.number > 0 }.sortedBy { it.number } }
    val citations = remember(numbered, r.sources, legacy) {
        if (legacy) runCatching { JSONArray(r.sources).let { a -> (0 until a.length()).map { Citation.from(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
        else (1..(numbered.lastOrNull()?.number ?: 0)).map { n -> numbered.find { it.number == n }?.let { Citation(it.canonicalUrl, it.title.ifBlank { it.domain }, "", date(it.publishedAt).orEmpty(), it.retrievedAt) } ?: Citation("", "") }
    }
    val checks by remember(r.id) { vm.citationChecks(r.id) }.collectAsStateWithLifecycle(emptyList())
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Report, top = 12.dp, minSide = 20.dp)) {
        if (r.summary.isNotBlank())
            item {
                Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.panel), color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f), modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Коротко", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        Markdown(r.summary, citations = citations, onCitation = { n -> numbered.find { it.number == n }?.let(cite) })
                    }
                }
            }
        item { Markdown(r.report.ifBlank { "_Звіт ще не готовий._" }, citations = citations, onCitation = { n -> numbered.find { it.number == n }?.let(cite) }) }
        val removed = checks.count { !it.valid }
        if (removed > 0 || r.stopReason.isNotBlank())
            item {
                Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (r.stopReason.isNotBlank()) Text("Дослідження завершено: ${r.stopReason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (removed > 0) Text("Перевірка цитат прибрала $removed посилань, які не підтверджувались прочитаними джерелами.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
    }
}

@Composable
private fun SourcesPane(r: Research, sources: List<ResearchSource>, vm: ResearchViewModel, legacy: Boolean, cite: (ResearchSource) -> Unit) {
    val uri = LocalUriHandler.current
    if (legacy) {
        val list = remember(r.sources) { runCatching { JSONArray(r.sources).let { a -> (0 until a.length()).map { Citation.from(a.getJSONObject(it)) } } }.getOrDefault(emptyList()) }
        LazyColumn(contentPadding = PaddingValues(16.dp)) {
            itemsIndexed(list) { i, c -> ListItem(headlineContent = { Text("[${i + 1}] ${c.title.ifBlank { c.url }}") }, supportingContent = { Text(c.url, maxLines = 1) }, modifier = Modifier.clickable { runCatching { uri.openUri(c.url) } }) }
        }
        return
    }
    val cited = sources.filter { it.number > 0 }.sortedBy { it.number }
    val read = sources.filter { it.number == 0 && it.status == SourceStatus.READ.name }
    val other = sources.filter { it.status != SourceStatus.READ.name }
    LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (cited.isNotEmpty()) item { SectionLabel("Використані в звіті · ${cited.size}", Modifier.padding(start = 4.dp, top = 8.dp)) }
        items(cited, key = { it.id }) { s -> SourceRow(s, vm) { cite(s) } }
        if (read.isNotEmpty()) item { SectionLabel("Прочитані, без цитат · ${read.size}", Modifier.padding(start = 4.dp, top = 8.dp)) }
        items(read, key = { it.id }) { s -> SourceRow(s, vm) { cite(s) } }
        if (other.isNotEmpty()) item { SectionLabel("Не прочитані / дублікати · ${other.size}", Modifier.padding(start = 4.dp, top = 8.dp)) }
        items(other, key = { it.id }) { s -> SourceRow(s, vm) { cite(s) } }
    }
}

@Composable
private fun SourceRow(s: ResearchSource, vm: ResearchViewModel, onCite: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val uri = LocalUriHandler.current
    ListItem(
        headlineContent = { Text((if (s.number > 0) "[${s.number}] " else "") + s.title.ifBlank { s.canonicalUrl }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(s.domain, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Badge(typeLabels[s.sourceType] ?: s.sourceType)
                    date(s.publishedAt)?.let { Badge(it) }
                    when (s.status) {
                        SourceStatus.READ.name -> Unit
                        SourceStatus.DUPLICATE.name -> Badge("дублікат", MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
                        SourceStatus.BLOCKED.name -> Badge("недоступне", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                        SourceStatus.FAILED.name -> Badge("не прочитано", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                        SourceStatus.EXCLUDED.name -> Badge("виключено", MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Badge("у черзі")
                    }
                    if (s.origin == "USER_PROVIDED") Badge("додано вами")
                    if (s.origin == "CITATION_FOLLOW") Badge("знайдено за посиланням")
                }
            }
        },
        trailingContent = {
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, "Дії з джерелом") }
                dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                    if (s.origin != "PROJECT_FILE") DropdownMenuItem({ Text("Відкрити сторінку") }, { menu = false; runCatching { uri.openUri(s.url) } })
                    DropdownMenuItem({ Text("Виключити джерело") }, { menu = false; vm.excludeSource(s.id) })
                    if (s.domain.isNotBlank() && s.origin != "PROJECT_FILE") DropdownMenuItem({ Text("Виключити домен ${s.domain}") }, { menu = false; vm.excludeDomain(s.researchId, s.domain) })
                }
            }
        },
        modifier = Modifier.clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.compact)).clickable(onClick = onCite),
    )
}

/** Tap on [n]: title, publisher, date, URL and the exact passages used as evidence (with page). */
@Composable
private fun SourceDetailSheet(s: ResearchSource, vm: ResearchViewModel, dismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    val evidence by produceState<List<ResearchEvidence>>(emptyList(), s.id) { value = vm.evidenceFor(s.id) }
    dev.flak.ai.ui.components.FlakBottomSheet(dismiss) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text((if (s.number > 0) "[${s.number}] " else "") + s.title.ifBlank { s.domain }, style = MaterialTheme.typography.titleLarge)
                Text(listOfNotNull(s.domain, typeLabels[s.sourceType], date(s.publishedAt)?.let { "опубліковано $it" }, if (s.retrievedAt > 0) "отримано ${date(s.retrievedAt)}" else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (s.status != SourceStatus.READ.name) Text("Джерело не було прочитане повністю: ${s.error.ifBlank { s.status }}. Його не можна цитувати як доказ.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
            }
            if (evidence.isEmpty() && s.snippet.isNotBlank()) item { Text("Фрагмент із пошуку (лише для виявлення): ${s.snippet}", style = MaterialTheme.typography.bodySmall) }
            items(evidence, key = { it.id }) { e ->
                Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(12.dp)) {
                        Text(when (e.stance) { "CONTRADICTS" -> "Суперечить твердженню"; "CONTEXT" -> "Контекст"; else -> "Підтверджує" } + (e.page?.let { " · стор. $it" } ?: ""), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        SelectionContainer { Text("“${e.passage}”", style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            if (s.origin != "PROJECT_FILE") item { FilledTonalButton({ runCatching { uri.openUri(s.url) } }) { Text("Відкрити джерело") } }
        }
    }
}

/** Research inspector: plan, queries per wave, claims with status, contradictions, usage. */
@Composable
private fun ProcessPane(r: Research, vm: ResearchViewModel) {
    val queries by remember(r.id) { vm.queries(r.id) }.collectAsStateWithLifecycle(emptyList())
    val claims by remember(r.id) { vm.claims(r.id) }.collectAsStateWithLifecycle(emptyList())
    val contradictions by remember(r.id) { vm.contradictions(r.id) }.collectAsStateWithLifecycle(emptyList())
    val plan = remember(r.plan) { ResearchPlan.parse(r.plan, r.question) }
    LazyColumn(contentPadding = adaptivePadding(ContentWidth.Report, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        plan?.let { p ->
            item { SectionLabel("План · ${p.classification}", Modifier.padding(0.dp)) }
            items(p.subQuestions) { q -> Text("${q.id}. ${q.text}", style = MaterialTheme.typography.bodyMedium) }
        }
        item { SectionLabel("Твердження · ${claims.size}", Modifier.padding(top = 12.dp)) }
        items(claims, key = { it.id }) { c ->
            Row(verticalAlignment = Alignment.Top) {
                Badge(claimLabels[c.status] ?: c.status, if (c.status == "SUPPORTED") MaterialTheme.colorScheme.primaryContainer else if (c.status in setOf("DISPUTED", "CONTRADICTED")) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
                Spacer(Modifier.width(8.dp))
                Text(c.statement, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (contradictions.isNotEmpty()) {
            item { SectionLabel("Суперечності · ${contradictions.size}", Modifier.padding(top = 12.dp)) }
            items(contradictions, key = { it.id }) { c -> Text("${c.nature} · ${when (c.resolution) { "RESOLVED" -> "вирішено"; "UNRESOLVED" -> "не вирішено"; "FOLLOW_UP" -> "перевіряється"; else -> "відкрито" }}", style = MaterialTheme.typography.bodySmall) }
        }
        item { SectionLabel("Пошукові запити · ${queries.size}", Modifier.padding(top = 12.dp)) }
        items(queries, key = { it.id }) { q ->
            Text("Хвиля ${q.wave} · ${q.purpose} · ${q.query} → ${q.resultCount}" + if (q.error.isNotBlank()) " (помилка: ${q.error.take(80)})" else "", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        item {
            SectionLabel("Використання", Modifier.padding(top = 12.dp))
            val usage = runCatching { JSONObject(r.usage.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            usage.keys().forEach { role ->
                val u = usage.getJSONObject(role)
                Text("$role · ${u.optString("model")} · ${u.optInt("calls")} викликів · ${u.optInt("tokens")} токенів" + (u.optDouble("cost").takeIf { !it.isNaN() }?.let { " · $%.4f".format(it) } ?: "") + (u.optString("fallbackFrom").takeIf { it.isNotBlank() }?.let { " · резерв замість $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
            }
            if (r.stopReason.isNotBlank()) Text("Причина завершення: ${r.stopReason}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
