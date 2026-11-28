package com.patronhubdevs.securemessages.core.filter

import com.patronhubdevs.securemessages.core.address.DefaultAddressNormalizer
import com.patronhubdevs.securemessages.core.address.RegionRules
import com.patronhubdevs.securemessages.core.address.SenderAddress
import com.patronhubdevs.securemessages.core.common.MillisClock
import com.patronhubdevs.securemessages.core.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class FilterEngineTest {

    private val normalizer = DefaultAddressNormalizer(RegionRules.PH)
    private val engine = FilterEngine(normalizer)
    private val now = 5_000_000L

    private val mom = "+639171234567"
    private val stranger = "0917 555 0100"

    private fun lists(trusted: List<String> = emptyList(), blocked: List<String> = emptyList()): ListSnapshot {
        val manager = SenderListManager(normalizer, MillisClock { now })
        trusted.forEach { manager.addToWhitelist(it).unwrap() }
        blocked.forEach { manager.addToBlacklist(it).unwrap() }
        return manager.snapshot()
    }

    private fun classify(
        sender: String?,
        lists: ListSnapshot = ListSnapshot.EMPTY,
        mode: FilteringMode = FilteringMode.NORMAL_INBOX,
        known: Boolean = false,
        custom: CustomFilterRules = CustomFilterRules(),
    ): FilterDecision = engine.classify(sender, known, lists, FilterConfig(mode, custom), now)

    // ---- precedence ----

    @Test
    fun `whitelist wins in every mode`() {
        val l = lists(trusted = listOf(mom))
        FilteringMode.entries.forEach { mode ->
            val d = classify("0917 123 4567", l, mode)
            assertEquals(Route.INBOX, d.route, "mode $mode")
            assertEquals(FilterReason.WHITELISTED, d.reason, "mode $mode")
            assertFalse(d.whitelistOverrodeBlacklist)
        }
    }

    @Test
    fun `whitelist overrides an active blacklist entry for the same address`() {
        val addr = SenderAddress.Phone(mom)
        val m = SenderListManager(normalizer, MillisClock { now })
        m.restore(listOf(SenderEntry(1, addr, "", "", 1L)), listOf(SenderEntry(2, addr, "", "", 1L))).unwrap()
        val d = classify("0917 123 4567", m.snapshot())
        assertEquals(Route.INBOX, d.route)
        assertEquals(FilterReason.WHITELISTED, d.reason)
        assertTrue(d.whitelistOverrodeBlacklist)
    }

    @Test
    fun `an expired blacklist entry is not reported as overridden`() {
        val addr = SenderAddress.Phone(mom)
        val m = SenderListManager(normalizer, MillisClock { now })
        m.restore(
            listOf(SenderEntry(1, addr, "", "", 1L)),
            listOf(SenderEntry(2, addr, "", "", 1L, expiresAtMillis = 2L)),
        ).unwrap()
        assertFalse(classify(mom, m.snapshot()).whitelistOverrodeBlacklist)
    }

    @Test
    fun `blacklist overrides mode rules in every mode`() {
        val l = lists(blocked = listOf(mom))
        FilteringMode.entries.forEach { mode ->
            val d = classify(mom, l, mode, known = true)
            assertEquals(Route.BLOCKED, d.route, "mode $mode")
            assertEquals(FilterReason.BLACKLISTED, d.reason, "mode $mode")
        }
    }

    @Test
    fun `expired temporary block is ignored`() {
        val addr = SenderAddress.Phone(mom)
        val m = SenderListManager(normalizer, MillisClock { now })
        m.restore(emptyList(), listOf(SenderEntry(1, addr, "", "", 1L, expiresAtMillis = 2L))).unwrap()
        val d = classify(mom, m.snapshot())
        assertEquals(Route.INBOX, d.route)
        assertEquals(FilterReason.NO_RULE_MATCHED, d.reason)
    }

    @Test
    fun `active temporary block applies until expiry instant`() {
        val addr = SenderAddress.Phone(mom)
        val m = SenderListManager(normalizer, MillisClock { now })
        m.restore(emptyList(), listOf(SenderEntry(1, addr, "", "", 1L, expiresAtMillis = now + 1))).unwrap()
        val snapshot = m.snapshot()
        assertEquals(Route.BLOCKED, engine.classify(mom, false, snapshot, FilterConfig(), now).route)
        assertEquals(Route.INBOX, engine.classify(mom, false, snapshot, FilterConfig(), now + 1).route)
    }

    // ---- matching safety ----

    @Test
    fun `formatting variants all match the same blacklist entry`() {
        val l = lists(blocked = listOf(mom))
        listOf("0917-123-4567", "639171234567", "+63 917 123 4567", "09171234567").forEach {
            assertEquals(Route.BLOCKED, classify(it, l).route, "sender $it")
        }
    }

    @Test
    fun `a near miss number is not blocked`() {
        assertEquals(Route.INBOX, classify("+639171234568", lists(blocked = listOf(mom))).route)
    }

    @Test
    fun `unresolvable senders are never blocked`() {
        val l = lists(blocked = listOf(mom))
        listOf(null, "", "6391234567", "+63917123456789", "+639171234567x", "+0639171234567").forEach {
            val d = classify(it, l)
            assertNotEquals(Route.BLOCKED, d.route, "sender $it")
            assertEquals(Route.INBOX, d.route, "sender $it")
        }
    }

    @Test
    fun `alphanumeric blacklist entries match case insensitively and exactly`() {
        val l = lists(blocked = listOf("SPAM"))
        assertEquals(Route.BLOCKED, classify("spam", l).route)
        assertEquals(Route.INBOX, classify("SPAM2", l).route)
    }

    @Test
    fun `short code blacklist entries match only that short code`() {
        val l = lists(blocked = listOf("2929"))
        assertEquals(Route.BLOCKED, classify("2929", l).route)
        assertEquals(Route.INBOX, classify("2930", l).route)
    }

    // ---- mode rules ----

    @Test
    fun `normal inbox delivers unknown senders`() {
        val d = classify(stranger)
        assertEquals(Route.INBOX, d.route)
        assertEquals(FilterReason.NO_RULE_MATCHED, d.reason)
    }

    @Test
    fun `trusted only filters everyone who is not whitelisted including contacts`() {
        val d = classify(stranger, mode = FilteringMode.TRUSTED_ONLY)
        assertEquals(Route.FILTERED, d.route)
        assertEquals(FilterReason.NOT_TRUSTED, d.reason)
        assertEquals(Route.FILTERED, classify(stranger, mode = FilteringMode.TRUSTED_ONLY, known = true).route)
        assertEquals(Route.FILTERED, classify(null, mode = FilteringMode.TRUSTED_ONLY).route)
    }

    @Test
    fun `unknown to filtered keeps contacts and filters strangers`() {
        val unknownDecision = classify(stranger, mode = FilteringMode.UNKNOWN_TO_FILTERED)
        assertEquals(Route.FILTERED, unknownDecision.route)
        assertEquals(FilterReason.UNKNOWN_SENDER, unknownDecision.reason)

        val contactDecision = classify(stranger, mode = FilteringMode.UNKNOWN_TO_FILTERED, known = true)
        assertEquals(Route.INBOX, contactDecision.route)
        assertEquals(FilterReason.KNOWN_CONTACT, contactDecision.reason)
    }

    @Test
    fun `custom mode applies per address kind`() {
        val rules = CustomFilterRules(
            knownContacts = Disposition.INBOX,
            unknownPhoneNumbers = Disposition.FILTERED,
            shortCodes = Disposition.FILTERED,
            alphanumericSenders = Disposition.INBOX,
            unresolvable = Disposition.FILTERED,
        )
        fun route(sender: String?, known: Boolean = false) =
            classify(sender, mode = FilteringMode.CUSTOM, known = known, custom = rules)

        assertEquals(Route.FILTERED, route(stranger).route)
        assertEquals(Route.FILTERED, route("2929").route)
        assertEquals(Route.INBOX, route("GLOBE").route)
        assertEquals(Route.FILTERED, route("6391234567").route)
        assertEquals(Route.FILTERED, route(null).route)
        assertEquals(Route.INBOX, route(stranger, known = true).route)
        assertEquals(FilterReason.CUSTOM_RULE, route(stranger).reason)
    }

    @Test
    fun `decision carries the normalized address`() {
        assertEquals(SenderAddress.Phone(mom), classify("0917 123 4567").address)
    }
}
