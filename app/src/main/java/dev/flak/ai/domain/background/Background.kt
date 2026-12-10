package dev.flak.ai.domain.background

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.scale
import androidx.core.content.ContextCompat
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.flak.ai.domain.diagnosticsAllowed
import dev.flak.ai.MainActivity
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.GenerationJob
import dev.flak.ai.data.GenerationJobDao
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.Message
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.ChatConfig
import dev.flak.ai.data.CharacterDao
import dev.flak.ai.data.JobState
import dev.flak.ai.data.Notices
import dev.flak.ai.data.Session
import dev.flak.ai.domain.ChatEngine
import dev.flak.ai.domain.ChatSettings
import dev.flak.ai.domain.context.ConversationResolver
import dev.flak.ai.domain.context.ModelResolver
import dev.flak.ai.domain.FailureOperation
import dev.flak.ai.domain.FailurePresenter
import dev.flak.ai.domain.NormalizedError
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/**
 * Debug-only lifecycle trail of generation jobs (logcat tag "FlaK/Job"). Ids, states, provider and
 * model names only — never keys, prompts, base64 or file content.
 */
object JobLog {
    const val TAG = "FlaK/Job"
    val events = java.util.concurrent.CopyOnWriteArrayList<String>()

    /** DEV-build "Діагностика" switch: pauses collection without changing the build. */
    @Volatile var enabled = true

    fun event(name: String, jobId: String = "", detail: String = "") {
        if (!diagnosticsAllowed || !enabled) return
        // The time ends the line (the event name leads it): without it a slow send could only be read back from the database.
        val line = listOf(name, jobId.takeIf { it.isNotBlank() }?.let { "job=$it" }, detail.takeIf { it.isNotBlank() }, "@" + clock()).filterNotNull().joinToString(" ")
        events += line
        if (events.size > 500) events.removeAt(0)
        runCatching { android.util.Log.d(TAG, line) }
    }

    /**
     * A failure FlaK handled (background summary, a cleanup, an unavailable verifier). Always in logcat,
     * as before; also in the exported job log, so «Експорт журналу» shows it beside the job it belongs to.
     * [detail] and the exception class only — never prompts, replies or the exception message, which
     * can carry provider text.
     */
    fun warn(name: String, detail: String = "", error: Throwable? = null) = problem(android.util.Log.WARN, name, detail, error)

    private fun clock(): String = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US).format(java.util.Date())

    fun error(name: String, detail: String = "", error: Throwable? = null) = problem(android.util.Log.ERROR, name, detail, error)

    private fun problem(priority: Int, name: String, detail: String, error: Throwable?) {
        val text = listOfNotNull(name, detail.takeIf { it.isNotBlank() }, error?.javaClass?.simpleName, "@" + clock()).joinToString(" ")
        // CHAT-02: logcat gets where it was thrown, never the exception itself — Log printed its message (a provider's error text,
        // a prompt it quoted, a path) although the exported log already kept it out.
        val where = error?.stackTrace?.take(3)?.joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        val line = listOfNotNull(text, where?.let { "at $it" }).joinToString(" ")
        runCatching {
            if (priority == android.util.Log.ERROR) android.util.Log.e("FlaK", line) else android.util.Log.w("FlaK", line)
        }
        if (diagnosticsAllowed && enabled) {
            events += (if (priority == android.util.Log.ERROR) "ERROR " else "WARN ") + text
            if (events.size > 500) events.removeAt(0)
        }
    }
}

/**
 * Whether any FlaK activity is started (visible). Driven by [MainActivity]'s onStart/onStop, so it
 * reflects what the user actually sees; used for the notification policy (foreground → in-app
 * state only, background → system notification).
 */
@Singleton
class AppVisibility @Inject constructor() {
    private var manualStarted = 0
    private var recreatingCount = 0
    private val activeActivities = LinkedHashSet<Int>()
    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()
    private val _visibleChat = MutableStateFlow<String?>(null)
    /** Actual chat destination on screen, not the last conversation stored by Session. */
    val visibleChat: StateFlow<String?> = _visibleChat.asStateFlow()

    fun showingChat(id: String?) { _visibleChat.value = id }

    @Synchronized
    fun started() {
        manualStarted++
        syncVisibility()
    }

    @Synchronized
    fun stopped() {
        if (manualStarted > 0) manualStarted--
        syncVisibility()
    }

    /** Tracks live Activity instances while preserving foreground state across configuration changes. */
    @Synchronized
    fun activityStarted(token: Int) {
        if (recreatingCount > 0) recreatingCount--
        activeActivities.add(token)
        syncVisibility()
    }

