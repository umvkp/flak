package dev.flak.ai.domain.agent

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.GenerationJob
import dev.flak.ai.data.GenerationJobDao
import dev.flak.ai.data.JobState
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.Message
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.RunDao
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.android.ActionCatalog
import dev.flak.ai.domain.background.AppVisibility
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.domain.background.shouldNotifyResult
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import java.util.Calendar
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Coroutine marker of a run nobody watches (a scheduled agent task); see [Unattended]. */
class UnattendedRun : AbstractCoroutineContextElement(UnattendedRun) {
    companion object Key : CoroutineContext.Key<UnattendedRun>
}

/**
 * An unattended run has nobody to confirm anything. An action that would ask the user (a device
 * action, a Google Sheets write) is deferred with a note the agent passes on; nothing is confirmed
 * on the user's behalf. [dev.flak.ai.domain.android.ConfirmationGate] holds the same line.
 */
object Unattended {
    fun needsUser(tool: String): Boolean =
        tool in ActionCatalog.names || tool in dev.flak.ai.domain.connectors.GoogleSheetsTools.writeNames

    fun deferred(tool: String) =
        "Not done: «$tool» needs the user's confirmation, and this run was started by a schedule while nobody could confirm. " +
            "Nothing was executed. Finish the rest of the task, and in your answer say which action is waiting (with its details) so the user can do it or ask you again."
}

enum class TaskRepeat { NONE, DAILY, WEEKLY }

/** One scheduled task of an agent: [instruction] runs at [at] (then every day/week). */
data class AgentSchedule(
    val id: String = dev.flak.ai.data.uid(),
    val agentId: String,
    val instruction: String,
    val at: Long,
    val repeat: TaskRepeat = TaskRepeat.NONE,
    /** The agent chat the runs write to; created by the first run. */
    val conversationId: String = "",
    /** The last occurrence that started (written before the run, so a restarted worker never sends twice). */
    val lastFiredAt: Long = 0,
    val created: Long = System.currentTimeMillis(),
    /** BGA-02: why the last occurrence did not run («no text model», «chat busy»); "" when it ran. */
    val lastSkipped: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("agentId", agentId).put("instruction", instruction).put("at", at)
        .put("repeat", repeat.name).put("conversationId", conversationId).put("lastFiredAt", lastFiredAt).put("created", created)
        .apply { if (lastSkipped.isNotBlank()) put("lastSkipped", lastSkipped) }

    /** The next occurrence to run, or null when a one-time task already ran. */
    fun next(): Long? {
        if (lastFiredAt < at) return at
        if (repeat == TaskRepeat.NONE) return null
        // Wall-clock steps (a daily 09:00 stays 09:00 across a DST change).
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val field = Calendar.DAY_OF_YEAR
        val step = if (repeat == TaskRepeat.DAILY) 1 else 7
        // Skip whole periods arithmetically, then fix up with calendar steps.
        val period = step * 86_400_000L
        val skip = ((lastFiredAt - at) / period - 1).coerceAtLeast(0)
        if (skip > 0) c.add(field, (skip * step).toInt())
        while (c.timeInMillis <= lastFiredAt) c.add(field, step)
        return c.timeInMillis
    }

    companion object {
        /**
         * The first occurrence for a time the user picked: a repeating task picked for a time already
         * past today starts at its next day/week; a one-time task in the past is not valid (null).
         */
        fun firstAt(at: Long, repeat: TaskRepeat, now: Long = System.currentTimeMillis()): Long? {
            if (at > now) return at
            if (repeat == TaskRepeat.NONE) return null
            val c = Calendar.getInstance().apply { timeInMillis = at }
            while (c.timeInMillis <= now) c.add(Calendar.DAY_OF_YEAR, if (repeat == TaskRepeat.DAILY) 1 else 7)
            return c.timeInMillis
        }

        fun of(o: JSONObject) = AgentSchedule(
            id = o.getString("id"), agentId = o.getString("agentId"), instruction = o.optString("instruction"), at = o.getLong("at"),
            repeat = runCatching { TaskRepeat.valueOf(o.optString("repeat")) }.getOrDefault(TaskRepeat.NONE),
            conversationId = o.optString("conversationId"), lastFiredAt = o.optLong("lastFiredAt"), created = o.optLong("created"),
            lastSkipped = o.optString("lastSkipped"),
        )
    }
}

