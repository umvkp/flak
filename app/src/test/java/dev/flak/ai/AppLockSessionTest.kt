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
    @Test fun aSecureDeviceStillRequiresThePrompt() {
        assertTrue(AppLockSession.needsPrompt(deviceSecure = true))
        assertFalse(AppLockSession.unlocked)
    }
    @Test fun noDeviceLockNeverLeavesTheUserOnTheLockedScreen() {
        // App lock on, device lock removed later: no credential exists to verify, so no prompt can appear.
        assertFalse(AppLockSession.needsPrompt(deviceSecure = false))
        assertTrue(AppLockSession.unlocked)
        // Once the device is secured again, an expired grace locks as before.
        AppLockSession.leave(1000); AppLockSession.returnToApp(1000 + AppLockSession.GRACE_MS)
        assertTrue(AppLockSession.needsPrompt(deviceSecure = true))
    }
    @Test fun backwardsClockFailsClosed() {
        AppLockSession.unlock(); AppLockSession.leave(1000); AppLockSession.returnToApp(999)
        assertFalse(AppLockSession.unlocked)
    }
}