    @Synchronized
    fun activityStopped(token: Int, changingConfigurations: Boolean) {
        activeActivities.remove(token)
        if (changingConfigurations) recreatingCount++ else recreatingCount = 0
        syncVisibility()
    }

    @Synchronized
    fun activityDestroyed(token: Int, changingConfigurations: Boolean) {
        activeActivities.remove(token)
        if (!changingConfigurations && activeActivities.isEmpty()) recreatingCount = 0
        syncVisibility()
    }

    private fun syncVisibility() {
        val nowVisible = manualStarted > 0 || activeActivities.isNotEmpty() || recreatingCount > 0
        if (nowVisible != _visible.value) {
            _visible.value = nowVisible
            JobLog.event(if (nowVisible) "APP_FOREGROUND" else "APP_BACKGROUND")
        }
    }
}

/** A running request as the ongoing notification shows it (in memory; the DB row is the record). */
data class RunningJob(val id: String, val conversationId: String, val kind: String, val provider: String, val model: String, val status: String = "")

/**
 * Keeps generation alive and visible outside the chat screen:
 * - the request runs in [ChatEngine]'s application scope (not a ViewModel/Activity/Composable);
 * - while the origin chat is visible, the app-owned coroutine runs with in-chat progress only;
 * - a running request promoted to background starts the OS-required foreground service;
 * - when a request ends while FlaK is in the background, one result notification is posted.
 */
@Singleton
class GenerationRuntime
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val visibility: AppVisibility,
    private val jobs: GenerationJobDao,
    private val session: Session,
    private val dao: LumaDao,
    private val characters: CharacterDao,
    private val notices: Notices,
) {
    private val _running = MutableStateFlow<Map<String, RunningJob>>(emptyMap())
    val running: StateFlow<Map<String, RunningJob>> = _running.asStateFlow()

    /** Registers the request without publishing an in-progress system notification. */
    fun begin(job: RunningJob) {
        _running.update { it + (job.id to job) }
        JobLog.event("JOB_STARTED", job.id, "kind=${job.kind} provider=${job.provider} model=${job.model} visible=${visibility.visible.value}")
        ensureBackgroundService()
    }

    /** Called before the Activity finishes going to background, and for jobs started there. */
    fun ensureBackgroundService() {
        if (!shouldRunForegroundService(_running.value.values, visibility.visible.value, visibility.visibleChat.value)) {
            Notifications.cancelOngoing(context)
            return
        }
        try {
            ContextCompat.startForegroundService(context, Intent(context, GenerationService::class.java))
            JobLog.event("SERVICE_START_REQUESTED", detail = "jobs=${_running.value.size}")
        } catch (e: Exception) {
            // Android can refuse a late background FGS start. The request remains app-scoped and
            // its durable state is reconciled at next launch; never crash Send/STOP for this.
            JobLog.event("SERVICE_START_DENIED", detail = e.javaClass.simpleName)
        }
    }

    fun update(id: String, transform: (RunningJob) -> RunningJob) {
        _running.update { map -> map[id]?.let { map + (id to transform(it)) } ?: map }
    }

    /** Clears the ongoing foreground-service notification from the shade when returning to the app or when no jobs remain. */
    fun onAppForeground() {
        Notifications.cancelOngoing(context)
        visibility.visibleChat.value?.let { Notifications.cancelResult(context, it) }
    }

    fun end(id: String) {
        _running.update { it - id }
        if (!shouldRunForegroundService(_running.value.values, visibility.visible.value, visibility.visibleChat.value)) {
            Notifications.cancelOngoing(context)
        }
    }

    fun notificationsAllowed(): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /**
     * Called once when a request reaches a terminal state. Foreground → nothing (the chat shows it).
     * Background → exactly one notification per attempt (success or the single primary failure).
     */
    suspend fun finished(job: GenerationJob) {
        end(job.id)
        val state = job.jobState
        when (state) {
            JobState.COMPLETED -> JobLog.event("JOB_COMPLETED", job.id)
            JobState.CANCELLED -> JobLog.event("JOB_CANCELLED", job.id)
            else -> JobLog.event("JOB_FAILED", job.id, "state=${state.name} error=${runCatching { JSONObject(job.error).optString("kind") }.getOrDefault("")}")
        }
        if (state != JobState.COMPLETED) {
            if (state == JobState.CANCELLED) Notifications.cancelResult(context, job.conversationId)
            return
        }
        if (job.notified) return
        val conversation = dao.conversation(job.conversationId) ?: return
        if (conversation.incognito) return
        // Only a reply that is really there is announced: the job's own assistant message, completed, with words to read
        // (or a picture). A turn that ended with nothing written was posted as «Відповідь готова» with no reply behind it.
        val reply = job.messageId.takeIf { it.isNotBlank() }?.let { dao.message(it) }
        val visibleText = reply?.let { dev.flak.ai.domain.HiddenBlocks.split(it.text).visible.trim() }.orEmpty()
        val media = job.kind == GenerationJob.KIND_IMAGE || job.kind == GenerationJob.KIND_VIDEO || job.childJobId.isNotBlank()
        if (reply == null || reply.role != "assistant" || reply.status != dev.flak.ai.domain.GenerationState.Completed.name || (!media && visibleText.isEmpty())) {
            JobLog.event("NOTIFICATION_SKIPPED", job.id, "no reply")
            return
        }
        val character = conversation.characterId?.let { characters.character(it) }
        val owner = character?.name ?: conversation.agentId?.let { dao.agent(it)?.name }
        val sender = notificationSender(owner, conversation.title, Notifications.APP)
        if (!shouldNotifyResult(visibility.visible.value, visibility.visibleChat.value, job.conversationId)) {
            if (visibility.visible.value &&
                visibility.visibleChat.value != job.conversationId &&
                session.current.value != job.conversationId
            ) {
                val summary = visibleText.ifBlank { AppLanguageSettings.text(context, R.string.notification_image_ready) }
                    .replace(Regex("\\s+"), " ").trim().take(72)
                notices.post(
                    text = "$sender: $summary",
                    actionLabel = AppLanguageSettings.text(context, R.string.chat_open),
                    tone = Notices.Tone.INFO,
                ) {
                    session.open(job.conversationId)
                    session.showChat()
                }
            }
            return
        }
        if (!notificationsAllowed()) {
            JobLog.event("NOTIFICATION_SKIPPED", job.id, "permission")
            return
        }
        Notifications.result(
            context, job, sender,
            visibleText,
            character?.avatar,
        )
        jobs.save(job.copy(notified = true))
        JobLog.event("NOTIFICATION_POSTED", job.id, "state=${state.name}")
    }
}

