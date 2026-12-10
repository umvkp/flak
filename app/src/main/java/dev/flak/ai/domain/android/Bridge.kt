package dev.flak.ai.domain.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Connects tool execution (which runs in the engine, off the UI) with the visible Activity:
 * activity results, runtime permissions and intents. Holds only a weak reference to the Activity,
 * cleared in onDestroy, so no Activity is ever leaked.
 */
@Singleton
class ActivityBridge @Inject constructor(@ApplicationContext private val context: Context) {
    /** FlaK's windows in the order they opened: «Поділитися» opens a second one over the first (BGA-01). */
    private val windows = java.util.concurrent.CopyOnWriteArrayList<WeakReference<ComponentActivity>>()
    private val keys = AtomicInteger()

    /** The newest window still open. */
    private val activity: ComponentActivity? get() = windows.lastOrNull { it.get()?.isFinishing == false }?.get()

    fun attach(a: ComponentActivity) {
        windows.removeIf { it.get() == null || it.get() === a }
        windows += WeakReference(a)
        // BGA-04 (audit 9.5.0): a launch whose window was recreated (a rotation) is registered again under its own key on the new one,
        // which the system hands the result to: the photo taken in landscape was deleted as «no photo».
        val carried = synchronized(waiting) { recreated.toList().also { recreated.clear() } }
        carried.forEach { p ->
            synchronized(waiting) { waiting[p.result] = a }
            @Suppress("UNCHECKED_CAST")
            var again: androidx.activity.result.ActivityResultLauncher<Any?>? = null
            again = a.activityResultRegistry.register(p.key, p.contract as ActivityResultContract<Any?, Any?>) { value ->
                p.result.complete(value); again?.unregister()
            }
        }
    }

    fun detach(a: ComponentActivity) {
        windows.removeIf { it.get() == null || it.get() === a }
        synchronized(waiting) {
            if (a.isChangingConfigurations) {
                // Recreated, not closed: the launch waits for the new window (BGA-04).
                waiting.filterValues { it === a }.keys.forEach { d -> keyOf[d]?.let { recreated += it }; waiting -= d }
                return
            }
            // Results registered on a destroyed Activity never arrive; release the tool calls waiting on it.
            waiting.filterValues { it === a }.keys.forEach { it.completeExceptionally(ActivityGone()); waiting -= it }
        }
    }

    private class Pending(val key: String, val contract: ActivityResultContract<*, *>, val result: CompletableDeferred<Any?>)
    private val keyOf = mutableMapOf<CompletableDeferred<*>, Pending>()
    private val recreated = mutableListOf<Pending>()

    private class ActivityGone : Exception("Activity closed before the result arrived")

    private val waiting = mutableMapOf<CompletableDeferred<*>, ComponentActivity>()

    fun window(): android.view.Window? = activity?.window

    val hasActivity: Boolean
        get() = activity != null

    /**
     * Unit tests have no FlaK window yet start screens through the application (Robolectric records them); on a phone Android blocks
     * a screen started with no window of FlaK's (BGA-10), so this stays false there.
     */
    @androidx.annotation.VisibleForTesting internal var windowlessStarts = false

    /** Tests answer a launched contract here (a unit test has no Activity to launch the camera on); null launches as usual. */
    internal var answer: ((ActivityResultContract<*, *>, Any?) -> Any?)? = null

    /** Launches [contract] on the visible Activity and suspends until its result; null if no UI. */
    suspend fun <I, O> launch(contract: ActivityResultContract<I, O>, input: I): O? {
        @Suppress("UNCHECKED_CAST")
        answer?.let { return it(contract, input) as O? }
        // No visible UI: nothing to launch (checked before touching the main thread).
        if (activity == null) return null
        return withContext(Dispatchers.Main) {
            val a = activity ?: return@withContext null
            val result = CompletableDeferred<Any?>()
            val key = "flak-action-${keys.incrementAndGet()}"
            synchronized(waiting) { waiting[result] = a; keyOf[result] = Pending(key, contract, result) }
            val launcher = a.activityResultRegistry.register(key, contract) { result.complete(it) }
            try {
                launcher.launch(input)
                @Suppress("UNCHECKED_CAST")
                result.await() as O?
            } catch (e: ActivityGone) {
                null
            } catch (e: android.content.ActivityNotFoundException) {
                null
            } finally {
                synchronized(waiting) { waiting -= result; keyOf -= result }
                launcher.unregister()
            }
        }
    }

    fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    /** Requests a runtime permission only at the moment a capability needs it. */
    suspend fun ensurePermission(permission: String): Boolean {
        if (granted(permission)) return true
        return launch(ActivityResultContracts.RequestPermission(), permission) == true
    }

