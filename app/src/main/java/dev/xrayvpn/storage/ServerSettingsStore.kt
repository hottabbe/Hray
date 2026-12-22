package dev.xrayvpn.storage

import android.content.Context

internal class ServerSettingsStore(context: Context) {
    private val app = context.applicationContext

    fun read(groupId: String, profileId: String?): ConnectionOverrides {
        val store = TrafficSettingsStore(app, fileName(groupId, profileId))
        store.overrideFields?.let { fields ->
            return if (fields.isEmpty()) ConnectionOverrides.empty else ConnectionOverrides(store.read(), fields)
        }
        if (profileId == null) return ConnectionOverrides.empty
        // v1 used the same file for identical nodes in different subscriptions. Leave
        // it intact for other groups. An explicit reset in this group masks it here.
        val legacy = TrafficSettingsStore(app, "server_${safe(profileId)}")
        if (!legacy.configured) return ConnectionOverrides.empty
        return ConnectionOverrides.legacy(legacy.read().advanced)
    }

    fun write(groupId: String, profileId: String?, parent: TrafficSettings, value: TrafficSettings) {
        val overrides = ConnectionOverrides.between(parent, value)
        TrafficSettingsStore(app, fileName(groupId, profileId)).write(overrides.applyTo(TrafficSettings()), overrides.fields)
    }

    fun delete(groupId: String, profileIds: List<String>) {
        app.deleteSharedPreferences(fileName(groupId, null))
        profileIds.forEach { app.deleteSharedPreferences(fileName(groupId, it)) }
    }

    private fun fileName(groupId: String, profileId: String?): String =
        if (profileId == null) "subscription_${safe(groupId)}" else "server_${safe(groupId)}_${safe(profileId)}"

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(96)
}