fun shouldRunForegroundService(jobs: Collection<RunningJob>, appVisible: Boolean, visibleChat: String?): Boolean =
    jobs.isNotEmpty() && !appVisible

/**
 * Who a result notification is from: the character or agent of the chat by name, otherwise the
 * chat's own title. Never an id; an untitled chat is shown as the app.
 */
fun notificationSender(ownerName: String?, conversationTitle: String, appName: String): String =
    ownerName?.trim()?.takeIf { it.isNotEmpty() }
        ?: conversationTitle.trim().takeIf { it.isNotEmpty() && it != dev.flak.ai.data.ConversationTitle.UNTITLED && it != dev.flak.ai.data.ConversationTitle.UNTITLED_LEGACY }
        ?: appName

/** The originating chat itself must be on screen to replace a system result notification. */
fun shouldNotifyResult(appVisible: Boolean, visibleChat: String?, jobChat: String): Boolean =
    !appVisible

object Notifications {
    /** Legacy FGS channel, retained only for Android-managed service compatibility. */
    const val TASKS = "ai_tasks"
    /**
     * Finished AI tasks while FlaK is in the background. A low-importance channel: SystemUI expands
     * the first alerting notification of the shade on its own, so a reply opened in full and its
     * messages took the shade (Pixel 10, 2026-10-19). Silent results stay one collapsed line that
     * the user expands. Importance is fixed at creation, hence a new id and [LEGACY_RESULTS] removed.
     */
    const val RESULTS = "ai_results_quiet"
    private const val LEGACY_RESULTS = "ai_results"
    /** The sender of a result from a chat with no name of its own (the brand, not the build label). */
    const val APP = "FlaK"
    const val ONGOING_ID = 7_301
    const val EXTRA_CONVERSATION = "dev.flak.ai.conversation"
    const val EXTRA_MESSAGE = "dev.flak.ai.message"
    const val ACTION_OPEN_CHAT = "dev.flak.ai.OPEN_CHAT"
    const val EXTRA_JOB = "dev.flak.ai.job"
    const val EXTRA_REPLY = "dev.flak.ai.inlineReply"

    /** Stable group key for every result notification, so Android collapses them in the shade. */
    const val GROUP_AI_MESSAGES = "flak_ai_messages"
    /** Fixed id of the single group-summary notification (distinct from ONGOING_ID and any result id). */
    const val SUMMARY_ID = 7_399
    /** Extra on a result notification carrying the one-line text shown for it in the group summary. */
    private const val EXTRA_SUMMARY_LINE = "dev.flak.ai.summaryLine"

