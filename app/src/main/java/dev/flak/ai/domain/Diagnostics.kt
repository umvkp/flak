package dev.flak.ai.domain

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.first
import org.json.JSONObject

/** One line of Settings → Діагностика. [key] is the stable English name used in the copied text; [label] and [value] follow the in-app language. */
data class DiagnosticRow(val key: String, val label: String, val value: String)

/**
 * What a bug report needs: build, device, active provider/model and their status, the last network
 * and generation errors, notification permission and background work. Never API keys, auth
 * headers, prompts or file contents — errors are reduced to their category, provider and short
 * message.
 */
@Singleton
class Diagnostics
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val appInfo: AppInfo,
    private val dao: LumaDao,
    private val jobs: GenerationJobDao,
    private val prefs: Preferences,
    private val availability: ModelAvailabilityService,
    private val session: Session,
    private val resolver: dev.flak.ai.domain.context.ConversationResolver,
    private val modelResolver: dev.flak.ai.domain.context.ModelResolver,
) {
    suspend fun rows(): List<DiagnosticRow> {
        val b = appInfo.build
        val settings = prefs.values.first()
        // The open chat's model (its own, its owner's or the default), else the global default.
        val resolved = runCatching { session.current.value?.let { id -> dao.conversation(id) }?.let { modelResolver.text(resolver.resolve(it)) } }.getOrNull()
        val text = resolved?.let { "${it.provider.id}|${it.model.id}" } ?: settings[ModelSlot.TEXT.key].orEmpty()
        val providerId = text.substringBefore('|', "")
        val provider = dao.providers().first().find { it.id == providerId }
        val health = provider?.let { availability.providers.value[it.id] }
        val failures = jobs.recentFailures()
        val network = failures.firstOrNull { isNetwork(context, it) }
        val generation = failures.firstOrNull()
        val active = jobs.active().first()
        return listOf(
            DiagnosticRow("FlaK version", t(dev.flak.ai.R.string.diag_version), b.versionName),
            DiagnosticRow("Build", t(dev.flak.ai.R.string.diag_build), b.versionCode.toString()),
            DiagnosticRow("Build type", t(dev.flak.ai.R.string.diag_build_type), b.buildType),
            DiagnosticRow("Commit", t(dev.flak.ai.R.string.diag_commit), b.commit),
            DiagnosticRow("Android", "Android", b.android),
            DiagnosticRow("Device", t(dev.flak.ai.R.string.diag_device), b.device),
            DiagnosticRow("Active provider", t(dev.flak.ai.R.string.diag_provider), provider?.let { "${it.name} (${it.protocol})" } ?: t(dev.flak.ai.R.string.diag_not_selected)),
            DiagnosticRow("Active model", t(dev.flak.ai.R.string.diag_model), text.substringAfter('|').ifBlank { t(dev.flak.ai.R.string.diag_not_selected) }),
            DiagnosticRow("Provider connection", t(dev.flak.ai.R.string.diag_connection), health?.availability?.let { status(it) + (health.checkedAt.takeIf { t -> t > 0 }?.let { t -> " · ${time(t)}" } ?: "") } ?: t(dev.flak.ai.R.string.diag_not_checked)),
            DiagnosticRow("Last network error", t(dev.flak.ai.R.string.diag_last_network), network?.let { describe(it) } ?: t(dev.flak.ai.R.string.diag_none)),
            DiagnosticRow("Last generation error", t(dev.flak.ai.R.string.diag_last_generation), generation?.let { describe(it) } ?: t(dev.flak.ai.R.string.diag_none)),
            DiagnosticRow("Notifications", t(dev.flak.ai.R.string.diag_notifications), notifications()),
            DiagnosticRow("Background tasks", t(dev.flak.ai.R.string.diag_background), if (active.isEmpty()) t(dev.flak.ai.R.string.diag_none) else active.groupingBy { it.kind }.eachCount().entries.joinToString { (k, n) -> t(if (k == GenerationJob.KIND_IMAGE) dev.flak.ai.R.string.diag_kind_images else dev.flak.ai.R.string.diag_kind_replies, n) }),
        )
    }

    private fun t(id: Int, vararg a: Any) = AppLanguageSettings.text(context, id, *a)

    /** Plain text for "Копіювати діагностику". */
    suspend fun text(): String = "FlaK diagnostics\n" + rows().joinToString("\n") { "${it.key}: ${it.value}" }

    /** Starts a fresh provider check (the row updates when it finishes). */
    fun refresh() = availability.refresh(force = true)

    private fun status(a: ModelAvailability) =
        when (a) {
            ModelAvailability.Available -> t(dev.flak.ai.R.string.diag_available)
            ModelAvailability.Checking -> t(dev.flak.ai.R.string.diag_checking)
            ModelAvailability.Unknown -> t(dev.flak.ai.R.string.diag_not_checked)
            is ModelAvailability.Unavailable -> t(dev.flak.ai.R.string.diag_unavailable, AvailabilityReasons.res(a.reason)?.let { t(it) } ?: a.reason)
        }

    private fun notifications(): String {
        val enabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        val runtime = android.os.Build.VERSION.SDK_INT >= 33
        return when {
            enabled -> t(dev.flak.ai.R.string.diag_notif_allowed)
            runtime -> t(dev.flak.ai.R.string.diag_notif_denied)
            else -> t(dev.flak.ai.R.string.diag_notif_off)
        }
    }

    private fun describe(job: GenerationJob): String {
        val view = view(context, job) ?: return listOf(time(job.updated), job.state).joinToString(" · ")
        // Title and provider only (no raw bodies, which can echo request content).
        return listOf(time(job.updated), view.title, view.typeLabel.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · ")
    }

    private fun time(t: Long) = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(t))

    companion object {
        private val networkCategories = setOf(FailureCategory.NO_CONNECTION, FailureCategory.DNS, FailureCategory.TIMEOUT, FailureCategory.TLS)

        fun view(context: android.content.Context, job: GenerationJob): FailureView? {
            val error = NormalizedError.from(runCatching { JSONObject(job.error) }.getOrNull()) ?: return null
            return FailurePresenter.present(context, error, if (job.kind == GenerationJob.KIND_IMAGE || job.childJobId.isNotBlank()) FailureOperation.IMAGE else FailureOperation.ANSWER)
        }

        fun isNetwork(context: android.content.Context, job: GenerationJob) = view(context, job)?.category in networkCategories
    }
}
