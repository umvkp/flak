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
                notices.post(e.message ?: dev.flak.ai.data.AppLanguageSettings.text(context, R.string.research_error))
            }
        }

    fun create(question: String, depth: ResearchDepth, autoStart: Boolean, instructions: String, open: (String) -> Unit) =
        act {
            val (provider, model) = models.selected(ModelSlot.RESEARCH) ?: models.selected(ModelSlot.TEXT) ?: error(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_choose_model))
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

    fun addInstruction(id: String, text: String) = act { service.addInstruction(id, text); notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_instruction_added)) }

    fun addSource(id: String, url: String) = act { if (service.addSource(id, url)) notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_source_added)) else notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_source_invalid)) }

    fun excludeSource(sourceId: String) = act { service.excludeSource(sourceId) }

    fun excludeDomain(id: String, domain: String) = act { service.excludeDomain(id, domain); notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_domain_excluded, domain)) }

    fun followUp(id: String, question: String, open: (String) -> Unit) = act { service.followUp(id, question)?.let { open(it.id) } }

    fun delete(id: String, done: () -> Unit) = act { service.delete(id); done() }

    fun addToProject(id: String) = act { notices.post(if (service.addToProject(id)) dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_added_to_project) else dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_not_in_project)) }

    fun share(r: Research, json: Boolean) =
        act {
            val text = if (json) service.json(r.id) else service.markdown(r, rdao.sources(r.id))
            shareText(context, text, if (json) "research.json" else "research.md")
        }

    /** "Копіювати контент": the same faithful markdown export share() sends, on the clipboard instead. */
    fun copy(r: Research) =
        act {
            copyToClipboard(context, service.markdown(r, rdao.sources(r.id)), dev.flak.ai.data.AppLanguageSettings.text(context, R.string.project_research))
            notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.rs_copied))
        }

    suspend fun evidenceFor(sourceId: String) = rdao.sourceEvidence(sourceId)

    fun setDefaultDepth(depth: ResearchDepth) = act { prefs.set("researchDepth", depth.name) }
}

// ---------------------------------------------------------------- labels

@Composable
fun statusLabel(state: String) =
    stringResource(when (ResearchStatus.of(state)) {
        ResearchStatus.DRAFT -> R.string.rs_status_queued
        ResearchStatus.PLANNING -> R.string.rs_status_planning
        ResearchStatus.PLAN_READY -> R.string.rs_status_plan_ready
        ResearchStatus.SEARCHING -> R.string.rs_status_searching
        ResearchStatus.READING -> R.string.rs_status_reading
        ResearchStatus.ANALYZING -> R.string.rs_status_analyzing
        ResearchStatus.VERIFYING -> R.string.rs_status_verifying
        ResearchStatus.SYNTHESIZING -> R.string.rs_status_synthesizing
        ResearchStatus.VALIDATING -> R.string.rs_status_validating
        ResearchStatus.COMPLETED -> R.string.research_done
        ResearchStatus.PAUSED -> R.string.research_paused
        ResearchStatus.CANCELLED -> R.string.research_cancelled
        ResearchStatus.FAILED -> R.string.research_error
    })

/** Depths offered in order; their names in the app's language. */
private val depths = listOf(ResearchDepth.QUICK, ResearchDepth.STANDARD, ResearchDepth.DEEP, ResearchDepth.EXHAUSTIVE)

@Composable
private fun depthLabel(d: ResearchDepth): String = when (d) {
    ResearchDepth.QUICK -> stringResource(R.string.rs_depth_quick)
    ResearchDepth.STANDARD -> stringResource(R.string.rs_depth_standard)
    ResearchDepth.DEEP -> stringResource(R.string.rs_depth_deep)
    ResearchDepth.EXHAUSTIVE -> stringResource(R.string.rs_depth_exhaustive)
    else -> d.name
}

@Composable
private fun typeLabel(type: String): String? = when (type) {
    "PRIMARY" -> stringResource(R.string.rs_type_primary)
    "OFFICIAL_DOCUMENT" -> stringResource(R.string.rs_type_official)
    "GOVERNMENT" -> stringResource(R.string.rs_type_government)
    "ACADEMIC" -> stringResource(R.string.rs_type_academic)
    "PREPRINT" -> stringResource(R.string.rs_type_preprint)
    "DOCUMENTATION" -> stringResource(R.string.rs_type_documentation)
    "REPOSITORY" -> stringResource(R.string.rs_type_repository)
    "NEWS" -> stringResource(R.string.rs_type_news)
    "COMPANY" -> stringResource(R.string.rs_type_company)
    "BLOG" -> stringResource(R.string.rs_type_blog)
    "FORUM" -> stringResource(R.string.rs_type_forum)
    "SOCIAL" -> stringResource(R.string.rs_type_social)
    "DATABASE" -> stringResource(R.string.rs_type_database)
    "PROJECT_FILE" -> stringResource(R.string.rs_type_project_file)
    "OTHER" -> stringResource(R.string.rs_web)
    else -> null
}

