package dev.flak.ai.domain

import dev.flak.ai.data.CatalogEntry
import dev.flak.ai.data.Credentials
import dev.flak.ai.data.LumaDao
import dev.flak.ai.data.ProviderEntity
import dev.flak.ai.data.api
import dev.flak.ai.network.ProviderClient
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Whether a model can actually be used right now — separate from "exists in the cached catalog",
 * "has capability X" and "provider is configured".
 */
sealed interface ModelAvailability {
    data object Unknown : ModelAvailability

    data object Checking : ModelAvailability

    data object Available : ModelAvailability

    data class Unavailable(val reason: String) : ModelAvailability

    val label: String
        get() =
            when (this) {
                Unknown -> "Не перевірено"
                Checking -> "Перевіряється"
                Available -> "Доступна"
                is Unavailable -> "Недоступна: $reason"
            }
}

/** Short user-facing reasons (no raw provider payloads, never secrets). */
object AvailabilityReasons {
    const val DISCONNECTED = "Провайдер не підключено"
    const val INVALID_KEY = "Недійсний API-ключ"
    const val MODEL = "Модель недоступна"
    const val UNREACHABLE = "Endpoint недоступний"
    const val DENIED = "Доступ заборонено"
    const val RATE_LIMITED = "Перевищено ліміт запитів"
    const val ERROR = "Помилка провайдера"

    /** The localized text of a known reason (these constants are stored and compared); other reasons are shown as reported. */
    @androidx.annotation.StringRes
    fun res(reason: String): Int? =
        when (reason) {
            DISCONNECTED -> dev.flak.ai.R.string.availability_reason_disconnected
            INVALID_KEY -> dev.flak.ai.R.string.connection_invalid_key
            MODEL -> dev.flak.ai.R.string.availability_reason_model
            UNREACHABLE -> dev.flak.ai.R.string.availability_reason_unreachable
            DENIED -> dev.flak.ai.R.string.availability_reason_denied
            RATE_LIMITED -> dev.flak.ai.R.string.connection_rate_limited
            ERROR -> dev.flak.ai.R.string.connection_failed
            else -> null
        }

    fun of(e: NormalizedError): String =
        when {
            e.status == 403 -> DENIED
            e.kind == ErrorKind.Unauthorized -> INVALID_KEY
            e.kind == ErrorKind.NetworkError || e.kind == ErrorKind.Timeout -> UNREACHABLE
            e.kind == ErrorKind.RateLimited -> RATE_LIMITED
            e.status == 404 -> MODEL
            else -> ERROR
        }
}

/**
 * Cached, asynchronous availability layer for the model picker.
 *
 * One lightweight model-list request per provider (never per model, never per render), bounded
 * concurrency, a timeout, a TTL, and evidence from real chat requests. Results only change the
 * status of a row; they never touch the catalog, so the picker's order and geometry stay put.
 */
