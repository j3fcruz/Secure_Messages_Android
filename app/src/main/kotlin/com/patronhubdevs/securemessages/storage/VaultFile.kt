package com.patronhubdevs.securemessages.storage

import android.util.AtomicFile
import com.patronhubdevs.securemessages.messaging.MalformedException
import com.patronhubdevs.securemessages.messaging.VaultCodec
import com.patronhubdevs.securemessages.messaging.VaultState
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

sealed interface LoadResult {
    data object Empty : LoadResult
    data class Loaded(val state: VaultState) : LoadResult
    /** The file exists but cannot be read. It is NEVER deleted automatically: the user decides. */
    data class Unreadable(val reason: String) : LoadResult
}

/**
 * The whole vault in one AEAD-encrypted file in app-private storage, replaced atomically (crash-safe via [AtomicFile]).
 * Suitable for personal-scale volume. Past a few tens of thousands of messages, migrate to an encrypted database
 * (see docs/ARCHITECTURE_NEXT.md).
 */
class VaultFile(dir: File, private val cipher: KeystoreCipher) {
    private val atomic = AtomicFile(File(dir, "vault.bin"))

    fun load(): LoadResult {
        val blob = try {
            atomic.readFully()
        } catch (e: FileNotFoundException) {
            return LoadResult.Empty
        } catch (e: IOException) {
            return LoadResult.Unreadable("storage error")
        }
        return try {
            LoadResult.Loaded(VaultCodec.decode(cipher.decrypt(blob, AAD)))
        } catch (e: VaultCryptoException) {
            LoadResult.Unreadable(e.message ?: "decryption failed")
        } catch (e: MalformedException) {
            LoadResult.Unreadable("vault structure is damaged")
        }
    }

    @Throws(IOException::class, VaultCryptoException::class)
    fun save(state: VaultState) {
        val blob = cipher.encrypt(VaultCodec.encode(state), AAD)
        val out = atomic.startWrite()
        try {
            out.write(blob)
            atomic.finishWrite(out)
        } catch (e: IOException) {
            atomic.failWrite(out)
            throw e
        }
    }

    /** Irreversibly removes the vault file and its Keystore key. */
    fun erase() {
        atomic.delete()
        cipher.deleteKey()
    }

    private companion object {
        val AAD = "PHD-SECUREMESSAGES/vault/v1".toByteArray()
    }
}
