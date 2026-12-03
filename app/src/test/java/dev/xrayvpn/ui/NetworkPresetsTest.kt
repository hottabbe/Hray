package dev.xrayvpn.ui

import dev.xrayvpn.storage.TrafficSettings
import dev.xrayvpn.vpn.CoreTrafficOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPresetsTest {
    @Test
    fun defaultsAreBalanced() {
        assertEquals(NetworkPreset.BALANCED, activeNetworkPreset(TrafficSettings()))
        assertEquals(NetworkPreset.BALANCED, activeNetworkPreset(TrafficSettings()))
    }

    @Test
    fun antiTspuEnablesFragmentationWarmupAndFastDial() {
        val settings = NetworkPreset.ANTI_TSPU.applyTo(TrafficSettings())

        assertTrue(settings.core.fragmentEnabled)
        assertTrue(settings.core.warmTelegramOnConnect)
        assertTrue(settings.core.fastDialBudget)
        assertFalse(settings.core.muxEnabled)
        assertFalse(settings.core.fastTcpHandshake)
        assertEquals(NetworkPreset.ANTI_TSPU, activeNetworkPreset(settings))
    }

    @Test
    fun maxSpeedEnablesMuxXudpAndFastOpen() {
        val settings = NetworkPreset.MAX_SPEED.applyTo(TrafficSettings())

        assertFalse(settings.core.fragmentEnabled)
        assertTrue(settings.core.muxEnabled)
        assertEquals(128, settings.core.muxTcp)
        assertEquals(8, settings.core.muxXudp)
        assertTrue(settings.core.fastTcpHandshake)
        assertFalse(settings.core.udpMux)
        assertEquals(NetworkPreset.MAX_SPEED, activeNetworkPreset(settings))
    }

    @Test
    fun presetsKeepUnmanagedValuesExact() {
        val original = TrafficSettings(
            vpn = TrafficSettings().vpn.copy(mtu = 1360),
            core = CoreTrafficOptions(
                sniffing = true,
                routeOnly = false,
                tcpKeepAliveIdle = 90,
                tcpKeepAliveInterval = 20,
            ),
        )

        NetworkPreset.entries.filter { it.selectable }.forEach { preset ->
            val applied = preset.applyTo(original)
            assertEquals(1360, applied.vpn.mtu)
            assertEquals(original.vpn.address, applied.vpn.address)
            assertTrue(applied.core.sniffing)
            assertFalse(applied.core.routeOnly)
            assertEquals(90, applied.core.tcpKeepAliveIdle)
            assertEquals(20, applied.core.tcpKeepAliveInterval)
        }
    }

    @Test
    fun manualEditDerivesCustomState() {
        val preset = NetworkPreset.MAX_SPEED.applyTo(TrafficSettings())
        val edited = preset.copy(core = preset.core.copy(muxXudp = 64))

        assertEquals(NetworkPreset.CUSTOM, activeNetworkPreset(edited))
        assertEquals(NetworkPreset.CUSTOM, activeNetworkPreset(edited))
    }

    @Test
    fun everyPresetRoundTripsAndValidates() {
        NetworkPreset.entries.filter { it.selectable }.forEach { preset ->
            val applied = preset.applyTo(TrafficSettings())
            applied.core.validate()
            assertEquals(preset, activeNetworkPreset(applied))
        }
    }

    @Test
    fun customApplyIsNoOp() {
        val settings = TrafficSettings(core = CoreTrafficOptions(muxXudp = 64))
        assertEquals(settings, NetworkPreset.CUSTOM.applyTo(settings))
    }
}
