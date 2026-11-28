package com.patronhubdevs.securemessages.messaging

import java.util.Base64

enum class CardError { FORMAT, VERSION, NAME, KEY, SIGNATURE }

/** Typed result for expected, user-triggerable failures. */
sealed interface Decoded<out T> {
    data class Ok<out T>(val value: T) : Decoded<T>
    data class Err(val error: CardError) : Decoded<Nothing>
}

/**
 * Text encodings that survive being pasted into any chat/SMS/email.
 * Contact card: `PHDCARD1:` + base64url( ver | name | ek | sk | ECDSA signature by sk over everything before it ).
 * The self-signature proves possession of the signing key and detects accidental corruption. It does NOT prove who the person
 * is: only comparing fingerprints out-of-band does that.
 */
object ContactCards {
    const val PREFIX = "PHDCARD1:"
    private const val MAX_CHARS = 1_024
    private const val VERSION = 1
    private val DOMAIN = "PHD-SM1/card".toByteArray()
    private val FINDER = Regex("PHDCARD1:[A-Za-z0-9_-]{1,$MAX_CHARS}")

    fun encode(identity: Identity): String {
        val body = ByteWriter().u8(VERSION).str8(identity.displayName).raw(identity.ekPub).raw(identity.skPub).toByteArray()
        val sig = P256.sign(identity.skPriv, DOMAIN + body)
        val bytes = ByteWriter().raw(body).lp8(sig).toByteArray()
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** Accepts the card anywhere inside surrounding text (chat apps add decoration). */
    fun decode(text: String): Decoded<ContactCard> {
        val token = FINDER.find(text.take(MAX_CHARS * 4))?.value ?: return Decoded.Err(CardError.FORMAT)
        val raw = try {
            Base64.getUrlDecoder().decode(token.removePrefix(PREFIX))
        } catch (e: IllegalArgumentException) {
            return Decoded.Err(CardError.FORMAT)
        }
        return try {
            val r = ByteReader(raw)
            val version = r.u8()
            if (version != VERSION) return Decoded.Err(CardError.VERSION)
            val name = r.str8()
            if (!NameRules.isValid(name)) return Decoded.Err(CardError.NAME)
            val ek = r.take(P256.POINT_SIZE)
            val sk = r.take(P256.POINT_SIZE)
            val signedLength = r.position
            val sig = r.lp8()
            r.expectEnd()
            try {
                P256.decodePublic(ek); P256.decodePublic(sk)
            } catch (e: MalformedException) {
                return Decoded.Err(CardError.KEY)
            }
            if (!P256.verify(sk, DOMAIN + raw.copyOf(signedLength), sig)) return Decoded.Err(CardError.SIGNATURE)
            Decoded.Ok(ContactCard(name, ek, sk))
        } catch (e: MalformedException) {
            Decoded.Err(CardError.FORMAT)
        }
    }
}
