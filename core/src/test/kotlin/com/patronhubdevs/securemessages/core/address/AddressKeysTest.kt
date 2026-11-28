package com.patronhubdevs.securemessages.core.address

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AddressKeysTest {
    private val ph = DefaultAddressNormalizer(RegionRules.PH)
    private val us = DefaultAddressNormalizer(RegionRules.US)
    private val gb = DefaultAddressNormalizer(RegionRules.GB)

    @Test
    fun `everything the normalizer produces is canonical`() {
        val inputs = listOf(
            "+639171234567", "0917 123 4567", "(02) 8123 4567", "2929", "12-345",
            "GLOBE", "BDO   Alerts", "ABCDEFGHIJK", "0917abc4567", "+447911123456",
        )
        inputs.forEach { raw ->
            val address = ph.normalize(raw)
            assertTrue(AddressKeys.isCanonical(address), "address for '$raw'")
            assertTrue(AddressKeys.isCanonicalKey(checkNotNull(address.key)), "key for '$raw'")
        }
        assertTrue(AddressKeys.isCanonical(us.normalize("(415) 555-0100")))
        assertTrue(AddressKeys.isCanonical(gb.normalize("07911 123456")))
    }

    @Test
    fun `non canonical addresses are rejected`() {
        val fullwidth = "+\uFF16\uFF13\uFF19\uFF11\uFF17\uFF11\uFF12\uFF13\uFF14\uFF15\uFF16\uFF17"
        val bad = listOf(
            SenderAddress.Phone("09171234567"),
            SenderAddress.Phone("+0639171234567"),
            SenderAddress.Phone("+63 917 123 4567"),
            SenderAddress.Phone("+6391712"),
            SenderAddress.Phone("+6391712345678901"),
            SenderAddress.Phone("garbage"),
            SenderAddress.Phone(fullwidth),
            SenderAddress.ShortCode("12"),
            SenderAddress.ShortCode("1234567"),
            SenderAddress.ShortCode("12a45"),
            SenderAddress.Alphanumeric(" GLOBE"),
            SenderAddress.Alphanumeric("GLOBE "),
            SenderAddress.Alphanumeric("A  B"),
            SenderAddress.Alphanumeric("12345"),
            SenderAddress.Alphanumeric("ABCDEFGHIJKL"),
            SenderAddress.Alphanumeric("\u00DCnicode"),
            SenderAddress.Unresolvable(UnresolvableReason.EMPTY),
        )
        bad.forEach { assertFalse(AddressKeys.isCanonical(it), "should be rejected: $it") }
    }

    @Test
    fun `canonical keys`() {
        listOf("tel:+639171234567", "short:2929", "alpha:globe", "alpha:bdo alerts").forEach {
            assertTrue(AddressKeys.isCanonicalKey(it), it)
        }
    }

    @Test
    fun `non canonical keys are rejected`() {
        val fullwidth = "tel:+\uFF16\uFF13\uFF19\uFF11\uFF17\uFF11\uFF12\uFF13\uFF14\uFF15\uFF16\uFF17"
        listOf(
            "tel:09171234567", "tel:", "short:12", "short:1234567", "alpha:GLOBE", "alpha: globe",
            "alpha:glo  be", "alpha:12345", "other:x", "", fullwidth,
        ).forEach { assertFalse(AddressKeys.isCanonicalKey(it), "should be rejected: '$it'") }
    }

    @Test
    fun `a key built from a canonical address is canonical and stable`() {
        val address = SenderAddress.Alphanumeric("GLOBE")
        assertEquals("alpha:globe", address.key)
        assertTrue(AddressKeys.isCanonicalKey(checkNotNull(address.key)))
    }
}
