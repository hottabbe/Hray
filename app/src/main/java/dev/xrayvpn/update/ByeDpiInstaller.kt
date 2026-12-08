package dev.xrayvpn.update

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.xrayvpn.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

internal data class ByeDpiRelease(val tag: String, val asset: String, val url: String)

/**
 * Installs ByeByeDPI from its official GitHub releases. Hray never runs the proxy
 * itself and never enables unknown software silently: the system installer and the
 * user's own ByeByeDPI setup stay in control.
 */
internal object ByeDpiInstaller {
    private const val API = "https://api.github.com/repos/romanvht/ByeByeDPI/releases/latest"
    private const val RELEASES = "https://github.com/romanvht/ByeByeDPI/releases/latest"
    private const val MAX_APK_BYTES = 128L * 1024 * 1024
    private const val MAX_ATTEMPTS = 3

    suspend fun latestRelease(): ByeDpiRelease = withContext(Dispatchers.IO) {
        val connection = (URL(API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "Hray-Android/${BuildConfig.VERSION_NAME}")
        }
        try {
            when (connection.responseCode) {
                HttpURLConnection.HTTP_OK -> Unit
                403, 429 -> throw IOException("GitHub временно ограничил запросы. Попробуйте позже.")
                else -> throw IOException("GitHub вернул HTTP ${connection.responseCode}.")
            }
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val tag = json.optString("tag_name").takeIf { it.isNotBlank() }
                ?: throw IOException("Релиз ByeByeDPI не найден.")
            val asset = chooseAsset(json.optJSONArray("assets") ?: JSONArray())
                ?: throw IOException("В релизе нет APK для этого устройства.")
            makeRelease(tag, asset)
        } finally {
            connection.disconnect()
        }
    }

    fun releasesPage(context: Context) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    private fun chooseAsset(assets: JSONArray): JSONObject? {
        val apks = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }
            .filter { it.optString("name").endsWith(".apk", ignoreCase = true) }
        for (abi in Build.SUPPORTED_ABIS) {
            apks.firstOrNull { it.optString("name").contains(abi, ignoreCase = true) }?.let { return it }
        }
        return apks.firstOrNull { it.optString("name").contains("universal", ignoreCase = true) }
            ?: apks.firstOrNull()
    }

    private fun makeRelease(tag: String, asset: JSONObject): ByeDpiRelease {
        val name = asset.optString("name")
        val url = asset.optString("browser_download_url")
        if (name.isBlank() || !url.startsWith("https://")) throw IOException("Некорректный APK в релизе.")
        return ByeDpiRelease(tag, name, url)
    }

    suspend fun download(
        context: Context,
        release: ByeDpiRelease,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, "apk").apply { check(isDirectory || mkdirs()) }
        val target = File(directory, "ByeByeDPI-${release.tag}.apk")
        val partial = File(directory, "${release.tag}.part")
        var lastPercent = -1
        var lastFailure: IOException? = null
        repeat(MAX_ATTEMPTS) { attempt ->
            try {
                downloadAttempt(release, partial) { percent ->
                    if (percent != lastPercent) {
                        lastPercent = percent
                        onProgress(percent)
                    }
                }
                val info = context.packageManager.getPackageArchiveInfo(partial.absolutePath, 0)
                    ?: throw PermanentDownloadFailure("Скачанный файл не является APK.")
                @Suppress("DEPRECATION")
                if (info.packageName != dev.xrayvpn.vpn.BYE_DPI_PACKAGE) {
                    throw PermanentDownloadFailure("Скачанный APK имеет другой пакет.")
                }
                target.delete()
                if (!partial.renameTo(target)) {
                    partial.copyTo(target, overwrite = true)
                    partial.delete()
                }
                directory.listFiles()?.filter { it != target }?.forEach { it.delete() }
                onProgress(100)
                return@withContext target
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: PermanentDownloadFailure) {
                partial.delete()
                throw IOException(failure.message ?: "Не удалось скачать ByeByeDPI.", failure)
            } catch (failure: IOException) {
                lastFailure = failure
                if (attempt + 1 < MAX_ATTEMPTS) delay(1_500L * (attempt + 1))
            }
        }
        // Keep the partial file: the next tap resumes from the same byte offset.
        throw IOException("Скачивание прервалось. Проверьте сеть и повторите.", lastFailure)
    }

    /**
     * One HTTP attempt. If a partial file exists, asks GitHub for the remainder;
     * a server that ignores `Range` restarts the file instead of corrupting it.
     */
    private suspend fun downloadAttempt(
        release: ByeDpiRelease,
        partial: File,
        onProgress: (Int) -> Unit,
    ) {
        val existing = partial.length()
        val connection = (URL(release.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("Accept", "application/octet-stream")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", "Hray-Android/${BuildConfig.VERSION_NAME}")
            if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
        }
        try {
            val status = connection.responseCode
            if (status != HttpURLConnection.HTTP_OK && status != 206) {
                throw PermanentDownloadFailure("GitHub вернул HTTP $status.")
            }
            val resumed = status == 206
            if (!resumed && existing > 0) partial.delete()
            val start = if (resumed) existing else 0L
            val total = connection.contentLengthLong.takeIf { it > 0 }?.let { start + it }
            if (total != null && total > MAX_APK_BYTES) throw PermanentDownloadFailure("APK слишком большой.")
            var copied = start
            connection.inputStream.use { input ->
                FileOutputStream(partial, resumed).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        if (copied > MAX_APK_BYTES) throw PermanentDownloadFailure("APK слишком большой.")
                        if (total != null) {
                            onProgress(((copied * 100) / total).toInt().coerceIn(0, 100))
                        }
                    }
                }
            }
            if (total != null && copied != total) throw IOException("Скачивание оборвалось.")
        } catch (timeout: java.net.SocketTimeoutException) {
            throw IOException("Скачивание прервалось по таймауту.", timeout)
        } finally {
            connection.disconnect()
        }
    }

    private class PermanentDownloadFailure(message: String) : IOException(message)

    fun install(context: Context, file: File): InstallResult {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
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
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file, file.name)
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
}
