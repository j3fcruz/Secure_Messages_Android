package com.patronhubdevs.securemessages.core.throttle

import com.patronhubdevs.securemessages.core.common.CoreResult

/** Boot ids are UUID-like; the pattern also guarantees the codec separator can never appear in one. */
private val BOOT_ID_PATTERN = Regex("[A-Za-z0-9._:-]{0,64}")

/** Result of reading persisted throttle state. Storage (and its AEAD authentication) is a later phase. */
sealed interface StateLoad {
    /** Nothing stored. */
    data object Absent : StateLoad

    /** Something was stored but could not be read or failed authentication. */
    data object Corrupt : StateLoad

    data class Loaded(val state: ThrottleState) : StateLoad
}

enum class ThrottleStateError { NEGATIVE_VALUE, LOCK_EXCEEDS_POLICY, INVALID_BOOT_ID, INCONSISTENT }

enum class CodecError { MALFORMED, UNSUPPORTED_VERSION }

/** Range and consistency checks for [ThrottleState] values that come from outside this process. */
object ThrottleStateValidator {
    fun validate(state: ThrottleState, policy: ThrottlePolicy): CoreResult<ThrottleState, ThrottleStateError> = when {
        state.consecutiveFailures < 0 ||
            state.lockDurationMillis < 0L ||
            state.lockStartWallMillis < 0L ||
            state.lockStartMonotonicMillis < 0L -> CoreResult.Err(ThrottleStateError.NEGATIVE_VALUE)

        state.lockDurationMillis > policy.maxLockMillis -> CoreResult.Err(ThrottleStateError.LOCK_EXCEEDS_POLICY)
        !BOOT_ID_PATTERN.matches(state.lockBootId) -> CoreResult.Err(ThrottleStateError.INVALID_BOOT_ID)
        // A lock can only exist once the free attempts are used up.
        state.lockDurationMillis > 0L && state.consecutiveFailures < policy.freeAttempts ->
            CoreResult.Err(ThrottleStateError.INCONSISTENT)

        else -> CoreResult.Ok(state)
    }
}

/**
 * Strict, canonical text form: `v1|failures|lockDurationMillis|lockStartWall|lockStartMonotonic|bootId`.
 * Numbers must be canonical non-negative decimals, so `encode(decode(x)) == x` for every accepted input.
 *
 * This is a serialisation format only. It provides NO integrity or confidentiality: the storage layer
 * must wrap it in authenticated encryption (Android Keystore + AES-GCM) before persisting.
 */
object ThrottleStateCodec {
    private const val VERSION = "v1"
    private const val MAX_LENGTH = 256
    private val NUMBER = Regex("0|[1-9][0-9]*")
    private val VERSION_TOKEN = Regex("v[0-9]+")

    fun encode(state: ThrottleState): String = listOf(
        VERSION,
        state.consecutiveFailures,
        state.lockDurationMillis,
        state.lockStartWallMillis,
        state.lockStartMonotonicMillis,
        state.lockBootId,
    ).joinToString("|")

    fun decode(text: String?): CoreResult<ThrottleState, CodecError> {
        if (text == null || text.length > MAX_LENGTH) return CoreResult.Err(CodecError.MALFORMED)
        val parts = text.split('|')
        if (parts.size != 6) return CoreResult.Err(CodecError.MALFORMED)
        if (parts[0] != VERSION) {
            return CoreResult.Err(if (VERSION_TOKEN.matches(parts[0])) CodecError.UNSUPPORTED_VERSION else CodecError.MALFORMED)
        }
        if (!parts.subList(1, 5).all { NUMBER.matches(it) }) return CoreResult.Err(CodecError.MALFORMED)
        val failures = parts[1].toIntOrNull() ?: return CoreResult.Err(CodecError.MALFORMED)
        val duration = parts[2].toLongOrNull() ?: return CoreResult.Err(CodecError.MALFORMED)
        val wall = parts[3].toLongOrNull() ?: return CoreResult.Err(CodecError.MALFORMED)
        val mono = parts[4].toLongOrNull() ?: return CoreResult.Err(CodecError.MALFORMED)
        val bootId = parts[5]
        if (!BOOT_ID_PATTERN.matches(bootId)) return CoreResult.Err(CodecError.MALFORMED)
        return CoreResult.Ok(ThrottleState(failures, duration, wall, mono, bootId))
    }
}

/**
 * Decides which [ThrottleState] to use after loading persisted state. Principle: FAIL CLOSED.
 *
 * - Valid stored state: used as is.
 * - Nothing stored, and setup was never completed: first run, clean state.
 * - Nothing stored but setup WAS completed, or stored state is corrupt or invalid: someone deleted or
 *   damaged the state (or storage failed). Resetting to "clean" would hand an attacker unlimited
 *   attempts, so the maximum lock is applied instead.
 *
 * Limitation: if an attacker can write the storage with a valid key they can still reset it. Keeping
 * the state under a Keystore-bound key (Phase 4) is what addresses that; this class only guarantees
 * that damage and deletion are never rewarded.
 */
object ThrottleRecovery {

    fun resolve(load: StateLoad, setupCompleted: Boolean, policy: ThrottlePolicy, now: TimeReading): ThrottleState =
        when (load) {
            is StateLoad.Loaded -> when (ThrottleStateValidator.validate(load.state, policy)) {
                is CoreResult.Ok -> load.state
                is CoreResult.Err -> failClosed(policy, now)
            }
            StateLoad.Absent -> if (setupCompleted) failClosed(policy, now) else ThrottleState.CLEAN
            StateLoad.Corrupt -> failClosed(policy, now)
        }

    fun failClosed(policy: ThrottlePolicy, now: TimeReading): ThrottleState = ThrottleState(
        consecutiveFailures = policy.freeAttempts,
        lockDurationMillis = policy.maxLockMillis,
        lockStartWallMillis = now.wallMillis,
        lockStartMonotonicMillis = now.monotonicMillis,
        lockBootId = now.bootId,
    )
}
