package dev.flak.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** RR-16 / INV-E01: a slow generator gets its own slice of the image eval and never runs the whole job out. */
class EvalTimeGuardTest {
    @Test fun aSlowModelStopsAtItsSliceAndTheNextStartsFresh() {
        var now = 0L
        val guard = EvalTimeGuard(perModelMs = 7 * 60_000L) { now }
        assertTrue(guard.mayRun("qwen/slow"))
        now += 6 * 60_000L
        assertTrue(guard.mayRun("qwen/slow"))
        now += 2 * 60_000L
        assertFalse("past its 7 minutes", guard.mayRun("qwen/slow"))
        assertTrue("the next model has its own slice", guard.mayRun("bytedance-seed/seedream-5-5"))
        now += 6 * 60_000L
        assertTrue(guard.mayRun("bytedance-seed/seedream-5-5"))
    }
}
