package dev.xrayvpn.vpn

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File

internal object SubscriptionGeoData {
    fun installIfNeeded(context: Context, config: JSONObject): String? {
        val rules = config.optJSONObject("routing")?.optJSONArray("rules") ?: return null
        val usesGeoData = (0 until rules.length()).any { index ->
            val domains = rules.optJSONObject(index)?.optJSONArray("domain") ?: return@any false
            (0 until domains.length()).any { domains.optString(it) == "geosite:category-ru" }
        }
        if (!usesGeoData) return null
        val folder = File(context.noBackupFilesDir, "hray-xray-assets")
        check(folder.mkdirs() || folder.isDirectory)
        val file = AtomicFile(File(folder, "geosite.dat"))
        val bundle = context.assets.open("xray/geosite.dat").use { it.readBytes() }
        if (!file.baseFile.isFile || !file.readFully().contentEquals(bundle)) {
            val output = file.startWrite()
            try {
                output.write(bundle)
                file.finishWrite(output)
            } catch (failure: Exception) {
                file.failWrite(output)
                throw failure
            }
        }
        return folder.absolutePath
    }
}
