package dev.flak.ai

import android.content.Intent
import android.content.Context
import android.app.ActivityManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.content.edit
import dagger.hilt.android.AndroidEntryPoint
import dev.flak.ai.data.Session
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.domain.android.ActivityBridge
import dev.flak.ai.domain.background.AppVisibility
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.domain.background.GenerationRuntime
import javax.inject.Inject
import dev.flak.ai.ui.shell.FlakApp

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLanguageSettings.localizedContext(newBase))
    }
    @Inject lateinit var bridge: ActivityBridge
    @Inject lateinit var visibility: AppVisibility
    @Inject lateinit var generationRuntime: GenerationRuntime
    @Inject lateinit var session: Session

    override fun onDestroy() {
        bridge.detach(this)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) recordLastProcessExit()
        bridge.attach(this)
        // A notification tap on a fresh process: open that chat (not after a configuration change).
        if (savedInstanceState == null) handle(intent)
        setContent { FlakApp() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
    }

    override fun onStart() {
        super.onStart()
        visibility.started()
    }

    override fun onStop() {
        visibility.stopped()
        if (!isChangingConfigurations) generationRuntime.ensureBackgroundService()
        super.onStop()
    }

    /** Result notification → the conversation it belongs to, scrolled to the generated result. */
    private fun handle(intent: Intent?) {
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
