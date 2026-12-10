package dev.flak.ai

import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.GenerationJob
import dev.flak.ai.data.Research
import dev.flak.ai.domain.background.Notifications
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationPrivacyTest {
    @Test fun allResultResearchReminderSummaryAndProgressNotificationsAreSecret() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        assertEquals(Notification.VISIBILITY_SECRET, Notifications.ongoing(app, emptyList()).visibility)
        Notifications.result(app, GenerationJob(conversationId = "private-chat", state = "COMPLETED"), "Private name", "Private answer")
        Notifications.researchResult(app, Research(question = "Private query", providerId = "p", model = "m", summary = "Private summary"))
        dev.flak.ai.domain.android.Reminders.show(app, "Private reminder", "Private content")
        assertTrue(manager.activeNotifications.size >= 3)
        manager.activeNotifications.forEach {
            assertEquals("Notification ${it.id} exposed on lockscreen", Notification.VISIBILITY_SECRET, it.notification.visibility)
            assertNull("No public version may leak title or preview", it.notification.publicVersion)
        }
        manager.cancelAll()
    }

    /** DAT-10 (audit 9.5.0; the owner, 2026-12-08): with the app lock on, nothing of her shows — no name, words or Reply. */
    @Test fun withTheAppLockOnANotificationShowsOnlyThatSomethingCame() {
        val app = ApplicationProvider.getApplicationContext<android.app.Application>()
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.cancelAll()
        Notifications.appLocked = true
        try {
            Notifications.result(app, GenerationJob(conversationId = "locked-chat", state = "COMPLETED"), "Оля", "Приватна відповідь", null)
            Notifications.researchResult(app, Research(question = "Приватне питання", providerId = "p", model = "m", summary = "Приватний підсумок"))
            manager.activeNotifications.forEach { n ->
                val extras = n.notification.extras
                val shown = listOf(Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_BIG_TEXT).joinToString(" ") { extras.getCharSequence(it)?.toString().orEmpty() }
                assertFalse(shown, shown.contains("Оля") || shown.contains("Приватн"))
                assertTrue("no Reply: ${n.notification.actions?.size}", n.notification.actions.isNullOrEmpty())
            }
        } finally {
            Notifications.appLocked = false
            manager.cancelAll()
        }
    }
}
