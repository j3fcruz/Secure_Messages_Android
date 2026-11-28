package com.patronhubdevs.securemessages.storage

import java.io.File

/**
 * Encrypted attachment blobs (already sealed by AttachmentCrypto with their own key) in app-private storage.
 * The key lives only inside the message descriptor in the vault, so these files are useless on their own.
 */
class AttachmentStore(private val dir: File) {
    private val idRule = Regex("[0-9a-f]{32}")

    private fun fileFor(id: String): File? {
        if (!idRule.matches(id)) return null          // blocks path traversal: ids are exactly 32 hex chars
        dir.mkdirs()
        return File(dir, "$id.phdatt")
    }

    fun write(id: String, blob: ByteArray): Boolean = fileFor(id)?.let { f ->
        val tmp = File(f.parentFile, "$id.tmp")
        tmp.writeBytes(blob)
        tmp.renameTo(f)
    } ?: false

    fun read(id: String): ByteArray? = fileFor(id)?.takeIf { it.isFile }?.readBytes()
    fun has(id: String): Boolean = fileFor(id)?.isFile == true
    fun delete(id: String) { fileFor(id)?.delete() }

    /** Removes every stored blob whose id is not in [referenced]. Returns how many were removed. */
    fun sweep(referenced: Set<String>): Int {
        var n = 0
        dir.listFiles()?.forEach { f ->
            val id = f.name.removeSuffix(".phdatt").removeSuffix(".tmp")
            if (id !in referenced && f.delete()) n++
        }
        return n
    }

    fun deleteAll() { dir.listFiles()?.forEach { it.delete() } }
}
