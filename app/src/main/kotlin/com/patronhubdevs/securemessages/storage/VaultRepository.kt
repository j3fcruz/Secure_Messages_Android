package com.patronhubdevs.securemessages.storage

import com.patronhubdevs.securemessages.messaging.VaultState
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The ONLY writer of the vault file. The UI (view model) and the background cleanup worker both go through [update], which is
 * a synchronized read-modify-write: two writers can never overwrite each other's changes. Callers must not touch the main
 * thread with it (it does file I/O and Keystore work).
 */
class VaultRepository(private val file: VaultFile) {
    private val lock = Any()
    private var cache: VaultState? = null
    private val listeners = CopyOnWriteArrayList<(VaultState) -> Unit>()

    fun addListener(l: (VaultState) -> Unit) { listeners += l }
    fun removeListener(l: (VaultState) -> Unit) { listeners -= l }

    /** Loads (or re-loads after [drop]) from disk. An [LoadResult.Unreadable] vault is never overwritten. */
    fun load(): LoadResult = synchronized(lock) {
        cache?.let { return LoadResult.Loaded(it) }
        val r = file.load()
        when (r) {
            is LoadResult.Loaded -> cache = r.state
            LoadResult.Empty -> cache = VaultState()
            is LoadResult.Unreadable -> Unit
        }
        if (r == LoadResult.Empty) LoadResult.Loaded(VaultState()) else r
    }

    /** Applies [change] atomically and persists the result when it differs. Throws if the vault is unreadable or the write fails. */
    @Throws(IOException::class, VaultCryptoException::class)
    fun <R> update(change: (VaultState) -> Pair<VaultState, R>): R = synchronized(lock) {
        val current = cache ?: when (val r = load()) {
            is LoadResult.Loaded -> r.state
            else -> throw IOException("vault unreadable")
        }
        val (next, result) = change(current)
        if (next !== current) {
            file.save(next)           // persist first: the cache must never run ahead of disk
            cache = next
            listeners.forEach { it(next) }
        }
        result
    }

    /** Replaces the whole vault (backup restore). */
    @Throws(IOException::class, VaultCryptoException::class)
    fun replace(state: VaultState) { update { state to Unit } }

    /** Drops the decrypted copy from memory (app lock). The file stays. */
    fun drop() = synchronized(lock) { cache = null }

    fun snapshot(): VaultState? = synchronized(lock) { cache }

    /** Irreversible: removes the vault file and the Keystore key. */
    fun erase() = synchronized(lock) { file.erase(); cache = VaultState(); listeners.forEach { it(VaultState()) } }
}
