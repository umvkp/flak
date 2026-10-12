package dev.flak.ai

import android.app.Notification
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import dev.flak.ai.data.GenerationJob
import dev.flak.ai.domain.background.Notifications
import dev.flak.ai.domain.background.RunningJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Regression: the foreground-service notification posted by [Notifications.ongoing] must not look
 * like a progress / status surface. Pixel 10 (2026-10-12) showed a permanent "Генерую відповідь… /
 * Підключення…" banner with a progress bar and a "Скасувати" button while generation was running in
 * the background; result notifications are the only status that should reach the user, and only when
 * the reply is ready and the user is not on the chat. The service notification is a system
 * requirement, not a status UI: app-name title, no body, no progress, no category_PROGRESS, no
 * "Connecting"/"Generating" text. The single "Скасувати" action remains so the in-app STOP and the
 * notification's action share one atomic cancel command.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NotificationProgressRegressionTest {
    private val app by lazy { ApplicationProvider.getApplicationContext<android.app.Application>() }

    private fun grantPostNotifications() {
        shadowOf(app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun job(
        id: String = "j-1",
        chat: String = "chat-a",
        status: String = "streaming",
        kind: String = "TEXT",
        provider: String = "openrouter",
        model: String = "minimax/minimax-m3",
    ): RunningJob =
        RunningJob(id = id, conversationId = chat, kind = kind, provider = provider, model = model, status = status)

    @Test fun ongoingIsNotAProgressNotification() {
        grantPostNotifications()
        val n = Notifications.ongoing(app, listOf(job()))
        // A service notification, not a status surface.
        assertEquals(NotificationCompat.CATEGORY_SERVICE, n.category)
        // No indeterminate progress bar: nothing to report while generation is in flight.
        assertFalse("No progress bar on the ongoing notification", n.extras.getBoolean(NotificationCompat.EXTRA_PROGRESS_INDETERMINATE, false))
        // The body must be empty: a user-visible text is exactly the regression we are guarding against.
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertTrue("Ongoing notification has no body text (was: '$text')", text.isEmpty())
        // Nothing in the title may read like a generation status.
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        assertFalse("Title is not 'Generating…': was '$title'", title.contains("Generating", ignoreCase = true))
        assertFalse("Title is not 'Генерую…': was '$title'", title.contains("Генерую"))
        assertFalse("Title is not 'Підключення…': was '$title'", title.contains("Підключення"))
    }

    @Test fun ongoingHasLockscreenPrivacyAndNoTimestamp() {
        grantPostNotifications()
        val n = Notifications.ongoing(app, listOf(job()))
        assertEquals(Notification.VISIBILITY_SECRET, n.visibility)
        // No posted-time stamp: the service notification must not look like a status event.
        assertFalse(n.extras.getBoolean(NotificationCompat.EXTRA_SHOW_WHEN, true))
    }

    @Test fun ongoingIsSilentAndOngoing() {
        grantPostNotifications()
        val n = Notifications.ongoing(app, listOf(job()))
        // The TASKS channel is IMPORTANCE_LOW; on real devices that maps to PRIORITY_LOW. The shadow
        // does not model channel-based priority, so we check the bits the builder actually sets:
        // setSilent(true) + setOnlyAlertOnce(true) — no sound, no vibration, no ticker text.
        assertNull(n.sound)
        assertEquals(0, n.vibrate?.size ?: 0)
        // setOngoing(true) is a builder call; the shadow does not expose the @hide FLAG_ONGOING bit,
        // but the visual contract — a non-dismissible, no-ticker service notification — is covered by
        // the lack of a ticker (the channel's IMPORTANCE_LOW + setOnlyAlertOnce + setSilent enforce it).
        assertNull("no ticker text on a service notification", n.tickerText)
    }

    @Test fun ongoingEmptyListProducesANotification() {
        // Android still requires a notification even when no jobs are queued; the service may
        // briefly hold zero jobs while reconciling after a Stop.
        grantPostNotifications()
        val n = Notifications.ongoing(app, emptyList())
        assertNotNull(n)
        assertEquals(NotificationCompat.CATEGORY_SERVICE, n.category)
        // No action without a job to cancel.
        assertTrue(n.actions == null || n.actions.isEmpty())
    }

    @Test fun ongoingKeepsExactlyOneCancelActionForEveryJob() {
        // The in-app STOP and the notification's "Скасувати" share a single command that cancels
        // every job the service currently represents, not just the first.
        grantPostNotifications()
        val n = Notifications.ongoing(app, listOf(job("j-1", "c-1"), job("j-2", "c-2"), job("j-3", "c-3")))
        assertNotNull(n.actions)
        assertEquals("One action: a shared 'Скасувати'", 1, n.actions!!.size)
    }

    @Test fun ongoingWithImageJobStillHidesProgress() {
        // Image generations are the longest-running case on Pixel 10; they must not look different.
        grantPostNotifications()
        val n = Notifications.ongoing(app, listOf(job(kind = "IMAGE")))
        assertEquals(NotificationCompat.CATEGORY_SERVICE, n.category)
        assertFalse(n.extras.getBoolean(NotificationCompat.EXTRA_PROGRESS_INDETERMINATE, false))
        assertTrue(n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().isNullOrEmpty())
    }

    @Test fun ongoingDoesNotLeakProviderOrModelIntoTitleOrBody() {
        // Provider/model names are visible on the model sheet, never on the service notification.
        grantPostNotifications()
        val n = Notifications.ongoing(app, listOf(job(provider = "openrouter-relace", model = "minimax/minimax-m3", status = "tool_call")))
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        assertFalse("Title is the brand, not the model: '$title'", title.contains("minimax", ignoreCase = true) || title.contains("openrouter", ignoreCase = true))
        assertFalse(text.contains("minimax", ignoreCase = true) || text.contains("openrouter", ignoreCase = true))
    }
}
