@file:OptIn(ExperimentalMaterial3Api::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package dev.flak.ai.ui.agents

import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.AgentRun
import dev.flak.ai.data.AgentRunStep
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.RunDao
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.agent.AgentDelegation
import dev.flak.ai.domain.agent.AgentProgress
import dev.flak.ai.domain.agent.AgentRunStats
import dev.flak.ai.domain.agent.AgentSchedule
import dev.flak.ai.domain.agent.AgentSchedules
import dev.flak.ai.domain.agent.AgentTaskScheduler
import dev.flak.ai.domain.agent.TaskRepeat
import dev.flak.ai.ui.adaptive.ContentWidth
import dev.flak.ai.ui.adaptive.adaptivePadding
import dev.flak.ai.ui.components.*
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** An agent's scheduled tasks and the history of its runs («Завдання й аналітика»). */
@HiltViewModel
class AgentRunsViewModel
@Inject
constructor(
    @ApplicationContext private val context: Context,
    savedState: SavedStateHandle,
    private val dao: LumaDao,
    private val runDao: RunDao,
    private val prefs: Preferences,
    private val engine: ChatEngine,
) : ViewModel() {
    val agentId: String = savedState["id"] ?: ""
    val agent = flow { emit(dao.agent(agentId)) }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val schedules = prefs.values.map { p -> AgentSchedules.parse(p[AgentSchedules.KEY]).filter { it.agentId == agentId } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val delegationChat = prefs.values.map { it[AgentDelegation.CHAT_KEY + agentId] }
    val runs = runDao.agentRuns(agentId, LIMIT).flatMapLatest { list ->
        runDao.stepsFlow(list.map { it.id }).map { steps -> steps.groupBy { it.runId }.let { by -> list.map { it to by[it.id].orEmpty() } } }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    /** conversationId → how the run came about, for the badge. */
    val origins = combine(schedules, delegationChat) { s, d -> s.associate { it.conversationId to RunOrigin.SCHEDULED } + listOfNotNull(d).associateWith { RunOrigin.DELEGATED } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())
    val active = engine.active

    fun addSchedule(instruction: String, at: Long, repeat: TaskRepeat): Boolean {
        val first = AgentSchedule.firstAt(at, repeat) ?: return false
        val schedule = AgentSchedule(agentId = agentId, instruction = instruction.trim(), at = first, repeat = repeat)
        viewModelScope.launch {
            AgentSchedules.save(prefs, schedule)
            AgentTaskScheduler.enqueue(context, schedule)
        }
        return true
    }

    fun removeSchedule(id: String) = viewModelScope.launch {
        AgentSchedules.remove(prefs, id)
        AgentTaskScheduler.cancel(context, id)
    }

    fun stop(conversationId: String) = engine.cancel(conversationId)

    /** The run's answer diagnostics (why it failed or stopped). */
    suspend fun detail(run: AgentRun): String = dao.message(run.messageId)?.diagnostics.orEmpty()

    companion object { const val LIMIT = 50 }
}

enum class RunOrigin { SCHEDULED, DELEGATED }

@Composable
fun AgentRunsRoute(onBack: () -> Unit, openChat: (String) -> Unit, vm: AgentRunsViewModel = hiltViewModel()) {
    val agent by vm.agent.collectAsStateWithLifecycle()
    val schedules by vm.schedules.collectAsStateWithLifecycle()
    val runs by vm.runs.collectAsStateWithLifecycle()
    val origins by vm.origins.collectAsStateWithLifecycle()
    val active by vm.active.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    Scaffold(topBar = { ScreenTopBar(stringResource(R.string.agent_runs_title), onBack, subtitle = agent?.name) }) { padding ->
        LazyColumn(Modifier.padding(padding).testTag("agent-runs"), contentPadding = adaptivePadding(ContentWidth.Editor, top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                SettingsGroup(stringResource(R.string.agent_tasks_section), footer = if (schedules.isEmpty()) stringResource(R.string.agent_tasks_empty) else null) {
                    schedules.forEach { s -> androidx.compose.runtime.key(s.id) { ScheduleRow(s, onOpen = { s.conversationId.takeIf { it.isNotBlank() }?.let(openChat) }) { vm.removeSchedule(s.id) } } }
                    SettingsAction(stringResource(R.string.agent_task_add), FlakIcons.add, modifier = Modifier.testTag("agent-task-add")) { adding = true }
                }
            }
            item { SettingsLabel(stringResource(R.string.agent_runs_section)) }
            if (runs.isEmpty()) item { SettingsGroup { SettingsNote(stringResource(R.string.agent_runs_empty)) } }
            items(runs, key = { "r:" + it.first.id }) { (run, steps) ->
                RunCard(AgentRunStats.of(run, steps), steps, origins[run.conversationId], running = run.status == "RUNNING" && run.conversationId in active,
                    detail = { vm.detail(run) }, stop = { vm.stop(run.conversationId) }, open = { openChat(run.conversationId) })
            }
        }
    }
    if (adding) ScheduleSheet(dismiss = { adding = false }) { text, at, repeat -> vm.addSchedule(text, at, repeat) }
}

private fun dateTime(millis: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(millis))

@Composable
private fun repeatLabel(r: TaskRepeat) = stringResource(when (r) {
    TaskRepeat.NONE -> R.string.agent_task_once
    TaskRepeat.DAILY -> R.string.agent_task_daily
    TaskRepeat.WEEKLY -> R.string.agent_task_weekly
})

@Composable
private fun ScheduleRow(s: AgentSchedule, onOpen: () -> Unit, delete: () -> Unit) {
    val next = s.next()
    SettingsRow(
        s.instruction.take(200),
        listOf(repeatLabel(s.repeat), next?.let { stringResource(R.string.agent_task_next, dateTime(it)) }
            ?: s.lastSkipped.takeIf { it.isNotBlank() }?.let { stringResource(R.string.agent_task_not_done, it) }
            ?: stringResource(R.string.agent_task_done)).joinToString(" · "),
        icon = FlakIcons.history,
        modifier = Modifier.testTag("agent-task-${s.id}"),
        trailing = { IconButton(delete, Modifier.testTag("agent-task-delete-${s.id}")) { Icon(FlakIcons.trash, stringResource(R.string.agent_task_delete)) } },
        onClick = if (s.conversationId.isNotBlank()) onOpen else null,
    )
}

/** A step's state in the run card ("DONE" → «виконано»); unknown states stay as reported. */
@Composable
private fun stepStatus(status: String): String = when (status) {
    "DONE" -> stringResource(R.string.agent_step_done)
    "FAILED" -> stringResource(R.string.agent_step_failed)
    "RUNNING" -> stringResource(R.string.agent_step_running)
    else -> status.lowercase()
}

@Composable
private fun statusLabel(status: String) = stringResource(when (status) {
    "RUNNING" -> R.string.agent_run_running
    "COMPLETED" -> R.string.agent_run_completed
    "FAILED" -> R.string.agent_run_failed
    "CANCELLED" -> R.string.agent_run_cancelled
    "STEP_LIMIT" -> R.string.agent_run_step_limit
    dev.flak.ai.domain.agent.AgentBudget.STATUS -> R.string.agent_run_budget_limit
    "INTERRUPTED" -> R.string.agent_run_interrupted
    else -> R.string.agent_run_unknown
})

private fun statusState(status: String) = when (status) {
    "RUNNING" -> StatusState.Connecting
    "COMPLETED" -> StatusState.Connected
    "FAILED" -> StatusState.Error
    "STEP_LIMIT", dev.flak.ai.domain.agent.AgentBudget.STATUS, "INTERRUPTED" -> StatusState.Warning
    else -> StatusState.Disconnected
}

@Composable
private fun duration(ms: Long): String =
    if (ms < 60_000) stringResource(R.string.agent_run_seconds, "%.1f".format(ms / 1000.0))
    else stringResource(R.string.agent_run_minutes, ms / 60_000, (ms / 1000) % 60)

@Composable
internal fun RunCard(stats: AgentRunStats, steps: List<AgentRunStep>, origin: RunOrigin?, running: Boolean, detail: suspend () -> String, stop: () -> Unit, open: () -> Unit) {
    var expanded by rememberSaveable(stats.run.id) { mutableStateOf(false) }
    val run = stats.run
    Surface(onClick = { expanded = !expanded }, shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.card),
        color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth().testTag("agent-run-${run.id}")) {
        Column(Modifier.padding(start = SettingsKit.TextEdge, end = SettingsKit.TextEdge, top = 14.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StatusPill(statusLabel(run.status), statusState(run.status))
                origin?.let { Badge(stringResource(if (it == RunOrigin.SCHEDULED) R.string.agent_run_scheduled else R.string.agent_run_delegated)) }
                Spacer(Modifier.weight(1f))
                Text(dateTime(run.started), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val facts = buildList {
                add(pluralStringResource(R.plurals.agent_run_steps, stats.modelSteps, stats.modelSteps))
                stats.durationMs?.let { add(duration(it)) }
                stats.tokens?.let { add(pluralStringResource(R.plurals.agent_run_tokens, it.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), it)) }
                stats.cost?.let { add("$" + "%.4f".format(it)) }
                if (stats.failedTools > 0) add(stringResource(R.string.agent_run_failed_tools, stats.failedTools))
            }
            Text(facts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (stats.tools.isNotEmpty())
                BadgeRow {
                    stats.tools.forEach { Badge(if (it == AgentDelegation.TOOL) stringResource(R.string.agent_run_delegation) else toolBadge(it)) }
                }
            if (expanded) {
                stats.plan?.let { plan ->
                    Text(stringResource(R.string.agent_run_plan), style = MaterialTheme.typography.labelMedium)
                    Text(AgentProgress.render(plan), style = MaterialTheme.typography.bodySmall)
                }
                val work = steps.filter { it.type != "MODEL" && it.type != AgentProgress.PLAN_STEP && it.type != dev.flak.ai.domain.agent.AgentVerification.STEP_TYPE }
                if (work.isNotEmpty()) {
                    Text(stringResource(R.string.agent_run_steps_title), style = MaterialTheme.typography.labelMedium)
                    work.forEach { s ->
                        // How long each step took: the slow search or page is seen in the run, not guessed (AGT-15).
                        val took = (s.finished - s.started).takeIf { s.finished > 0 && it >= 0 }?.let { " · " + duration(it) }.orEmpty()
                        Text("• ${toolBadge(s.name)} — ${stepStatus(s.status)}$took" + s.output.takeIf { s.status == "FAILED" && it.isNotBlank() }?.let { ": ${it.take(160)}" }.orEmpty(),
                            style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                // AGT-13: what the check of the answer found, as it said it.
                stats.verification?.let { said ->
                    Text(stringResource(R.string.agent_run_verify), style = MaterialTheme.typography.labelMedium)
                    Text(if (said == "ok") stringResource(R.string.agent_run_verify_ok) else said, style = MaterialTheme.typography.bodySmall, maxLines = 6, overflow = TextOverflow.Ellipsis)
                }
                if (run.status in setOf("FAILED", "STEP_LIMIT", dev.flak.ai.domain.agent.AgentBudget.STATUS, "INTERRUPTED", "CANCELLED")) {
                    val why by produceState("", run.id) { value = detail() }
                    if (why.isNotBlank()) Text(why, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 4, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                if (running) TextButton(stop, Modifier.testTag("agent-run-stop-${run.id}")) { Text(stringResource(R.string.agent_run_stop), color = MaterialTheme.colorScheme.error) }
                TextButton(open) { Text(stringResource(R.string.agent_run_open_chat)) }
            }
        }
    }
}

/** The form for a new scheduled task: instruction, date, time, repeat. */
@Composable
private fun ScheduleSheet(dismiss: () -> Unit, save: (String, Long, TaskRepeat) -> Boolean) {
    var text by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf(TaskRepeat.NONE) }
    val start = remember { Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) } }
    var day by remember { mutableLongStateOf(start.timeInMillis) }
    val time = rememberTimePickerState(start.get(Calendar.HOUR_OF_DAY), 0, is24Hour = true)
    var pickingDate by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    fun at(): Long = Calendar.getInstance().apply {
        timeInMillis = day
        set(Calendar.HOUR_OF_DAY, time.hour); set(Calendar.MINUTE, time.minute); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    FlakBottomSheet(dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.agent_task_add), Modifier.padding(start = SettingsKit.TextEdge), style = MaterialTheme.typography.titleLarge)
            SettingsGroup(footer = stringResource(R.string.agent_task_unattended_hint)) {
                SettingsField { OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("agent-task-text"), label = { Text(stringResource(R.string.agent_task_instruction)) }, minLines = 3) }
            }
            SettingsGroup(stringResource(R.string.agent_task_when)) {
                SettingsRow(stringResource(R.string.agent_task_date), value = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(day)), icon = FlakIcons.history) { pickingDate = true }
                SettingsField { TimeInput(time) }
            }
            SettingsGroup(stringResource(R.string.agent_task_repeat)) {
                Column(Modifier.selectableGroup()) {
                    TaskRepeat.entries.forEach { r -> SettingsRadio(repeatLabel(r), selected = repeat == r, modifier = Modifier.testTag("agent-task-repeat-${r.name}")) { repeat = r } }
                }
            }
            if (invalid) SettingsFooter(stringResource(R.string.agent_task_past), color = MaterialTheme.colorScheme.error)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(dismiss) { Text(stringResource(R.string.common_cancel)) }
                Button({ if (save(text, at(), repeat)) dismiss() else invalid = true }, enabled = text.isNotBlank(), modifier = Modifier.testTag("agent-task-save")) {
                    Text(stringResource(R.string.common_save))
                }
            }
        }
    }
    if (pickingDate) {
        // BGA-08 (audit 9.5.0): the picker reads UTC; given the local midnight, a second OK in Kyiv moved the task a day back.
        val state = rememberDatePickerState(initialSelectedDateMillis = localDayAsUtcMidnight(day))
        DatePickerDialog(onDismissRequest = { pickingDate = false },
            confirmButton = { TextButton({
                // The picker reports UTC midnight of the chosen day; keep it as that local day.
                state.selectedDateMillis?.let { utc ->
                    val u = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = utc }
                    day = Calendar.getInstance().apply { set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH), 0, 0, 0) }.timeInMillis
                }
                pickingDate = false
            }) { Text(stringResource(R.string.common_ok)) } },
            dismissButton = { TextButton({ pickingDate = false }) { Text(stringResource(R.string.common_cancel)) } }) { DatePicker(state) }
    }
}

/** The UTC midnight of the local calendar day of [localMillis]: what a Material date picker shows as that day (BGA-08). */
internal fun localDayAsUtcMidnight(localMillis: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Long {
    val local = Calendar.getInstance(zone).apply { timeInMillis = localMillis }
    return Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
        clear(); set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
    }.timeInMillis
}
