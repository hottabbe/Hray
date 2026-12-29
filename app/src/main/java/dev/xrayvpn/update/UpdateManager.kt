package dev.xrayvpn.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.xrayvpn.BuildConfig
import dev.xrayvpn.MainActivity
import dev.xrayvpn.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit

internal data class UpdateStatus(
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val latestTag: String? = null,
    val updateAvailable: Boolean = false,
    val error: String? = null,
    val checkedAt: Long = 0L,
)

internal data class DownloadedUpdate(val tag: String, val file: File)

internal enum class InstallResult { STARTED, PERMISSION_REQUIRED, FAILED }

/**
 * Checks the public GitHub releases feed, downloads the ARM64 APK in advance,
 * and installs it only when the user confirms "Обновить".
 *
 * Android requires a one-time "install unknown apps" permission for the first
 * update; the manager opens that system screen when needed. The APK itself is
 * always fetched over HTTPS from the official release and is verified to be
 * the same package with the announced, newer version before it is exposed.
 */
internal object UpdateManager {
    const val REPO_URL = "https://github.com/hottabbe/Hray"
    const val RELEASES_URL = "$REPO_URL/releases/latest"
    const val EXTRA_OPEN_UPDATES = "dev.xrayvpn.OPEN_UPDATES"
    const val EXTRA_INSTALL_UPDATE = "dev.xrayvpn.INSTALL_UPDATE"

    private const val API_URL = "https://api.github.com/repos/hottabbe/Hray/releases/latest"
    private const val APK_ASSET = "Hray-arm64.apk"
    private const val PREFS = "hray_updates"
    private const val AUTO_CHECK = "auto_check"
    private const val LAST_CHECK = "last_check"
    private const val LAST_ATTEMPT = "last_attempt"
    private const val LAST_NOTIFIED = "last_notified"
    private const val LATEST_TAG = "latest_tag"
    private const val DOWNLOADED_TAG = "downloaded_tag"
    private const val DOWNLOADED_PATH = "downloaded_path"
    private const val CHANNEL = "hray_updates"
    private const val WORK_NAME = "hray_update_check"
    private const val IMMEDIATE_WORK = "hray_update_check_once"
    private const val DOWNLOAD_WORK = "hray_update_download"
    private const val NOTIFICATION_ID = 2
    private const val MAX_APK_BYTES = 200L * 1024L * 1024L

    private val downloadMutex = Mutex()

    fun autoCheckEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(AUTO_CHECK, true)

    fun setAutoCheck(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(AUTO_CHECK, enabled)
            .apply()
        if (enabled) {
            schedule(context)
        } else {
            WorkManager.getInstance(context.applicationContext).apply {
                cancelUniqueWork(WORK_NAME)
                cancelUniqueWork(DOWNLOAD_WORK)
            }
        }
    }

    fun lastCheckedAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(LAST_CHECK, 0L)

    /** Includes failures so an unreachable update feed is not retried on every process start. */
    fun lastAttemptAt(context: Context): Long {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return prefs.getLong(LAST_ATTEMPT, prefs.getLong(LAST_CHECK, 0L))
    }

    /** Latest tag announced by GitHub, when it is newer than the installed build. */
    fun knownUpdateTag(context: Context): String? {
        val tag = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(LATEST_TAG, null) ?: return null
        return tag.takeIf { isNewerVersion(it, BuildConfig.VERSION_NAME) }
    }

