package dev.flak.ai

import dev.flak.ai.domain.MAX_ATTACHMENT_FILE_BYTES
import dev.flak.ai.domain.readBounded
import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

/**
 * DEV.15 Task 11: the single-file attachment cap moved from 20 MB to 100 MB and was centralized
 * into one constant ([MAX_ATTACHMENT_FILE_BYTES]) referenced by every enforcement point (chat
 * attachments, Character/Agent references, project file ingestion, instruction import, the
 * file-picker device action). These pin the boundary logic itself — with a tiny synthetic limit,
 * so most of this runs instantly — plus the real constant's two edges, without allocating more
 * than one real ~100 MB buffer at a time (the 2 GB test heap comfortably fits that).
 */
class DocumentsTest {
    @Test
    fun canonicalLimitIs100Mebibytes() {
        assertEquals(100 * 1024 * 1024, MAX_ATTACHMENT_FILE_BYTES)
    }

    @Test
    fun readBoundedAcceptsExactlyAtTheLimitAndRejectsOneByteOver() {
        val limit = 10
        assertEquals(limit, ByteArrayInputStream(ByteArray(limit)).readBounded(limit).size)
        val over = runCatching { ByteArrayInputStream(ByteArray(limit + 1)).readBounded(limit) }.exceptionOrNull()
        assertTrue(over is IllegalArgumentException)
    }

    @Test
    fun aFileJustAboveTheOldTwentyMegabyteCeilingIsNowAccepted() {
        // Below the old 20 MB ceiling: was always accepted, still is.
        val underOld = 19 * 1024 * 1024
        assertEquals(underOld, ByteArrayInputStream(ByteArray(underOld)).readBounded(MAX_ATTACHMENT_FILE_BYTES).size)
        // Just above the OLD 20 MB limit: used to be rejected outright, must now be accepted.
        val justAboveOld = 20 * 1024 * 1024 + 1
        assertEquals(justAboveOld, ByteArrayInputStream(ByteArray(justAboveOld)).readBounded(MAX_ATTACHMENT_FILE_BYTES).size)
    }

    @Test
    fun exactlyAtTheNewLimitIsAcceptedAndOneByteOverIsRejected() {
        assertEquals(MAX_ATTACHMENT_FILE_BYTES, ByteArrayInputStream(ByteArray(MAX_ATTACHMENT_FILE_BYTES)).readBounded(MAX_ATTACHMENT_FILE_BYTES).size)
        val over = runCatching { ByteArrayInputStream(ByteArray(MAX_ATTACHMENT_FILE_BYTES + 1)).readBounded(MAX_ATTACHMENT_FILE_BYTES) }.exceptionOrNull()
        assertTrue(over is IllegalArgumentException)
    }
}