    fun channels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Names follow the in-app language; creating an existing channel again only renames it.
        fun t(id: Int) = dev.flak.ai.data.AppLanguageSettings.text(context, id)
        manager.createNotificationChannel(NotificationChannel(TASKS, t(R.string.notif_channel_tasks), NotificationManager.IMPORTANCE_LOW).apply { description = t(R.string.notif_channel_tasks_desc) })
        manager.createNotificationChannel(NotificationChannel(RESULTS, t(R.string.notif_channel_results), NotificationManager.IMPORTANCE_LOW).apply { description = t(R.string.notif_channel_results_desc) })
        // The old per-feature channel is replaced by the shared one above.
        runCatching { manager.deleteNotificationChannel("research") }
        runCatching { manager.deleteNotificationChannel(LEGACY_RESULTS) }
    }

    /** One stable id per conversation: repeated answers in the same chat update this notification. */
    fun resultId(conversationId: String) = 7_400 + (conversationId.hashCode() and 0x3FFFFFFF) % 1_000_000

    fun openChat(context: Context, conversationId: String, messageId: String, requestCode: Int): PendingIntent =
        PendingIntent.getActivity(
            context,
            requestCode,
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_OPEN_CHAT)
                .putExtra(EXTRA_CONVERSATION, conversationId)
                .putExtra(EXTRA_MESSAGE, messageId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /**
     * "Скасувати" on the shared ongoing notification must stop every job it currently represents
     * ("Завдань: N"), not just one — a single button for an aggregate summary that only cancelled the
     * first job left the rest running and looked like Cancel had silently failed.
     */
    fun cancelIntent(context: Context, conversationIds: List<String>): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            conversationIds.joinToString(",").hashCode(),
            Intent(context, GenerationActionReceiver::class.java).setAction(GenerationActionReceiver.ACTION_CANCEL).putExtra(EXTRA_CONVERSATION, conversationIds.joinToString(",")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun actionIntent(context: Context, action: String, conversationId: String, jobId: String, mutable: Boolean): PendingIntent =
        PendingIntent.getBroadcast(context, (conversationId + jobId + action).hashCode(),
            Intent(context, GenerationActionReceiver::class.java).setAction(action).putExtra(EXTRA_CONVERSATION, conversationId).putExtra(EXTRA_JOB, jobId),
            (if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE) or PendingIntent.FLAG_UPDATE_CURRENT)

    /**
     * The mandatory foreground-service notification (Android 8+ requires a visible one within ~5 s of
     * [ContextCompat.startForegroundService]). It must not look like progress, so the user does not
     * see a sticky "Generating a reply…" / "Connecting…" banner during connecting, waiting, streaming
     * or tool calls (Pixel 10, 2026-10-12). Only the icon, a generic title, no body, no progress bar
     * and a single "Скасувати" action that still cancels every job the service represents. Result
     * notifications — the only thing that may mention the reply — are posted by
     * [dev.flak.ai.domain.background.GenerationRuntime.finished] when the job actually completes and
     * the user is not already on this chat.
     */
    fun ongoing(context: Context, jobs: Collection<RunningJob>): Notification {
        channels(context)
        val first = jobs.firstOrNull()
        fun t(id: Int, vararg a: Any) = dev.flak.ai.data.AppLanguageSettings.text(context, id, *a)
        return NotificationCompat.Builder(context, TASKS)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_notification)
            // The app name is enough; the user does not need a status string on a service notification.
            .setContentTitle(t(R.string.app_name))
            // No body, no progress: a service notification is a system requirement, not a status surface.
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .apply {
                if (first != null) {
                    setContentIntent(openChat(context, first.conversationId, "", first.conversationId.hashCode()))
                    // "Скасувати" cancels every job the service currently represents (not just one), so the
                    // in-app STOP and the notification's action share a single, atomic cancel command.
                    addAction(0, t(R.string.common_cancel), cancelIntent(context, jobs.map { it.conversationId }.distinct()))
                }
            }
            .build()
    }

    /** At most this many recent replies of one chat stay in its notification. */
    private const val MAX_MESSAGES = 6

    /**
     * One notification per chat, from [sender] (the character, agent or chat title): its title is
     * the sender and its text is the reply. Further replies in the same chat join it as messages
     * until the chat is opened. Pixel 10 (RC10): the result showed «FlaK — 1 нове повідомлення»
     * with the user's own request as its line, so nothing said who wrote or what.
     */
    /** Set only by tests: the app lock as on, whatever the setting says. */
    @Volatile var appLocked = false

    private const val LOCK_MIRROR = "flak_app_lock"

    /**
     * The app lock is on: what a notification may show is only that something came (DAT-10). Read from a synchronous mirror of the
     * setting (LumaApplication keeps it): a process started for a background job posted its result before the setting was loaded,
     * with her name and words (and a test's own lock was overwritten by that load).
     */
    fun locked(context: Context): Boolean = appLocked ||
        context.getSharedPreferences(LOCK_MIRROR, Context.MODE_PRIVATE).getBoolean("on", false)

    @android.annotation.SuppressLint("ApplySharedPref")
    fun mirrorLock(context: Context, on: Boolean) {
        val prefs = context.getSharedPreferences(LOCK_MIRROR, Context.MODE_PRIVATE)
        if (prefs.getBoolean("on", false) != on) prefs.edit().putBoolean("on", on).commit()
    }

    fun result(context: Context, job: GenerationJob, sender: String = "FlaK", visibleText: String = "", characterAvatar: String? = null) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        channels(context)
        fun str(id: Int) = AppLanguageSettings.text(context, id)
        // DAT-10 (audit 9.5.0; the owner, 2026-12-08): locked, it is «FlaK: a new message» — no name, avatar, words or Reply, which
        // answered a chat without unlocking FlaK; the lock-screen secrecy alone left all of it on an unlocked phone.
        if (locked(context) && job.jobState == JobState.COMPLETED) return lockedResult(context, job, str(R.string.notification_answer_ready))
        val name = sender.trim().ifBlank { APP }
        // ENG-06 (audit 9.5.0): a child job is also a voice message, or a photo that failed and she answered in words — then the reply
        // has its text, and the notification says it, with Reply, not «image ready».
        val image = job.kind == GenerationJob.KIND_IMAGE || (job.childJobId.isNotBlank() && visibleText.isBlank())
        val ok = job.jobState == JobState.COMPLETED
        // One root cause → one line (e.g. "Немає з’єднання з OpenRouter"), no raw exception text.
        val text =
            if (ok && !image) visibleText.trim().ifBlank { str(R.string.notification_answer_ready) }
            else if (ok) str(R.string.notification_image_ready)
            else NormalizedError.from(runCatching { JSONObject(job.error) }.getOrNull())?.let { FailurePresenter.present(context, it, if (image) FailureOperation.IMAGE else FailureOperation.ANSWER).title }
                ?: str(if (image) R.string.notification_image_failed else R.string.notification_answer_failed)
        val id = resultId(job.conversationId)
        val line = text.replace(Regex("\\s+"), " ").trim().let { if (it.length > 80) it.take(79) + "…" else it }
        val builder =
            NotificationCompat.Builder(context, RESULTS)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(name)
                .setContentText(text.take(160))
                .setAutoCancel(true)
                .setCategory(if (ok) NotificationCompat.CATEGORY_STATUS else NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setContentIntent(openChat(context, job.conversationId, job.messageId, id))
                .setGroup(GROUP_AI_MESSAGES)
                .addExtras(android.os.Bundle().apply { putString(EXTRA_SUMMARY_LINE, "$name: $line") })
        if (ok && !image && visibleText.isNotBlank()) {
            val from = Person.Builder().setName(name).setKey("flak:${job.conversationId}")
                .apply { characterAvatar?.takeIf { it.isNotBlank() }?.let { setIcon(avatarIcon(it)) } }.build()
            // Earlier unread replies of this chat stay, so a second message does not replace the first.
            val earlier = runCatching {
                context.getSystemService(NotificationManager::class.java)?.activeNotifications
                    ?.firstOrNull { it.id == id }?.notification
                    ?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }?.messages.orEmpty()
            }.getOrDefault(emptyList())
            val style = NotificationCompat.MessagingStyle(Person.Builder().setName(str(R.string.notification_you)).build())
            (earlier.takeLast(MAX_MESSAGES - 1).map { NotificationCompat.MessagingStyle.Message(it.text, it.timestamp, from) } +
                NotificationCompat.MessagingStyle.Message(visibleText.take(800), job.updated, from)).forEach { style.addMessage(it) }
            builder.setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setStyle(style)
                .setNumber(style.messages.size)
                .addAction(NotificationCompat.Action.Builder(0, str(R.string.notification_read),
                    actionIntent(context, GenerationActionReceiver.ACTION_READ, job.conversationId, job.id, false)).build())
                .addAction(NotificationCompat.Action.Builder(0, str(R.string.notification_reply),
                    actionIntent(context, GenerationActionReceiver.ACTION_REPLY, job.conversationId, job.id, true))
                    .addRemoteInput(RemoteInput.Builder(EXTRA_REPLY).setLabel(str(R.string.notification_reply_label)).build())
                    .setAuthenticationRequired(true)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build())
        }
        val notification = builder.build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
        updateSummary(context)
    }

    private fun lockedResult(context: Context, job: GenerationJob, text: String) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val id = resultId(job.conversationId)
        val notification = NotificationCompat.Builder(context, RESULTS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(APP)
            .setContentText(text)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(openChat(context, job.conversationId, job.messageId, id))
            .setGroup(GROUP_AI_MESSAGES)
            .addExtras(android.os.Bundle().apply { putString(EXTRA_SUMMARY_LINE, "$APP: $text") })
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, notification) }
        updateSummary(context)
    }

    /** Character photo or emoji, rendered into a bounded icon for SystemUI. */
    private fun avatarIcon(emoji: String): IconCompat {
        dev.flak.ai.domain.character.CharacterAvatarStore.path(emoji)?.let { path ->
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth in 1..8192 && bounds.outHeight in 1..8192) {
                val sample = (minOf(bounds.outWidth, bounds.outHeight) / 96).coerceAtLeast(1)
                val options = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                android.graphics.BitmapFactory.decodeFile(path, options)?.let { decoded ->
                    val side = minOf(decoded.width, decoded.height)
                    val square = android.graphics.Bitmap.createBitmap(decoded, (decoded.width - side) / 2, (decoded.height - side) / 2, side, side)
                    val icon = square.scale(96, 96)
                    if (square !== decoded) square.recycle()
                    decoded.recycle()
                    return IconCompat.createWithBitmap(icon)
                }
            }
        }
        val bitmap = createBitmap(96, 96)
        val canvas = android.graphics.Canvas(bitmap)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(36, 51, 48)
        }
        canvas.drawCircle(48f, 48f, 48f, paint)
        paint.color = android.graphics.Color.WHITE
        paint.textSize = 56f
        paint.textAlign = android.graphics.Paint.Align.CENTER
        canvas.drawText(if (emoji.startsWith("avatar:")) "F" else emoji.take(2), 48f, 67f, paint)
        return IconCompat.createWithBitmap(bitmap)
    }

    fun researchResult(context: Context, research: dev.flak.ai.data.Research) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        channels(context)
        val chatId = research.conversationId
        val open = if (chatId != null) openChat(context, chatId, "", research.id.hashCode())
            else PendingIntent.getActivity(context, research.id.hashCode(), Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // DAT-10: locked, the research says only that it is ready.
        val preview = if (locked(context)) "" else research.summary.ifBlank { research.question }
        val notification = NotificationCompat.Builder(context, RESULTS)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.notif_research_ready))
            .setContentText(preview.take(160))
            .setStyle(NotificationCompat.BigTextStyle().bigText(preview.take(500)))
            .setAutoCancel(true)
            .setContentIntent(open)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(research.id.hashCode(), notification) }
    }

    /** Cancels the ongoing foreground-service notification directly. */
    fun cancelOngoing(context: Context) {
        runCatching { NotificationManagerCompat.from(context).cancel(ONGOING_ID) }
    }

    /** Cancels the one result notification for [conversationId] (e.g. the chat was opened/read). */
    fun cancelResult(context: Context, conversationId: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(resultId(conversationId)) }
        updateSummary(context)
    }

    /**
     * Rebuilds (or removes) the single group-summary notification from whatever result
     * notifications are currently posted, rather than keeping a separate store: `activeNotifications`
     * is the source of truth Android itself uses, so it can never drift from what the shade shows.
     */
    private fun updateSummary(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val children =
            runCatching {
                manager.activeNotifications
                    .filter { it.id != SUMMARY_ID && it.notification.group == GROUP_AI_MESSAGES }
            }.getOrDefault(emptyList())
        // A summary only groups two or more chats. With one chat it was what the shade showed
        // («FlaK — 1 нове повідомлення») instead of the chat's own notification.
        if (children.size < 2) {
            runCatching { NotificationManagerCompat.from(context).cancel(SUMMARY_ID) }
            return
        }
        val lines = children.mapNotNull { it.notification.extras?.getString(EXTRA_SUMMARY_LINE) }.distinct()
        val title = AppLanguageSettings.plural(context, R.plurals.notification_chats, children.size, children.size)
        val style = NotificationCompat.InboxStyle().setBigContentTitle(title)
        lines.take(5).forEach { style.addLine(it) }
        if (lines.size > 5) style.setSummaryText(AppLanguageSettings.text(context, R.string.notification_more, lines.size - 5))
        val summary =
            NotificationCompat.Builder(context, RESULTS)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(lines.joinToString(" · "))
                .setGroup(GROUP_AI_MESSAGES)
                .setGroupSummary(true)
                // Rebuilt whenever a chat's notification goes (the chat was opened): the summary itself never alerts, only
                // a new reply does — opening a chat posted it again as a fresh notification.
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setAutoCancel(false)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setStyle(style)
                .build()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        runCatching { NotificationManagerCompat.from(context).notify(SUMMARY_ID, summary) }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BackgroundDependencies {
    fun runtime(): GenerationRuntime

    fun visibility(): AppVisibility

    fun engine(): ChatEngine

    fun replies(): NotificationReplies
}

/** Inline notification replies enter the same conversation and provider pipeline as Send. */
@Singleton
class NotificationReplies @Inject constructor(
    private val dao: LumaDao,
    private val jobs: GenerationJobDao,
    private val prefs: Preferences,
    private val resolver: ConversationResolver,
    private val models: ModelResolver,
    private val engine: ChatEngine,
    private val roomEngine: dagger.Lazy<dev.flak.ai.domain.room.RoomEngine>,
) {
    private val mutex = Mutex()

    suspend fun send(conversationId: String, sourceJobId: String, text: String): Boolean = mutex.withLock {
        val body = text.trim().take(4000)
        if (body.isBlank() || sourceJobId.isBlank()) return@withLock false
        val conversation = dao.conversation(conversationId)?.takeUnless { it.incognito } ?: return@withLock false
        val source = jobs.job(sourceJobId)?.takeIf {
            it.conversationId == conversationId && it.kind == GenerationJob.KIND_CHAT && it.jobState == JobState.COMPLETED
        } ?: return@withLock false
        if (source.messageId.isBlank()) return@withLock false
        if (dao.recentHistory(conversationId, 100).any { message ->
                message.role == "user" && runCatching { JSONObject(message.meta).optString("notificationReplyJobId") }.getOrDefault("") == sourceJobId
            }) return@withLock false
        val scope = resolver.resolve(conversation)
        val settings = ChatSettings.resolve(prefs.values.first(), ChatConfig.of(conversation), canWeb = true,
            characterWeb = (scope as? dev.flak.ai.domain.context.ConversationScope.CharacterChat)?.character?.webSearch)
        if (scope is dev.flak.ai.domain.context.ConversationScope.Room) {
            if (conversationId in engine.active.value) engine.cancelAndJoin(conversationId)
            val message = Message(conversationId = conversationId, role = "user", text = body,
                meta = JSONObject().put("notificationReplyJobId", sourceJobId).toString())
            dao.save(message)
            roomEngine.get().userSpoke(conversationId, settings)
            return@withLock true
        }
        val target = models.text(scope) ?: return@withLock false
        if (conversationId in engine.active.value) engine.cancelAndJoin(conversationId)
        val message = Message(conversationId = conversationId, role = "user", text = body,
            meta = JSONObject().put("notificationReplyJobId", sourceJobId).toString())
        dao.save(message)
        if (engine.generate(conversation, target.provider, target.model, settings) == null) {
            dao.delete(message)
            return@withLock false
        }
        true
    }
}

/**
 * dataSync foreground service that exists only while generation requests run. It owns no request:
 * it keeps the process eligible to finish them (Home, screen off, other apps) and shows progress.
 */
class GenerationService : Service() {
    private val deps by lazy { EntryPointAccessors.fromApplication(applicationContext, BackgroundDependencies::class.java) }
    // Unlike ChatEngine's own scope, this one had no exception handler: any exception escaping the
    // running-jobs observer (a STOP tap collapsing the map to empty, a startForeground refusal
    // beyond what promote()/stop() already catch) would otherwise crash the whole app, since a
    // Service has no default handler of its own on Dispatchers.Main.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, e -> android.util.Log.e("FlaK", "GenerationService background failure", e) })
    private var observer: Job? = null
    private var foreground = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val running = deps.runtime().running.value
        val appVisible = deps.visibility().visible.value
        val visibleChat = deps.visibility().visibleChat.value
        // startForeground must follow startForegroundService promptly, even if the work just ended or app is visible.
        promote(running.values)
        if (!shouldRunForegroundService(running.values, appVisible, visibleChat)) {
            stop()
            return START_NOT_STICKY
        }
        JobLog.event("WORKER_RUNNING", detail = "service jobs=${running.size}")
        // The one and only thing that keeps the ongoing notification honest ("Завдань: N" == the
        // real count) is this collector reacting to every future change of [running]. A single
        // uncaught exception on ANY one update (a notification/PendingIntent build failure, a
        // startForeground refusal not already caught below) would otherwise complete this coroutine
        // for good — collect() never resumes, so no later change (a job finishing, dropping to 0)
        // is ever rendered again: the notification freezes at whatever it last showed, potentially
        // forever, even though [running] itself keeps advancing correctly (device fail: "Завдань: 2"
        // staying up after a job's own result notification already posted). Never let this die.
        if (observer == null)
            observer =
                scope.launch {
                    kotlinx.coroutines.flow.combine(deps.runtime().running, deps.visibility().visible, deps.visibility().visibleChat) { jobs, appVisible, chat ->
                        Triple(jobs, appVisible, chat)
                    }.collect { (jobs, appVisible, chat) ->
                        try {
                            if (shouldRunForegroundService(jobs.values, appVisible, chat)) promote(jobs.values) else stop()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            JobLog.event("SERVICE_OBSERVER_FAILED", detail = e.javaClass.simpleName)
                        }
                    }
                }
        return START_NOT_STICKY
    }

    private fun promote(jobs: Collection<RunningJob>) {
        try {
            val notification = Notifications.ongoing(this, jobs)
            ServiceCompat.startForeground(this, Notifications.ONGOING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            foreground = true
            if (jobs.isNotEmpty() && wakeLock?.isHeld != true) {
                wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FlaK::Generation").apply {
                        setReferenceCounted(false)
                        acquire(15 * 60 * 1000L)
                    }
            }
        } catch (e: Exception) {
            JobLog.event("SERVICE_FOREGROUND_REFUSED", detail = e.javaClass.simpleName)
            if (!foreground) stopSelf()
        }
    }

    private fun stop() {
        // Same defensiveness as promote(): stopping a service that was never actually promoted to
        // foreground (a quick request finished, or promote() itself failed) can throw on some OEM
        // builds, and this runs off a STOP tap — it must never crash the app.
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (e: Exception) {
            JobLog.event("SERVICE_STOP_FOREGROUND_FAILED", detail = e.javaClass.simpleName)
        }
        Notifications.cancelOngoing(this)
        foreground = false
        releaseWakeLock()
        try {
            stopSelf()
        } catch (e: Exception) {
            JobLog.event("SERVICE_STOP_SELF_FAILED", detail = e.javaClass.simpleName)
        }
    }

    /** Android 15+: the dataSync time budget is used up; stop the service (requests keep running). */
    override fun onTimeout(startId: Int, fgsType: Int) {
        JobLog.event("SERVICE_TIMEOUT")
        stop()
    }

    override fun onDestroy() {
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        Notifications.cancelOngoing(this)
        releaseWakeLock()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    private fun releaseWakeLock() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }
}