@Composable
private fun claimLabel(status: String): String? = when (status) {
    "SUPPORTED" -> stringResource(R.string.rs_claim_supported)
    "PARTIALLY_SUPPORTED" -> stringResource(R.string.rs_claim_partial)
    "DISPUTED" -> stringResource(R.string.rs_claim_disputed)
    "CONTRADICTED" -> stringResource(R.string.rs_claim_contradicted)
    "INSUFFICIENT_EVIDENCE" -> stringResource(R.string.rs_claim_insufficient)
    "UNVERIFIED" -> stringResource(R.string.availability_unknown)
    else -> null
}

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
                Badge(depthLabel(config.depth))
                if (config.useWeb) Badge(stringResource(R.string.rs_web))
                if (config.useProjectFiles) Badge(stringResource(R.string.rs_project_files))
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
                        Text(stringResource(R.string.rs_sources_read, counts.find { it.status == "READ" }?.count ?: 0), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                }
            }
            if (compact) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton({ instruction = true }) { Text(stringResource(R.string.rs_research_deeper)) }
                TextButton({ vm.share(r, false) }) { Text(stringResource(R.string.research_share)) }
            }
        }
        else -> {
            Text(r.progress.ifBlank { statusLabel(r.state) }, style = MaterialTheme.typography.bodyMedium, color = if (status == ResearchStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button({ vm.resume(r.id) }) { Text(if (status == ResearchStatus.FAILED) stringResource(R.string.research_retry) else stringResource(R.string.research_continue)) }
                if (r.report.isNotBlank()) TextButton({ openReport(r.id) }) { Text(stringResource(R.string.rs_open_report)) }
            }
        }
    }
    if (editing) PlanEditorSheet(r, dismiss = { editing = false }) { plan, depth -> vm.start(r.id, plan, depth); editing = false }
    if (instruction)
        EditTextDialog(if (status == ResearchStatus.COMPLETED) stringResource(R.string.rs_what_deeper) else stringResource(R.string.rs_extra_instruction), "", singleLine = false, dismiss = { instruction = false }) {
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
            stringResource(R.string.rs_step_plan) to "✓",
            stringResource(R.string.rs_step_search, wave) to stringResource(R.string.rs_step_found, found),
            stringResource(R.string.rs_step_reading) to stringResource(R.string.rs_step_read, read),
            stringResource(R.string.rs_step_analysis) to stringResource(R.string.rs_step_claims, claims.size),
            stringResource(R.string.rs_step_contradictions) to "${contradictions.size}",
            stringResource(R.string.rs_step_report) to "",
            stringResource(R.string.rs_step_citations) to "",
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
            item { Text(stringResource(R.string.rs_plan_title), style = MaterialTheme.typography.titleLarge) }
            item { OutlinedTextField(scope, { scope = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rs_scope)) }, minLines = 2) }
            itemsIndexed(questions) { i, q ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(q, { questions[i] = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.rs_sub_question, i + 1)) })
                    IconButton({ questions.removeAt(i) }, enabled = questions.size > 1) { Icon(Icons.Outlined.Delete, stringResource(R.string.rs_remove_sub_question)) }
                }
            }
            item { TextButton({ questions.add("") }) { Icon(Icons.Outlined.Add, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.rs_add_sub_question)) } }
            item {
                Text(stringResource(R.string.rs_depth), style = MaterialTheme.typography.labelLarge)
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    depths.forEach { d -> FilterChip(depth == d, { depth = d }, { Text(depthLabel(d)) }) }
                }
            }
            item {
                Button(
                    {
                        start(initial.copy(scope = scope, subQuestions = questions.filter { it.isNotBlank() }.mapIndexed { i, t -> ResearchPlan.SubQuestion("q${i + 1}", t.trim(), initial.subQuestions.getOrNull(i)?.takeIf { it.text == t }?.evidence.orEmpty()) }), depth)
                    },
                    Modifier.fillMaxWidth(),
                    enabled = questions.any { it.isNotBlank() },
                ) { Text(stringResource(R.string.research_start)) }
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
                stringResource(R.string.research_deep_research),
                onBack,
                subtitle = identity?.let { stringResource(R.string.images_model_named, it.title) },
                onSubtitleClick = { modelDetails = true },
                subtitleClickLabel = stringResource(R.string.chat_model_details),
                actions = { IconButton(pickModel) { Icon(Icons.Outlined.Tune, stringResource(R.string.projects_research_model)) } },
            )
        },
        floatingActionButton = { ExtendedFloatingActionButton(onClick = { composing = true }, icon = { Icon(Icons.Outlined.TravelExplore, null) }, text = { Text(stringResource(R.string.rs_new)) }) },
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
                item { EmptyState(stringResource(R.string.projects_no_research), stringResource(R.string.rs_empty_body)) }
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
            Text(stringResource(R.string.rs_what), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(question, { question = it }, Modifier.fillMaxWidth(), placeholder = { Text(stringResource(R.string.rs_question_placeholder)) }, minLines = 3)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                val simple = listOf(ResearchDepth.STANDARD to stringResource(R.string.rs_depth_standard), ResearchDepth.DEEP to stringResource(R.string.rs_depth_deep))
                simple.forEachIndexed { i, (d, l) ->
                    SegmentedButton(depth == d, { depth = d }, SegmentedButtonDefaults.itemShape(i, simple.size)) { Text(l) }
                }
            }
            Text(stringResource(R.string.rs_sources_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ advanced = !advanced }) {
                Icon(if (advanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.rs_advanced))
            }
            if (advanced) {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    depths.forEach { d -> FilterChip(depth == d, { depth = d }, { Text(depthLabel(d)) }) }
                }
                OutlinedTextField(instructions, { instructions = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.rs_instructions)) }, placeholder = { Text(stringResource(R.string.rs_instructions_placeholder)) }, minLines = 2)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { autoStart = !autoStart }) {
                    Text(stringResource(R.string.rs_auto_start), Modifier.weight(1f))
                    Switch(autoStart, { autoStart = it })
                }
                Text(stringResource(R.string.rs_settings_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Button({
                dismissKeyboard()
                create(question, depth, autoStart, instructions)
            }, Modifier.fillMaxWidth(), enabled = question.isNotBlank()) { Text(if (autoStart) stringResource(R.string.research_start) else stringResource(R.string.rs_make_plan)) }
        }
    }
}

