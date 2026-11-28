package com.patronhubdevs.securemessages.messaging

import java.security.MessageDigest
import java.security.PrivateKey

/** Display-name rules shared by identities and contact cards. */
object NameRules {
    const val MAX_LENGTH = 40

    fun isValid(name: String): Boolean =
        name.isNotBlank() && name == name.trim() && name.length <= MAX_LENGTH &&
            name.none { it.isISOControl() || it == ' ' || it == ' ' || it in '​'..'‏' || it in '‪'..'‮' || it in '⁦'..'⁩' }
}

/** SHA-256 over both public keys. Compared out-of-band (in person / phone call) to defeat key substitution. */
class Fingerprint internal constructor(internal val bytes: ByteArray) {
    /** 8-byte lookup id carried in message envelopes (not secret, not authenticated on its own). */
    internal val keyId: ByteArray get() = bytes.copyOf(8)
    val hex: String get() = bytes.toHex()

    /** Human-comparable form: first 128 bits as 8 groups of 4 hex digits. */
    val display: String get() = hex.take(32).uppercase().chunked(4).joinToString(" ")

    override fun equals(other: Any?) = other is Fingerprint && bytes.constantTimeEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = "Fingerprint(${hex.take(8)}…)"

    internal companion object {
        fun of(ekPub: ByteArray, skPub: ByteArray) = Fingerprint(
            MessageDigest.getInstance("SHA-256").apply { update("PHD-SM1/fp".toByteArray()); update(ekPub); update(skPub) }.digest(),
        )
    }
}

/**
 * The local user's identity: one P-256 key pair for key agreement and a SEPARATE one for signatures (no key reuse across
 * purposes). Private keys exist only inside this object and the encrypted vault.
 */
class Identity internal constructor(
    val displayName: String,
    internal val ekPriv: PrivateKey,
    internal val ekPub: ByteArray,
    internal val skPriv: PrivateKey,
    internal val skPub: ByteArray,
    /** Creation time (epoch ms) for key-lifecycle reporting. 0 = unknown (identities migrated from vault v1). */
    val createdAtMillis: Long = 0L,
) {
    val fingerprint: Fingerprint = Fingerprint.of(ekPub, skPub)

    override fun toString() = "Identity($displayName, ${fingerprint})" // never prints key material

    companion object {
        fun generate(displayName: String, createdAtMillis: Long = 0L): Identity {
            require(NameRules.isValid(displayName)) { "invalid display name" }
            val ek = P256.generate()
            val sk = P256.generate()
            return Identity(displayName, ek.private, P256.encodePublic(ek.public), sk.private, P256.encodePublic(sk.public), createdAtMillis)
        }
    }
}

/** A peer's public identity, as received in a contact card. */
class ContactCard internal constructor(val name: String, internal val ekPub: ByteArray, internal val skPub: ByteArray) {
    val fingerprint: Fingerprint = Fingerprint.of(ekPub, skPub)
}
