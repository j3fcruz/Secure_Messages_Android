package com.patronhubdevs.securemessages.core.throttle

import com.patronhubdevs.securemessages.core.common.MillisClock
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SlidingWindowRateLimiterTest {

    private var now = 0L
    private val clock = MillisClock { now }

    @Test
    fun `allows up to the maximum then denies with a retry hint`() {
        val limiter = SlidingWindowRateLimiter(maxEvents = 2, windowMillis = 1_000, clock = clock)
        assertEquals(RateDecision.Allowed, limiter.tryAcquire())
        now = 100
        assertEquals(RateDecision.Allowed, limiter.tryAcquire())
        now = 200
        assertEquals(RateDecision.Denied(retryAfterMillis = 800), limiter.tryAcquire())
    }

    @Test
    fun `window is half open so the oldest event frees up exactly after the window`() {
        val limiter = SlidingWindowRateLimiter(maxEvents = 1, windowMillis = 1_000, clock = clock)
        assertEquals(RateDecision.Allowed, limiter.tryAcquire())
        now = 999
        assertEquals(RateDecision.Denied(1), limiter.tryAcquire())
        now = 1_000
        assertEquals(RateDecision.Allowed, limiter.tryAcquire())
    }

    @Test
    fun `denied attempts are not recorded`() {
        val limiter = SlidingWindowRateLimiter(maxEvents = 1, windowMillis = 1_000, clock = clock)
        limiter.tryAcquire()
        repeat(10) {
            now += 10
            limiter.tryAcquire()
        }
        now = 1_000
        assertEquals(RateDecision.Allowed, limiter.tryAcquire())
    }

    @Test
    fun `a clock that moves backwards recovers after one window`() {
        val limiter = SlidingWindowRateLimiter(maxEvents = 2, windowMillis = 1_000, clock = clock)
        now = 1_000
        limiter.tryAcquire()
        now = 1_010
        limiter.tryAcquire()

        now = 0
        assertEquals(RateDecision.Denied(1_000), limiter.tryAcquire())
        now = 1_000
        assertEquals(RateDecision.Allowed, limiter.tryAcquire())
    }

    @Test
    fun `reset clears recorded events`() {
        val limiter = SlidingWindowRateLimiter(maxEvents = 1, windowMillis = 1_000, clock = clock)
        limiter.tryAcquire()
        limiter.reset()
        assertEquals(RateDecision.Allowed, limiter.tryAcquire())
    }

    @Test
    fun `concurrent callers never exceed the limit`() {
        val limiter = SlidingWindowRateLimiter(maxEvents = 50, windowMillis = 60_000, clock = clock)
        val allowed = AtomicInteger()
        val threads = (0 until 8).map {
            thread {
                repeat(100) { if (limiter.tryAcquire() == RateDecision.Allowed) allowed.incrementAndGet() }
            }
        }
        threads.forEach { it.join() }
        assertEquals(50, allowed.get())
    }

    @Test
    fun `parameter validation`() {
        assertFailsWith<IllegalArgumentException> { SlidingWindowRateLimiter(0, 1_000, clock) }
        assertFailsWith<IllegalArgumentException> { SlidingWindowRateLimiter(1, 0, clock) }
    }
}