/** Durable list of schedules (DataStore preferences, one JSON array); no schema change. */
object AgentSchedules {
    const val KEY = "agent.schedules"

    fun parse(raw: String?): List<AgentSchedule> = runCatching {
        val a = JSONArray(raw.orEmpty().ifBlank { "[]" })
        (0 until a.length()).mapNotNull { i -> runCatching { AgentSchedule.of(a.getJSONObject(i)) }.getOrNull() }
    }.getOrDefault(emptyList())

    internal fun encode(list: List<AgentSchedule>) = JSONArray(list.map { it.toJson() }).toString()

    suspend fun all(prefs: Preferences): List<AgentSchedule> = parse(prefs.values.first()[KEY])

    suspend fun find(prefs: Preferences, id: String) = all(prefs).firstOrNull { it.id == id }

    suspend fun save(prefs: Preferences, schedule: AgentSchedule) =
        prefs.update(KEY) { raw -> encode(parse(raw).filter { it.id != schedule.id } + schedule) }

    suspend fun update(prefs: Preferences, id: String, transform: (AgentSchedule) -> AgentSchedule) =
        prefs.update(KEY) { raw -> encode(parse(raw).map { if (it.id == id) transform(it) else it }) }

    /** Atomically claims [occurrence] if it has not yet fired and records [lastFiredAt]. */
    suspend fun claim(prefs: Preferences, id: String, occurrence: Long, now: Long = System.currentTimeMillis()): AgentSchedule? {
        var claimed: AgentSchedule? = null
        prefs.update(KEY) { raw ->
            val list = parse(raw)
            val current = list.firstOrNull { it.id == id } ?: return@update raw.orEmpty()
            if (current.lastFiredAt >= occurrence) return@update raw.orEmpty()
            val updated = current.copy(lastFiredAt = maxOf(occurrence, now))
            claimed = updated
            encode(list.map { if (it.id == id) updated else it })
        }
        return claimed
    }

    suspend fun remove(prefs: Preferences, id: String) = prefs.update(KEY) { raw -> encode(parse(raw).filter { it.id != id }) }

    /** Drops the schedules of deleted agents; returns what is left. */
    suspend fun prune(prefs: Preferences, agents: Set<String>): List<AgentSchedule> {
        var left = emptyList<AgentSchedule>()
        prefs.update(KEY) { raw -> encode(parse(raw).filter { it.agentId in agents }.also { left = it }) }
        return left
    }
}

/**
 * Runs one scheduled task as an ordinary agent run: the instruction is a user message in the
 * schedule's own agent chat, [ChatEngine.generate] runs it (tools, plan, step limit, fallback,
 * continuation, run log), unattended. The result is that chat's answer with a notification.
 */
