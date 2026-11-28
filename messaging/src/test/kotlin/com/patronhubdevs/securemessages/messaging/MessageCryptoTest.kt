package com.patronhubdevs.securemessages.messaging

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class MessageCryptoTest {
    private val id = ByteArray(16) { it.toByte() }

    @Test
    fun `round trip delivers body, id and sender`() {
        val p = Pair2()
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "Meet at 9. Unicode: żółć 🔐", id, 1_700_000_000_000)
        assertTrue(wire.startsWith("PHDMSG1:"))
        val r = assertIs<OpenResult.Ok>(p.openAsBob(wire))
        assertEquals("Meet at 9. Unicode: żółć 🔐", r.message.body)
        assertEquals(id.toHex(), r.message.msgId)
        assertEquals(1_700_000_000_000, r.message.timestampMillis)
        assertEquals(p.alice.fingerprint, r.message.sender.fingerprint)
    }

    @Test
    fun `plaintext never appears in the wire text`() {
        val p = Pair2()
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "TOP-SECRET-PHRASE", id, 1)
        assertFalse(wire.contains("TOP-SECRET-PHRASE"))
        assertFalse(java.util.Base64.getUrlDecoder().decode(wire.removePrefix("PHDMSG1:")).toString(Charsets.ISO_8859_1).contains("TOP-SECRET"))
    }

    @Test
    fun `same message sealed twice differs (fresh ephemeral key and nonce)`() {
        val p = Pair2()
        assertNotEquals(MessageCrypto.seal(p.alice, p.bobCard, "hi", id, 1), MessageCrypto.seal(p.alice, p.bobCard, "hi", id, 1))
    }

    @Test
    fun `length is hidden inside 128 byte buckets`() {
        val p = Pair2()
        val a = MessageCrypto.seal(p.alice, p.bobCard, "a", id, 1)
        val b = MessageCrypto.seal(p.alice, p.bobCard, "a".repeat(90), id, 1)
        val c = MessageCrypto.seal(p.alice, p.bobCard, "a".repeat(200), id, 1)
        // DER signatures vary by up to 2 bytes (=3 base64 chars); the padded ciphertext itself must be identical in size.
        assertTrue(kotlin.math.abs(a.length - b.length) <= 4, "a=${a.length} b=${b.length}")
        assertTrue(c.length - a.length >= 150, "a=${a.length} c=${c.length}")
    }

    @Test
    fun `any single changed character is rejected`() {
        val p = Pair2()
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "integrity", id, 1)
        val start = MessageCrypto.PREFIX.length
        var accepted = 0
        // Sample positions across the whole token (header, ephemeral key, nonce, ciphertext, signature).
        for (i in start until wire.length step 7) {
            if (p.openAsBob(flipChar(wire, i)) is OpenResult.Ok) accepted++
        }
        assertEquals(0, accepted)
    }

    @Test
    fun `truncated and extended tokens are rejected`() {
        val p = Pair2()
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "x", id, 1)
        assertIs<OpenResult.Err>(p.openAsBob(wire.dropLast(4)))
        assertIs<OpenResult.Err>(p.openAsBob(wire + "AAAA"))
    }

    @Test
    fun `message for someone else is NOT_FOR_ME`() {
        val p = Pair2()
        val carol = Identity.generate("Carol")
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "for bob", id, 1)
        val r = MessageCrypto.open(wire, carol) { listOf(p.aliceCard) }
        assertEquals(OpenResult.Err(OpenError.NOT_FOR_ME), r)
    }

    @Test
    fun `unknown sender is reported, not decrypted`() {
        val p = Pair2()
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "hello", id, 1)
        assertEquals(OpenResult.Err(OpenError.UNKNOWN_SENDER), p.openAsBob(wire, known = emptyList()))
    }

    @Test
    fun `impersonation is rejected, attacker cannot sign as alice`() {
        val p = Pair2()
        val mallory = Identity.generate("Alice") // same display name, different keys
        val wire = MessageCrypto.seal(mallory, p.bobCard, "send me money", id, 1)
        // Bob only knows the real Alice, and Mallory's key id does not match, so the sender is unknown...
        assertEquals(OpenResult.Err(OpenError.UNKNOWN_SENDER), p.openAsBob(wire))
        // ...and even if a collision on the 8-byte key id is forced, the signature check still fails.
        val forced = MessageCrypto.open(wire, p.bob) { listOf(p.aliceCard) }
        assertEquals(OpenResult.Err(OpenError.BAD_SIGNATURE), forced)
    }

    @Test
    fun `ciphertext cannot be re-wrapped for another recipient or sender`() {
        val p = Pair2()
        val carol = Identity.generate("Carol")
        val carolCard = (ContactCards.decode(ContactCards.encode(carol)) as Decoded.Ok).value
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "for bob only", id, 1)
        // Carol received a copy and re-targets the key id to herself: the signature binds both fingerprints.
        val raw = java.util.Base64.getUrlDecoder().decode(wire.removePrefix("PHDMSG1:")).clone()
        System.arraycopy(carol.fingerprint.keyId, 0, raw, 4 + 8, 8)
        val rewrapped = "PHDMSG1:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
        assertIs<OpenResult.Err>(MessageCrypto.open(rewrapped, carol) { listOf(p.aliceCard) })
        // Surreptitious forwarding: Mallory (a contact of Bob) cannot re-sign Alice's ciphertext as his own message.
        val mallory = Identity.generate("Mallory")
        val malloryCard = (ContactCards.decode(ContactCards.encode(mallory)) as Decoded.Ok).value
        val raw2 = java.util.Base64.getUrlDecoder().decode(wire.removePrefix("PHDMSG1:")).clone()
        System.arraycopy(mallory.fingerprint.keyId, 0, raw2, 4, 8)
        val stripped = "PHDMSG1:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(raw2)
        assertIs<OpenResult.Err>(p.openAsBob(stripped, known = listOf(malloryCard)))
        assertIs<OpenResult.Err>(carolCard.let { MessageCrypto.open(wire, carol) { listOf(p.aliceCard) } })
    }

    @Test
    fun `token is found inside surrounding chat text`() {
        val p = Pair2()
        val wire = MessageCrypto.seal(p.alice, p.bobCard, "embedded", id, 1)
        val r = assertIs<OpenResult.Ok>(p.openAsBob("hey bob, see below\n$wire\n-- sent from my phone"))
        assertEquals("embedded", r.message.body)
    }

    @Test
    fun `garbage is FORMAT`() {
        val p = Pair2()
        assertEquals(OpenResult.Err(OpenError.FORMAT), p.openAsBob("hello world"))
        assertEquals(OpenResult.Err(OpenError.FORMAT), p.openAsBob("PHDMSG1:!!!"))
        assertIs<OpenResult.Err>(p.openAsBob("PHDMSG1:AAAA"))
        assertEquals(OpenResult.Err(OpenError.TOO_LARGE), p.openAsBob("PHDMSG1:" + "A".repeat(MessageCrypto.MAX_WIRE_CHARS + 1)))
    }

    @Test
    fun `size limits are enforced`() {
        val p = Pair2()
        assertFailsWithIllegal { MessageCrypto.seal(p.alice, p.bobCard, "", id, 1) }
        assertFailsWithIllegal { MessageCrypto.seal(p.alice, p.bobCard, "x".repeat(MessageCrypto.MAX_BODY_BYTES + 1), id, 1) }
        val max = MessageCrypto.seal(p.alice, p.bobCard, "x".repeat(MessageCrypto.MAX_BODY_BYTES), id, 1)
        assertTrue(max.length <= MessageCrypto.MAX_WIRE_CHARS, "max message must fit the wire limit, was ${max.length}")
        assertIs<OpenResult.Ok>(p.openAsBob(max))
    }

    private fun assertFailsWithIllegal(block: () -> Unit) {
        try { block(); throw AssertionError("expected IllegalArgumentException") } catch (_: IllegalArgumentException) { }
    }
}
