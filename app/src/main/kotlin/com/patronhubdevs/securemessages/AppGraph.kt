package com.patronhubdevs.securemessages

import android.content.Context
import android.provider.Settings
import android.os.SystemClock
import com.patronhubdevs.securemessages.core.retention.ClockObservation
import com.patronhubdevs.securemessages.messaging.CleanupReport
import com.patronhubdevs.securemessages.messaging.Messenger
import com.patronhubdevs.securemessages.messaging.runCleanup
import com.patronhubdevs.securemessages.storage.AttachmentStore
import com.patronhubdevs.securemessages.storage.KeystoreCipher
import com.patronhubdevs.securemessages.storage.LoadResult
import com.patronhubdevs.securemessages.storage.VaultFile
import com.patronhubdevs.securemessages.storage.VaultRepository
import java.io.File

/** Process-wide singletons shared by the UI and the background worker (one vault writer per process). */
class AppGraph private constructor(context: Context) {
    private val app = context.applicationContext
    val messenger = Messenger()
    val repository = VaultRepository(VaultFile(app.filesDir, KeystoreCipher()))
    val attachments = AttachmentStore(File(app.filesDir, "attachments"))
    val exportDir = File(app.cacheDir, "exports")

    fun clockObservation(): ClockObservation {
        val boot = try { Settings.Global.getInt(app.contentResolver, "boot_count", 0).toString() } catch (e: Exception) { "0" }
        return ClockObservation(System.currentTimeMillis(), SystemClock.elapsedRealtime(), boot)
    }

    /** Runs auto-delete once and removes attachment files that no message references any more. Null if there is no readable vault. */
    fun runCleanup(confirmed: Boolean): CleanupReport? {
        if (repository.load() !is LoadResult.Loaded) return null
        val obs = clockObservation()
        val report = repository.update { s -> messenger.runCleanup(s, obs, confirmed).let { (n, r) -> n to r } }
        val referenced = repository.snapshot()?.messages?.mapNotNull { it.attachment?.id }?.toSet() ?: emptySet()
        attachments.sweep(referenced)
        return report
    }

    /** Export files are ciphertext, but there is no reason to keep them: clear on every start. */
    fun clearExports() { exportDir.listFiles()?.forEach { it.delete() } }

    companion object {
        @Volatile private var instance: AppGraph? = null
        fun get(context: Context): AppGraph = instance ?: synchronized(this) {
            instance ?: AppGraph(context).also { instance = it }
        }
    }
}
