package dev.xrayvpn.storage

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import dev.xrayvpn.profiles.decodeSubscriptionUtf8
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

internal class ExportFileProvider : FileProvider()

internal fun readTransferText(input: InputStream): String {
    val bytes = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        require(bytes.size() + count <= 2 * 1024 * 1024)
        bytes.write(buffer, 0, count)
    }
    return decodeSubscriptionUtf8(bytes.toByteArray()).trim().removePrefix("\uFEFF").trim()
}

internal fun shareExport(context: Context, name: String, mime: String, text: String): Intent {
    val directory = File(context.cacheDir, "shared-exports")
    check(directory.isDirectory || directory.mkdirs())
    val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
    directory.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    val file = File.createTempFile("export-", ".${name.substringAfterLast('.')}", directory)
    file.writeText(text, Charsets.UTF_8)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.exports", file, name)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    return Intent.createChooser(send, "Поделиться файлом")
}