    /** APK already fetched for the latest announced release. */
    fun downloadedUpdate(context: Context): DownloadedUpdate? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val latest = prefs.getString(LATEST_TAG, null) ?: return null
        val tag = prefs.getString(DOWNLOADED_TAG, null) ?: return null
        if (tag != latest || !isNewerVersion(tag, BuildConfig.VERSION_NAME)) return null
        val path = prefs.getString(DOWNLOADED_PATH, null) ?: return null
        val file = File(path)
        if (!validApk(context, file, tag)) {
            clearDownloaded(context)
            return null
        }
        return DownloadedUpdate(tag, file)
    }

    /** Called from Application: periodic GitHub checks while the app is installed. */
    fun ensureScheduled(context: Context) {
        createChannel(context)
        if (!autoCheckEnabled(context)) return
        schedule(context)
    }

    /** Called when the user opens the app, never by a background worker's process start. */
    fun ensureImmediateCheck(context: Context) {
        val app = context.applicationContext
        if (!UpdatePolicy.shouldCheckNow(autoCheckEnabled(app), lastAttemptAt(app), System.currentTimeMillis())) {
            return
        }
        val request = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.KEEP, request)
    }

    private fun schedule(context: Context) {
        createChannel(context)
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /**
     * Metadata checks stay on any connected network. APK prefetch waits for charging,
     * an unmetered network and sufficient battery so it does not wake the radio on cellular.
     */
    fun enqueueBackgroundDownload(context: Context, tag: String) {
        val app = context.applicationContext
        val downloaded = downloadedUpdate(app)?.tag
        if (!UpdatePolicy.shouldPrefetch(autoCheckEnabled(app), tag, downloaded)) return
        val request = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
            .setInputData(Data.Builder().putString(INPUT_DOWNLOAD_TAG, tag).build())
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .setRequiresCharging(true)
                    .setRequiresBatteryNotLow(true)
                    .build(),
            )
            .build()
        WorkManager.getInstance(app).enqueueUniqueWork(
            DOWNLOAD_WORK,
            ExistingWorkPolicy.REPLACE,
            request,
        )
    }

    fun notifyDownloaded(context: Context, tag: String) {
        if (!autoCheckEnabled(context)) return
        postUpdateNotification(context.applicationContext, tag)
    }

    /**
     * Runs the lightweight release metadata check. [download] remains available
     * for explicit callers; the background worker prefetches separately with
     * charging and unmetered constraints. [notify] posts one notification per tag.
     */
    suspend fun check(
        context: Context,
        notify: Boolean,
        download: Boolean = false,
    ): UpdateStatus = withContext(Dispatchers.IO) {
        val checkedAt = System.currentTimeMillis()
        val result = try {
            val tag = fetchLatestTag()
            if (tag == null) {
                UpdateStatus(error = "Не удалось проверить обновления. Попробуйте позже.", checkedAt = checkedAt)
            } else {
                val available = isNewerVersion(tag, BuildConfig.VERSION_NAME)
                if (available) {
                    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putString(LATEST_TAG, tag)
                        .apply()
                    if (download) {
                        runCatching { ensureDownloaded(context, tag) }
                    }
                } else {
                    clearUpdateState(context)
                }
                UpdateStatus(
                    latestTag = tag,
                    updateAvailable = available,
                    checkedAt = checkedAt,
                )
            }
        } catch (_: Exception) {
            UpdateStatus(error = "Нет связи с GitHub. Проверьте сеть.", checkedAt = checkedAt)
        }
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val update = prefs.edit().putLong(LAST_ATTEMPT, checkedAt)
        if (result.error == null) update.putLong(LAST_CHECK, checkedAt)
        update.apply()
        if (result.error == null && !result.updateAvailable) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(DOWNLOAD_WORK)
        }
        if (notify) {
            if (result.error == null && result.updateAvailable && result.latestTag != null) {
                if (prefs.getString(LAST_NOTIFIED, null) != result.latestTag &&
                    postUpdateNotification(context, result.latestTag)
                ) {
                    prefs.edit().putString(LAST_NOTIFIED, result.latestTag).apply()
                }
            } else if (result.error == null) {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            }
        }
        result
    }

    /** Downloads and verifies the release APK. Returns the cached file. */
    suspend fun download(
        context: Context,
        tag: String,
        onProgress: (Int) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        downloadMutex.withLock { downloadLocked(context.applicationContext, tag, onProgress) }
    }

    /** Returns the cached APK, downloading it when necessary. */
    suspend fun ensureDownloaded(context: Context, tag: String): File {
        downloadedUpdate(context)?.takeIf { it.tag == tag }?.let { return it.file }
        return download(context, tag)
    }

    /** Opens the system installer, or its one-time "install unknown apps" screen. */
    fun installDownloaded(context: Context, file: File): InstallResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            return try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                InstallResult.PERMISSION_REQUIRED
            } catch (_: ActivityNotFoundException) {
                InstallResult.FAILED
            }
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.exports",
            file,
            file.name,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            clipData = ClipData.newRawUri(file.name, uri)
        }
        return try {
            context.startActivity(intent)
            InstallResult.STARTED
        } catch (_: ActivityNotFoundException) {
            InstallResult.FAILED
        }
    }

    fun openReleasePage(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // No browser available; nothing else to open.
        }
    }

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Hray · обновления", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Новые версии Hray на GitHub"
                    setShowBadge(true)
                },
            )
        }
    }

    private fun downloadLocked(context: Context, tag: String, onProgress: (Int) -> Unit): File {
        val directory = File(context.cacheDir, "updates").apply { check(isDirectory || mkdirs()) }
        val safeTag = tag.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val target = File(directory, "Hray-$safeTag-arm64.apk")
        if (validApk(context, target, tag)) return target

        val partial = File(directory, "$safeTag.part")
        if (partial.exists()) partial.delete()
        val connection = (URL(downloadUrl(tag)).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("User-Agent", "Hray-Android/${BuildConfig.VERSION_NAME}")
        }
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                throw IOException("GitHub returned HTTP ${connection.responseCode}")
            }
            val total = connection.contentLengthLong
            if (total > MAX_APK_BYTES) throw IOException("Update APK is too large")
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var copied = 0L
                    var lastPercent = -1
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        if (copied > MAX_APK_BYTES) throw IOException("Update APK is too large")
                        if (total > 0) {
                            val percent = ((copied * 100) / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                }
            }
            if (!validApk(context, partial, tag)) {
                throw IOException("Downloaded APK failed verification")
            }
            if (target.exists()) target.delete()
            if (!partial.renameTo(target)) {
                partial.copyTo(target, overwrite = true)
                partial.delete()
            }
            directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(DOWNLOADED_TAG, tag)
                .putString(DOWNLOADED_PATH, target.absolutePath)
                .apply()
            onProgress(100)
            return target
        } catch (error: Exception) {
            partial.delete()
            throw error
        } finally {
            connection.disconnect()
        }
    }

    private fun validApk(context: Context, file: File, tag: String): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return false
        if (info.packageName != context.packageName) return false
        val version = info.versionName ?: return false
        if (version != tag.removePrefix("v")) return false
        return isNewerVersion(version, BuildConfig.VERSION_NAME)
    }

    private fun downloadUrl(tag: String): String = "$REPO_URL/releases/download/$tag/$APK_ASSET"

    private fun clearUpdateState(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .remove(LATEST_TAG)
            .remove(DOWNLOADED_TAG)
            .remove(DOWNLOADED_PATH)
            .apply()
        clearDownloaded(context)
    }

    private fun clearDownloaded(context: Context) {
        File(context.cacheDir, "updates").listFiles()?.forEach { it.delete() }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .remove(DOWNLOADED_TAG)
            .remove(DOWNLOADED_PATH)
            .apply()
    }

    private fun fetchLatestTag(): String? {
        val connection = (URL(API_URL).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Hray-Android/${BuildConfig.VERSION_NAME}")
        }
        return try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body).optString("tag_name").takeIf { it.isNotBlank() }
        } finally {
            connection.disconnect()
        }
    }

    /** The background worker validates the input before asking for any network transfer. */
    internal fun validDownloadTag(tag: String): Boolean = UpdatePolicy.validTag(tag)

    private fun postUpdateNotification(context: Context, tag: String): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        createChannel(context)
        val downloaded = downloadedUpdate(context)?.takeIf { it.tag == tag }
        val openIntent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN_UPDATES, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(
            context,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.hray_mark_mono)
            .setContentTitle(if (downloaded != null) "Обновление Hray скачано" else "Доступно обновление Hray")
            .setContentText(
                if (downloaded != null) "Версия $tag готова. Нажмите «Обновить»."
                else "Версия $tag доступна. Откройте Настройки → Обновления.",
            )
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    if (downloaded != null) {
                        "Версия $tag уже загружена в Hray. Установка начнётся только по кнопке «Обновить»."
                    } else {
                        "Версия $tag уже на GitHub. Откройте Hray → Настройки → Обновления, чтобы скачать APK."
                    },
                ),
            )
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (downloaded != null) {
            val installIntent = Intent(context, MainActivity::class.java)
                .putExtra(EXTRA_INSTALL_UPDATE, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val installPending = PendingIntent.getActivity(
                context,
                2,
                installIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            builder.addAction(R.drawable.hray_mark_mono, "Обновить", installPending)
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        manager.notify(NOTIFICATION_ID, builder.build())
        return true
    }
}