    /** Starts an external screen (dialer, clock, maps…). Uses the Activity when visible. */
    fun start(intent: Intent) {
        val a = activity
        if (a != null) a.startActivity(intent) else context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun resolves(intent: Intent): Boolean = intent.resolveActivity(context.packageManager) != null
}

/** One pending device action awaiting the user's decision in the confirmation sheet. */
data class PendingConfirmation(val id: Int, val title: String, val detail: String, val confirmLabel: String, val risk: ActionRisk, val requester: String)

/**
 * Outcome of one confirmation request. Only [DECLINED] is a user decision against the action (an
 * explicit tap on Cancel); [UI_UNAVAILABLE] and [TIMED_OUT] mean nobody decided and must never be
 * reported as "the user cancelled".
 */
enum class ConfirmationDecision { CONFIRMED, DECLINED, UI_UNAVAILABLE, TIMED_OUT }

/**
 * User control over side-effect actions — not content moderation. The engine suspends until the
 * user taps Confirm/Cancel in the sheet the shell shows for [pending]. Until then the request is
 * pending: a sheet dismissal, a second request or a missing window never count as Cancel.
 */
@Singleton
class ConfirmationGate @Inject constructor(private val bridge: ActivityBridge, private val visibility: dev.flak.ai.domain.background.AppVisibility) {
    private val _pending = MutableStateFlow<PendingConfirmation?>(null)
    val pending = _pending.asStateFlow()
    private var answer: CompletableDeferred<ConfirmationDecision>? = null
    private var displayed: CompletableDeferred<Unit>? = null
    private val ids = AtomicInteger()

    /** One sheet at a time: a second request waits instead of silently cancelling the first. */
    private val serial = Mutex()

    /** Tests (and headless runs) may pre-answer; null means ask the user. */
    @Volatile var autoAnswer: Boolean? = null

    /** While the app is visible, the sheet must report itself displayed within this window. */
    @Volatile var displayTimeoutMs: Long = 15_000

    /** Upper bound for an undecided request; it then ends as "no decision", not "cancelled". */
    @Volatile var decisionTimeoutMs: Long = 10 * 60_000L

    suspend fun confirm(title: String, detail: String, confirmLabel: String, risk: ActionRisk, requester: String): Boolean =
        request(title, detail, confirmLabel, risk, requester) == ConfirmationDecision.CONFIRMED

    suspend fun request(title: String, detail: String, confirmLabel: String, risk: ActionRisk, requester: String): ConfirmationDecision {
        // A scheduled (unattended) run: nobody is there to decide, and nothing decides for the user.
        if (kotlinx.coroutines.currentCoroutineContext()[dev.flak.ai.domain.agent.UnattendedRun] != null)
            return ConfirmationDecision.UI_UNAVAILABLE.also { log("UI_UNAVAILABLE", "unattended run") }
        autoAnswer?.let { return if (it) ConfirmationDecision.CONFIRMED else ConfirmationDecision.DECLINED }
        return serial.withLock { ask(title, detail, confirmLabel, risk, requester) }
    }

    private suspend fun ask(title: String, detail: String, confirmLabel: String, risk: ActionRisk, requester: String): ConfirmationDecision {
        // Without any Activity nobody can be asked: an internal condition, never a user decision.
        if (!bridge.hasActivity) return ConfirmationDecision.UI_UNAVAILABLE.also { log("UI_UNAVAILABLE", "no activity") }
        val decision = CompletableDeferred<ConfirmationDecision>()
        val shown = CompletableDeferred<Unit>()
        val request = PendingConfirmation(ids.incrementAndGet(), title, detail, confirmLabel, risk, requester)
        synchronized(this) {
            answer = decision
            displayed = shown
            _pending.value = request
        }
        log("REQUESTED", "id=${request.id}")
        return try {
            coroutineScope {
                // Once the app is on screen the sheet must appear; if it never does, that is an app
                // error reported as such (not a silent cancel and not an endless wait).
                val watchdog = launch {
                    visibility.visible.first { it }
                    if (withTimeoutOrNull(displayTimeoutMs) { shown.await() } == null) {
                        log("UI_UNAVAILABLE", "id=${request.id} sheet not displayed")
                        decision.complete(ConfirmationDecision.UI_UNAVAILABLE)
                    }
                }
                val result = withTimeoutOrNull(decisionTimeoutMs) { decision.await() } ?: ConfirmationDecision.TIMED_OUT
                watchdog.cancel()
                log(result.name, "id=${request.id}")
                result
            }
        } finally {
            synchronized(this) {
                if (answer === decision) {
                    answer = null
                    displayed = null
                    _pending.value = null
                }
            }
        }
    }

    /** The confirmation sheet for [id] is on screen. */
    fun shown(id: Int) {
        synchronized(this) { if (_pending.value?.id == id) displayed?.complete(Unit) }
    }

    /** An explicit tap: Confirm ([allowed] = true) or Cancel ([allowed] = false). */
    fun respond(id: Int, allowed: Boolean) {
        synchronized(this) {
            if (_pending.value?.id == id) answer?.complete(if (allowed) ConfirmationDecision.CONFIRMED else ConfirmationDecision.DECLINED)
        }
    }

    private fun log(what: String, detail: String) = dev.flak.ai.domain.background.JobLog.event("ACTION_CONFIRMATION_$what", detail = detail)
}
