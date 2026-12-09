package dev.flak.ai.ui.images

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.Notices
import dev.flak.ai.data.Preferences
import dev.flak.ai.domain.ImageService
import dev.flak.ai.domain.NormalizedError
import dev.flak.ai.domain.normalized
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * The Images studio's picture requests. They belong to the app, not to a screen: the studio grid and
 * the full-screen viewer each have their own view model, and a request started from one must finish,
 * and show as being made, after that screen closes (SCR-02, audit 9.5.0).
 */
@Singleton
class StudioGenerations @Inject constructor(
    private val service: ImageService,
    private val prefs: Preferences,
    private val notices: Notices,
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _generating = MutableStateFlow(0)
    private val _error = MutableStateFlow<NormalizedError?>(null)
    private var job: Job? = null

    /** How many pictures are being made now; 0 when none. */
    val generating: StateFlow<Int> = _generating
    val error: StateFlow<NormalizedError?> = _error

    /** Starts one request unless one is running. [providerName] names the provider in an error. */
    fun start(prompt: String, parameters: String, references: List<Pair<String, String>>, raw: String, providerName: () -> String) {
        if (prompt.isBlank() || _generating.value > 0) return
        _error.value = null
        val count = runCatching { JSONObject(parameters).optInt("n", 1) }.getOrDefault(1).coerceIn(1, 10)
        _generating.value = count
        job = scope.launch {
            try {
                if (!dev.flak.ai.data.MediaModule.PHOTO.enabled(prefs.values.first())) return@launch
                val made = service.generate(prompt, references.map { it.second }, JSONObject(parameters.ifBlank { "{}" }), raw, lenient = false, referenceLabels = references.map { it.first })
                notices.post(if (made.size == 1) dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_ready_one) else dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_ready_many, made.size))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                _error.value = e.normalized(providerName())
            } finally {
                _generating.value = 0
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }
}
