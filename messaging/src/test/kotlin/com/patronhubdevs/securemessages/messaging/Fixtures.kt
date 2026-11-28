package com.patronhubdevs.securemessages.messaging

/** Two parties who have exchanged cards, plus helpers. Key generation is fast enough to do per test. */
internal class Pair2 {
    val alice = Identity.generate("Alice")
    val bob = Identity.generate("Bob")
    val aliceCard = (ContactCards.decode(ContactCards.encode(alice)) as Decoded.Ok).value
    val bobCard = (ContactCards.decode(ContactCards.encode(bob)) as Decoded.Ok).value
    fun openAsBob(wire: String, known: List<ContactCard> = listOf(aliceCard)) =
        MessageCrypto.open(wire, bob) { id -> known.filter { it.fingerprint.keyId.contentEquals(id) } }
}

internal fun flipChar(s: String, index: Int): String {
    val c = s[index]
    val replacement = if (c == 'A') 'B' else 'A'
    return s.substring(0, index) + replacement + s.substring(index + 1)
}

internal fun hex(s: String): ByteArray = s.hexToBytes()

/** Two or more parties sharing one controllable clock. Each party is just a [VaultState]: exactly what one phone would hold. */
internal class World(var now: Long = 1_700_000_000_000L) {
    val m = Messenger { now }
    fun user(name: String): VaultState = m.createIdentity(VaultState(), name)
    fun card(s: VaultState): String = m.myCard(s)!!

    /** a and b add each other deliberately (both APPROVED). Returns (a', b', idOfBinA, idOfAinB). */
    fun connect(a: VaultState, b: VaultState): Quad {
        val (a2, ra) = m.addContact(a, card(b))
        val (b2, rb) = m.addContact(b, card(a))
        return Quad(a2, b2, (ra as AddContactResult.Added).contact.id, (rb as AddContactResult.Added).contact.id)
    }

    fun send(from: VaultState, toId: String, text: String, attachment: AttachmentRef? = null): Pair<VaultState, StoredMessage> {
        val (s, r) = m.compose(from, toId, text, attachment)
        return s to (r as ComposeResult.Ok).message
    }
}

internal data class Quad(val a: VaultState, val b: VaultState, val bInA: String, val aInB: String)

internal fun obs(now: Long, mono: Long = now, boot: String = "boot-1") =
    com.patronhubdevs.securemessages.core.retention.ClockObservation(now, mono, boot)
