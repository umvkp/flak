package dev.flak.ai.domain

import android.os.SystemClock

/** Process-local unlock state. A new process always starts locked when app lock is enabled. */
object AppLockSession {
    const val GRACE_MS = 3 * 60 * 1000L

    var unlocked: Boolean = false
        private set
    private var leftAt: Long = 0L

    fun unlock() { unlocked = true; leftAt = 0L }

    fun lock() { unlocked = false; leftAt = 0L }

    /**
     * Whether the system unlock prompt must be shown. With no device lock (removed after App lock
     * was turned on) there is no credential to verify: the prompt never appears, and the locked
     * screen used to stay forever, with Settings out of reach and Clear data the only way out. The
     * session opens instead; the setting stays on and applies again once a device lock exists.
     */
    fun needsPrompt(deviceSecure: Boolean): Boolean {
        if (!deviceSecure) unlock()
        return deviceSecure && !unlocked
    }

    fun leave(now: Long = SystemClock.elapsedRealtime()) { leftAt = now }

    fun returnToApp(now: Long = SystemClock.elapsedRealtime()) {
        if (leftAt != 0L && (now < leftAt || now - leftAt >= GRACE_MS)) lock()
        else leftAt = 0L
    }
}
