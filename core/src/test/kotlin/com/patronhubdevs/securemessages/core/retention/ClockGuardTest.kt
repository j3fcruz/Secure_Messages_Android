package com.patronhubdevs.securemessages.core.retention

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ClockGuardTest {
    private val w = 1_800_000_000_000L
    private val tol = ClockGuard.DEFAULT_TOLERANCE_MILLIS
    private val day = 86_400_000L

    private fun obs(wall: Long, mono: Long, boot: String = "b1") = ClockObservation(wall, mono, boot)
    private val anchor = obs(w, 1_000L)

    @Test
    fun `first observation is accepted`() {
        assertEquals(ClockCheck.OK, ClockGuard.check(obs(w, 1_000L), null))
    }

    @Test
    fun `implausible readings are rejected`() {
        assertEquals(ClockCheck.IMPLAUSIBLE, ClockGuard.check(obs(1_000L, 5L), null))
        assertEquals(ClockCheck.IMPLAUSIBLE, ClockGuard.check(obs(w, -1L), null))
        assertEquals(ClockCheck.IMPLAUSIBLE, ClockGuard.check(obs(ClockGuard.MAX_PLAUSIBLE_MILLIS + 1, 5L), null))
        assertEquals(ClockCheck.IMPLAUSIBLE, ClockGuard.check(obs(w, ClockGuard.MAX_PLAUSIBLE_MILLIS + 1), anchor))
        assertEquals(ClockCheck.IMPLAUSIBLE, ClockGuard.check(obs(Long.MIN_VALUE, 5L), anchor))
    }

    @Test
    fun `same boot with consistent wall and monotonic progress is fine`() {
        assertEquals(ClockCheck.OK, ClockGuard.check(obs(w + 60_000L, 61_000L), anchor))
        assertEquals(ClockCheck.OK, ClockGuard.check(obs(w + day, 1_000L + day), anchor))
    }

    @Test
    fun `same boot forward jump is detected with an exclusive tolerance boundary`() {
        assertEquals(ClockCheck.OK, ClockGuard.check(obs(w + 60_000L + tol, 61_000L), anchor))
        assertEquals(ClockCheck.JUMPED_FORWARD, ClockGuard.check(obs(w + 60_000L + tol + 1, 61_000L), anchor))
        assertEquals(ClockCheck.JUMPED_FORWARD, ClockGuard.check(obs(w + 365 * day, 61_000L), anchor))
    }

    @Test
    fun `same boot backward change is detected with an exclusive tolerance boundary`() {
        assertEquals(ClockCheck.OK, ClockGuard.check(obs(w + 60_000L - tol, 61_000L), anchor))
        assertEquals(ClockCheck.WENT_BACKWARDS, ClockGuard.check(obs(w + 60_000L - tol - 1, 61_000L), anchor))
        assertEquals(ClockCheck.WENT_BACKWARDS, ClockGuard.check(obs(w - 400_000L, 61_000L), anchor))
    }

    @Test
    fun `monotonic time going backwards within one boot cannot be verified`() {
        assertEquals(ClockCheck.UNVERIFIABLE_GAP, ClockGuard.check(obs(w + 1_000L, 500L), obs(w, 5_000L)))
    }

    @Test
    fun `across a reboot only the wall clock is available`() {
        val rebooted = { wall: Long -> obs(wall, 5L, "b2") }
        assertEquals(ClockCheck.OK, ClockGuard.check(rebooted(w + 10 * day), anchor))
        assertEquals(ClockCheck.OK, ClockGuard.check(rebooted(w + ClockGuard.DEFAULT_MAX_UNVERIFIABLE_GAP_MILLIS), anchor))
        assertEquals(ClockCheck.UNVERIFIABLE_GAP, ClockGuard.check(rebooted(w + ClockGuard.DEFAULT_MAX_UNVERIFIABLE_GAP_MILLIS + 1), anchor))
        assertEquals(ClockCheck.OK, ClockGuard.check(rebooted(w - tol), anchor))
        assertEquals(ClockCheck.WENT_BACKWARDS, ClockGuard.check(rebooted(w - tol - 1), anchor))
    }

    @Test
    fun `an invalid anchor is unverifiable not trusted`() {
        assertEquals(ClockCheck.UNVERIFIABLE_GAP, ClockGuard.check(obs(w, 1_000L), obs(-1L, 0L)))
        assertEquals(ClockCheck.UNVERIFIABLE_GAP, ClockGuard.check(obs(w, 1_000L), obs(w, -1L)))
        assertEquals(ClockCheck.UNVERIFIABLE_GAP, ClockGuard.check(obs(w, 1_000L), obs(ClockGuard.MAX_PLAUSIBLE_MILLIS + 1, 0L)))
    }

    @Test
    fun `custom tolerance is honoured`() {
        assertEquals(ClockCheck.JUMPED_FORWARD, ClockGuard.check(obs(w + 60_000L + 1, 61_000L), anchor, toleranceMillis = 0L))
        assertEquals(ClockCheck.OK, ClockGuard.check(obs(w + 60_000L, 61_000L), anchor, toleranceMillis = 0L))
    }

    // ---- anchor management ----

    @Test
    fun `the anchor advances only on OK or on a confirmed non implausible verdict`() {
        val now = obs(w + day, 5_000L)
        assertSame(now, ClockGuard.nextAnchor(ClockCheck.OK, now, anchor, confirmed = false))
        assertSame(anchor, ClockGuard.nextAnchor(ClockCheck.JUMPED_FORWARD, now, anchor, confirmed = false))
        assertSame(anchor, ClockGuard.nextAnchor(ClockCheck.WENT_BACKWARDS, now, anchor, confirmed = false))
        assertSame(anchor, ClockGuard.nextAnchor(ClockCheck.UNVERIFIABLE_GAP, now, anchor, confirmed = false))
        assertSame(now, ClockGuard.nextAnchor(ClockCheck.JUMPED_FORWARD, now, anchor, confirmed = true))
        assertSame(now, ClockGuard.nextAnchor(ClockCheck.UNVERIFIABLE_GAP, now, anchor, confirmed = true))
        assertSame(anchor, ClockGuard.nextAnchor(ClockCheck.IMPLAUSIBLE, now, anchor, confirmed = true))
        assertNull(ClockGuard.nextAnchor(ClockCheck.IMPLAUSIBLE, now, null, confirmed = true))
    }

    @Test
    fun `waiting does not launder a forward jump because the anchor stays behind`() {
        val jumped = obs(w + 365 * day, 61_000L)
        val first = ClockGuard.check(jumped, anchor)
        val kept = ClockGuard.nextAnchor(first, jumped, anchor, confirmed = false)
        // A later scheduled run, one hour on, still sees the same discrepancy relative to the unchanged anchor.
        val later = obs(w + 365 * day + 3_600_000L, 61_000L + 3_600_000L)
        assertEquals(ClockCheck.JUMPED_FORWARD, first)
        assertEquals(ClockCheck.JUMPED_FORWARD, ClockGuard.check(later, kept))
    }
}
