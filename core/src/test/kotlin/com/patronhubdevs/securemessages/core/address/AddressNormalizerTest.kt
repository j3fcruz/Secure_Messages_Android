package com.patronhubdevs.securemessages.core.address

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class AddressNormalizerTest {

    private val ph = DefaultAddressNormalizer(RegionRules.PH)
    private val us = DefaultAddressNormalizer(RegionRules.US)
    private val gb = DefaultAddressNormalizer(RegionRules.GB)

    private fun phone(e164: String) = SenderAddress.Phone(e164)
    private fun bad(reason: UnresolvableReason) = SenderAddress.Unresolvable(reason)

    @Test
    fun `philippine mobile numbers in every common format normalize to one E164`() {
        val inputs = listOf(
            "+639171234567",
            "+63 917 123 4567",
            "0917 123 4567",
            "(0917) 123-4567",
            "09171234567",
            "9171234567",
            "639171234567",
            "00639171234567",
            "0917.123.4567",
            "  +639171234567  ",
        )
        inputs.forEach { assertEquals(phone("+639171234567"), ph.normalize(it), "input: '$it'") }
    }

    @Test
    fun `philippine landline with area code normalizes`() {
        assertEquals(phone("+63281234567"), ph.normalize("(02) 8123 4567"))
    }

    @Test
    fun `us numbers normalize with and without country code`() {
        assertEquals(phone("+14155550100"), us.normalize("(415) 555-0100"))
        assertEquals(phone("+14155550100"), us.normalize("1-415-555-0100"))
        assertEquals(phone("+14155550100"), us.normalize("+1 415 555 0100"))
        assertEquals(phone("+14155550100"), us.normalize("4155550100"))
    }

    @Test
    fun `gb national format normalizes`() {
        assertEquals(phone("+447911123456"), gb.normalize("07911 123456"))
    }

    @Test
    fun `foreign international numbers pass through under another default region`() {
        assertEquals(phone("+447911123456"), ph.normalize("+447911123456"))
    }

    @Test
    fun `normalization is idempotent`() {
        listOf("0917 123 4567", "+63 281234567", "2929", "GLOBE").forEach { raw ->
            val first = ph.normalize(raw)
            val canonical = when (first) {
                is SenderAddress.Phone -> first.e164
                is SenderAddress.ShortCode -> first.digits
                is SenderAddress.Alphanumeric -> first.id
                is SenderAddress.Unresolvable -> error("unexpected for $raw")
            }
            assertEquals(first, ph.normalize(canonical), "input: $raw")
        }
    }

    @Test
    fun `short codes are recognised and ignore separators`() {
        assertEquals(SenderAddress.ShortCode("2929"), ph.normalize("2929"))
        assertEquals(SenderAddress.ShortCode("12345"), ph.normalize("12-345"))
        assertEquals(SenderAddress.ShortCode("123456"), ph.normalize("123456"))
    }

    @Test
    fun `seven digit local numbers are not guessed`() {
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), ph.normalize("1234567"))
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), us.normalize("5550100"))
    }

    @Test
    fun `alphanumeric sender ids are case insensitive and collapse spaces`() {
        assertEquals(SenderAddress.Alphanumeric("GLOBE"), ph.normalize("GLOBE"))
        assertEquals(ph.normalize("GLOBE").key, ph.normalize("Globe").key)
        assertEquals(SenderAddress.Alphanumeric("BDO Alerts"), ph.normalize("BDO   Alerts"))
        assertEquals("alpha:globe", ph.normalize("GLOBE").key)
    }

    @Test
    fun `alphanumeric ids longer than eleven characters are rejected`() {
        assertEquals(SenderAddress.Alphanumeric("ABCDEFGHIJK"), ph.normalize("ABCDEFGHIJK"))
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), ph.normalize("ABCDEFGHIJKL"))
    }

    @Test
    fun `alphanumeric input can never produce a phone key`() {
        val mixed = ph.normalize("0917abc4567")
        assertEquals(SenderAddress.Alphanumeric("0917abc4567"), mixed)
        assertNotEquals(ph.normalize("09174564567").key, mixed.key)
    }

    @Test
    fun `illegal characters are rejected`() {
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("NOT/ALLOWED"))
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("+63917abc"))
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("\u00DCn\u00EFcode"))
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("0917#1234567"))
        // Fullwidth digits are not silently converted.
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("\uFF10\uFF19\uFF11\uFF17\uFF11\uFF12\uFF13\uFF14\uFF15\uFF16\uFF17"))
    }

    @Test
    fun `control and invisible formatting characters are rejected`() {
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("0917\u0000123"))
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("\u202E09171234567"))
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("0917\u200B1234567"))
        assertEquals(bad(UnresolvableReason.ILLEGAL_CHARACTERS), ph.normalize("\uFEFF09171234567"))
    }

    @Test
    fun `empty blank and null are rejected`() {
        assertEquals(bad(UnresolvableReason.EMPTY), ph.normalize(null))
        assertEquals(bad(UnresolvableReason.EMPTY), ph.normalize(""))
        assertEquals(bad(UnresolvableReason.EMPTY), ph.normalize("   "))
    }

    @Test
    fun `oversized input is rejected before any parsing`() {
        assertEquals(bad(UnresolvableReason.TOO_LONG), ph.normalize("1".repeat(65)))
        assertEquals(bad(UnresolvableReason.TOO_LONG), ph.normalize("A".repeat(100_000)))
    }

    @Test
    fun `malformed international numbers are rejected`() {
        assertEquals(bad(UnresolvableReason.MALFORMED_INTERNATIONAL), ph.normalize("+0639171234567"))
        assertEquals(bad(UnresolvableReason.MALFORMED_INTERNATIONAL), ph.normalize("000639171234567"))
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), ph.normalize("+1"))
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), ph.normalize("+"))
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), ph.normalize("---"))
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), ph.normalize("+63917123"))
        assertEquals(bad(UnresolvableReason.INVALID_LENGTH), ph.normalize("0"))
    }

    @Test
    fun `numbers valid under two different interpretations are ambiguous not guessed`() {
        // National reading: +63 6391234567. International reading: +63 91234567.
        assertEquals(bad(UnresolvableReason.AMBIGUOUS), ph.normalize("6391234567"))
    }

    @Test
    fun `same result under both interpretations is not ambiguous`() {
        // US "1" is both trunk prefix and calling code; both readings give +14155550100.
        assertEquals(phone("+14155550100"), us.normalize("14155550100"))
    }

    @Test
    fun `keys of different address kinds never collide`() {
        val keys = listOf(phone("+639171234567"), SenderAddress.ShortCode("2929"), SenderAddress.Alphanumeric("GLOBE"))
            .map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        assertEquals("tel:+639171234567", keys[0])
        assertEquals("short:2929", keys[1])
        assertNull(bad(UnresolvableReason.EMPTY).key)
    }

    @Test
    fun `region rules reject invalid definitions`() {
        assertFailsWith<IllegalArgumentException> { RegionRules("PHL", "63", "0", 8..10) }
        assertFailsWith<IllegalArgumentException> { RegionRules("XX", "0", null, 8..10) }
        assertFailsWith<IllegalArgumentException> { RegionRules("XX", "1234", null, 8..10) }
        assertFailsWith<IllegalArgumentException> { RegionRules("XX", "63", "a", 8..10) }
        // Lengths below 7 could collide with short codes.
        assertFailsWith<IllegalArgumentException> { RegionRules("XX", "63", null, 3..10) }
    }

    @Test
    fun `region lookup by iso code`() {
        assertEquals(RegionRules.PH, RegionRules.byIsoCode("ph"))
        assertNull(RegionRules.byIsoCode("zz"))
        assertNull(RegionRules.byIsoCode(null))
    }
}
