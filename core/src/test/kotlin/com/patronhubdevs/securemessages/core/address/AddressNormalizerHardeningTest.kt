package com.patronhubdevs.securemessages.core.address

import kotlin.test.Test
import kotlin.test.assertEquals

class AddressNormalizerHardeningTest {
    private val ph = DefaultAddressNormalizer(RegionRules.PH)

    @Test
    fun `huge padded input is rejected before trimming`() {
        assertEquals(
            SenderAddress.Unresolvable(UnresolvableReason.TOO_LONG),
            ph.normalize(" ".repeat(10_000) + "09171234567"),
        )
    }

    @Test
    fun `moderate padding is still trimmed`() {
        assertEquals(SenderAddress.Phone("+639171234567"), ph.normalize(" ".repeat(100) + "09171234567"))
    }

    @Test
    fun `pre trim guard boundary is 256 characters`() {
        assertEquals(SenderAddress.Phone("+639171234567"), ph.normalize(" ".repeat(245) + "09171234567"))
        assertEquals(
            SenderAddress.Unresolvable(UnresolvableReason.TOO_LONG),
            ph.normalize(" ".repeat(246) + "09171234567"),
        )
    }
}
