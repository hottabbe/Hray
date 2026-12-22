package dev.xrayvpn.ui

import dev.xrayvpn.vpn.TunnelStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTest {
    @Test
    fun `decorative motion needs an eligible foreground window`() {
        val foreground = MotionPolicy()
        assertTrue(foreground.decorativeMotion)
        assertFalse(foreground.copy(resumed = false).decorativeMotion)
        assertFalse(foreground.copy(windowFocused = false).decorativeMotion)
        assertFalse(foreground.copy(animatorsEnabled = false).decorativeMotion)
        assertFalse(foreground.copy(powerSave = true).decorativeMotion)
    }

    @Test
    fun `only connecting and connected states have moving atmospheres`() {
        val expected = mapOf(
            TunnelStatus.Idle to ConnectionAtmosphere.Offline,
            TunnelStatus.Starting to ConnectionAtmosphere.Connecting,
            TunnelStatus.Active to ConnectionAtmosphere.Connected,
            TunnelStatus.Switching to ConnectionAtmosphere.Connecting,
            TunnelStatus.Blocked to ConnectionAtmosphere.Blocked,
            TunnelStatus.Stopping to ConnectionAtmosphere.Offline,
            TunnelStatus.Failed to ConnectionAtmosphere.Offline,
        )
        assertEquals(expected, TunnelStatus.entries.associateWith(::connectionAtmosphere))
    }

    @Test
    fun `session duration keeps hours beyond one day and clamps negative time`() {
        assertEquals("00:00:00", formatSessionDuration(-1))
        assertEquals("00:59:59", formatSessionDuration(3_599))
        assertEquals("01:00:00", formatSessionDuration(3_600))
        assertEquals("100:00:01", formatSessionDuration(360_001))
    }
}
