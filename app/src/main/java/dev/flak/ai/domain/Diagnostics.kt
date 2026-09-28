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

/** One line of Settings → Діагностика. [key] is the stable English name used in the copied text. */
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
        val network = failures.firstOrNull { isNetwork(it) }
        val generation = failures.firstOrNull()
        val active = jobs.active().first()
        return listOf(
            DiagnosticRow("FlaK version", "Версія FlaK", b.versionName),
            DiagnosticRow("Build", "Збірка", b.versionCode.toString()),
            DiagnosticRow("Build type", "Тип збірки", b.buildType),
            DiagnosticRow("Commit", "Commit", b.commit),
            DiagnosticRow("Android", "Android", b.android),
            DiagnosticRow("Device", "Пристрій", b.device),
            DiagnosticRow("Active provider", "Провайдер", provider?.let { "${it.name} (${it.protocol})" } ?: "не вибрано"),
            DiagnosticRow("Active model", "Модель", text.substringAfter('|').ifBlank { "не вибрано" }),
            DiagnosticRow("Provider connection", "З’єднання з провайдером", health?.availability?.let { status(it) + (health.checkedAt.takeIf { t -> t > 0 }?.let { t -> " · ${time(t)}" } ?: "") } ?: "не перевірено"),
            DiagnosticRow("Last network error", "Остання мережева помилка", network?.let { describe(it) } ?: "немає"),
            DiagnosticRow("Last generation error", "Остання помилка генерації", generation?.let { describe(it) } ?: "немає"),
            DiagnosticRow("Notifications", "Сповіщення", notifications()),
            DiagnosticRow("Background tasks", "Фонові завдання", if (active.isEmpty()) "немає" else active.groupingBy { it.kind }.eachCount().entries.joinToString { (k, n) -> "${if (k == GenerationJob.KIND_IMAGE) "зображення" else "відповіді"}: $n" }),
        )
    }

    /** Plain text for "Копіювати діагностику". */
    suspend fun text(): String = "FlaK diagnostics\n" + rows().joinToString("\n") { "${it.key}: ${it.value}" }

    /** Starts a fresh provider check (the row updates when it finishes). */
    fun refresh() = availability.refresh(force = true)

    private fun status(a: ModelAvailability) =
        when (a) {
            ModelAvailability.Available -> "доступний"
            ModelAvailability.Checking -> "перевіряється"
            ModelAvailability.Unknown -> "не перевірено"
            is ModelAvailability.Unavailable -> "недоступний: ${a.reason}"
        }

    private fun notifications(): String {
        val enabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
        val runtime = android.os.Build.VERSION.SDK_INT >= 33
        return when {
            enabled -> "дозволено"
            runtime -> "не дозволено"
            else -> "вимкнено в налаштуваннях Android"
        }
    }

    private fun describe(job: GenerationJob): String {
        val view = view(job) ?: return listOf(time(job.updated), job.state).joinToString(" · ")
        // Title and provider only (no raw bodies, which can echo request content).
        return listOf(time(job.updated), view.title, view.typeLabel.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · ")
    }

    private fun time(t: Long) = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(t))

    companion object {
        private val networkCategories = setOf(FailureCategory.NO_CONNECTION, FailureCategory.DNS, FailureCategory.TIMEOUT, FailureCategory.TLS)

        fun view(job: GenerationJob): FailureView? {
            val error = NormalizedError.from(runCatching { JSONObject(job.error) }.getOrNull()) ?: return null
            return FailurePresenter.present(error, if (job.kind == GenerationJob.KIND_IMAGE || job.childJobId.isNotBlank()) FailureOperation.IMAGE else FailureOperation.ANSWER)
        }

        fun isNetwork(job: GenerationJob) = view(job)?.category in networkCategories
    }
}
