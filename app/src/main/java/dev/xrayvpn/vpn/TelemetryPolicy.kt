package dev.xrayvpn.vpn

/** Device power state needed to decide whether periodic UI telemetry is useful. */
internal data class DevicePowerState(
    val interactive: Boolean = true,
    val powerSave: Boolean = false,
)

/** Server endpoint used for the optional notification ping. */
internal data class TunnelServerTarget(val host: String, val port: Int)

/**
 * Keep live speed and the optional server ping on independent schedules.
 *
 * Visible Compose consumers get one sample per second for the live speed label. The
 * ongoing notification is refreshed less often when it is the only consumer. Both
 * speed and ping stop while the screen is off: those notification values are
 * invisible then, so polling would only wake the CPU and radio. The ping keeps its
 * requested interval while the screen is on and refreshes immediately on wake.
 */
internal object TelemetryPolicy {
    const val UI_INTERVAL_MS = 1_000L
    const val NOTIFICATION_INTERVAL_MS = 2_000L
    const val POWER_SAVE_INTERVAL_MS = 5_000L
    const val PING_INTERVAL_MS = 1_000L

    fun speedIntervalMs(
        active: Boolean,
        hasServer: Boolean,
        speedInNotification: Boolean,
        uiSubscribers: Int,
        power: DevicePowerState,
    ): Long? {
        if (!active || !hasServer) return null
        if (uiSubscribers > 0) return UI_INTERVAL_MS
        if (!speedInNotification || !power.interactive) return null
        return if (power.powerSave) POWER_SAVE_INTERVAL_MS else NOTIFICATION_INTERVAL_MS
    }

    fun pingEnabled(
        active: Boolean,
        hasServer: Boolean,
        pingInNotification: Boolean,
        power: DevicePowerState,
    ): Boolean = active && hasServer && pingInNotification && power.interactive

    fun pingIntervalMs(seconds: Int): Long = seconds.coerceAtLeast(1).toLong() * PING_INTERVAL_MS
}
