package com.patronhubdevs.securemessages.core.throttle

import com.patronhubdevs.securemessages.core.unwrap
import com.patronhubdevs.securemessages.core.unwrapErr
import kotlin.test.Test
import kotlin.test.assertEquals

class ThrottleStateStoreTest {

    private val policy = ThrottlePolicy()
    private val now = TimeReading(wallMillis = 1_800_000_000_000L, monotonicMillis = 5_000L, bootId = "boot-2")
    private val locked = ThrottleState(5, 30_000L, 1_799_999_000_000L, 100L, "boot-1")

    // ---- validator ----

    @Test
    fun `a state produced by AuthThrottle always validates`() {
        val throttle = AuthThrottle(policy)
        var state = ThrottleState.CLEAN
        var mono = 0L
        repeat(14) {
            state = throttle.recordFailure(state, TimeReading(1_800_000_000_000L + mono, mono, "boot-1"))
            assertEquals(state, ThrottleStateValidator.validate(state, policy).unwrap())
            mono += 4_000_000L
        }
    }

    @Test
    fun `negative values are rejected`() {
        listOf(
            ThrottleState(consecutiveFailures = -1),
            ThrottleState(lockDurationMillis = -1L),
            ThrottleState(lockStartWallMillis = -1L),
            ThrottleState(lockStartMonotonicMillis = -1L),
        ).forEach { assertEquals(ThrottleStateError.NEGATIVE_VALUE, ThrottleStateValidator.validate(it, policy).unwrapErr()) }
    }

    @Test
    fun `a lock longer than the policy maximum is rejected`() {
        val tooLong = locked.copy(lockDurationMillis = policy.maxLockMillis + 1)
        assertEquals(ThrottleStateError.LOCK_EXCEEDS_POLICY, ThrottleStateValidator.validate(tooLong, policy).unwrapErr())
        assertEquals(locked.copy(lockDurationMillis = policy.maxLockMillis), ThrottleStateValidator.validate(locked.copy(lockDurationMillis = policy.maxLockMillis), policy).unwrap())
    }

    @Test
    fun `boot id must match the allowed pattern`() {
        listOf("has space", "pipe|char", "x".repeat(65), "\u202Eboot", "new\nline").forEach {
            assertEquals(ThrottleStateError.INVALID_BOOT_ID, ThrottleStateValidator.validate(locked.copy(lockBootId = it), policy).unwrapErr(), it)
        }
    }

    @Test
    fun `a lock without the failures that cause it is inconsistent`() {
        assertEquals(ThrottleStateError.INCONSISTENT, ThrottleStateValidator.validate(locked.copy(consecutiveFailures = 4), policy).unwrapErr())
        assertEquals(locked.copy(consecutiveFailures = 5), ThrottleStateValidator.validate(locked.copy(consecutiveFailures = 5), policy).unwrap())
    }

    // ---- codec ----

    @Test
    fun `encoding is canonical and round trips`() {
        assertEquals("v1|5|30000|1799999000000|100|boot-1", ThrottleStateCodec.encode(locked))
        assertEquals(locked, ThrottleStateCodec.decode(ThrottleStateCodec.encode(locked)).unwrap())
        assertEquals("v1|0|0|0|0|", ThrottleStateCodec.encode(ThrottleState.CLEAN))
        assertEquals(ThrottleState.CLEAN, ThrottleStateCodec.decode("v1|0|0|0|0|").unwrap())
    }

    @Test
    fun `the codec rejects malformed input`() {
        listOf(
            null, "", "garbage", "v1|5|30000|1799999000000|100", "v1|5|30000|1799999000000|100|boot-1|extra",
            "v1|05|30000|1|1|b", "v1|+5|30000|1|1|b", "v1|-1|30000|1|1|b", "v1|5||1|1|b", "v1|5|3 0|1|1|b",
            "v1|99999999999|0|0|0|b", "v1|0|99999999999999999999|0|0|b",
            "v1|5|30000|1|1|has space", "v1|5|30000|1|1|" + "x".repeat(65), "x".repeat(300),
        ).forEach { assertEquals(CodecError.MALFORMED, ThrottleStateCodec.decode(it).unwrapErr(), "input: $it") }
    }

    @Test
    fun `the codec reports unsupported versions separately`() {
        assertEquals(CodecError.UNSUPPORTED_VERSION, ThrottleStateCodec.decode("v2|0|0|0|0|").unwrapErr())
        assertEquals(CodecError.MALFORMED, ThrottleStateCodec.decode("x1|0|0|0|0|").unwrapErr())
    }

    // ---- recovery: fail closed ----

    @Test
    fun `valid stored state is used unchanged`() {
        assertEquals(locked, ThrottleRecovery.resolve(StateLoad.Loaded(locked), setupCompleted = true, policy = policy, now = now))
    }

    @Test
    fun `first run with nothing stored starts clean`() {
        assertEquals(ThrottleState.CLEAN, ThrottleRecovery.resolve(StateLoad.Absent, setupCompleted = false, policy = policy, now = now))
    }

    @Test
    fun `deleted state after setup fails closed with the maximum lock`() {
        val state = ThrottleRecovery.resolve(StateLoad.Absent, setupCompleted = true, policy = policy, now = now)
        assertEquals(ThrottleCheck.Locked(policy.maxLockMillis), AuthThrottle(policy).check(state, now))
    }

    @Test
    fun `corrupt state fails closed in both setup situations`() {
        listOf(false, true).forEach { setup ->
            val state = ThrottleRecovery.resolve(StateLoad.Corrupt, setupCompleted = setup, policy = policy, now = now)
            assertEquals(ThrottleCheck.Locked(policy.maxLockMillis), AuthThrottle(policy).check(state, now), "setup=$setup")
        }
    }

    @Test
    fun `invalid stored state fails closed`() {
        val tampered = locked.copy(lockDurationMillis = -5L)
        val state = ThrottleRecovery.resolve(StateLoad.Loaded(tampered), setupCompleted = true, policy = policy, now = now)
        assertEquals(ThrottleCheck.Locked(policy.maxLockMillis), AuthThrottle(policy).check(state, now))
    }

    @Test
    fun `the fail closed state is itself valid and keeps escalating normally`() {
        val state = ThrottleRecovery.failClosed(policy, now)
        assertEquals(state, ThrottleStateValidator.validate(state, policy).unwrap())
        val later = TimeReading(now.wallMillis + policy.maxLockMillis, now.monotonicMillis + policy.maxLockMillis, now.bootId)
        assertEquals(ThrottleCheck.Allowed, AuthThrottle(policy).check(state, later))
        val next = AuthThrottle(policy).recordFailure(state, later)
        assertEquals(ThrottleCheck.Locked(60_000L), AuthThrottle(policy).check(next, later))
    }
}
