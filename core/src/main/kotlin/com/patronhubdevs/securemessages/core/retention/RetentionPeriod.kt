package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.common.CoreResult

enum class RetentionError { OUT_OF_RANGE }

/**
 * How long a message is kept. Durations are absolute (milliseconds), never
 * calendar-based, so timezone changes and DST transitions cannot shorten or
 * lengthen retention.
 */
sealed interface RetentionPeriod {

    data object Never : RetentionPeriod

    data class After(val millis: Long) : RetentionPeriod {
        init {
            require(millis in RetentionPeriod.MIN_MILLIS..RetentionPeriod.MAX_MILLIS) {
                "retention out of bounds: $millis"
            }
        }
    }

    companion object {
        const val MILLIS_PER_HOUR = 3_600_000L
        const val MILLIS_PER_DAY = 86_400_000L
        const val MIN_MILLIS = MILLIS_PER_HOUR
        const val MAX_MILLIS = 3_650L * MILLIS_PER_DAY

        /** For compile-time constants (presets). Throws on out-of-range values. */
        fun hours(count: Int): RetentionPeriod = After(count * MILLIS_PER_HOUR)

        /** For compile-time constants (presets). Throws on out-of-range values. */
        fun days(count: Int): RetentionPeriod = After(count * MILLIS_PER_DAY)

        /** Safe factory for user input. Allowed range: 1 hour to 3650 days. */
        fun custom(millis: Long): CoreResult<RetentionPeriod, RetentionError> =
            if (millis in MIN_MILLIS..MAX_MILLIS) {
                CoreResult.Ok(After(millis))
            } else {
                CoreResult.Err(RetentionError.OUT_OF_RANGE)
            }

        fun customDays(count: Int): CoreResult<RetentionPeriod, RetentionError> =
            custom(count.toLong() * MILLIS_PER_DAY)
    }
}

/** The user-facing retention options. Custom periods are built with [RetentionPeriod.custom]. */
enum class RetentionPreset(val period: RetentionPeriod) {
    NEVER(RetentionPeriod.Never),
    HOURS_24(RetentionPeriod.hours(24)),
    DAYS_3(RetentionPeriod.days(3)),
    DAYS_7(RetentionPeriod.days(7)),
    DAYS_14(RetentionPeriod.days(14)),
    DAYS_30(RetentionPeriod.days(30)),
    DAYS_60(RetentionPeriod.days(60)),
    DAYS_90(RetentionPeriod.days(90)),
}
