package com.patronhubdevs.securemessages.messaging

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class OpenError { FORMAT, VERSION, TOO_LARGE, NOT_FOR_ME, UNKNOWN_SENDER, BAD_SIGNATURE, DECRYPT_FAILED }

class OpenedMessage(val sender: ContactCard, val msgId: String, val timestampMillis: Long, val body: String)

sealed interface OpenResult {
    data class Ok(val message: OpenedMessage) : OpenResult
    data class Err(val error: OpenError) : OpenResult
}

/**
 * Message protocol "PHD-SM1" (offline, transport-agnostic, one self-contained text token per message).
 *
 *   wire     = "PHDMSG1:" + base64url(envelope)
 *   envelope = "PHM" | ver | senderKeyId(8) | recipientKeyId(8) | ephemeralPub(65) | nonce(12) | ctLen(4) | ct | sigLen(1) | sig
 *   key      = HKDF-SHA256(ECDH(ephemeralPriv, recipientEk), salt = ephemeralPub|recipientEk, info = label|senderFp|recipientFp)
 *   ct       = AES-256-GCM(key, nonce, plaintext = msgId(16) | timestamp(8) | bodyLen(4) | body | zero padding to 128-byte blocks,
 *                          aad = envelope header | senderFp | recipientFp)
 *   sig      = ECDSA-P256-SHA256 by the sender's signing key over label|senderFp|recipientFp|header|ct
 *
 * Properties: confidentiality + integrity (AEAD); sender authentication and recipient binding (signature covers both full
 * fingerprints, so a ciphertext cannot be re-wrapped for another recipient or attributed to another sender); length hiding
 * to 128-byte buckets; fresh ephemeral key per message. NOT provided: forward secrecy against compromise of the RECIPIENT's
 * long-term key (no ratchet), metadata hiding (key ids are visible to whoever sees the token), deniability.
 */
object MessageCrypto {
    const val PREFIX = "PHDMSG1:"
    const val MAX_BODY_BYTES = 8_192
    const val MAX_WIRE_CHARS = 12_000
    private const val VERSION = 1
    private const val BLOCK = 128
    private val MAGIC = byteArrayOf('P'.code.toByte(), 'H'.code.toByte(), 'M'.code.toByte())
    private val SIG_LABEL = "PHD-SM1/sig".toByteArray()
    private val KEY_LABEL = "PHD-SM1/key".toByteArray()
    private val FINDER = Regex("PHDMSG1:[A-Za-z0-9_-]+")
    private val random = SecureRandom()

    fun newMessageId(): ByteArray = ByteArray(16).also { random.nextBytes(it) }

    /** Unauthenticated routing data from an envelope header. Never trust it for anything except cheap pre-filtering. */
    class Header(val senderKeyId: ByteArray, val recipientKeyId: ByteArray)

    sealed interface Peek {
        class Ok(val header: Header) : Peek
        data class Err(val error: OpenError) : Peek
    }

    /** Reads only the 8-byte sender/recipient key ids so blocked senders can be rejected BEFORE any decryption work. */
    fun peek(text: String): Peek {
        val found = FINDER.find(text.take(MAX_WIRE_CHARS * 2))?.value ?: return Peek.Err(OpenError.FORMAT)
        if (found.length > MAX_WIRE_CHARS) return Peek.Err(OpenError.TOO_LARGE)
        val raw = try {
            Base64.getUrlDecoder().decode(found.removePrefix(PREFIX))
        } catch (e: IllegalArgumentException) {
            return Peek.Err(OpenError.FORMAT)
        }
        return try {
            val r = ByteReader(raw)
            if (!r.take(3).contentEquals(MAGIC)) return Peek.Err(OpenError.FORMAT)
            if (r.u8() != VERSION) return Peek.Err(OpenError.VERSION)
            Peek.Ok(Header(r.take(8), r.take(8)))
        } catch (e: MalformedException) {
            Peek.Err(OpenError.FORMAT)
        }
    }

    /** Finds a message token inside arbitrary pasted/shared text. */
    fun extract(text: String): String? = FINDER.find(text.take(MAX_WIRE_CHARS * 2))?.value?.takeIf { it.length <= MAX_WIRE_CHARS }

