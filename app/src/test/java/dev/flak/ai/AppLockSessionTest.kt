package dev.flak.ai

import dev.flak.ai.domain.AppLockSession
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class AppLockSessionTest {
    @Before fun reset() = AppLockSession.lock()
    @Test fun coldProcessStartsLocked() { assertFalse(AppLockSession.unlocked) }
    @Test fun gracePreservesUnlock() {
        AppLockSession.unlock(); AppLockSession.leave(1000)
        AppLockSession.returnToApp(1000 + AppLockSession.GRACE_MS - 1)
        assertTrue(AppLockSession.unlocked)
    }
    @Test fun expiryRequiresAuthentication() {
        AppLockSession.unlock(); AppLockSession.leave(1000)
        AppLockSession.returnToApp(1000 + AppLockSession.GRACE_MS)
        assertFalse(AppLockSession.unlocked)
    }
    @Test fun backwardsClockFailsClosed() {
        AppLockSession.unlock(); AppLockSession.leave(1000); AppLockSession.returnToApp(999)
        assertFalse(AppLockSession.unlocked)
    }
}
