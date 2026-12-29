package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryPolicyTest {
    private fun interval(
        active: Boolean = true,
        hasServer: Boolean = true,
        speed: Boolean = true,
        subscribers: Int = 0,
        interactive: Boolean = true,
        powerSave: Boolean = false,
    ) = TelemetryPolicy.speedIntervalMs(
        active, hasServer, speed, subscribers, DevicePowerState(interactive, powerSave),
    )

    @Test fun speedStopsWhenNoVisibleConsumerOrScreenCanSeeIt() {
        assertNull(interval(interactive = false))
        assertNull(interval(active = false))
        assertNull(interval(hasServer = false))
        assertNull(interval(speed = false))
        assertEquals(TelemetryPolicy.NOTIFICATION_INTERVAL_MS, interval()!!)
    }

    @Test fun visibleUiKeepsOneSecondSamples() {
        assertEquals(1_000L, interval(interactive = false, powerSave = true, subscribers = 1))
        assertEquals(1_000L, interval(speed = false, subscribers = 2))
    }

    @Test fun backgroundNotificationAndPowerSaverUseLongerIntervals() {
        assertEquals(2_000L, interval())
        assertEquals(5_000L, interval(powerSave = true))
    }

    @Test fun pingPausesOffScreenAndKeepsItsOwnInterval() {
        val screenOn = DevicePowerState(interactive = true, powerSave = true)
        val screenOff = DevicePowerState(interactive = false)
        assertTrue(TelemetryPolicy.pingEnabled(true, true, true, screenOn))
        assertFalse(TelemetryPolicy.pingEnabled(true, true, true, screenOff))
        assertFalse(TelemetryPolicy.pingEnabled(false, true, true, screenOn))
        assertFalse(TelemetryPolicy.pingEnabled(true, false, true, screenOn))
        assertFalse(TelemetryPolicy.pingEnabled(true, true, false, screenOn))
        assertEquals(15_000L, TelemetryPolicy.pingIntervalMs(15))
        assertEquals(300_000L, TelemetryPolicy.pingIntervalMs(300))
    }
}
