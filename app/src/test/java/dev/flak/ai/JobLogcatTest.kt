package dev.flak.ai

import dev.flak.ai.domain.background.JobLog
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLog

/**
 * CHAT-02 (the user, 2026-10-22, main chat audit: «секрети й службові дані не потрапляють до логів або тексту помилок»). A handled
 * failure went to logcat with its exception, and logcat printed the exception's message — a provider's error text, a prompt it
 * quoted, a path — although the exported log already kept it out. Logcat gets the event, the exception class and where it was
 * thrown, never the message.
 */
@RunWith(RobolectricTestRunner::class)
class JobLogcatTest {
    @Test fun aHandledFailureReachesLogcatWithoutItsMessage() {
        ShadowLog.clear()
        JobLog.warn("BACKGROUND_SUMMARY_FAILED", "chat=1", IllegalStateException("provider said: SECRET user text"))
        JobLog.error("CANCELLED_IMAGE_CLEANUP_FAILED", error = java.io.IOException("path /data/SECRET", RuntimeException("SECRET cause")))
        val logs = ShadowLog.getLogsForTag("FlaK")
        assertEquals(2, logs.size)
        val printed = logs.joinToString("\n") { it.msg + (it.throwable?.let { t -> "\n" + android.util.Log.getStackTraceString(t) } ?: "") }
        assertFalse(printed, printed.contains("SECRET"))
        assertTrue(printed, logs[0].msg.contains("BACKGROUND_SUMMARY_FAILED chat=1 IllegalStateException"))
        assertTrue("where it was thrown stays: $printed", logs[0].msg.contains("JobLogcatTest.aHandledFailureReachesLogcatWithoutItsMessage"))
    }
}
