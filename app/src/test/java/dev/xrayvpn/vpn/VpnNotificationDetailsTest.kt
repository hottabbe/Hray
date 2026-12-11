package dev.xrayvpn.vpn

import dev.xrayvpn.storage.NotificationSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VpnNotificationDetailsTest {
    private val speed = "↓ 1.0 КБ/с · ↑ 0 Б/с"
    private val telemetry = TunnelTelemetry(speed, pingMillis = 35)

    @Test fun defaultsShowServerRoutingAndSpeed() {
        assertEquals(
            "Hray server · весь трафик · $speed",
            vpnNotificationDetails(NotificationSettings(), "Hray server", AppRoutingMode.ALL, telemetry),
        )
    }

    @Test fun detailsCanBeToggledIndependently() {
        val settings = NotificationSettings(ping = true)
        assertEquals(
            "Hray server · выбранные приложения · 35 мс",
            vpnNotificationDetails(settings.copy(speed = false), "Hray server", AppRoutingMode.INCLUDE, telemetry),
        )
        assertEquals(
            "выбранные приложения · 35 мс · $speed",
            vpnNotificationDetails(settings.copy(showServerName = false), "Hray server", AppRoutingMode.INCLUDE, telemetry),
        )
        assertEquals(
            "Hray server · 35 мс · $speed",
            vpnNotificationDetails(settings.copy(showRoutingMode = false), "Hray server", AppRoutingMode.INCLUDE, telemetry),
        )
    }

    @Test fun detailsUseExistingPlaceholdersUntilTelemetryArrives() {
        assertEquals(
            "Сервер не выбран · весь трафик · — мс",
            vpnNotificationDetails(NotificationSettings(ping = true), " ", AppRoutingMode.ALL, TunnelTelemetry()),
        )
    }

    @Test fun allDetailsCanBeHidden() {
        val settings = NotificationSettings(speed = false, showServerName = false, showRoutingMode = false)
        assertNull(vpnNotificationDetails(settings, "Hray server", AppRoutingMode.ALL, telemetry))
    }
}
