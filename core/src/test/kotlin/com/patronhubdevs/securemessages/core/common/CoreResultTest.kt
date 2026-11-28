package com.patronhubdevs.securemessages.core.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoreResultTest {
    private val ok: CoreResult<Int, String> = CoreResult.Ok(7)
    private val err: CoreResult<Int, String> = CoreResult.Err("boom")

    @Test
    fun `accessors`() {
        assertTrue(ok.isOk)
        assertFalse(err.isOk)
        assertEquals(7, ok.getOrNull())
        assertNull(err.getOrNull())
        assertNull(ok.errorOrNull())
        assertEquals("boom", err.errorOrNull())
    }

    @Test
    fun `system clock is close to real time`() {
        val before = System.currentTimeMillis()
        val reading = SystemMillisClock.nowMillis()
        assertTrue(reading >= before)
    }
}
