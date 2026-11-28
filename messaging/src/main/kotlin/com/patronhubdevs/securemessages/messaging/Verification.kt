package com.patronhubdevs.securemessages.messaging

/**
 * Out-of-band verification code: `PHDVER1:` + the full 256-bit fingerprint. Shown as a QR code (or read aloud) on one phone and
 * scanned/compared on the other. A match proves that BOTH phones hold the same public keys for this identity.
 */
object VerificationCode {
    const val PREFIX = "PHDVER1:"
    private val FINDER = Regex("PHDVER1:[0-9a-f]{64}")

    fun of(fingerprint: Fingerprint): String = PREFIX + fingerprint.hex

    /** The fingerprint hex inside a scanned/pasted code, or null. */
    fun parse(text: String): String? = FINDER.find(text.take(512))?.value?.removePrefix(PREFIX)

    fun matches(fingerprint: Fingerprint, scanned: String): Boolean {
        val hex = parse(scanned) ?: return false
        return java.security.MessageDigest.isEqual(hex.toByteArray(Charsets.US_ASCII), fingerprint.hex.toByteArray(Charsets.US_ASCII))
    }
}
