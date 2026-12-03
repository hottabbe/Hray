package dev.xrayvpn.storage

import android.content.Context
import dev.xrayvpn.vpn.XrayAdvancedOptions

internal class ServerSettingsStore(context: Context) {
    private val app = context.applicationContext

    fun read(profileId: String): XrayAdvancedOptions? {
        val store = store(profileId)
        return if (store.configured) store.read().advanced else null
    }

    fun write(profileId: String, advanced: XrayAdvancedOptions) {
        store(profileId).write(TrafficSettings(advanced = advanced))
    }

    private fun store(profileId: String): TrafficSettingsStore {
        val safe = profileId.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(96)
        return TrafficSettingsStore(app, "server_$safe")
    }
}
