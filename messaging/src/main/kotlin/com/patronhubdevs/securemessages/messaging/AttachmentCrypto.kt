package com.patronhubdevs.securemessages.messaging

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class AttachmentError { FORMAT, TOO_LARGE, WRONG_ATTACHMENT, DECRYPT_FAILED, HASH_MISMATCH }

sealed interface AttachmentOpen {
    class Ok(val bytes: ByteArray) : AttachmentOpen
    data class Err(val error: AttachmentError) : AttachmentOpen
}

class SealedAttachment(val blob: ByteArray, val ref: AttachmentRef)

/**
 * Attachments are encrypted with their OWN random AES-256-GCM key (never derived from the message key), so the blob can be
 * stored, moved or deleted independently of the conversation. The key travels only inside the end-to-end encrypted message.
 *
 *   blob = "PHDATT1" | attachmentId(16) | nonce(12) | AES-256-GCM(plaintext, aad = "PHDATT1" | attachmentId)
 *
 * The descriptor also carries SHA-256 and size of the plaintext; both are re-checked on open.
 */
object AttachmentCrypto {
    const val FILE_EXTENSION = "phdatt"
    private val MAGIC = "PHDATT1".toByteArray(Charsets.US_ASCII)
    private const val HEADER = 7 + 16 + 12
    private val random = SecureRandom()

    fun seal(plain: ByteArray, name: String, mime: String): SealedAttachment {
        require(plain.isNotEmpty() && plain.size <= Limits.MAX_ATTACHMENT_BYTES) { "attachment size" }
        val id = ByteArray(16).also { random.nextBytes(it) }
        val key = ByteArray(32).also { random.nextBytes(it) }
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val ct = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(MAGIC + id)
        }.doFinal(plain)
        val sha = MessageDigest.getInstance("SHA-256").digest(plain)
        val safeMime = mime.lowercase().takeIf { Regex("[a-z0-9][a-z0-9.+-]{0,40}/[a-z0-9][a-z0-9.+-]{0,60}").matches(it) } ?: "application/octet-stream"
        val ref = AttachmentRef(id.toHex(), key.toHex(), sha.toHex(), plain.size.toLong(), DisplayText.fileName(name), safeMime)
        key.fill(0)
        return SealedAttachment(MAGIC + id + nonce + ct, ref)
    }

    /** The attachment id a blob claims (unauthenticated: only used to find the matching message descriptor). */
    fun peekId(blob: ByteArray): String? =
        if (blob.size > HEADER + 16 && blob.copyOf(7).contentEquals(MAGIC)) blob.copyOfRange(7, 23).toHex() else null

    fun open(blob: ByteArray, ref: AttachmentRef): AttachmentOpen {
        if (blob.size <= HEADER + 16 || !blob.copyOf(7).contentEquals(MAGIC)) return AttachmentOpen.Err(AttachmentError.FORMAT)
        if (blob.size > Limits.MAX_ATTACHMENT_BYTES + HEADER + 16) return AttachmentOpen.Err(AttachmentError.TOO_LARGE)
        val id = blob.copyOfRange(7, 23)
        if (!id.toHex().equals(ref.id)) return AttachmentOpen.Err(AttachmentError.WRONG_ATTACHMENT)
        val nonce = blob.copyOfRange(23, 35)
        val key = ref.keyHex.hexToBytes()
        val plain = try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(MAGIC + id)
            }.doFinal(blob, HEADER, blob.size - HEADER)
        } catch (e: java.security.GeneralSecurityException) {
            return AttachmentOpen.Err(AttachmentError.DECRYPT_FAILED)
        } finally {
            key.fill(0)
        }
        if (plain.size.toLong() != ref.size || !MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(plain), ref.sha256Hex.hexToBytes())) {
            return AttachmentOpen.Err(AttachmentError.HASH_MISMATCH)
        }
        return AttachmentOpen.Ok(plain)
    }
}
