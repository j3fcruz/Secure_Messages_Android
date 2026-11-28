package com.patronhubdevs.securemessages.core.throttle

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AuthThrottleTest {

    private val throttle = AuthThrottle()
    private val boot = "boot-1"

    private fun at(mono: Long, wall: Long = 1_800_000_000_000L + mono, bootId: String = boot) = TimeReading(wall, mono, bootId)

    @Test
    fun `failures below the free attempt count never lock`() {
        var state = ThrottleState.CLEAN
        repeat(4) {
            assertEquals(ThrottleCheck.Allowed, throttle.check(state, at(0)))
            state = throttle.recordFailure(state, at(0))
        }
        assertEquals(4, state.consecutiveFailures)
        assertEquals(ThrottleCheck.Allowed, throttle.check(state, at(0)))
    }

    @Test
    fun `lock durations grow exponentially and are capped`() {
        var state = ThrottleState.CLEAN
        var mono = 0L
        repeat(4) { state = throttle.recordFailure(state, at(mono)) }

        val expected = listOf(30_000L, 60_000L, 120_000L, 240_000L, 480_000L, 960_000L, 1_920_000L, 3_600_000L, 3_600_000L)
        expected.forEach { duration ->
            state = throttle.recordFailure(state, at(mono))
            assertEquals(ThrottleCheck.Locked(duration), throttle.check(state, at(mono)))
            mono += duration
            assertEquals(ThrottleCheck.Allowed, throttle.check(state, at(mono)), "unlocks exactly at expiry")
        }
    }

    @Test
    fun `remaining lock time counts down on the monotonic clock`() {
        var state = ThrottleState.CLEAN
        repeat(5) { state = throttle.recordFailure(state, at(1_000)) }
        assertEquals(ThrottleCheck.Locked(30_000L), throttle.check(state, at(1_000)))
        assertEquals(ThrottleCheck.Locked(20_000L), throttle.check(state, at(11_000)))
        assertEquals(ThrottleCheck.Locked(1L), throttle.check(state, at(30_999)))
        assertEquals(ThrottleCheck.Allowed, throttle.check(state, at(31_000)))
    }

    @Test
    fun `a failure while locked does not extend or escalate the lock`() {
        var state = ThrottleState.CLEAN
        repeat(5) { state = throttle.recordFailure(state, at(0)) }
        assertEquals(state, throttle.recordFailure(state, at(10_000)))
    }

    @Test
    fun `success clears all state`() {
        var state = ThrottleState.CLEAN
        repeat(7) { state = throttle.recordFailure(state, at(it * 10_000_000L)) }
        assertEquals(ThrottleState.CLEAN, throttle.recordSuccess())
        state = throttle.recordSuccess()
        assertEquals(ThrottleCheck.Allowed, throttle.check(state, at(0)))
        state = throttle.recordFailure(state, at(0))
        assertEquals(1, state.consecutiveFailures)
    }

    @Test
    fun `changing the wall clock within one boot does not shorten the lock`() {
        var state = ThrottleState.CLEAN
        repeat(5) { state = throttle.recordFailure(state, at(mono = 100, wall = 1_000_000L)) }
        // The user sets the clock a full day ahead, but only 1 second really passed.
        val tampered = TimeReading(wallMillis = 1_000_000L + 86_400_000L, monotonicMillis = 1_100, bootId = boot)
        assertEquals(ThrottleCheck.Locked(29_000L), throttle.check(state, tampered))
        // And a clock set backwards does not lengthen it either.
        val backwards = TimeReading(wallMillis = 0L, monotonicMillis = 1_100, bootId = boot)
        assertEquals(ThrottleCheck.Locked(29_000L), throttle.check(state, backwards))
    }

    @Test
    fun `after a reboot the wall clock is used and a rolled back clock keeps the full lock`() {
        var state = ThrottleState.CLEAN
        repeat(5) { state = throttle.recordFailure(state, TimeReading(1_000_000L, 100L, "boot-1")) }

        assertEquals(ThrottleCheck.Locked(30_000L), throttle.check(state, TimeReading(500_000L, 5L, "boot-2")))
        assertEquals(ThrottleCheck.Locked(20_000L), throttle.check(state, TimeReading(1_010_000L, 5L, "boot-2")))
        assertEquals(ThrottleCheck.Allowed, throttle.check(state, TimeReading(1_030_000L, 5L, "boot-2")))
    }

    @Test
    fun `lock arithmetic saturates instead of overflowing`() {
        val policy = ThrottlePolicy(freeAttempts = 1, baseLockMillis = 1L shl 40, maxLockMillis = 1L shl 50)
        val t = AuthThrottle(policy)
        val nearMax = ThrottleState(consecutiveFailures = Int.MAX_VALUE - 1)
        val locked = t.recordFailure(nearMax, at(0))
        assertEquals(Int.MAX_VALUE, locked.consecutiveFailures)
        assertEquals(1L shl 50, locked.lockDurationMillis)

        val after = t.recordFailure(locked, at((1L shl 50) + 1))
        assertEquals(Int.MAX_VALUE, after.consecutiveFailures)
        assertEquals(1L shl 50, after.lockDurationMillis)
    }

    @Test
    fun `custom free attempt count`() {
        val strict = AuthThrottle(ThrottlePolicy(freeAttempts = 1))
        val state = strict.recordFailure(ThrottleState.CLEAN, at(0))
        assertEquals(ThrottleCheck.Locked(30_000L), strict.check(state, at(0)))
    }

    @Test
    fun `policy validation`() {
        assertFailsWith<IllegalArgumentException> { ThrottlePolicy(freeAttempts = 0) }
        assertFailsWith<IllegalArgumentException> { ThrottlePolicy(baseLockMillis = 0) }
        assertFailsWith<IllegalArgumentException> { ThrottlePolicy(baseLockMillis = 10, maxLockMillis = 5) }
    }
}