@Singleton
class ModelAvailabilityService
@Inject
constructor(private val client: ProviderClient, private val dao: LumaDao, private val credentials: Credentials) {
    /** Result of checking one provider. */
    data class ProviderHealth(val availability: ModelAvailability, val modelIds: Set<String> = emptySet(), val checkedAt: Long = 0)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, _ -> })
    private val gate = Semaphore(3)
    private val _providers = MutableStateFlow<Map<String, ProviderHealth>>(emptyMap())
    private val _runtime = MutableStateFlow<Map<String, Pair<ModelAvailability, Long>>>(emptyMap())
    private val running = mutableSetOf<String>()

    val providers = _providers.asStateFlow()
    val runtime = _runtime.asStateFlow()

    var ttlMs = 5 * 60_000L
    var timeoutMs = 12_000L
    var now: () -> Long = System::currentTimeMillis

    /** Starts checks for providers whose result is missing or stale; returns immediately. */
    fun refresh(force: Boolean = false): Job =
        scope.launch {
            dao.providers().first().forEach { p ->
                val last = _providers.value[p.id]
                val fresh = last != null && last.availability != ModelAvailability.Checking && now() - last.checkedAt < ttlMs
                if (!force && fresh) return@forEach
                val start = synchronized(running) { running.add(p.id) }
                if (start) launch { check(p) }
            }
        }

    private suspend fun check(p: ProviderEntity) {
        try {
            _providers.update { it + (p.id to (it[p.id]?.copy(availability = ModelAvailability.Checking) ?: ProviderHealth(ModelAvailability.Checking))) }
            val key = withContext(Dispatchers.IO) { credentials.get(p.id) }
            val health =
                if (key.isBlank() && !ProviderLocality.isLocal(p)) ProviderHealth(ModelAvailability.Unavailable(AvailabilityReasons.DISCONNECTED), checkedAt = now())
                else
                    gate.withPermit {
                        try {
                            val read = withTimeout(timeoutMs) { client.catalog(p) }
                            // A list that could not be read says nothing against the models it would have named.
                            val unread = if (read.missing.isEmpty()) emptyList() else dao.catalog(p.id).filter { it.api() in read.missing }.map { it.id }
                            ProviderHealth(ModelAvailability.Available, read.models.map { it.id }.toSet() + unread, now())
                        } catch (e: TimeoutCancellationException) {
                            ProviderHealth(ModelAvailability.Unavailable(AvailabilityReasons.UNREACHABLE), checkedAt = now())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            ProviderHealth(ModelAvailability.Unavailable(AvailabilityReasons.of(e.normalized(p.name))), checkedAt = now())
                        }
                    }
            _providers.update { it + (p.id to health) }
        } finally {
            synchronized(running) { running.remove(p.id) }
        }
    }

    /** Evidence from a real request with this model ("providerId|modelId"). Kept for 10 minutes. */
    fun record(ref: String, availability: ModelAvailability) {
        _runtime.update { it + (ref to (availability to now())) }
    }

    /** Status of one catalog row from the cached layers (pure; safe to call during composition). */
    fun status(entry: CatalogEntry, providers: Map<String, ProviderHealth> = _providers.value, runtime: Map<String, Pair<ModelAvailability, Long>> = _runtime.value): ModelAvailability =
        resolve(entry.ref, entry.entity.providerId, entry.entity.id, entry.info.userConfigured, providers, runtime, now())

    companion object {
        fun resolve(
            ref: String,
            providerId: String,
            modelId: String,
            userConfigured: Boolean,
            providers: Map<String, ProviderHealth>,
            runtime: Map<String, Pair<ModelAvailability, Long>>,
            now: Long,
        ): ModelAvailability {
            runtime[ref]?.takeIf { now - it.second < 10 * 60_000L }?.let { return it.first }
            val health = providers[providerId] ?: return ModelAvailability.Unknown
            return when (val a = health.availability) {
                ModelAvailability.Available ->
                    when {
                        modelId in health.modelIds -> ModelAvailability.Available
                        // Models the user declared by hand are often not listed by /models.
                        userConfigured || health.modelIds.isEmpty() -> ModelAvailability.Unknown
                        else -> ModelAvailability.Unavailable(AvailabilityReasons.MODEL)
                    }
                else -> a
            }
        }
    }
}

/** Providers running on this device or the local network (Ollama, LM Studio, a LAN server…). */
object ProviderLocality {
    fun isLocal(p: ProviderEntity): Boolean {
        val host = runCatching { java.net.URI(p.baseUrl).host.orEmpty().lowercase() }.getOrDefault("")
        if (host.isBlank()) return false
        if (host == "localhost" || host.endsWith(".local") || host.endsWith(".lan") || host.endsWith(".internal") || host.startsWith("127.") || host == "10.0.2.2") return true
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        if (parts.size == 4) {
            if (parts[0] == 10) return true
            if (parts[0] == 192 && parts[1] == 168) return true
            if (parts[0] == 172 && parts[1] in 16..31) return true
            if (parts[0] == 100 && parts[1] in 64..127) return true
        }
        return false
    }
}
