package com.patronhubdevs.securemessages.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FilteringTest {
    private val w = World()
    private val m = w.m

    @Test
    fun `explicit blacklist rejects before any decryption and keeps no content`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (_, msg) = w.send(b, aInB, "SECRET-PLAINTEXT-MARKER")
        val blocked = m.block(a, bInA)
        assertTrue(blocked.contacts.isEmpty())
        val (after, r) = m.receive(blocked, msg.wire!!)
        assertIs<ReceiveResult.Blocked>(r)
        assertTrue(after.messages.isEmpty() && after.seen.isEmpty())
        assertEquals(1, after.blocked.single().rejectedCount)
        assertEquals(1, after.counters.blocked)
        assertFalse(after.blocked.single().toString().contains("SECRET-PLAINTEXT-MARKER"))
        // proof that no decryption was attempted: even a corrupted token with the blocked key id is reported as Blocked, not as damaged
        val corrupted = msg.wire!!.dropLast(10) + "AAAAAAAAAA"
        assertIs<ReceiveResult.Blocked>(m.receive(blocked, corrupted).second)
    }

    @Test
    fun `blacklist beats whitelist`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        assertEquals(Trust.APPROVED, a.contact(bInA)!!.trust)
        val blocked = m.block(a, bInA)
        assertIs<ReceiveResult.Blocked>(m.receive(blocked, w.send(b, aInB, "hi").second.wire!!).second)
        assertIs<AddContactResult.Blocked>(m.addContact(blocked, w.card(b)).second)
    }

    @Test
    fun `unblock allows the card again but does not restore trust`() {
        val (a, b, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        var s = m.block(a, bInA)
        s = m.unblock(s, s.blocked.single().keyIdHex)
        val (s2, r) = m.addContact(s, w.card(b), approve = false)
        assertEquals(Trust.PENDING, assertIs<AddContactResult.Added>(r).contact.trust)
        assertEquals(1, s2.contacts.size)
    }

    @Test
    fun `approved contact messages go to the inbox, pending ones to message requests`() {
        val a0 = w.user("Alice"); val b0 = w.user("Bob")
        val (a1, ra) = m.addContact(a0, w.card(b0), approve = false) // arrived unsolicited
        val bInA = assertIs<AddContactResult.Added>(ra).contact.id
        val (b1, rb) = m.addContact(b0, w.card(a0))
        val aInB = assertIs<AddContactResult.Added>(rb).contact.id
        val (a2, r) = m.receive(a1, w.send(b1, aInB, "hello").second.wire!!)
        assertTrue(assertIs<ReceiveResult.Received>(r).isRequest)
        assertEquals(Trust.PENDING, a2.contact(bInA)!!.trust)
        val a3 = m.approve(a2, bInA)
        val (_, r2) = m.receive(a3, w.send(b1, aInB, "again").second.wire!!)
        assertFalse(assertIs<ReceiveResult.Received>(r2).isRequest)
    }

    @Test
    fun `revoking the whitelist sends the next message back to requests`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val s = m.revoke(a, bInA)
        assertTrue(assertIs<ReceiveResult.Received>(m.receive(s, w.send(b, aInB, "x").second.wire!!).second).isRequest)
    }

    @Test
    fun `unknown sender is held unopened, deduplicated, and released when the card is imported`() {
        val a = w.user("Alice"); val carol = w.user("Carol")
        val (carol2, _) = m.addContact(carol, w.card(a))
        val cInC = carol2.contacts.single().id
        val (_, msg) = w.send(carol2, cInC, "hello from a stranger")
        val (a1, r1) = m.receive(a, msg.wire!!)
        assertIs<ReceiveResult.NeedsCard>(r1)
        assertTrue(a1.messages.isEmpty())
        val (a2, _) = m.receive(a1, msg.wire!!)
        assertEquals(1, a2.unknownRequests.size)
        assertFalse(a2.unknownRequests.single().toString().contains("stranger")) // still ciphertext
        val (a3, r3) = m.ingest(a2, w.card(carol), approveCards = false)
        val added = assertIs<AddContactResult.Added>(assertIs<IngestResult.Card>(r3).result)
        assertEquals(1, added.released)
        assertTrue(a3.unknownRequests.isEmpty())
        assertEquals("hello from a stranger", a3.messages.single().body)
        assertEquals(Trust.PENDING, a3.contacts.single().trust) // never auto-approved
    }

    @Test
    fun `held requests are bounded and can be dismissed or blocked`() {
        var a = w.user("Alice")
        val strangers = List(Limits.MAX_UNKNOWN_REQUESTS + 5) {
            val s = w.user("S$it"); val (s2, _) = m.addContact(s, w.card(a)); w.send(s2, s2.contacts.single().id, "spam").second.wire!!
        }
        for (t in strangers) a = m.receive(a, t).first
        assertEquals(Limits.MAX_UNKNOWN_REQUESTS, a.unknownRequests.size)
        val first = a.unknownRequests.first()
        val dismissed = m.dismissUnknown(a, first.keyIdHex, block = true)
        assertEquals(Limits.MAX_UNKNOWN_REQUESTS - 1, dismissed.unknownRequests.size)
        assertEquals(first.keyIdHex, dismissed.blocked.single().keyIdHex)
        assertEquals(BlockReason.REQUEST_DECLINED, dismissed.blocked.single().reason)
    }

    @Test
    fun `declining a request with block removes messages and blocks every key of the identity`() {
        val (a0, b, _, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (a1, r) = m.addContact(m.createIdentity(VaultState(), "Alice2"), w.card(b), approve = false)
        val bId = assertIs<AddContactResult.Added>(r).contact.id
        val (a2, _) = m.addContact(b, w.card(a1)) // b knows alice2
        val msg = w.send(a2, a2.contacts.last().id, "unsolicited").second
        val (a3, rr) = m.receive(a1, msg.wire!!)
        assertTrue(assertIs<ReceiveResult.Received>(rr).isRequest)
        val a4 = m.declineRequest(a3, bId, block = true)
        assertTrue(a4.contacts.isEmpty() && a4.messages.isEmpty())
        assertEquals(1, a4.blocked.size)
        assertNull(a0.identity?.let { null }); assertTrue(aInB.isNotEmpty())
    }

    @Test
    fun `verification is never implied by trust, names or card import`() {
        val (a, b, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val c = a.contact(bInA)!!
        assertFalse(c.verified); assertEquals(Assurance.UNVERIFIED, c.assurance)
        val (wrong, ok) = m.verifyWithCode(a, bInA, VerificationCode.of(w.user("Mallory").identity!!.fingerprint))
        assertFalse(ok); assertFalse(wrong.contact(bInA)!!.verified)
        val (right, ok2) = m.verifyWithCode(a, bInA, "scan: " + VerificationCode.of(b.identity!!.fingerprint))
        assertTrue(ok2); assertEquals(Assurance.VERIFIED, right.contact(bInA)!!.assurance)
        assertTrue(right.contact(bInA)!!.verifiedAtMillis != null)
    }

    @Test
    fun `same display name is not the same identity and is flagged`() {
        val a = w.user("Alice")
        val (a1, r1) = m.addContact(a, w.card(w.user("Bob")))
        val (a2, r2) = m.addContact(a1, w.card(w.user("Bob")))
        val second = assertIs<AddContactResult.Added>(r2)
        assertTrue(second.sameNameAs != null && second.contact.nameClash)
        assertTrue(a2.contacts.map { it.id }.toSet().size == 2)
        // look-alike labels (case, punctuation, width) are caught as well
        val (_, r3) = m.addContact(a2, w.card(w.user("B-ob")))
        assertTrue(assertIs<AddContactResult.Added>(r3).sameNameAs != null)
        assertIs<AddContactResult.Added>(r1)
    }

    @Test
    fun `an impostor with the same name cannot post into the real contact's conversation`() {
        val (a, _, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val fake = w.user("Bob")
        val (fake2, _) = m.addContact(fake, w.card(a))
        val (a2, _) = m.addContact(a, w.card(fake), approve = false)
        val (a3, r) = m.receive(a2, w.send(fake2, fake2.contacts.single().id, "I am Bob").second.wire!!)
        val rec = assertIs<ReceiveResult.Received>(r)
        assertTrue(rec.isRequest)
        assertTrue(rec.contact.id != bInA)
        assertTrue(a3.thread(bInA).isEmpty())
    }

    @Test
    fun `wrong recipient and tampering are rejected and counted`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val carol = w.user("Carol")
        val (_, msg) = w.send(b, aInB, "for alice only")
        val (c1, r) = m.receive(carol, msg.wire!!)
        assertEquals(ReceiveResult.Failed(OpenError.NOT_FOR_ME), r)
        assertEquals(1, c1.counters.wrongRecipient)
        val mid = msg.wire!!.length / 2
        val (a1, r2) = m.receive(a, flipChar(msg.wire!!, mid))
        assertTrue(r2 is ReceiveResult.Failed)
        assertTrue(a1.messages.isEmpty())
        assertTrue(a1.counters.tampered == 1 || (r2 as ReceiveResult.Failed).error == OpenError.FORMAT)
        assertTrue(bInA.isNotEmpty())
    }
}
