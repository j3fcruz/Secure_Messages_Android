package com.patronhubdevs.securemessages.core.retention

/** One reading of both clocks, taken by the caller (wall = System.currentTimeMillis, monotonic = elapsedRealtime). */
data class ClockObservation(val wallMillis: Long, val monotonicMillis: Long, val bootId: String)

/**
 * Detects device-clock manipulation between two observations so that automatic deletion cannot be
 * triggered by moving the clock forward.
 *
 * Same boot: wall-clock progress must match monotonic progress (monotonic time cannot be set by the
 * user). A difference larger than the tolerance means the clock was changed.
 * Different boot: monotonic values are not comparable; wall progress must be non-negative (within
 * tolerance) and not larger than [DEFAULT_MAX_UNVERIFIABLE_GAP_MILLIS]; a longer gap is unverifiable.
 *
 * Fail-safe direction: every non-OK verdict only ever PAUSES deletion (data is kept) until the user
 * confirms. The anchor must not advance past a non-OK verdict unless confirmed; see [nextAnchor].
 */
object ClockGuard {
    const val DEFAULT_TOLERANCE_MILLIS = 5L * 60L * 1000L
    const val DEFAULT_MAX_UNVERIFIABLE_GAP_MILLIS = 30L * 24L * 60L * 60L * 1000L

    /** 3000-01-01T00:00:00Z. Keeps all arithmetic far from Long overflow and rejects garbage readings. */
    const val MAX_PLAUSIBLE_MILLIS = 32_503_680_000_000L

    fun check(
        now: ClockObservation,
        anchor: ClockObservation?,
        toleranceMillis: Long = DEFAULT_TOLERANCE_MILLIS,
        maxGapMillis: Long = DEFAULT_MAX_UNVERIFIABLE_GAP_MILLIS,
    ): ClockCheck {
        if (now.wallMillis < ClockSanity.MIN_PLAUSIBLE_EPOCH_MILLIS ||
            now.wallMillis > MAX_PLAUSIBLE_MILLIS ||
            now.monotonicMillis < 0L ||
            now.monotonicMillis > MAX_PLAUSIBLE_MILLIS
        ) {
            return ClockCheck.IMPLAUSIBLE
        }
        if (anchor == null) return ClockCheck.OK
        if (anchor.wallMillis < 0L || anchor.wallMillis > MAX_PLAUSIBLE_MILLIS ||
            anchor.monotonicMillis < 0L || anchor.monotonicMillis > MAX_PLAUSIBLE_MILLIS
        ) {
            return ClockCheck.UNVERIFIABLE_GAP
        }

        val wallDelta = now.wallMillis - anchor.wallMillis
        if (now.bootId == anchor.bootId) {
            val monotonicDelta = now.monotonicMillis - anchor.monotonicMillis
            if (monotonicDelta < 0L) return ClockCheck.UNVERIFIABLE_GAP
            val drift = wallDelta - monotonicDelta
            return when {
                drift > toleranceMillis -> ClockCheck.JUMPED_FORWARD
                drift < -toleranceMillis -> ClockCheck.WENT_BACKWARDS
                else -> ClockCheck.OK
            }
        }
        return when {
            wallDelta < -toleranceMillis -> ClockCheck.WENT_BACKWARDS
            wallDelta > maxGapMillis -> ClockCheck.UNVERIFIABLE_GAP
            else -> ClockCheck.OK
        }
    }

    /**
     * The anchor to persist after a check. It advances only on OK, or after the user confirmed a
     * non-OK verdict. An implausible clock never becomes an anchor. Not advancing keeps every later
     * automatic run paused until the user confirms, so waiting out a clock change does not work.
     */
    fun nextAnchor(
        verdict: ClockCheck,
        now: ClockObservation,
        previous: ClockObservation?,
        confirmed: Boolean,
    ): ClockObservation? =
        if (verdict == ClockCheck.OK || (confirmed && verdict != ClockCheck.IMPLAUSIBLE)) now else previous
}
