package dev.xrayvpn.storage

import android.content.Context

/** Selected standalone REALITY server id per Chimera profile id. */
internal class A2RealityStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("a2_reality", Context.MODE_PRIVATE)

    fun read(): Map<String, String> = prefs.all.mapNotNull { (key, value) ->
        (value as? String)?.takeIf { it.isNotBlank() }?.let { key to it }
    }.toMap()

    fun write(profileId: String, realityProfileId: String?) {
        prefs.edit().apply {
            if (realityProfileId.isNullOrBlank()) remove(profileId) else putString(profileId, realityProfileId)
        }.apply()
    }
}
