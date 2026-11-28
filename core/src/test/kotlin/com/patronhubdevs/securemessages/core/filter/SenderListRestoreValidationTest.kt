package com.patronhubdevs.securemessages.core.filter

import com.patronhubdevs.securemessages.core.address.DefaultAddressNormalizer
import com.patronhubdevs.securemessages.core.address.RegionRules
import com.patronhubdevs.securemessages.core.address.SenderAddress
import com.patronhubdevs.securemessages.core.common.MillisClock
import com.patronhubdevs.securemessages.core.unwrap
import com.patronhubdevs.securemessages.core.unwrapErr
import kotlin.test.Test
import kotlin.test.assertEquals

/** External state (database rows, backups) is untrusted: restore must accept only canonical, bounded entries. */
class SenderListRestoreValidationTest {

    private val now = 1_000_000L
    private fun manager() = SenderListManager(DefaultAddressNormalizer(RegionRules.PH), MillisClock { now })

    private fun entry(
        id: Long = 1L,
        address: SenderAddress = SenderAddress.Phone("+639170000001"),
        label: String = "",
        note: String = "",
        created: Long = 1L,
        expires: Long? = null,
    ) = SenderEntry(id, address, label, note, created, expires)

    private fun restoreError(white: List<SenderEntry> = emptyList(), black: List<SenderEntry> = emptyList()) =
        manager().restore(white, black).unwrapErr()

    @Test
    fun `ids outside the allowed range are rejected in both lists`() {
        listOf(0L, -1L, SenderListManager.MAX_ENTRY_ID + 1, Long.MAX_VALUE, Long.MIN_VALUE).forEach { id ->
            assertEquals(RestoreError.INVALID_ID, restoreError(white = listOf(entry(id = id))), "whitelist id $id")
            assertEquals(RestoreError.INVALID_ID, restoreError(black = listOf(entry(id = id))), "blacklist id $id")
        }
    }

    @Test
    fun `the largest allowed id restores and then the id space is reported as exhausted`() {
        val m = manager()
        m.restore(listOf(entry(id = SenderListManager.MAX_ENTRY_ID)), emptyList()).unwrap()
        assertEquals(ListError.LimitReached, m.addToWhitelist("09170000002").unwrapErr())
    }

    @Test
    fun `non canonical addresses are rejected because they could never match`() {
        listOf(
            SenderAddress.Phone("garbage"),
            SenderAddress.Phone("09171234567"),
            SenderAddress.Phone("+0639171234567"),
            SenderAddress.ShortCode("12"),
            SenderAddress.Alphanumeric(" GLOBE"),
            SenderAddress.Alphanumeric("12345"),
        ).forEach { address ->
            assertEquals(RestoreError.INVALID_ADDRESS, restoreError(white = listOf(entry(address = address))), "$address")
            assertEquals(RestoreError.INVALID_ADDRESS, restoreError(black = listOf(entry(address = address))), "$address")
        }
    }

    @Test
    fun `labels and notes must already be canonical`() {
        listOf("\u202E", " Mom ", "a  b", "a".repeat(65), "x\u0007").forEach {
            assertEquals(RestoreError.INVALID_TEXT, restoreError(white = listOf(entry(label = it))), "label '$it'")
        }
        listOf("x\u0007", "line1\r\nline2", "a".repeat(501), " padded ").forEach {
            assertEquals(RestoreError.INVALID_TEXT, restoreError(black = listOf(entry(note = it))), "note '$it'")
        }
    }

    @Test
    fun `negative creation timestamps are rejected`() {
        assertEquals(RestoreError.INVALID_TIMESTAMP, restoreError(white = listOf(entry(created = -1L))))
    }

    @Test
    fun `a failed restore leaves the existing state untouched`() {
        val m = manager()
        val kept = m.addToWhitelist("09170000009", "Kept").unwrap()
        assertEquals(RestoreError.INVALID_ADDRESS, m.restore(listOf(entry(address = SenderAddress.Phone("x"))), emptyList()).unwrapErr())
        assertEquals(listOf(kept), m.entries(ListType.WHITELIST))
    }

    @Test
    fun `canonical entries of every address kind restore`() {
        val m = manager()
        val white = listOf(
            entry(id = 1, address = SenderAddress.Phone("+639170000001"), label = "Mom", note = "line1\nline2"),
            entry(id = 2, address = SenderAddress.ShortCode("2929")),
        )
        val black = listOf(entry(id = 3, address = SenderAddress.Alphanumeric("SPAM"), expires = 5_000_000L))
        m.restore(white, black).unwrap()
        assertEquals(white, m.entries(ListType.WHITELIST))
        assertEquals(black, m.entries(ListType.BLACKLIST))
        assertEquals(4L, m.addToWhitelist("09170000004").unwrap().id)
    }
}
