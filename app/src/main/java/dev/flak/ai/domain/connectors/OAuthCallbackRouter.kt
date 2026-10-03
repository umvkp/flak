package dev.flak.ai.domain.connectors

import android.net.Uri
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Receives OAuth 2.0 redirect callbacks (Custom Tab → FLAK) and fans them out to anyone who
 * started a flow. The router exists so the deep-link in `MainActivity` stays decoupled from the
 * connector's view-model lifecycle: the activity broadcasts the URI, and the active screen's
 * view-model collects it via [events].
 *
 * We use a SharedFlow (not StateFlow) because callbacks are point-in-time: the active flow is
 * a single observer (the screen that started it), and a buffered replay is enough to recover
 * from a process-death cold start mid-OAuth.
 */
@Singleton
class OAuthCallbackRouter @Inject constructor() {
    private val _events = MutableSharedFlow<Uri>(replay = 1, extraBufferCapacity = 2)
    val events: SharedFlow<Uri> = _events.asSharedFlow()

    fun handleCallback(uri: Uri) {
        _events.tryEmit(uri)
    }
}
