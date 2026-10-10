package dev.flak.ai

import dev.flak.ai.domain.background.JobLog
import org.junit.Assert.*
import org.junit.Test

/**
 * Handled failures (background summary, cleanups, an unavailable verifier) went to logcat only, so the
 * exported job log never showed them next to the job they belong to. They are in it now, with the event
 * name, detail and exception class — never the exception message, which can carry provider text.
 */
class JobLogTest {
    @Test fun handledFailuresReachTheExportedLogWithoutTheirMessage() {
        val before = JobLog.events.size
        JobLog.warn("BACKGROUND_SUMMARY_FAILED", "chat=1", IllegalStateException("provider said: SECRET user text"))
        JobLog.error("CANCELLED_IMAGE_CLEANUP_FAILED", error = java.io.IOException("path /data/SECRET"))
        val added = JobLog.events.drop(before)
        assertEquals(listOf("WARN BACKGROUND_SUMMARY_FAILED chat=1 IllegalStateException", "ERROR CANCELLED_IMAGE_CLEANUP_FAILED IOException"), added)
        assertTrue("no exception message", added.none { it.contains("SECRET") })
    }
}