/** "Скасувати" in the ongoing notification: cancels the request itself (job, HTTP call, state). */
class GenerationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Runs directly on the main thread as a system broadcast callback, entirely outside any
        // coroutine or lifecycle owner's own try/catch (unlike promote()/stop() above, which are
        // careful about exactly this class of OEM/lifecycle throw). An uncaught exception here —
        // Hilt's entry point not being resolvable, or anything cancel() itself does — would crash
        // the whole app process on a plain STOP tap. It must never do that.
        try {
            if (intent.action == ACTION_READ) {
                intent.getStringExtra(Notifications.EXTRA_CONVERSATION)?.let { Notifications.cancelResult(context, it) }
                return
            }
            if (intent.action == ACTION_REPLY) {
                val body = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifications.EXTRA_REPLY)?.toString().orEmpty()
                val conversation = intent.getStringExtra(Notifications.EXTRA_CONVERSATION).orEmpty()
                val job = intent.getStringExtra(Notifications.EXTRA_JOB).orEmpty()
                val pending = goAsync()
                val replyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                replyScope.launch {
                    try {
                        val deps = EntryPointAccessors.fromApplication(context.applicationContext, BackgroundDependencies::class.java)
                        if (deps.replies().send(conversation, job, body)) Notifications.cancelResult(context, conversation)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        JobLog.event("NOTIFICATION_REPLY_FAILED", detail = e.javaClass.simpleName)
                    } finally {
                        pending.finish()
                        replyScope.coroutineContext[Job]?.cancel()
                    }
                }
                return
            }
            if (intent.action != ACTION_CANCEL) return
            val conversationIds = intent.getStringExtra(Notifications.EXTRA_CONVERSATION)?.split(",")?.filter { it.isNotBlank() } ?: return
            val engine = EntryPointAccessors.fromApplication(context.applicationContext, BackgroundDependencies::class.java).engine()
            // One tap on the shared notification cancels every job it currently represents, not just one.
            conversationIds.forEach { id ->
                JobLog.event("CANCEL_CLICKED", detail = "conversation=$id source=notification")
                runCatching { engine.cancelAll(id) }
                    .onFailure { JobLog.event("CANCEL_FROM_NOTIFICATION_FAILED", detail = "${it.javaClass.simpleName}: conversation=$id") }
            }
        } catch (e: Exception) {
            JobLog.event("CANCEL_FROM_NOTIFICATION_RECEIVER_FAILED", detail = e.javaClass.simpleName)
        }
    }

    companion object {
        const val ACTION_CANCEL = "dev.flak.ai.CANCEL_GENERATION"
        const val ACTION_READ = "dev.flak.ai.MARK_READ"
        const val ACTION_REPLY = "dev.flak.ai.INLINE_REPLY"
    }
}