@Singleton
class AgentTaskRunner
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val dao: LumaDao,
    private val prefs: Preferences,
    private val resolver: ConversationResolver,
    private val models: ModelResolver,
    private val engine: ChatEngine,
    private val runs: RunDao,
    private val jobs: GenerationJobDao,
    private val visibility: AppVisibility,
) {
    sealed interface Outcome {
        data object Gone : Outcome
        data object AlreadyRan : Outcome
        data class NotRun(val reason: String) : Outcome
        data class Ran(val conversationId: String, val messageId: String, val runStatus: String) : Outcome
    }

    /** Message meta of a task's instruction: the schedule it came from. */
    companion object { const val META = "scheduledTask" }

    /** How long a task waits for its chat to finish a turn the user started there. */
    var busyWaitMs: Long = 10 * 60_000L

    private val locks = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Mutex>()
    /** Where a finished run is announced, whatever became of the worker that started it (BGA-03). */
    private val notices = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)
    private val announcing = kotlinx.coroutines.sync.Mutex()

    suspend fun run(scheduleId: String, occurrence: Long, now: Long = System.currentTimeMillis()): Outcome {
        val lock = locks.getOrPut(scheduleId) { kotlinx.coroutines.sync.Mutex() }
        lock.lock()
        try {
            val existing = AgentSchedules.find(prefs, scheduleId) ?: return Outcome.Gone
            if (existing.lastFiredAt >= occurrence) return Outcome.AlreadyRan
            val agent = dao.agent(existing.agentId) ?: run { AgentSchedules.remove(prefs, scheduleId); return Outcome.Gone }
            // Atomically claim the occurrence before anything is sent: a restarted or concurrent worker never sends twice,
            // and a missed occurrence is caught up once, not once per missed day.
            val schedule = AgentSchedules.claim(prefs, scheduleId, occurrence, now)
                ?: return if (AgentSchedules.find(prefs, scheduleId) == null) Outcome.Gone else Outcome.AlreadyRan
            val conversation = schedule.conversationId.takeIf { it.isNotBlank() }?.let { dao.conversation(it) }?.takeIf { it.agentId == agent.id }
                ?: Conversation.agent(agent).copy(title = "${agent.name} · ${AppLanguageSettings.text(context, R.string.agent_task_chat)}").also { c ->
                    dao.save(c)
                    AgentSchedules.update(prefs, scheduleId) { it.copy(conversationId = c.id) }
                }
            // BGA-02 (audit 9.5.0): an occurrence that could not run says so — on the task and in a notification; it showed «done».
            val target = models.text(resolver.resolve(conversation)) ?: return Outcome.NotRun("no text model").also { skipped(scheduleId, agent.name, conversation.id, it, R.string.agent_task_skipped_no_model) }
            withTimeoutOrNull(busyWaitMs) { engine.active.first { conversation.id !in it } } ?: return Outcome.NotRun("chat busy").also { skipped(scheduleId, agent.name, conversation.id, it, R.string.agent_task_skipped_busy) }
            AgentSchedules.update(prefs, scheduleId) { it.copy(lastSkipped = "") }
            val task = Message(conversationId = conversation.id, role = "user", text = schedule.instruction,
                meta = JSONObject().put(META, JSONObject().put("id", schedule.id).put("occurrence", occurrence)).toString())
            dao.save(task)
            dao.touchConversation(conversation.id, task.created)
            val settings = ChatSettings.resolve(prefs.values.first(), ChatConfig.of(conversation), canWeb = true).copy(unattended = true)
            val job = engine.generate(conversation, target.provider, target.model, settings)
                ?: return Outcome.NotRun("chat busy").also { dao.delete(task); log(scheduleId, it) }
            JobLog.event("AGENT_TASK_STARTED", detail = "schedule=$scheduleId agent=${agent.id} conversation=${conversation.id}")
            // BGA-03 (audit 9.5.0): the announcement goes with the run itself. WorkManager stops a plain worker after about ten minutes,
            // its join was cancelled, and a long night run that failed or hit its limit ended with no word.
            job.invokeOnCompletion {
                notices.launch {
                    val answer = dao.recentHistory(conversation.id, 20).lastOrNull { it.role == "assistant" && it.created >= task.created } ?: return@launch
                    notifyUnfinished(agent.name, conversation.id, answer, runs.latest(conversation.id)?.takeIf { it.messageId == answer.id }?.status)
                }
            }
            // The run belongs to the engine's scope: a stopped worker does not stop it, the user's Stop does.
            job.join()
            val answer = dao.recentHistory(conversation.id, 20).lastOrNull { it.role == "assistant" && it.created >= task.created }
                ?: return Outcome.NotRun("no answer").also { log(scheduleId, it) }
            val run = runs.latest(conversation.id)?.takeIf { it.messageId == answer.id }
            notifyUnfinished(agent.name, conversation.id, answer, run?.status)
            JobLog.event("AGENT_TASK_FINISHED", detail = "schedule=$scheduleId run=${run?.status}")
            return Outcome.Ran(conversation.id, answer.id, run?.status.orEmpty())
        } finally {
            lock.unlock()
        }
    }

    /**
     * A completed answer is announced by the engine like any background reply. A run that stopped at
     * its step limit or failed is announced here, so a task that ran while the user was away never ends silently.
     */
    private suspend fun notifyUnfinished(sender: String, conversationId: String, answer: Message, status: String?) = announcing.withLock {
        if (status == null || status == "COMPLETED" || status == "CANCELLED") return@withLock
        val job = jobs.forMessage(answer.id) ?: return@withLock
        if (job.notified || !shouldNotifyResult(visibility.visible.value, visibility.visibleChat.value, conversationId)) return@withLock
        if (status == "STEP_LIMIT" || status == AgentBudget.STATUS)
            Notifications.result(context, job.copy(state = JobState.COMPLETED.name, kind = GenerationJob.KIND_CHAT), sender,
                AppLanguageSettings.text(context, if (status == AgentBudget.STATUS) R.string.agent_task_budget_notice else R.string.agent_task_step_limit_notice))
        else Notifications.result(context, job, sender)
        jobs.save(job.copy(notified = true))
    }

    private fun log(id: String, outcome: Outcome) = JobLog.event("AGENT_TASK_SKIPPED", detail = "schedule=$id $outcome")

    private suspend fun skipped(id: String, sender: String, conversationId: String, outcome: Outcome, why: Int) {
        log(id, outcome)
        val text = AppLanguageSettings.text(context, why)
        AgentSchedules.update(prefs, id) { it.copy(lastSkipped = text) }
        if (shouldNotifyResult(visibility.visible.value, visibility.visibleChat.value, conversationId))
            Notifications.result(context, GenerationJob(conversationId = conversationId, kind = GenerationJob.KIND_CHAT, state = JobState.COMPLETED.name), sender, text)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AgentTaskDependencies {
    fun runner(): AgentTaskRunner
    fun preferences(): Preferences
}

class AgentTaskWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, AgentTaskDependencies::class.java)
        val id = inputData.getString(AgentTaskScheduler.KEY_ID) ?: return Result.success()
        val occurrence = inputData.getLong(AgentTaskScheduler.KEY_AT, 0L)
        try {
            val outcome = deps.runner().run(id, occurrence)
            JobLog.event("AGENT_TASK_RUN", detail = outcome.toString().take(200))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never retried automatically: a repeated paid run is the user's decision.
            JobLog.event("AGENT_TASK_FAILED", detail = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)}")
        }
        AgentSchedules.find(deps.preferences(), id)?.let { AgentTaskScheduler.enqueue(applicationContext, it, ExistingWorkPolicy.APPEND_OR_REPLACE) }
        return Result.success()
    }
}

