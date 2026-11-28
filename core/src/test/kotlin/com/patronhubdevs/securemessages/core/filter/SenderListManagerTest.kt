package com.patronhubdevs.securemessages.core.filter

import com.patronhubdevs.securemessages.core.address.DefaultAddressNormalizer
import com.patronhubdevs.securemessages.core.address.RegionRules
import com.patronhubdevs.securemessages.core.address.SenderAddress
import com.patronhubdevs.securemessages.core.address.UnresolvableReason
import com.patronhubdevs.securemessages.core.common.MillisClock
import com.patronhubdevs.securemessages.core.unwrap
import com.patronhubdevs.securemessages.core.unwrapErr
import com.patronhubdevs.securemessages.core.validation.TextError
import java.util.Collections
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SenderListManagerTest {

    private var now = 1_000_000L
    private val clock = MillisClock { now }
    private val normalizer = DefaultAddressNormalizer(RegionRules.PH)

    private fun manager(max: Int = SenderListManager.DEFAULT_MAX_ENTRIES) = SenderListManager(normalizer, clock, max)

    private val mom = "+639171234567"

    @Test
    fun `adds trusted sender with normalized address label and note`() {
        val m = manager()
        val entry = m.addToWhitelist("0917 123 4567", "  Mom  ", "family").unwrap()
        assertEquals(SenderAddress.Phone(mom), entry.address)
        assertEquals("Mom", entry.label)
        assertEquals("family", entry.note)
        assertEquals(1L, entry.id)
        assertEquals(now, entry.createdAtMillis)
        assertNull(entry.expiresAtMillis)
        assertEquals("tel:$mom", entry.key)
    }

    @Test
    fun `formatting variants of one number are duplicates`() {
        val m = manager()
        m.addToWhitelist("0917 123 4567").unwrap()
        assertEquals(ListError.Duplicate, m.addToWhitelist("+63 917 123 4567").unwrapErr())
        assertEquals(ListError.Duplicate, m.addToWhitelist("639171234567").unwrapErr())
        assertEquals(1, m.entries(ListType.WHITELIST).size)
    }

    @Test
    fun `invalid and ambiguous addresses are never stored`() {
        val m = manager()
        assertEquals(ListError.InvalidAddress(UnresolvableReason.EMPTY), m.addToWhitelist(null).unwrapErr())
        assertEquals(ListError.InvalidAddress(UnresolvableReason.EMPTY), m.addToBlacklist("").unwrapErr())
        assertEquals(ListError.InvalidAddress(UnresolvableReason.AMBIGUOUS), m.addToBlacklist("6391234567").unwrapErr())
        assertEquals(ListError.InvalidAddress(UnresolvableReason.ILLEGAL_CHARACTERS), m.addToBlacklist("a/b").unwrapErr())
        assertTrue(m.entries(ListType.WHITELIST).isEmpty())
        assertTrue(m.entries(ListType.BLACKLIST).isEmpty())
    }

    @Test
    fun `invalid label and note are rejected without side effects`() {
        val m = manager()
        assertEquals(ListError.InvalidLabel(TextError.UNSAFE_CHARACTERS), m.addToWhitelist(mom, "\u202E").unwrapErr())
        assertEquals(ListError.InvalidLabel(TextError.TOO_LONG), m.addToWhitelist(mom, "a".repeat(65)).unwrapErr())
        assertEquals(ListError.InvalidNote(TextError.TOO_LONG), m.addToWhitelist(mom, null, "a".repeat(501)).unwrapErr())
        assertTrue(m.entries(ListType.WHITELIST).isEmpty())
    }

    @Test
    fun `conflict with whitelist is rejected by default`() {
        val m = manager()
        m.addToWhitelist(mom).unwrap()
        assertEquals(ListError.ConflictsWithOtherList(ListType.WHITELIST), m.addToBlacklist("0917 123 4567").unwrapErr())
        assertEquals(1, m.entries(ListType.WHITELIST).size)
        assertTrue(m.entries(ListType.BLACKLIST).isEmpty())
    }

    @Test
    fun `conflict with blacklist is rejected by default`() {
        val m = manager()
        m.addToBlacklist(mom).unwrap()
        assertEquals(ListError.ConflictsWithOtherList(ListType.BLACKLIST), m.addToWhitelist(mom).unwrapErr())
        assertEquals(1, m.entries(ListType.BLACKLIST).size)
    }

    @Test
    fun `move resolves a conflict by removing the opposite entry`() {
        val m = manager()
        m.addToWhitelist(mom).unwrap()
        m.addToBlacklist(mom, onConflict = ConflictResolution.MOVE).unwrap()
        assertTrue(m.entries(ListType.WHITELIST).isEmpty())
        assertEquals(1, m.entries(ListType.BLACKLIST).size)
    }

    @Test
    fun `move at a full list changes nothing`() {
        val m = manager(max = 1)
        m.addToWhitelist(mom).unwrap()
        m.addToBlacklist("09170000001").unwrap()
        assertEquals(ListError.LimitReached, m.addToBlacklist(mom, onConflict = ConflictResolution.MOVE).unwrapErr())
        assertEquals(1, m.entries(ListType.WHITELIST).size)
    }

    @Test
    fun `list size limit is enforced`() {
        val m = manager(max = 2)
        m.addToWhitelist("09170000001").unwrap()
        m.addToWhitelist("09170000002").unwrap()
        assertEquals(ListError.LimitReached, m.addToWhitelist("09170000003").unwrapErr())
    }

    @Test
    fun `temporary block expires and can be added again`() {
        val m = manager()
        val block = m.addToBlacklist(mom, expiresAtMillis = now + 1_000).unwrap()
        assertEquals(now + 1_000, block.expiresAtMillis)

        now += 999
        assertTrue(m.purgeExpired().isEmpty())
        assertEquals(1, m.snapshot().blacklist.size)

        now += 1
        assertEquals(listOf(block), m.purgeExpired())
        assertTrue(m.snapshot().blacklist.isEmpty())

        val again = m.addToBlacklist(mom).unwrap()
        assertEquals(2L, again.id)
    }

    @Test
    fun `expired block does not count as duplicate or conflict`() {
        val m = manager()
        m.addToBlacklist(mom, expiresAtMillis = now + 10).unwrap()
        now += 10
        m.addToWhitelist(mom).unwrap()
        assertTrue(m.entries(ListType.BLACKLIST).isEmpty())
    }

    @Test
    fun `invalid expiry values are rejected`() {
        val m = manager()
        assertEquals(ListError.InvalidExpiry, m.addToBlacklist(mom, expiresAtMillis = now).unwrapErr())
        assertEquals(ListError.InvalidExpiry, m.addToBlacklist(mom, expiresAtMillis = now - 1).unwrapErr())
    }

    @Test
    fun `block expiry can be changed and cleared`() {
        val m = manager()
        val entry = m.addToBlacklist(mom).unwrap()
        assertEquals(now + 5_000, m.setBlockExpiry(entry.id, now + 5_000).unwrap().expiresAtMillis)
        assertNull(m.setBlockExpiry(entry.id, null).unwrap().expiresAtMillis)
        assertEquals(ListError.InvalidExpiry, m.setBlockExpiry(entry.id, now).unwrapErr())
        assertEquals(ListError.NotFound, m.setBlockExpiry(999L, now + 1).unwrapErr())
    }

    @Test
    fun `block expiry survives a backwards clock without throwing`() {
        val m = manager()
        val entry = m.addToBlacklist(mom).unwrap()
        now = 500_000L // clock moved before the entry's creation time
        assertEquals(ListError.InvalidExpiry, m.setBlockExpiry(entry.id, 600_000L).unwrapErr())
    }

    @Test
    fun `edit updates label and note and keeps identity`() {
        val m = manager()
        val entry = m.addToWhitelist(mom, "Mom").unwrap()
        now += 50
        val edited = m.edit(ListType.WHITELIST, entry.id, "Mother", "updated").unwrap()
        assertEquals("Mother", edited.label)
        assertEquals("updated", edited.note)
        assertEquals(entry.id, edited.id)
        assertEquals(entry.createdAtMillis, edited.createdAtMillis)
        assertEquals(edited, m.entries(ListType.WHITELIST).single())
    }

    @Test
    fun `edit failures leave the entry unchanged`() {
        val m = manager()
        val entry = m.addToWhitelist(mom, "Mom").unwrap()
        assertEquals(ListError.NotFound, m.edit(ListType.WHITELIST, 99L, "x", "y").unwrapErr())
        assertEquals(ListError.NotFound, m.edit(ListType.BLACKLIST, entry.id, "x", "y").unwrapErr())
        assertEquals(ListError.InvalidLabel(TextError.UNSAFE_CHARACTERS), m.edit(ListType.WHITELIST, entry.id, "\u202E", "").unwrapErr())
        assertEquals(entry, m.entries(ListType.WHITELIST).single())
    }

    @Test
    fun `remove returns the entry and reports unknown ids`() {
        val m = manager()
        val entry = m.addToBlacklist(mom).unwrap()
        assertEquals(ListError.NotFound, m.remove(ListType.WHITELIST, entry.id).unwrapErr())
        assertEquals(entry, m.remove(ListType.BLACKLIST, entry.id).unwrap())
        assertEquals(ListError.NotFound, m.remove(ListType.BLACKLIST, entry.id).unwrapErr())
        assertTrue(m.snapshot().blacklist.isEmpty())
    }

    @Test
    fun `contact import adds valid numbers and reports everything it skipped`() {
        val m = manager(max = 3)
        m.addToBlacklist("09170000001").unwrap()

        val report = m.importTrusted(
            listOf(
                ContactImport("Alice", listOf("0917 000 0002", "+63 917 000 0002")),
                ContactImport("Bob\u202E", listOf("09170000003")),
                ContactImport("Carol", listOf("09170000001")),
                ContactImport("Dave", listOf("not a number!")),
                ContactImport("Eve", listOf("09170000004", "09170000005")),
            ),
        )

        assertEquals(listOf("Alice", "", "Eve"), report.added.map { it.label })
        assertEquals(1, report.duplicates)
        assertEquals(1, report.conflicts)
        assertEquals(1, report.invalid)
        assertEquals(1, report.limitReached)
        assertEquals(1, m.entries(ListType.BLACKLIST).size)
    }

    @Test
    fun `restore replaces state and continues id sequence`() {
        val m = manager()
        val a = SenderEntry(5L, SenderAddress.Phone("+639170000001"), "", "", 1L)
        val b = SenderEntry(9L, SenderAddress.Phone("+639170000002"), "", "", 1L, expiresAtMillis = now + 100)
        m.restore(listOf(a), listOf(b)).unwrap()
        assertEquals(listOf(a), m.entries(ListType.WHITELIST))
        assertEquals(listOf(b), m.entries(ListType.BLACKLIST))
        assertEquals(10L, m.addToWhitelist("09170000003").unwrap().id)
    }

    @Test
    fun `restore validates input and is all or nothing`() {
        val m = manager(max = 2)
        val kept = m.addToWhitelist(mom).unwrap()
        val p1 = SenderAddress.Phone("+639170000001")
        val p2 = SenderAddress.Phone("+639170000002")
        val p3 = SenderAddress.Phone("+639170000003")

        assertEquals(
            RestoreError.DUPLICATE_ADDRESS,
            m.restore(listOf(SenderEntry(1, p1, "", "", 1L), SenderEntry(2, p1, "", "", 1L)), emptyList()).unwrapErr(),
        )
        assertEquals(
            RestoreError.DUPLICATE_ID,
            m.restore(listOf(SenderEntry(1, p1, "", "", 1L)), listOf(SenderEntry(1, p2, "", "", 1L))).unwrapErr(),
        )
        assertEquals(
            RestoreError.TOO_MANY_ENTRIES,
            m.restore(
                listOf(SenderEntry(1, p1, "", "", 1L), SenderEntry(2, p2, "", "", 1L), SenderEntry(3, p3, "", "", 1L)),
                emptyList(),
            ).unwrapErr(),
        )
        assertEquals(
            RestoreError.EXPIRY_ON_WHITELIST,
            m.restore(listOf(SenderEntry(1, p1, "", "", 1L, expiresAtMillis = 5L)), emptyList()).unwrapErr(),
        )
        assertEquals(listOf(kept), m.entries(ListType.WHITELIST))
    }

    @Test
    fun `snapshots are immutable copies`() {
        val m = manager()
        m.addToWhitelist("09170000001").unwrap()
        val before = m.snapshot()
        m.addToWhitelist("09170000002").unwrap()
        assertEquals(1, before.whitelist.size)
        assertEquals(2, m.snapshot().whitelist.size)
    }

    @Test
    fun `concurrent adds are serialised and ids stay unique`() {
        val m = manager()
        val ids = Collections.synchronizedList(ArrayList<Long>())
        val threads = (0 until 8).map { t ->
            thread {
                for (i in 0 until 50) {
                    val number = String.format(Locale.ROOT, "+63917%07d", t * 1000 + i)
                    ids.add(m.addToWhitelist(number).unwrap().id)
                }
            }
        }
        threads.forEach { it.join() }
        assertEquals(400, m.entries(ListType.WHITELIST).size)
        assertEquals(400, ids.toSet().size)
    }

    @Test
    fun `entry invariants`() {
        val unresolvable = SenderAddress.Unresolvable(UnresolvableReason.EMPTY)
        kotlin.test.assertFailsWith<IllegalArgumentException> { SenderEntry(1, unresolvable, "", "", 1L) }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            SenderEntry(1, SenderAddress.Phone(mom), "", "", 10L, expiresAtMillis = 10L)
        }
    }
}