    fun seal(sender: Identity, recipient: ContactCard, body: String, msgId: ByteArray, timestampMillis: Long): String {
        require(msgId.size == 16)
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        require(bodyBytes.isNotEmpty() && bodyBytes.size <= MAX_BODY_BYTES) { "body size" }

        val eph = P256.generate()
        val ephPub = P256.encodePublic(eph.public)
        val senderFp = sender.fingerprint
        val recipientFp = recipient.fingerprint
        val nonce = ByteArray(12).also { random.nextBytes(it) }

        val header = ByteWriter().raw(MAGIC).u8(VERSION).raw(senderFp.keyId).raw(recipientFp.keyId).raw(ephPub).raw(nonce).toByteArray()
        val key = deriveKey(P256.ecdh(eph.private, P256.decodePublic(recipient.ekPub)), ephPub, recipient.ekPub, senderFp, recipientFp)

        val inner = ByteWriter().raw(msgId).u64(timestampMillis).lp32(bodyBytes).toByteArray()
        val padded = inner.copyOf(((inner.size + BLOCK - 1) / BLOCK) * BLOCK)

        val ct = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header + senderFp.bytes + recipientFp.bytes)
        }.doFinal(padded)
        key.fill(0)

        val sig = P256.sign(sender.skPriv, SIG_LABEL + senderFp.bytes + recipientFp.bytes + header + ct)
        val envelope = ByteWriter().raw(header).lp32(ct).lp8(sig).toByteArray()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(envelope)
    }

    /** [candidatesFor] returns the known contacts whose key id matches (normally 0 or 1). */
    fun open(text: String, me: Identity, candidatesFor: (senderKeyId: ByteArray) -> List<ContactCard>): OpenResult {
        val found = FINDER.find(text.take(MAX_WIRE_CHARS * 2))?.value ?: return OpenResult.Err(OpenError.FORMAT)
        if (found.length > MAX_WIRE_CHARS) return OpenResult.Err(OpenError.TOO_LARGE)
        val token = found
        val raw = try {
            Base64.getUrlDecoder().decode(token.removePrefix(PREFIX))
        } catch (e: IllegalArgumentException) {
            return OpenResult.Err(OpenError.FORMAT)
        }
        try {
            val r = ByteReader(raw)
            if (!r.take(3).contentEquals(MAGIC)) return OpenResult.Err(OpenError.FORMAT)
            if (r.u8() != VERSION) return OpenResult.Err(OpenError.VERSION)
            val senderId = r.take(8)
            val recipientId = r.take(8)
            val ephPub = r.take(P256.POINT_SIZE)
            val nonce = r.take(12)
            val headerLength = r.position
            val ct = r.lp32(MAX_BODY_BYTES + 1_024)
            val sig = r.lp8()
            r.expectEnd()
            val header = raw.copyOf(headerLength)

            val meFp = me.fingerprint
            if (!recipientId.constantTimeEquals(meFp.keyId)) return OpenResult.Err(OpenError.NOT_FOR_ME)
            val candidates = candidatesFor(senderId)
            if (candidates.isEmpty()) return OpenResult.Err(OpenError.UNKNOWN_SENDER)

            val sender = candidates.firstOrNull { c ->
                P256.verify(c.skPub, SIG_LABEL + c.fingerprint.bytes + meFp.bytes + header + ct, sig)
            } ?: return OpenResult.Err(OpenError.BAD_SIGNATURE)

            val ephKey = try {
                P256.decodePublic(ephPub)
            } catch (e: MalformedException) {
                return OpenResult.Err(OpenError.FORMAT)
            }
            val key = deriveKey(P256.ecdh(me.ekPriv, ephKey), ephPub, me.ekPub, sender.fingerprint, meFp)
            val plain = try {
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                    updateAAD(header + sender.fingerprint.bytes + meFp.bytes)
                }.doFinal(ct)
            } catch (e: java.security.GeneralSecurityException) {
                return OpenResult.Err(OpenError.DECRYPT_FAILED)
            } finally {
                key.fill(0)
            }

            val p = ByteReader(plain)
            val msgId = p.take(16).toHex()
            val ts = p.u64()
            val body = p.lp32(MAX_BODY_BYTES)
            // Canonical padding only: exact bucket size and all-zero filler (rejects malleable/garbage padding).
            if (body.isEmpty() || plain.size != ((28 + body.size + BLOCK - 1) / BLOCK) * BLOCK || p.take(p.remaining).any { it != 0.toByte() }) {
                return OpenResult.Err(OpenError.FORMAT)
            }
            return OpenResult.Ok(OpenedMessage(sender, msgId, ts, String(body, Charsets.UTF_8)))
        } catch (e: MalformedException) {
            return OpenResult.Err(OpenError.FORMAT)
        }
    }

    private fun deriveKey(shared: ByteArray, ephPub: ByteArray, recipientEk: ByteArray, senderFp: Fingerprint, recipientFp: Fingerprint): ByteArray =
        Hkdf.derive(shared, ephPub + recipientEk, KEY_LABEL + senderFp.bytes + recipientFp.bytes, 32).also { shared.fill(0) }
}
