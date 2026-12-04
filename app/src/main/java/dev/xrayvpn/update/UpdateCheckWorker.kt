package dev.xrayvpn.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

/**
 * Periodic background check and APK prefetch. The worker is owned by
 * WorkManager, so it also runs when Hray is not in the foreground. Installation
 * is never automatic: the user presses "Обновить" in the app or notification.
 */
internal class UpdateCheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!UpdateManager.autoCheckEnabled(context)) return Result.success()
        val lastCheck = UpdateManager.lastCheckedAt(context)
        if (lastCheck > 0 && System.currentTimeMillis() - lastCheck < 60L * 60L * 1000L) {
            return Result.success()
        }
        val status = UpdateManager.check(context, notify = true, download = true)
        return if (status.error == null) Result.success() else Result.success()
    }
}