// ---------------------------------------------------------------- full report

private enum class Pane(@androidx.annotation.StringRes val label: Int) { REPORT(R.string.rs_step_report), SOURCES(R.string.research_sources), PROCESS(R.string.rs_process) }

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
                    if (status == ResearchStatus.COMPLETED) IconButton({ vm.share(r, false) }) { Icon(Icons.Outlined.Share, stringResource(R.string.rs_share_report)) }
                    Box {
                        IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.rs_more)) }
                        dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text(stringResource(R.string.rs_copy_content)) }, { menu = false; vm.copy(r) }, leadingIcon = { Icon(Icons.Outlined.ContentCopy, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.rs_export_markdown)) }, { menu = false; vm.share(r, false) }, leadingIcon = { Icon(Icons.Outlined.Description, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.rs_export_json)) }, { menu = false; vm.share(r, true) }, leadingIcon = { Icon(Icons.Outlined.DataObject, null) })
                            if (r.projectId != null) DropdownMenuItem({ Text(stringResource(R.string.rs_add_to_project)) }, { menu = false; vm.addToProject(r.id) }, leadingIcon = { Icon(Icons.Outlined.LibraryAdd, null) })
                            DropdownMenuItem({ Text(stringResource(R.string.rs_add_source)) }, { menu = false; addingSource = true }, leadingIcon = { Icon(Icons.Outlined.AddLink, null) })
                            if (status == ResearchStatus.COMPLETED) DropdownMenuItem({ Text(stringResource(R.string.rs_follow_up)) }, { menu = false; followUp = true }, leadingIcon = { Icon(Icons.Outlined.ZoomIn, null) })
                            HorizontalDivider()
                            DropdownMenuItem({ Text(stringResource(R.string.research_delete), color = MaterialTheme.colorScheme.error) }, { menu = false; deleting = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) })
                        }
                    }
                })
                if (!layout.twoPane && (status == ResearchStatus.COMPLETED || r.report.isNotBlank() || sources.isNotEmpty()))
                    PrimaryTabRow(pager.currentPage) { Pane.entries.forEachIndexed { index, p -> Tab(pager.currentPage == index, { tabScope.launch { pager.animateScrollToPage(index) } }, text = { Text(stringResource(p.label)) }) } }
            }
        }
    ) { padding ->
        val showResult = status == ResearchStatus.COMPLETED || r.report.isNotBlank()
        if (!showResult) {
            // Plan / progress view before the report exists.
            LazyColumn(Modifier.padding(padding), contentPadding = adaptivePadding(ContentWidth.Report, top = 12.dp)) {
                item { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { ResearchBody(r, vm, open, compact = false) } }
                if (sources.isNotEmpty()) {
                    item { SectionLabel(stringResource(R.string.rs_found_sources), Modifier.padding(0.dp)) }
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
    if (deleting) ConfirmDialog(stringResource(R.string.rs_delete_title), stringResource(R.string.rs_delete_body), dismiss = { deleting = false }) { vm.delete(r.id, onBack) }
    if (addingSource) EditTextDialog(stringResource(R.string.rs_add_source_url), "", dismiss = { addingSource = false }) { vm.addSource(r.id, it); addingSource = false }
    if (followUp) EditTextDialog(stringResource(R.string.rs_what_deeper), "", singleLine = false, dismiss = { followUp = false }) { q -> if (q.isNotBlank()) vm.followUp(r.id, q, open); followUp = false }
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
                        Text(stringResource(R.string.rs_summary), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(6.dp))
                        Markdown(r.summary, citations = citations, onCitation = { n -> numbered.find { it.number == n }?.let(cite) })
                    }
                }
            }
        item { Markdown(r.report.ifBlank { "_" + stringResource(R.string.rs_report_not_ready) + "_" }, citations = citations, onCitation = { n -> numbered.find { it.number == n }?.let(cite) }) }
        val removed = checks.count { !it.valid }
        if (removed > 0 || r.stopReason.isNotBlank())
            item {
                Column(Modifier.padding(top = 20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (r.stopReason.isNotBlank()) Text(stringResource(R.string.rs_finished, r.stopReason), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (removed > 0) Text(stringResource(R.string.rs_citations_removed, removed), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        if (cited.isNotEmpty()) item { SectionLabel(stringResource(R.string.rs_cited, cited.size), Modifier.padding(start = 4.dp, top = 8.dp)) }
        items(cited, key = { it.id }) { s -> SourceRow(s, vm) { cite(s) } }
        if (read.isNotEmpty()) item { SectionLabel(stringResource(R.string.rs_read_uncited, read.size), Modifier.padding(start = 4.dp, top = 8.dp)) }
        items(read, key = { it.id }) { s -> SourceRow(s, vm) { cite(s) } }
        if (other.isNotEmpty()) item { SectionLabel(stringResource(R.string.rs_unread, other.size), Modifier.padding(start = 4.dp, top = 8.dp)) }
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
                    Badge(typeLabel(s.sourceType) ?: s.sourceType)
                    date(s.publishedAt)?.let { Badge(it) }
                    when (s.status) {
                        SourceStatus.READ.name -> Unit
                        SourceStatus.DUPLICATE.name -> Badge(stringResource(R.string.rs_badge_duplicate), MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
                        SourceStatus.BLOCKED.name -> Badge(stringResource(R.string.rs_badge_blocked), MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                        SourceStatus.FAILED.name -> Badge(stringResource(R.string.rs_badge_failed), MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                        SourceStatus.EXCLUDED.name -> Badge(stringResource(R.string.rs_badge_excluded), MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
                        else -> Badge(stringResource(R.string.rs_badge_queued))
                    }
                    if (s.origin == "USER_PROVIDED") Badge(stringResource(R.string.rs_badge_yours))
                    if (s.origin == "CITATION_FOLLOW") Badge(stringResource(R.string.rs_badge_followed))
                }
            }
        },
        trailingContent = {
            Box {
                IconButton({ menu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.rs_source_actions)) }
                dev.flak.ai.ui.components.FlakDropdownMenu(menu, { menu = false }) {
                    if (s.origin != "PROJECT_FILE") DropdownMenuItem({ Text(stringResource(R.string.rs_open_page)) }, { menu = false; runCatching { uri.openUri(s.url) } })
                    DropdownMenuItem({ Text(stringResource(R.string.rs_exclude_source)) }, { menu = false; vm.excludeSource(s.id) })
                    if (s.domain.isNotBlank() && s.origin != "PROJECT_FILE") DropdownMenuItem({ Text(stringResource(R.string.rs_exclude_domain, s.domain)) }, { menu = false; vm.excludeDomain(s.researchId, s.domain) })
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
                Text(listOfNotNull(s.domain, typeLabel(s.sourceType), date(s.publishedAt)?.let { stringResource(R.string.rs_published, it) }, if (s.retrievedAt > 0) stringResource(R.string.rs_retrieved, date(s.retrievedAt).orEmpty()) else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (s.status != SourceStatus.READ.name) Text(stringResource(R.string.rs_source_unread, s.error.ifBlank { s.status }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp))
            }
            if (evidence.isEmpty() && s.snippet.isNotBlank()) item { Text(stringResource(R.string.rs_snippet, s.snippet), style = MaterialTheme.typography.bodySmall) }
            items(evidence, key = { it.id }) { e ->
                Surface(shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.thumbnail), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(12.dp)) {
                        Text(when (e.stance) { "CONTRADICTS" -> stringResource(R.string.rs_evidence_contradicts); "CONTEXT" -> stringResource(R.string.model_detail_context); else -> stringResource(R.string.rs_evidence_supports) } + (e.page?.let { " · " + stringResource(R.string.rs_page, it) } ?: ""), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        SelectionContainer { Text("“${e.passage}”", style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            }
            if (s.origin != "PROJECT_FILE") item { FilledTonalButton({ runCatching { uri.openUri(s.url) } }) { Text(stringResource(R.string.rs_open_source)) } }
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
            item { SectionLabel(stringResource(R.string.rs_plan_named, p.classification), Modifier.padding(0.dp)) }
            items(p.subQuestions) { q -> Text("${q.id}. ${q.text}", style = MaterialTheme.typography.bodyMedium) }
        }
        item { SectionLabel(stringResource(R.string.rs_claims, claims.size), Modifier.padding(top = 12.dp)) }
        items(claims, key = { it.id }) { c ->
            Row(verticalAlignment = Alignment.Top) {
                Badge(claimLabel(c.status) ?: c.status, if (c.status == "SUPPORTED") MaterialTheme.colorScheme.primaryContainer else if (c.status in setOf("DISPUTED", "CONTRADICTED")) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
                Spacer(Modifier.width(8.dp))
                Text(c.statement, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (contradictions.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.rs_contradictions, contradictions.size), Modifier.padding(top = 12.dp)) }
            items(contradictions, key = { it.id }) { c -> Text("${c.nature} · " + when (c.resolution) { "RESOLVED" -> stringResource(R.string.rs_resolved); "UNRESOLVED" -> stringResource(R.string.rs_unresolved); "FOLLOW_UP" -> stringResource(R.string.availability_checking); else -> stringResource(R.string.rs_open) }, style = MaterialTheme.typography.bodySmall) }
        }
        item { SectionLabel(stringResource(R.string.rs_queries, queries.size), Modifier.padding(top = 12.dp)) }
        items(queries, key = { it.id }) { q ->
            Text(stringResource(R.string.rs_query_line, q.wave, q.purpose, q.query, q.resultCount) + if (q.error.isNotBlank()) " (" + stringResource(R.string.rs_query_error, q.error.take(80)) + ")" else "", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
        item {
            SectionLabel(stringResource(R.string.rs_usage), Modifier.padding(top = 12.dp))
            val usage = runCatching { JSONObject(r.usage.ifBlank { "{}" }) }.getOrDefault(JSONObject())
            usage.keys().forEach { role ->
                val u = usage.getJSONObject(role)
                Text(stringResource(R.string.rs_usage_line, role, u.optString("model"), u.optInt("calls"), u.optInt("tokens")) + (u.optDouble("cost").takeIf { !it.isNaN() }?.let { " · $%.4f".format(it) } ?: "") + (u.optString("fallbackFrom").takeIf { it.isNotBlank() }?.let { " · " + stringResource(R.string.rs_fallback_for, it) } ?: ""), style = MaterialTheme.typography.bodySmall)
            }
            if (r.stopReason.isNotBlank()) Text(stringResource(R.string.rs_stop_reason, r.stopReason), style = MaterialTheme.typography.bodySmall)
        }
    }
}
