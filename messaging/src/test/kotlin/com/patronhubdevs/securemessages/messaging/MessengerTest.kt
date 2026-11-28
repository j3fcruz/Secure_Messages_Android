package com.patronhubdevs.securemessages.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MessengerTest {
    private var now = 1_700_000_000_000L
    private val m = Messenger { now }

    private fun user(name: String) = m.createIdentity(VaultState(), name)

    /** Alice and Bob who have added each other. */
    private fun connected(): Triple<VaultState, VaultState, Pair<String, String>> {
        var a = user("Alice"); var b = user("Bob")
        val (a2, ra) = m.addContact(a, m.myCard(b)!!); a = a2
        val (b2, rb) = m.addContact(b, m.myCard(a)!!); b = b2
        return Triple(a, b, (assertIs<AddContactResult.Added>(ra).contact.id) to (assertIs<AddContactResult.Added>(rb).contact.id))
    }

    @Test
    fun `end to end conversation both directions`() {
        var (a, b, ids) = connected()
        val (aId, bId) = ids // aId = Bob's id in Alice's vault; bId = Alice's id in Bob's vault
        val (a1, c1) = m.compose(a, aId, "  hello bob  "); a = a1
        val sent = assertIs<ComposeResult.Ok>(c1).message
        assertEquals("hello bob", sent.body)
        val (b1, r1) = m.receive(b, sent.wire!!); b = b1
        val got = assertIs<ReceiveResult.Received>(r1)
        assertEquals("hello bob", got.message.body)
        assertFalse(got.message.outgoing)
        assertEquals(bId, got.contact.id)

        val (b2, c2) = m.compose(b, bId, "hi alice"); b = b2
        val (a3, r2) = m.receive(a, assertIs<ComposeResult.Ok>(c2).message.wire!!); a = a3
        assertEquals("hi alice", assertIs<ReceiveResult.Received>(r2).message.body)
        assertEquals(listOf("hello bob", "hi alice"), a.thread(aId).map { it.body })
        assertEquals(2, b.thread(bId).size)
    }

    @Test
    fun `replaying a message is detected even after it was deleted`() {
        var (a, b, ids) = connected()
        val (a1, c) = m.compose(a, ids.first, "once"); a = a1
        val wire = assertIs<ComposeResult.Ok>(c).message.wire!!
        val (b1, r1) = m.receive(b, wire); b = b1
        val msg = assertIs<ReceiveResult.Received>(r1).message
        assertIs<ReceiveResult.Duplicate>(m.receive(b, wire).second)
        b = m.deleteMessage(b, msg.id)
        assertTrue(b.messages.isEmpty())
        assertIs<ReceiveResult.Duplicate>(m.receive(b, wire).second)
    }

    @Test
    fun `receive from unknown sender is held unopened and no message is stored`() {
        val (a, _, ids) = connected()
        val carol = user("Carol")
        val (carol2, _) = m.addContact(carol, m.myCard(a)!!)
        val (_, c) = m.compose(carol2, carol2.contacts.single().id, "psst")
        val wire = assertIs<ComposeResult.Ok>(c).message.wire!!
        val (after, r) = m.receive(a, wire)
        assertIs<ReceiveResult.NeedsCard>(r)
        assertEquals(a.messages, after.messages)
        assertEquals(1, after.unknownRequests.size)
        assertNotNull(ids)
    }

    @Test
    fun `contact handling covers own card, duplicates, name clash and bad cards`() {
        val a = user("Alice"); val b = user("Bob")
        assertEquals(AddContactResult.OwnCard, m.addContact(a, m.myCard(a)!!).second)
        val (a1, r1) = m.addContact(a, m.myCard(b)!!)
        assertNull(assertIs<AddContactResult.Added>(r1).sameNameAs)
        assertIs<AddContactResult.AlreadyKnown>(m.addContact(a1, m.myCard(b)!!).second)
        val impostor = user("bob") // same name, different keys
        val (a2, r2) = m.addContact(a1, m.myCard(impostor)!!)
        assertNotNull(assertIs<AddContactResult.Added>(r2).sameNameAs)
        assertEquals(2, a2.contacts.size)
        assertEquals(AddContactResult.Invalid(CardError.FORMAT), m.addContact(a2, "junk").second)
        assertEquals(AddContactResult.NoIdentity, m.addContact(VaultState(), m.myCard(b)!!).second)
    }

    @Test
    fun `compose validates input`() {
        val (a, _, ids) = connected()
        assertEquals(ComposeResult.EmptyBody, m.compose(a, ids.first, "   ").second)
        assertEquals(ComposeResult.TooLong, m.compose(a, ids.first, "x".repeat(MessageCrypto.MAX_BODY_BYTES + 1)).second)
        assertEquals(ComposeResult.UnknownContact, m.compose(a, "00".repeat(32), "hi").second)
        assertEquals(ComposeResult.NoIdentity, m.compose(VaultState(), ids.first, "hi").second)
    }

    @Test
    fun `verification flag and contact deletion`() {
        var (a, _, ids) = connected()
        a = m.setVerified(a, ids.first, true)
        assertTrue(a.contact(ids.first)!!.verified)
        a = m.compose(a, ids.first, "bye").first
        a = m.deleteContact(a, ids.first)
        assertTrue(a.contacts.isEmpty() && a.messages.isEmpty())
    }

    @Test
    fun `retention deletes only expired messages`() {
        var (a, _, ids) = connected()
        a = m.compose(a, ids.first, "old").first
        a = m.markHandedOff(a, a.messages.last().id, "TEST")
        now += 10 * 86_400_000L
        a = m.compose(a, ids.first, "new").first
        a = m.markHandedOff(a, a.messages.last().id, "TEST")
        a = m.setAutoDelete(a, 7)
        fun obs() = com.patronhubdevs.securemessages.core.retention.ClockObservation(now, now, "boot")
        a = m.runCleanup(a, obs()).first
        assertEquals(listOf("new"), a.messages.map { it.body })
        assertEquals(CleanupOutcome.NOTHING_TO_DELETE, m.runCleanup(a, obs()).second.outcome)
        assertTrue(m.runCleanup(m.setAutoDelete(a, 0), obs()).first.messages.size == 1)
    }

    @Test
    fun `received messages are stamped with local time, not the sender clock`() {
        val (a, b, ids) = connected()
        val wire = assertIs<ComposeResult.Ok>(m.compose(a, ids.first, "time").second).message.wire!!
        now += 5_000
        val got = assertIs<ReceiveResult.Received>(m.receive(b, wire).second)
        assertEquals(now, got.message.timestampMillis)
    }
}
