package dev.xrayvpn.update

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dev.xrayvpn.BuildConfig
import kotlinx.coroutines.CancellationException

internal const val INPUT_DOWNLOAD_TAG = "download_tag"

/**
 * Periodic metadata check or charging/Wi-Fi APK prefetch. The worker is owned by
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
        val downloadTag = inputData.getString(INPUT_DOWNLOAD_TAG)
        if (downloadTag != null) {
            if (!UpdateManager.validDownloadTag(downloadTag)) return Result.failure()
            if (!isNewerVersion(downloadTag, BuildConfig.VERSION_NAME)) return Result.success()
            return try {
                UpdateManager.download(context, downloadTag)
                UpdateManager.notifyDownloaded(context, downloadTag)
                Result.success()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Charging/Wi-Fi prefetch is best effort; the next check or manual tap retries.
                Result.success()
            }
        }
        if (!UpdatePolicy.shouldCheckNow(
                UpdateManager.autoCheckEnabled(context),
                UpdateManager.lastAttemptAt(context),
                System.currentTimeMillis(),
            )
        ) return Result.success()
        val status = UpdateManager.check(context, notify = true, download = false)
        if (status.error == null && status.updateAvailable && status.latestTag != null) {
            UpdateManager.enqueueBackgroundDownload(context, status.latestTag)
        }
        return Result.success()
    }
}
