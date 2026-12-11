package dev.xrayvpn.storage

import android.content.Context

internal data class NotificationSettings(
    val enabled: Boolean = true,
    val ping: Boolean = false,
    val speed: Boolean = true,
    val pingIntervalSeconds: Int = 15,
    val showServerName: Boolean = true,
    val showRoutingMode: Boolean = true,
)

internal class NotificationSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("notifications", Context.MODE_PRIVATE)

    fun read(): NotificationSettings = NotificationSettings(
        enabled = prefs.getBoolean("enabled", true),
        ping = prefs.getBoolean("ping", false),
        speed = prefs.getBoolean("speed", true),
        pingIntervalSeconds = prefs.getInt("pingInterval", 15).coerceIn(5, 300),
        showServerName = prefs.getBoolean("showServerName", true),
        showRoutingMode = prefs.getBoolean("showRoutingMode", true),
    )

    fun write(value: NotificationSettings) {
        prefs.edit()
            .putBoolean("enabled", value.enabled)
            .putBoolean("ping", value.ping)
            .putBoolean("speed", value.speed)
            .putInt("pingInterval", value.pingIntervalSeconds.coerceIn(5, 300))
            .putBoolean("showServerName", value.showServerName)
            .putBoolean("showRoutingMode", value.showRoutingMode)
            .apply()
    }
}