/** One unique WorkManager job per schedule, always for its next occurrence. */
object AgentTaskScheduler {
    const val PREFIX = "agent-task-"
    const val TAG = "agent-task"
    const val KEY_ID = "schedule"
    const val KEY_AT = "occurrence"

    fun name(id: String) = PREFIX + id

    /** [policy] REPLACE after the user changed it, KEEP on app start, APPEND_OR_REPLACE from the worker itself. */
    fun enqueue(context: Context, schedule: AgentSchedule, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE, now: Long = System.currentTimeMillis()) {
        val wm = WorkManager.getInstance(context)
        val next = schedule.next() ?: run { wm.cancelUniqueWork(name(schedule.id)); return }
        wm.enqueueUniqueWork(name(schedule.id), policy,
            OneTimeWorkRequestBuilder<AgentTaskWorker>()
                .setInitialDelay((next - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(KEY_ID to schedule.id, KEY_AT to next))
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .addTag(TAG)
                .build())
    }

    fun cancel(context: Context, id: String) {
        WorkManager.getInstance(context).cancelUniqueWork(name(id))
    }

    /** App start: every live schedule has its next run queued (a reboot or update loses nothing). */
    fun sync(context: Context, schedules: List<AgentSchedule>) = schedules.forEach { enqueue(context, it, ExistingWorkPolicy.KEEP) }
}
