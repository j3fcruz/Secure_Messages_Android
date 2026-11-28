package com.patronhubdevs.securemessages.messaging

import com.patronhubdevs.securemessages.core.retention.ClockCheck
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RetentionTest {
    private val w = World()
    private val m = w.m
    private val day = Limits.DAY_MILLIS
    private var counter = 0

    private fun msg(contact: String, ageMillis: Long, outgoing: Boolean = false, delivery: Delivery? = null, read: Boolean = true, att: String? = null): StoredMessage {
        val id = (counter++).toString(16).padStart(32, '0')
        return StoredMessage(
            id, contact, outgoing, w.now - ageMillis, "body$counter", null,
            delivery = delivery ?: if (outgoing) Delivery.HANDED_OFF else Delivery.RECEIVED, read = read,
            attachment = att?.let { AttachmentRef(it, "00".repeat(32), "11".repeat(32), 10, "f.bin", "application/octet-stream") },
        )
    }

    private fun base(vararg messages: StoredMessage): Pair<VaultState, Pair<String, String>> {
        val (a, _, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val (a2, rc) = m.addContact(a, w.card(w.user("Carol")))
        val cInA = (rc as AddContactResult.Added).contact.id
        return a2.copy(messages = messages.toList().map { if (it.contactId == "B") it.copy(contactId = bInA) else if (it.contactId == "C") it.copy(contactId = cInA) else it }) to (bInA to cInA)
    }

    private fun run(s: VaultState, confirmed: Boolean = false) = m.runCleanup(s, obs(w.now), confirmed)

    @Test
    fun `all presets and a custom duration expire exactly at their boundary`() {
        val presets = listOf(24L * 3_600_000, 3 * day, 7 * day, 14 * day, 30 * day, 5 * day + 7 * 3_600_000)
        for (p in presets) {
            val (s0, _) = base(msg("B", p + 1), msg("B", p), msg("B", p - 1))
            val s = m.setAutoDeleteMillis(s0, p)
            val (n, rep) = run(s)
            assertEquals(2, rep.deletedMessages, "preset $p")      // boundary instant counts as expired
            assertEquals(1, n.messages.size)
            assertEquals(CleanupOutcome.DELETED, rep.outcome)
        }
    }

    @Test
    fun `per-conversation policy overrides the global one in both directions`() {
        val (s0, ids) = base(msg("B", 3 * day), msg("C", 3 * day), msg("B", 40 * day), msg("C", 40 * day))
        var s = m.setAutoDelete(s0, 30)
        s = m.setContactRetention(s, ids.first, 24L * 3_600_000)   // Bob: 24 h, stricter
        s = m.setContactRetention(s, ids.second, 0L)               // Carol: never, looser
        val (n, rep) = run(s)
        assertEquals(2, rep.deletedMessages)                       // Bob's two, none of Carol's
        assertEquals(2, n.messages.size); assertTrue(n.messages.all { it.contactId == ids.second })
        assertNull(m.setContactRetention(s, ids.first, null).contact(ids.first)!!.retentionMillis)
    }

    @Test
    fun `private vault conversations use the vault retention, not the global or conversation one`() {
        val (s0, ids) = base(msg("B", 10 * day), msg("C", 10 * day))
        var s = m.setAutoDelete(s0, 3650)                          // global: effectively never
        s = m.setVaulted(s, ids.first, true)
        s = m.setVaultRetentionMillis(s, 7 * day)
        s = m.setContactRetention(s, ids.first, 0L)                // ignored for vaulted conversations
        val (n, rep) = run(s)
        assertEquals(1, rep.deletedMessages); assertEquals(ids.second, n.messages.single().contactId)
        assertEquals(0, run(m.setVaultRetentionMillis(s, 0)).second.deletedMessages)
    }

    @Test
    fun `unread incoming and queued outgoing messages are protected, failed ones are not`() {
        val (s0, _) = base(
            msg("B", 20 * day, read = false), msg("B", 20 * day, outgoing = true, delivery = Delivery.QUEUED),
            msg("B", 20 * day, outgoing = true, delivery = Delivery.FAILED), msg("B", 20 * day),
        )
        val s = m.setAutoDelete(s0, 7)
        val (n, rep) = run(s)
        assertEquals(2, rep.deletedMessages)
        assertEquals(2, n.messages.size)
        assertEquals(3, run(m.setDeleteUnread(s, true)).second.deletedMessages)
    }

    @Test
    fun `moving the clock forward cannot trigger deletion and waiting does not help`() {
        val (s0, _) = base(msg("B", 2 * day))
        var s = m.setAutoDelete(s0, 30)
        s = m.runCleanup(s, obs(w.now, mono = 10_000)).first                    // anchor recorded at a sane time
        assertEquals(1, s.messages.size)
        w.now += 40 * day                                                       // user (or attacker) sets the clock 40 days ahead
        val (held, rep) = m.runCleanup(s, obs(w.now, mono = 10_000 + 3_600_000))
        assertEquals(CleanupOutcome.SKIPPED_CLOCK, rep.outcome); assertEquals(ClockCheck.JUMPED_FORWARD, rep.clockCheck)
        assertEquals(1, held.messages.size); assertEquals("JUMPED_FORWARD", held.clockHold)
        val (still, rep2) = m.runCleanup(held, obs(w.now + 2 * day, mono = 10_000 + 3_600_000 + 2 * day))
        // even after more (consistent) time passes the anchor was not advanced, so the original jump keeps blocking deletion
        assertEquals(CleanupOutcome.SKIPPED_CLOCK, rep2.outcome); assertEquals(1, still.messages.size)
        val (done, rep3) = m.runCleanup(still, obs(w.now + 2 * day, mono = 10_000 + 3_600_000 + 2 * day), confirmed = true)
        assertEquals(CleanupOutcome.DELETED, rep3.outcome); assertTrue(done.messages.isEmpty()); assertNull(done.clockHold)
    }

    @Test
    fun `a backwards or implausible clock pauses deletion and an implausible clock cannot be confirmed`() {
        val (s0, _) = base(msg("B", 100 * day))
        val s = m.setAutoDelete(s0, 7).copy(clockAnchor = ClockAnchor(w.now, 5_000, "boot-1"))
        assertEquals(ClockCheck.WENT_BACKWARDS, m.runCleanup(s, obs(w.now - 3 * day, mono = 5_000 + 60_000)).second.clockCheck)
        val bad = m.runCleanup(s, obs(1_000L), confirmed = true)
        assertEquals(CleanupOutcome.SKIPPED_CLOCK, bad.second.outcome); assertEquals(1, bad.first.messages.size)
    }

    @Test
    fun `mass deletion is held for confirmation`() {
        val many = List(120) { msg("B", 50 * day) }
        val (s0, _) = base(*many.toTypedArray())
        val s = m.setAutoDelete(s0, 7)
        val (held, rep) = run(s)
        assertEquals(CleanupOutcome.HELD_FOR_CONFIRMATION, rep.outcome); assertEquals(120, rep.held)
        assertEquals(120, held.messages.size); assertEquals(HOLD_MASS_DELETION, held.clockHold)
        val (done, rep2) = run(held, confirmed = true)
        assertEquals(120, rep2.deletedMessages); assertTrue(done.messages.isEmpty())
    }

    @Test
    fun `attachments of deleted messages are reported for file cleanup, shared ones are kept`() {
        val (s0, _) = base(msg("B", 20 * day, att = "aa".repeat(16)), msg("B", 20 * day, att = "bb".repeat(16)), msg("B", 1 * day, att = "bb".repeat(16)))
        val (n, rep) = run(m.setAutoDelete(s0, 7))
        assertEquals(listOf("aa".repeat(16)), rep.deletedAttachmentIds)       // "bb" is still referenced by a newer message
        assertEquals(1, n.messages.size)
    }

    @Test
    fun `manual deletion and orphan detection`() {
        val (s, ids) = base(msg("B", 1 * day, att = "cc".repeat(16)), msg("C", 1 * day))
        val deleted = m.clearConversation(s, ids.first)
        assertEquals(listOf("cc".repeat(16)), m.orphanedAttachments(s, deleted))
        assertEquals(1, m.deleteContact(s, ids.second).messages.size)
        assertEquals(0, m.deleteMessage(s, s.messages.first().id).let { m.orphanedAttachments(s, s) }.size)
    }

    @Test
    fun `cleanup history keeps counts only and is bounded`() {
        var (s, _) = base(msg("B", 20 * day))
        s = m.setAutoDelete(s, 7)
        s = run(s).first
        assertEquals(1, s.cleanupLog.sumOf { it.deletedMessages })
        repeat(Limits.MAX_CLEANUP_LOG + 5) { s = run(s).first }
        assertEquals(Limits.MAX_CLEANUP_LOG, s.cleanupLog.size)
        assertFalse(s.cleanupLog.toString().contains("body"))
    }

    @Test
    fun `retention values are clamped to the allowed range`() {
        val (s, _) = base()
        assertEquals(0L, m.setAutoDeleteMillis(s, -5).autoDeleteMillis)
        assertEquals(3_600_000L, m.setAutoDeleteMillis(s, 1).autoDeleteMillis)
        assertEquals(3650 * day, m.setAutoDeleteMillis(s, Long.MAX_VALUE).autoDeleteMillis)
    }
}
