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
import kotlinx.coroutines.withContext

/**
 * Connects tool execution (which runs in the engine, off the UI) with the visible Activity:
 * activity results, runtime permissions and intents. Holds only a weak reference to the Activity,
 * cleared in onDestroy, so no Activity is ever leaked.
 */
@Singleton
class ActivityBridge @Inject constructor(@ApplicationContext private val context: Context) {
    private var activity = WeakReference<ComponentActivity>(null)
    private val keys = AtomicInteger()

    fun attach(a: ComponentActivity) {
        activity = WeakReference(a)
    }

    fun detach(a: ComponentActivity) {
        if (activity.get() === a) activity = WeakReference(null)
        // Results registered on a destroyed Activity never arrive; release the waiting tool calls.
        synchronized(waiting) {
            waiting.forEach { it.completeExceptionally(ActivityGone()) }
            waiting.clear()
        }
    }

    private class ActivityGone : Exception("Activity closed before the result arrived")

    private val waiting = mutableSetOf<CompletableDeferred<*>>()

    fun window(): android.view.Window? = activity.get()?.takeIf { !it.isFinishing }?.window

    val hasActivity: Boolean
        get() = activity.get()?.isFinishing == false

    /** Launches [contract] on the visible Activity and suspends until its result; null if no UI. */
    suspend fun <I, O> launch(contract: ActivityResultContract<I, O>, input: I): O? {
        // No visible UI: nothing to launch (checked before touching the main thread).
        if (activity.get()?.takeIf { !it.isFinishing } == null) return null
        return withContext(Dispatchers.Main) {
            val a = activity.get()?.takeIf { !it.isFinishing } ?: return@withContext null
            val result = CompletableDeferred<O>()
            synchronized(waiting) { waiting += result }
            val launcher = a.activityResultRegistry.register("flak-action-${keys.incrementAndGet()}", contract) { result.complete(it) }
            try {
                launcher.launch(input)
                result.await()
            } catch (e: ActivityGone) {
                null
            } catch (e: android.content.ActivityNotFoundException) {
                null
            } finally {
                synchronized(waiting) { waiting -= result }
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
        val a = activity.get()?.takeIf { !it.isFinishing }
        if (a != null) a.startActivity(intent) else context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun resolves(intent: Intent): Boolean = intent.resolveActivity(context.packageManager) != null
}

/** One pending device action awaiting the user's decision in the confirmation sheet. */
data class PendingConfirmation(val id: Int, val title: String, val detail: String, val confirmLabel: String, val risk: ActionRisk, val requester: String)

/**
 * User control over side-effect actions — not content moderation. The engine suspends until the
 * user taps Confirm/Cancel in the sheet the shell shows for [pending].
 */
@Singleton
class ConfirmationGate @Inject constructor(private val bridge: ActivityBridge) {
    private val _pending = MutableStateFlow<PendingConfirmation?>(null)
    val pending = _pending.asStateFlow()
    private var answer: CompletableDeferred<Boolean>? = null
    private val ids = AtomicInteger()

    /** Tests (and headless runs) may pre-answer; null means ask the user. */
    @Volatile var autoAnswer: Boolean? = null

    suspend fun confirm(title: String, detail: String, confirmLabel: String, risk: ActionRisk, requester: String): Boolean {
        autoAnswer?.let { return it }
        // Without a visible UI nobody can confirm, so a side-effect action never runs silently.
        if (!bridge.hasActivity) return false
        val deferred = CompletableDeferred<Boolean>()
        synchronized(this) {
            answer?.complete(false)
            answer = deferred
            _pending.value = PendingConfirmation(ids.incrementAndGet(), title, detail, confirmLabel, risk, requester)
        }
        return try {
            deferred.await()
        } finally {
            synchronized(this) { if (answer === deferred) { answer = null; _pending.value = null } }
        }
    }

    fun respond(id: Int, allowed: Boolean) {
        synchronized(this) {
            if (_pending.value?.id == id) answer?.complete(allowed)
        }
    }
}
