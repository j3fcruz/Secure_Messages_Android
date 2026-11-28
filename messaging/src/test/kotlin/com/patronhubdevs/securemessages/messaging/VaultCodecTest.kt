package com.patronhubdevs.securemessages.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VaultCodecTest {
    private val m = Messenger { 1_700_000_000_000L }

    private fun populated(): VaultState {
        var a = m.createIdentity(VaultState(), "Alice")
        val bob = m.createIdentity(VaultState(), "Bob")
        a = m.addContact(a, m.myCard(bob)!!).first
        a = m.setVerified(a, a.contacts.single().id, true)
        a = m.compose(a, a.contacts.single().id, "persist me ✓").first
        return m.setAutoDelete(a, 30).copy(seen = listOf(SeenId("ab".repeat(16), 5L)))
    }

    @Test
    fun `empty vault round trips`() {
        val d = VaultCodec.decode(VaultCodec.encode(VaultState()))
        assertNull(d.identity); assertTrue(d.contacts.isEmpty() && d.messages.isEmpty())
    }

    @Test
    fun `populated vault round trips and identity still works afterwards`() {
        val s = populated()
        val d = VaultCodec.decode(VaultCodec.encode(s))
        assertEquals(s.identity!!.fingerprint, d.identity!!.fingerprint)
        assertEquals(s.contacts.map { it.id to it.verified }, d.contacts.map { it.id to it.verified })
        assertEquals(s.messages, d.messages)
        assertEquals(s.seenIds, d.seenIds)
        assertEquals(30, d.autoDeleteDays)
    }

    @Test
    fun `restored identity can decrypt what was sent to it`() {
        val bob = Identity.generate("Bob")
        val alice = m.createIdentity(VaultState(), "Alice").identity!!
        val bobCard = (ContactCards.decode(ContactCards.encode(bob)) as Decoded.Ok).value
        val aliceCard = (ContactCards.decode(ContactCards.encode(alice)) as Decoded.Ok).value
        val wire = MessageCrypto.seal(bob, aliceCard, "to restored alice", ByteArray(16) { 1 }, 1)
        val restored = VaultCodec.decode(VaultCodec.encode(VaultState(identity = alice))).identity!!
        val r = MessageCrypto.open(wire, restored) { listOf(bobCard) }
        assertEquals("to restored alice", assertIs<OpenResult.Ok>(r).message.body)
    }

    @Test
    fun `every truncation and a bad header are rejected`() {
        val bytes = VaultCodec.encode(populated())
        for (n in listOf(0, 3, 4, 5, 10, bytes.size / 2, bytes.size - 1)) {
            assertFailsWith<MalformedException>("len $n") { VaultCodec.decode(bytes.copyOf(n)) }
        }
        assertFailsWith<MalformedException> { VaultCodec.decode(bytes.clone().also { it[0] = 'X'.code.toByte() }) }
        assertFailsWith<MalformedException> { VaultCodec.decode(bytes.clone().also { it[4] = 9 }) }
        assertFailsWith<MalformedException> { VaultCodec.decode(bytes + byteArrayOf(0)) }
    }

    @Test
    fun `huge declared counts do not allocate or loop`() {
        val w = ByteWriter().raw("PHDV".toByteArray()).u8(1).u8(0).u16(0).u32(0xFFFF_FFFFL).toByteArray()
        assertFailsWith<MalformedException> { VaultCodec.decode(w) }
    }
}
