package com.patronhubdevs.securemessages.core.validation

import com.patronhubdevs.securemessages.core.address.SenderAddress
import com.patronhubdevs.securemessages.core.address.UnresolvableReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class RedactorTest {

    @Test
    fun `phone numbers keep only prefix and suffix`() {
        val redacted = Redactor.address(SenderAddress.Phone("+639171234567"))
        assertEquals("+63********67", redacted)
        assertFalse(redacted.contains("9171234"))
    }

    @Test
    fun `short values are fully masked`() {
        assertEquals("***", Redactor.mask("1234567"))
        assertEquals("123***78", Redactor.mask("12345678"))
        assertEquals("***", Redactor.mask(""))
    }

    @Test
    fun `other address kinds`() {
        assertEquals("short:2929", Redactor.address(SenderAddress.ShortCode("2929")))
        assertEquals("alpha:G***", Redactor.address(SenderAddress.Alphanumeric("GLOBE")))
        assertEquals("unresolvable:EMPTY", Redactor.address(SenderAddress.Unresolvable(UnresolvableReason.EMPTY)))
    }
}
