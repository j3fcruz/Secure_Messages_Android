package com.patronhubdevs.securemessages.work

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.patronhubdevs.securemessages.AppGraph
import java.util.concurrent.TimeUnit

/**
 * Periodic auto-delete. It runs the same guarded cleanup as the foreground path (clock-manipulation guard, mass-deletion hold,
 * unread/queued protection). Never throws plaintext or message counts into logs. WorkManager timing is best-effort: Doze and
 * battery optimisation can delay runs, so the app also cleans up whenever it is opened.
 */
class CleanupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = try {
        AppGraph.get(applicationContext).runCleanup(confirmed = false)
        Result.success()
    } catch (e: Exception) {
        Result.retry()
    }

    companion object {
        private const val NAME = "phd-auto-delete"
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<CleanupWorker>(6, TimeUnit.HOURS).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
