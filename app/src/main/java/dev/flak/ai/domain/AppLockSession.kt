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

    fun leave(now: Long = SystemClock.elapsedRealtime()) { leftAt = now }

    fun returnToApp(now: Long = SystemClock.elapsedRealtime()) {
        if (leftAt != 0L && (now < leftAt || now - leftAt >= GRACE_MS)) lock()
        else leftAt = 0L
    }
}
