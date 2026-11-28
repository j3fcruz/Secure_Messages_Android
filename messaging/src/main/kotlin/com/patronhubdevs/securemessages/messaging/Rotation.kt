package com.patronhubdevs.securemessages.messaging

import java.util.Base64

sealed interface RotationResult {
    data class Applied(val contact: Contact) : RotationResult
    data object UnknownContact : RotationResult
    data object Invalid : RotationResult
}

/**
 * Signed key-rotation notice, `PHDROT1:` + base64url(ver | oldKeyId(8) | timestamp | newName | newEk | newSk | sigOld | sigNew).
 *  - sigOld: ECDSA by the OLD signing key over (domain | oldFingerprint | body): continuity, only the old key's owner can issue it.
 *  - sigNew: ECDSA by the NEW signing key over (domain | oldFingerprint | body): proof of possession of the new key.
 * A contact who receives it keeps the conversation, but the new key is NEVER verified automatically: the user must compare
 * fingerprints again. Anyone who stole only the old ENCRYPTION key cannot forge it; anyone who stole the old SIGNING key can,
 * which is exactly why a rotated contact is shown as KEY_CHANGED until re-verified.
 */
internal object RotationNotice {
    const val PREFIX = "PHDROT1:"
    private const val VERSION = 1
    private const val MAX_CHARS = 1_400
    private val DOMAIN_OLD = "PHD-SM1/rot-old".toByteArray()
    private val DOMAIN_NEW = "PHD-SM1/rot-new".toByteArray()
    private val FINDER = Regex("PHDROT1:[A-Za-z0-9_-]{1,$MAX_CHARS}")

    fun find(text: String): String? = FINDER.find(text.take(MAX_CHARS * 4))?.value

    fun create(old: Identity, new: Identity, nowMillis: Long): String {
        val body = ByteWriter().u8(VERSION).raw(old.fingerprint.keyId).u64(nowMillis).str8(new.displayName).raw(new.ekPub).raw(new.skPub).toByteArray()
        val sigOld = P256.sign(old.skPriv, DOMAIN_OLD + old.fingerprint.bytes + body)
        val sigNew = P256.sign(new.skPriv, DOMAIN_NEW + old.fingerprint.bytes + body)
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(ByteWriter().raw(body).lp8(sigOld).lp8(sigNew).toByteArray())
    }

    class Parsed(val oldKeyId: ByteArray, val timestamp: Long, val newCard: ContactCard, val body: ByteArray, val sigOld: ByteArray, val sigNew: ByteArray)

    fun parse(token: String): Parsed? {
        val raw = try {
            Base64.getUrlDecoder().decode(token.removePrefix(PREFIX))
        } catch (e: IllegalArgumentException) {
            return null
        }
        return try {
            val r = ByteReader(raw)
            if (r.u8() != VERSION) return null
            val oldKeyId = r.take(8)
            val ts = r.u64()
            val name = r.str8()
            val ek = r.take(P256.POINT_SIZE)
            val sk = r.take(P256.POINT_SIZE)
            val bodyLen = r.position
            val sigOld = r.lp8()
            val sigNew = r.lp8()
            r.expectEnd()
            if (!NameRules.isValid(name)) return null
            P256.decodePublic(ek); P256.decodePublic(sk)
            Parsed(oldKeyId, ts, ContactCard(name, ek, sk), raw.copyOf(bodyLen), sigOld, sigNew)
        } catch (e: MalformedException) {
            null
        }
    }

    fun verify(p: Parsed, current: ContactCard): Boolean =
        P256.verify(current.skPub, DOMAIN_OLD + current.fingerprint.bytes + p.body, p.sigOld) &&
            P256.verify(p.newCard.skPub, DOMAIN_NEW + current.fingerprint.bytes + p.body, p.sigNew)
}
