package dev.xrayvpn.update

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import dev.xrayvpn.BuildConfig
import dev.xrayvpn.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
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

/**
 * Checks the public GitHub releases feed for a newer Hray build.
 *
 * Obtainium is the supported installer: it tracks the same repository and can
 * download and install updates on its own. This manager adds an in-app periodic
 * check so Hray can tell the user when a new release exists even before
 * Obtainium's own background check runs.
 */
internal object UpdateManager {
    const val REPO_URL = "https://github.com/hottabbe/Hray"
    const val RELEASES_URL = "$REPO_URL/releases/latest"
    const val OBTAINIUM_ADD_URL = "obtainium://add/$REPO_URL"

    private const val API_URL = "https://api.github.com/repos/hottabbe/Hray/releases/latest"
    private const val PREFS = "hray_updates"
    private const val AUTO_CHECK = "auto_check"
    private const val LAST_CHECK = "last_check"
    private const val LAST_NOTIFIED = "last_notified"
    private const val CHANNEL = "hray_updates"
    private const val WORK_NAME = "hray_update_check"
    private const val IMMEDIATE_WORK = "hray_update_check_once"
    private const val NOTIFICATION_ID = 2
    private const val MIN_AUTO_INTERVAL_MILLIS = 60L * 60L * 1000L

    fun autoCheckEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(AUTO_CHECK, true)

    fun setAutoCheck(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(AUTO_CHECK, enabled)
            .apply()
        if (enabled) {
            schedule(context)
        } else {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }

    fun lastCheckedAt(context: Context): Long =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(LAST_CHECK, 0L)

    /** Called from Application: periodic GitHub checks while the app is installed. */
    fun ensureScheduled(context: Context) {
        createChannel(context)
        if (!autoCheckEnabled(context)) return
        schedule(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (System.currentTimeMillis() - prefs.getLong(LAST_CHECK, 0L) > MIN_AUTO_INTERVAL_MILLIS) {
            val request = OneTimeWorkRequestBuilder<UpdateCheckWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.KEEP, request)
        }
    }

    private fun schedule(context: Context) {
        createChannel(context)
        val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(12, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }

    /** Runs the network check. [notify] posts a single ongoing-free update notification. */
    suspend fun check(context: Context, notify: Boolean): UpdateStatus = withContext(Dispatchers.IO) {
        val checkedAt = System.currentTimeMillis()
        val result = try {
            val tag = fetchLatestTag()
            if (tag == null) {
                UpdateStatus(error = "Не удалось проверить обновления. Попробуйте позже.", checkedAt = checkedAt)
            } else {
                val available = isNewerVersion(tag, BuildConfig.VERSION_NAME)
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
        if (result.error == null) {
            prefs.edit().putLong(LAST_CHECK, checkedAt).apply()
        }
        if (notify && result.updateAvailable && result.latestTag != null) {
            if (prefs.getString(LAST_NOTIFIED, null) != result.latestTag) {
                prefs.edit().putString(LAST_NOTIFIED, result.latestTag).apply()
                postUpdateNotification(context, result.latestTag)
            }
        }
        result
    }

    /** Opens Obtainium's "add app" screen, or the release page when it is not installed. */
    fun openObtainium(context: Context): Boolean {
        val appContext = context.applicationContext
        if (obtainiumInstalled(appContext)) {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(OBTAINIUM_ADD_URL))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                appContext.startActivity(intent)
                return true
            } catch (_: ActivityNotFoundException) {
                // Fall through to the browser.
            }
        }
        openReleasePage(appContext)
        return false
    }

    fun obtainiumInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo("dev.imranr.obtainium", 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        try {
            context.packageManager.getPackageInfo("dev.imranr.obtainium.fdroid", 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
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

    private fun postUpdateNotification(context: Context, tag: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        createChannel(context)
        val target = if (obtainiumInstalled(context)) {
            Intent(Intent.ACTION_VIEW, Uri.parse(OBTAINIUM_ADD_URL))
        } else {
            Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES_URL))
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            context,
            0,
            target,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.hray_mark_mono)
            .setContentTitle("Доступно обновление Hray")
            .setContentText("Версия $tag — обновите через Obtainium.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                "Версия $tag уже на GitHub. Obtainium скачает и установит APK автоматически.",
            ))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(NOTIFICATION_ID, notification)
    }

}
