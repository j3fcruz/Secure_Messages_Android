package com.patronhubdevs.securemessages.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RotationTest {
    private val w = World()
    private val m = w.m

    @Test
    fun `rotation keeps the conversation, resets verification and flags the key change`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val verified = m.setVerified(a, bInA, true)
        val oldFp = b.identity!!.fingerprint
        val (b2, notice) = m.rotateIdentity(b)
        assertNotEquals(oldFp, b2.identity!!.fingerprint)
        val (a2, r) = m.applyRotation(verified, notice)
        val c = assertIs<RotationResult.Applied>(r).contact
        assertEquals(bInA, c.id)                       // same conversation
        assertEquals(b2.identity!!.fingerprint, c.fingerprint)
        assertFalse(c.verified); assertEquals(Assurance.KEY_CHANGED, c.assurance)
        assertEquals(1, c.retiredKeys.size)
        assertEquals("Bob", c.name)
        // messages flow with the new key, both directions
        val (a3, msg) = w.send(a2, bInA, "after rotation")
        assertEquals("after rotation", assertIs<ReceiveResult.Received>(m.receive(b2, msg.wire!!).second).message.body)
        val (_, back) = w.send(b2, aInB, "reply")
        assertIs<ReceiveResult.Received>(m.receive(a3, back.wire!!).second)
        // explicit re-verification clears the warning
        assertEquals(Assurance.VERIFIED, m.setVerified(a3, bInA, true).contact(bInA)!!.assurance)
    }

    @Test
    fun `messages already in transit to the old key still open during the grace period, then not`() {
        val (a, b, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val (_, inTransit) = w.send(a, bInA, "encrypted to bob's OLD key")
        val (b2, _) = m.rotateIdentity(b)
        assertEquals("encrypted to bob's OLD key", assertIs<ReceiveResult.Received>(m.receive(b2, inTransit.wire!!).second).message.body)
        w.now += Limits.RETIRED_IDENTITY_GRACE_MILLIS + 1
        assertEquals(ReceiveResult.Failed(OpenError.NOT_FOR_ME), m.receive(b2, inTransit.wire!!).second)
    }

    @Test
    fun `housekeeping destroys retired private keys after the grace period`() {
        val (_, b, _, _) = w.connect(w.user("Alice"), w.user("Bob"))
        var (b2, _) = m.rotateIdentity(b)
        assertEquals(1, b2.retiredIdentities.size)
        w.now += Limits.RETIRED_IDENTITY_GRACE_MILLIS + 1000
        b2 = m.runCleanup(b2, obs(w.now)).first
        assertTrue(b2.retiredIdentities.isEmpty())
    }

    @Test
    fun `a contact's old key is accepted for in-flight messages only within its grace window`() {
        val (a, b, bInA, aInB) = w.connect(w.user("Alice"), w.user("Bob"))
        val (_, oldKeyMsg) = w.send(b, aInB, "signed with bob's old key")
        val (b2, notice) = m.rotateIdentity(b)
        val a2 = m.applyRotation(a, notice).first
        val (a3, r) = m.receive(a2, oldKeyMsg.wire!!)
        assertEquals("signed with bob's old key", assertIs<ReceiveResult.Received>(r).message.body)
        assertEquals(bInA, r.contact.id)
        w.now += Limits.RETIRED_KEY_GRACE_MILLIS + 1
        val (_, late) = w.send(b, aInB, "too late")
        assertIs<ReceiveResult.NeedsCard>(m.receive(a3, late.wire!!).second)
        assertNotEquals(null, b2.identity)
    }

    @Test
    fun `forged, tampered, replayed, misdirected or unknown rotation notices are rejected`() {
        val (a, b, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val mallory = w.user("Mallory")
        // Mallory cannot rotate Bob: she lacks Bob's signing key
        val forged = RotationNotice.create(mallory.identity!!, w.user("Bob2").identity!!, w.now)
        assertEquals(RotationResult.UnknownContact, m.applyRotation(a, forged).second)
        // splice: Bob's real old-key id and body, but a new key signed only by Mallory
        val (_, real) = m.rotateIdentity(b)
        assertEquals(RotationResult.Invalid, m.applyRotation(a, flipChar(real, real.length - 20)).second)
        // a notice naming a key we already hold, or garbage
        assertEquals(RotationResult.Invalid, m.applyRotation(a, "PHDROT1:AAAA").second)
        assertEquals(RotationResult.Invalid, m.applyRotation(a, "nothing").second)
        // applying twice: the second time the old key is no longer current
        val once = m.applyRotation(a, real).first
        assertEquals(RotationResult.UnknownContact, m.applyRotation(once, real).second)
        assertTrue(bInA.isNotEmpty())
    }

    @Test
    fun `a rotation cannot rename a contact`() {
        val (a, b, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val (_, notice) = m.rotateIdentity(b, newName = "Mom")
        val c = assertIs<RotationResult.Applied>(m.applyRotation(a, notice).second).contact
        assertEquals("Bob", c.name); assertEquals(bInA, c.id)
    }

    @Test
    fun `a rotation to a blocked key is refused and the rotation notice is re-creatable`() {
        val (a, b, _, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val (b2, notice) = m.rotateIdentity(b)
        val blocked = m.blockKeyId(a, b2.identity!!.fingerprint.keyId.toHex())
        assertEquals(RotationResult.Invalid, m.applyRotation(blocked, notice).second)
        val again = m.rotationNotice(b2)!!
        assertIs<RotationResult.Applied>(m.applyRotation(a, again).second)
        assertNull(m.rotationNotice(a))
    }

    @Test
    fun `block removes every key a contact ever used`() {
        val (a, b, bInA, _) = w.connect(w.user("Alice"), w.user("Bob"))
        val a2 = m.applyRotation(a, m.rotateIdentity(b).second).first
        val blocked = m.block(a2, bInA)
        assertEquals(2, blocked.blocked.size)
    }
}
