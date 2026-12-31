package com.circlelens.app.service

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe generation gate preventing stale launches after dismiss/hide/re-show
 * and preventing duplicate launches within the same session generation.
 */
internal class SessionLaunchGate {
    private val generation = AtomicLong(0L)
    private val launched = AtomicBoolean(false)

    fun beginSession(): Long {
        launched.set(false)
        return generation.incrementAndGet()
    }

    fun acquireToken(): Long = generation.get()

    fun isTokenCurrent(token: Long): Boolean = generation.get() == token

    fun tryCommitLaunch(token: Long): Boolean {
        if (generation.get() != token) return false
        return launched.compareAndSet(false, true) && generation.get() == token
    }

    fun cancelActive() {
        generation.incrementAndGet()
        launched.set(false)
    }
}
