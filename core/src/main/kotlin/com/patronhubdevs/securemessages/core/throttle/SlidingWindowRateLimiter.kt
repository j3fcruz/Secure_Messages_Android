package com.patronhubdevs.securemessages.core.throttle

import com.patronhubdevs.securemessages.core.common.MillisClock

sealed interface RateDecision {
    data object Allowed : RateDecision
    data class Denied(val retryAfterMillis: Long) : RateDecision
}

/**
 * Allows at most [maxEvents] events in any rolling [windowMillis] window.
 * Thread-safe. Wire in a monotonic [MillisClock] for tamper resistance; if the
 * clock ever moves backwards, recorded events are clamped to "now" so the
 * limiter recovers instead of blocking indefinitely.
 */
class SlidingWindowRateLimiter(
    private val maxEvents: Int,
    private val windowMillis: Long,
    private val clock: MillisClock,
) {
    init {
        require(maxEvents >= 1) { "maxEvents must be >= 1" }
        require(windowMillis >= 1L) { "windowMillis must be >= 1" }
    }

    private val lock = Any()
    private var events = ArrayList<Long>()

    fun tryAcquire(): RateDecision = synchronized(lock) {
        val now = clock.nowMillis()
        if (events.isNotEmpty() && now < events.last()) {
            events = ArrayList(events.map { minOf(it, now) })
        }
        events.removeAll { it <= now - windowMillis }
        if (events.size < maxEvents) {
            events.add(now)
            RateDecision.Allowed
        } else {
            RateDecision.Denied(retryAfterMillis = events.first() + windowMillis - now)
        }
    }

    fun reset() {
        synchronized(lock) { events = ArrayList() }
    }
}
