package com.patronhubdevs.securemessages.core.retention

import com.patronhubdevs.securemessages.core.unwrap
import com.patronhubdevs.securemessages.core.unwrapErr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RetentionPeriodTest {

    private val day = RetentionPeriod.MILLIS_PER_DAY

    @Test
    fun `presets match the product options`() {
        assertEquals(RetentionPeriod.Never, RetentionPreset.NEVER.period)
        assertEquals(RetentionPeriod.After(24 * 3_600_000L), RetentionPreset.HOURS_24.period)
        assertEquals(
            listOf(3L, 7L, 14L, 30L, 60L, 90L).map { RetentionPeriod.After(it * day) },
            listOf(
                RetentionPreset.DAYS_3,
                RetentionPreset.DAYS_7,
                RetentionPreset.DAYS_14,
                RetentionPreset.DAYS_30,
                RetentionPreset.DAYS_60,
                RetentionPreset.DAYS_90,
            ).map { it.period },
        )
        assertEquals(8, RetentionPreset.entries.size)
    }

    @Test
    fun `custom period bounds`() {
        assertEquals(RetentionError.OUT_OF_RANGE, RetentionPeriod.custom(0L).unwrapErr())
        assertEquals(RetentionError.OUT_OF_RANGE, RetentionPeriod.custom(-5L).unwrapErr())
        assertEquals(RetentionError.OUT_OF_RANGE, RetentionPeriod.custom(3_599_999L).unwrapErr())
        assertEquals(RetentionPeriod.After(3_600_000L), RetentionPeriod.custom(3_600_000L).unwrap())
        assertEquals(RetentionPeriod.After(3_650L * day), RetentionPeriod.custom(3_650L * day).unwrap())
        assertEquals(RetentionError.OUT_OF_RANGE, RetentionPeriod.custom(3_650L * day + 1).unwrapErr())
    }

    @Test
    fun `custom days handles integer extremes without overflow`() {
        assertEquals(RetentionPeriod.After(45 * day), RetentionPeriod.customDays(45).unwrap())
        assertEquals(RetentionError.OUT_OF_RANGE, RetentionPeriod.customDays(Int.MAX_VALUE).unwrapErr())
        assertEquals(RetentionError.OUT_OF_RANGE, RetentionPeriod.customDays(0).unwrapErr())
        assertEquals(RetentionError.OUT_OF_RANGE, RetentionPeriod.customDays(Int.MIN_VALUE).unwrapErr())
    }

    @Test
    fun `direct construction of an invalid period is a programmer error`() {
        assertFailsWith<IllegalArgumentException> { RetentionPeriod.After(0L) }
        assertFailsWith<IllegalArgumentException> { RetentionPeriod.After(RetentionPeriod.MAX_MILLIS + 1) }
    }
}
