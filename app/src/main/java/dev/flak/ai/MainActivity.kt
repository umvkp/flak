package dev.flak.ai

import android.content.Intent
import android.content.Context
import android.app.ActivityManager
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.content.edit
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dagger.hilt.android.AndroidEntryPoint
import dev.flak.ai.data.Session
import dev.flak.ai.data.Preferences
import dev.flak.ai.data.ThemeRepository
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.domain.android.ActivityBridge
import dev.flak.ai.domain.background.AppVisibility
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.domain.background.GenerationRuntime
import dev.flak.ai.domain.AppLockSession
import javax.inject.Inject
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import dev.flak.ai.ui.shell.FlakApp
import dev.flak.ai.ui.theme.FlakTheme

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageSettings.localizedContext(newBase))
    }
    @Inject lateinit var bridge: ActivityBridge
    @Inject lateinit var visibility: AppVisibility
    @Inject lateinit var generationRuntime: GenerationRuntime
    @Inject lateinit var session: Session
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var themes: ThemeRepository
    private var lockEnabled by mutableStateOf<Boolean?>(null)
    private var unlocked by mutableStateOf(false)
    private var promptVisible = false
    private var unlockSignal: CancellationSignal? = null
    private val pendingIntents = ArrayDeque<Intent>()

    override fun onDestroy() {
        unlockSignal?.cancel()
        visibility.activityDestroyed(System.identityHashCode(this), isChangingConfigurations)
        bridge.detach(this)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        // Android 12+ draws the splash (the FlaK mark on white or black, styles.xml): it fades into the app instead of
        // cutting to it. The system's animator scale applies, so «animations off» ends it at once.
        if (Build.VERSION.SDK_INT >= 31)
            splash.setOnExitAnimationListener { provider ->
                provider.view.animate().alpha(0f).setDuration(180L).withEndAction { provider.remove() }.start()
            }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) recordLastProcessExit()
        bridge.attach(this)
        // A notification tap on a fresh process: open that chat only once app lock state allows it.
        if (savedInstanceState == null) {
            enqueueOrHandle(intent)
        } else {
            val saved = if (Build.VERSION.SDK_INT >= 33) savedInstanceState.getParcelableArrayList(STATE_PENDING_INTENTS, Intent::class.java)
            else @Suppress("DEPRECATION") savedInstanceState.getParcelableArrayList(STATE_PENDING_INTENTS)
            saved?.filter(::isActionable)?.let { pendingIntents.addAll(it) }
        }
        setContent {
            val appearance by remember {
                combine(preferences.values, themes.themes) { settings, installed ->
                    val requested = settings["palette"] ?: "Default"
                    val available = dev.flak.ai.domain.theme.BuiltinThemes.isBuiltin(requested) || requested in installed
                    val selected = if (available) requested else "Default"
                    Triple(settings["theme"] ?: "System", settings["dynamic"] == "true", selected to installed[selected])
                }
            }.collectAsState(initial = Triple("System", false, "Default" to null))
            val appState = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            when (lockEnabled) {
                // Until the lock setting is read nothing of the app is shown (no content before the lock).
                null -> FlakTheme(appearance.first, appearance.second, appearance.third.first, appearance.third.second) {
                    Surface(Modifier.fillMaxSize().testTag("app-starting"), color = MaterialTheme.colorScheme.background) {}
                }
                // SCR-15 (audit 9.5.0): the app's saved state (its screen, its back stack, what was typed) waits under the lock and comes
                // back with the unlock; it went out of composition, and FlaK came back on the chat with the editor's text lost.
                true -> if (unlocked) appState.SaveableStateProvider("flak") { FlakApp() } else FlakTheme(appearance.first, appearance.second, appearance.third.first, appearance.third.second) {
                    LockedScreen(::promptForUnlock)
                }
                false -> appState.SaveableStateProvider("flak") { FlakApp() }
            }
        }
        lifecycleScope.launch {
            preferences.values.collectLatest { settings ->
                val enabled = settings["appLockEnabled"] == "true"
                if (enabled && lockEnabled != true && lockEnabled != null) AppLockSession.lock()
                lockEnabled = enabled
                unlocked = !enabled || AppLockSession.unlocked
                if (enabled) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                flushPendingIntent()
                if (enabled && !unlocked && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) promptForUnlock()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        enqueueOrHandle(intent)
    }

    override fun onStart() {
        super.onStart()
        AppLockSession.returnToApp()
        unlocked = lockEnabled != true || AppLockSession.unlocked
        flushPendingIntent()
        visibility.activityStarted(System.identityHashCode(this))
        generationRuntime.onAppForeground()
    }

    override fun onResume() {
        super.onResume()
        generationRuntime.onAppForeground()
        if (lockEnabled == true && !unlocked) promptForUnlock()
    }

    override fun onStop() {
        promptVisible = false
        unlockSignal?.cancel()
        visibility.activityStopped(System.identityHashCode(this), isChangingConfigurations)
        if (!isChangingConfigurations) AppLockSession.leave()
        if (!isChangingConfigurations) generationRuntime.ensureBackgroundService()
        super.onStop()
    }

    private fun promptForUnlock() {
        if (lockEnabled != true || unlocked || promptVisible || isFinishing) return
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (!AppLockSession.needsPrompt(keyguard?.isDeviceSecure == true)) {
            JobLog.event("APP_LOCK_NO_DEVICE_LOCK")
            unlocked = AppLockSession.unlocked
            flushPendingIntent()
            return
        }
        promptVisible = true
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(getString(R.string.app_lock_title))
            .setSubtitle(getString(R.string.app_lock_hint))
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                } else setDeviceCredentialAllowed(true)
            }
            .build()
        val signal = CancellationSignal().also { unlockSignal = it }
        prompt.authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                promptVisible = false
                AppLockSession.unlock()
                unlocked = true
                flushPendingIntent()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                promptVisible = false
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (pendingIntents.isNotEmpty()) outState.putParcelableArrayList(STATE_PENDING_INTENTS, ArrayList(pendingIntents))
    }

    private fun isActionable(intent: Intent): Boolean =
        dev.flak.ai.domain.launch.Launches.parse(intent, packageName) != null ||
            (intent.action == Notifications.ACTION_OPEN_CHAT && !intent.getStringExtra(Notifications.EXTRA_CONVERSATION).isNullOrBlank())

    private fun enqueueOrHandle(intent: Intent?) {
        if (intent == null || !isActionable(intent)) return
        // BGA-07 (audit 9.5.0): reopened from Recents, the task's first intent comes again — a widget's camera, a share — and it made
        // another chat and draft. A launch is taken once, never from history.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0 && intent.action != Notifications.ACTION_OPEN_CHAT) return
        if (lockEnabled == true) {
            AppLockSession.returnToApp()
            unlocked = AppLockSession.unlocked
        }
        if (lockEnabled == false || (lockEnabled == true && unlocked)) handle(intent)
        else pendingIntents.addLast(intent)
    }

    private fun flushPendingIntent() {
        if (lockEnabled == false || (lockEnabled == true && unlocked)) {
            while (pendingIntents.isNotEmpty()) handle(pendingIntents.removeFirst())
        }
    }

    private companion object {
        private const val STATE_PENDING_INTENTS = "pending_intents"
    }

    /** Result notification → the conversation it belongs to, scrolled to the generated result; or a launch (LAUNCH-01). */
    private fun handle(intent: Intent?) {
        // LAUNCH-01: the widget, a launcher shortcut or another app's «Поділитися».
        dev.flak.ai.domain.launch.Launches.parse(intent, packageName)?.let { launch ->
            val kind = when (launch) {
                is dev.flak.ai.domain.launch.Launch.Open -> "Open"
                is dev.flak.ai.domain.launch.Launch.Character -> "Character"
                is dev.flak.ai.domain.launch.Launch.Shared -> "Shared"
            }
            JobLog.event("LAUNCH_REQUESTED", detail = kind)
            session.launch(launch)
            return
        }
        if (intent?.action != Notifications.ACTION_OPEN_CHAT) return
        val conversation = intent.getStringExtra(Notifications.EXTRA_CONVERSATION)?.takeIf { it.isNotBlank() } ?: return
        val message = intent.getStringExtra(Notifications.EXTRA_MESSAGE)
        JobLog.event("NOTIFICATION_OPENED", detail = "conversation=$conversation message=${message.orEmpty()}")
        session.openAt(conversation, message)
    }

    /** Record the OS reason for a prior app exit so a device STOP crash can be diagnosed. */
    private fun recordLastProcessExit() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val exit = getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(packageName, 0, 5).firstOrNull() ?: return
            val prefs = getSharedPreferences("flak_exit_diagnostics", MODE_PRIVATE)
            if (exit.timestamp <= prefs.getLong("last_logged", 0L)) return
            val detail = "reason=${exit.reason} status=${exit.status} importance=${exit.importance} at=${exit.timestamp}"
            android.util.Log.w("FlaK/Exit", detail)
            JobLog.event("PROCESS_EXIT", detail = detail)
            prefs.edit { putLong("last_logged", exit.timestamp) }
        }.onFailure { android.util.Log.w("FlaK", "Process exit reason unavailable", it) }
    }
}

@Composable
private fun LockedScreen(onUnlock: () -> Unit) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(R.string.app_lock_title), style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.app_lock_hint), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(24.dp))
            Button(onUnlock, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.app_lock_unlock)) }
        }
    }
}
