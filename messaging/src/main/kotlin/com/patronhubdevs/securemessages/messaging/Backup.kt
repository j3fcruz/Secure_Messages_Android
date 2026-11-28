package com.patronhubdevs.securemessages.messaging

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

enum class BackupError { WEAK_PASSWORD, NO_IDENTITY, FORMAT, UNSUPPORTED, WRONG_PASSWORD_OR_DAMAGED, INTEGRITY }

sealed interface BackupResult<out T> {
    data class Ok<T>(val value: T) : BackupResult<T>
    data class Err(val error: BackupError) : BackupResult<Nothing>
}

/** What a verified backup contains (counts only; no key material or content). */
data class BackupInfo(val createdAtMillis: Long, val contacts: Int, val messages: Int, val blocked: Int, val includesMessages: Boolean, val identityName: String?)

/**
 * Password-protected backup of the vault, safe to store anywhere (cloud drive, USB, e-mail): without the password it is
 * AES-256-GCM ciphertext.
 *
 *   file = "PHDBAK1\0" | version(1) | kdf(1 = PBKDF2-HMAC-SHA256) | iterations(u32) | salt(16) | nonce(12) | ciphertext+tag
 *   AAD  = every header byte before the ciphertext (so downgrading iterations or swapping the salt fails authentication)
 *   plaintext = "PHDBKP1" | createdAt(u64) | flags(u8) | vaultBytes | SHA-256(everything before it)
 *
 * The key is unique per backup (fresh random salt), so the random nonce can never repeat under one key. Messages are optional;
 * identity, contacts, block list, settings AND the replay-protection list are always included (restoring without it would
 * re-open the door to replayed messages). Attachments are never included. Pending held tokens are not included.
 */
object Backup {
    const val DEFAULT_ITERATIONS = 600_000
    const val MIN_PASSWORD_CHARS = 12
    private val MAGIC = "PHDBAK1\u0000".toByteArray(Charsets.US_ASCII)
    private const val VERSION = 1
    private const val HEADER = 8 + 1 + 1 + 4 + 16 + 12
    private val PLAIN_MAGIC = "PHDBKP1".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    fun create(state: VaultState, password: CharArray, includeMessages: Boolean, nowMillis: Long, iterations: Int = DEFAULT_ITERATIONS): BackupResult<ByteArray> {
        if (password.size < MIN_PASSWORD_CHARS) return BackupResult.Err(BackupError.WEAK_PASSWORD)
        if (state.identity == null) return BackupResult.Err(BackupError.NO_IDENTITY)
        val slim = state.copy(
            messages = if (includeMessages) state.messages else emptyList(),
            unknownRequests = emptyList(), clockAnchor = null, clockHold = null, cleanupLog = emptyList(),
        )
        val vaultBytes = VaultCodec.encode(slim)
        val body = ByteWriter().raw(PLAIN_MAGIC).u64(nowMillis).u8(if (includeMessages) 1 else 0).raw(vaultBytes).toByteArray()
        val plain = body + MessageDigest.getInstance("SHA-256").digest(body)
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val header = ByteWriter().raw(MAGIC).u8(VERSION).u8(1).u32(iterations.toLong()).raw(salt).raw(nonce).toByteArray()
        val key = derive(password, salt, iterations)
        val ct = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            updateAAD(header)
        }.doFinal(plain)
        key.fill(0)
        return BackupResult.Ok(header + ct)
    }

    /** Decrypts and fully validates a backup without restoring anything. */
    fun verify(file: ByteArray, password: CharArray): BackupResult<BackupInfo> = open(file, password).let {
        when (it) {
            is BackupResult.Err -> it
            is BackupResult.Ok -> BackupResult.Ok(
                BackupInfo(it.value.createdAt, it.value.state.contacts.size, it.value.state.messages.size, it.value.state.blocked.size, it.value.includesMessages, it.value.state.identity?.displayName),
            )
        }
    }

    fun restore(file: ByteArray, password: CharArray): BackupResult<VaultState> = open(file, password).let {
        when (it) {
            is BackupResult.Err -> it
            is BackupResult.Ok -> BackupResult.Ok(it.value.state)
        }
    }

    private class Opened(val state: VaultState, val createdAt: Long, val includesMessages: Boolean)

    private fun open(file: ByteArray, password: CharArray): BackupResult<Opened> {
        if (file.size < HEADER + 16 + 32 || !file.copyOf(8).contentEquals(MAGIC)) return BackupResult.Err(BackupError.FORMAT)
        val r = ByteReader(file.copyOf(HEADER))
        r.take(8)
        if (r.u8() != VERSION || r.u8() != 1) return BackupResult.Err(BackupError.UNSUPPORTED)
        val iterations = r.u32()
        if (iterations < 1_000 || iterations > 5_000_000) return BackupResult.Err(BackupError.UNSUPPORTED)
        val salt = r.take(16)
        val nonce = r.take(12)
        val key = derive(password, salt, iterations.toInt())
        val plain = try {
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(file, 0, HEADER)
            }.doFinal(file, HEADER, file.size - HEADER)
        } catch (e: java.security.GeneralSecurityException) {
            return BackupResult.Err(BackupError.WRONG_PASSWORD_OR_DAMAGED)
        } finally {
            key.fill(0)
        }
        if (plain.size < PLAIN_MAGIC.size + 9 + 32) return BackupResult.Err(BackupError.FORMAT)
        val body = plain.copyOf(plain.size - 32)
        if (!MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(body), plain.copyOfRange(plain.size - 32, plain.size))) {
            return BackupResult.Err(BackupError.INTEGRITY)
        }
        return try {
            val p = ByteReader(body)
            if (!p.take(PLAIN_MAGIC.size).contentEquals(PLAIN_MAGIC)) return BackupResult.Err(BackupError.FORMAT)
            val created = p.u64()
            val flags = p.u8()
            val state = VaultCodec.decode(p.take(p.remaining))
            if (state.identity == null) return BackupResult.Err(BackupError.FORMAT)
            BackupResult.Ok(Opened(state, created, flags and 1 != 0))
        } catch (e: MalformedException) {
            BackupResult.Err(BackupError.FORMAT)
        }
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }
}
