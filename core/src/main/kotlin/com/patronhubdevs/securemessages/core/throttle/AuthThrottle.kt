package com.patronhubdevs.securemessages.core.throttle

data class ThrottlePolicy(
    /** Failed attempts tolerated before the first lockout. The failure that reaches this count locks. */
    val freeAttempts: Int = 5,
    val baseLockMillis: Long = 30_000L,
    val maxLockMillis: Long = 3_600_000L,
) {
    init {
        require(freeAttempts >= 1) { "freeAttempts must be >= 1" }
        require(baseLockMillis > 0L) { "baseLockMillis must be positive" }
        require(maxLockMillis >= baseLockMillis) { "maxLockMillis must be >= baseLockMillis" }
    }
}

/**
 * One reading of both clocks.
 * @property monotonicMillis time since boot that user clock changes cannot move (SystemClock.elapsedRealtime on Android).
 * @property bootId identifies the current boot; monotonic values are only comparable within one boot.
 */
data class TimeReading(val wallMillis: Long, val monotonicMillis: Long, val bootId: String)

/** Persisted by the caller (in tamper-resistant storage, a later phase). Immutable value. */
data class ThrottleState(
    val consecutiveFailures: Int = 0,
    val lockDurationMillis: Long = 0L,
    val lockStartWallMillis: Long = 0L,
    val lockStartMonotonicMillis: Long = 0L,
    val lockBootId: String = "",
) {
    companion object {
        val CLEAN = ThrottleState()
    }
}

sealed interface ThrottleCheck {
    data object Allowed : ThrottleCheck
    data class Locked(val remainingMillis: Long) : ThrottleCheck
}

/**
 * Exponential lockout for PIN/password attempts, as pure functions over [ThrottleState].
 *
 * Lock length after the Nth consecutive failure (N >= freeAttempts) is
 * `base * 2^(N - freeAttempts)`, capped at `max`. With defaults: 30s, 60s, 2m, 4m, 8m, ... 1h.
 *
 * Clock-tampering resistance: within the same boot the lock is measured on the
 * monotonic clock, so changing the system time does nothing. After a reboot only
 * the wall clock is available; a wall clock that moved *backwards* is treated as
 * "no time elapsed" (full lock remains). Known limitation: moving the wall clock
 * *forward* after a reboot shortens a lock; closing that needs a Keystore-backed
 * counter (planned for the encrypted-storage phase).
 */
class AuthThrottle(private val policy: ThrottlePolicy = ThrottlePolicy()) {

    fun check(state: ThrottleState, now: TimeReading): ThrottleCheck {
        val remaining = remainingLockMillis(state, now)
        return if (remaining > 0L) ThrottleCheck.Locked(remaining) else ThrottleCheck.Allowed
    }

    /** Call only after [check] returned Allowed. If a lock is still active the state is returned unchanged. */
    fun recordFailure(state: ThrottleState, now: TimeReading): ThrottleState {
        if (remainingLockMillis(state, now) > 0L) return state
        val failures = if (state.consecutiveFailures == Int.MAX_VALUE) Int.MAX_VALUE else state.consecutiveFailures + 1
        if (failures < policy.freeAttempts) return state.copy(consecutiveFailures = failures)
        val exponent = minOf(failures - policy.freeAttempts, MAX_EXPONENT)
        return ThrottleState(
            consecutiveFailures = failures,
            lockDurationMillis = lockDurationFor(exponent),
            lockStartWallMillis = now.wallMillis,
            lockStartMonotonicMillis = now.monotonicMillis,
            lockBootId = now.bootId,
        )
    }

    fun recordSuccess(): ThrottleState = ThrottleState.CLEAN

    private fun lockDurationFor(exponent: Int): Long {
        val factor = 1L shl exponent
        return if (policy.baseLockMillis > policy.maxLockMillis / factor) {
            policy.maxLockMillis
        } else {
            policy.baseLockMillis * factor
        }
    }

    private fun remainingLockMillis(state: ThrottleState, now: TimeReading): Long {
        if (state.lockDurationMillis <= 0L) return 0L
        val elapsed = if (state.lockBootId == now.bootId) {
            now.monotonicMillis - state.lockStartMonotonicMillis
        } else {
            now.wallMillis - state.lockStartWallMillis
        }
        return maxOf(state.lockDurationMillis - maxOf(elapsed, 0L), 0L)
    }

    private companion object {
        const val MAX_EXPONENT = 30
    }
}
