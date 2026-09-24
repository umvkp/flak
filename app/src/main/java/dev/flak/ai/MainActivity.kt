package dev.flak.ai

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import dagger.hilt.android.AndroidEntryPoint
import dev.flak.ai.data.Session
import dev.flak.ai.domain.android.ActivityBridge
import dev.flak.ai.domain.background.AppVisibility
import dev.flak.ai.domain.background.JobLog
import dev.flak.ai.domain.background.Notifications
import javax.inject.Inject
import dev.flak.ai.ui.shell.FlakApp

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var bridge: ActivityBridge
    @Inject lateinit var visibility: AppVisibility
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
}
