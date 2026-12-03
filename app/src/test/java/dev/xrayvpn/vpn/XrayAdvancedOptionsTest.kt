package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.GrpcSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class XrayAdvancedOptionsTest {
    @Test
    fun earlyDataIsAddedOnceAndLeftOffForSecondaryHops() {
        val options = XrayAdvancedOptions(httpUpgradeEarlyData = 2048)
        assertEquals("/edge?ed=2048", options.withEarlyData("/edge", enabled = true))
        assertEquals("/edge?a=b&ed=2048", options.withEarlyData("/edge?a=b", enabled = true))
        assertEquals("/edge?ed=9", options.withEarlyData("/edge?ed=9", enabled = true))
        assertEquals("/edge", options.withEarlyData("/edge", enabled = false))
        assertEquals("/edge", options.copy(httpUpgradeEarlyData = 0).withEarlyData("/edge", enabled = true))
        assertThrows(IllegalArgumentException::class.java) { options.copy(httpUpgradeEarlyData = 65_536) }
    }

    @Test
    fun fingerprintOverridesAreSeparateAndLeaveSecondaryHopsUntouched() {
        val options = XrayAdvancedOptions(tlsFingerprint = "firefox", realityFingerprint = "chrome")
        assertEquals("firefox", options.fingerprintFor("safari", "tls", primary = true))
        assertEquals("chrome", options.fingerprintFor("safari", "reality", primary = true))
        assertEquals("safari", options.fingerprintFor("safari", "reality", primary = false))
        assertThrows(IllegalArgumentException::class.java) { options.copy(realityFingerprint = "android") }
    }

    @Test
    fun defaultsKeepTheImportedTransportAndCurrentPolicy() {
        val settings = XrayAdvancedOptions()
        val imported = GrpcSettings("provider", "edge.example")
        assertEquals(imported, settings.grpcFor(imported, primary = true))
        assertEquals(listOf("http", "tls", "quic"), settings.sniffProtocols())
        assertEquals(120, settings.policy.connectionIdle)
    }

    @Test
    fun transportOverrideOnlyAppliesToThePrimaryHop() {
        val imported = GrpcSettings("provider", "edge.example")
        val settings = XrayAdvancedOptions(grpcOverride = true, grpc = GrpcSettings("other", "ALT.example:443"))
        assertEquals(imported, settings.grpcFor(imported, primary = false))
        assertEquals(GrpcSettings("other", "alt.example:443"), settings.grpcFor(imported, primary = true))
        assertThrows(IllegalArgumentException::class.java) {
            settings.copy(grpc = GrpcSettings("a", "user@alt.example"))
        }
    }

    @Test
    fun validatesTimeoutsAndBufferBeforeTheyReachTheCore() {
        assertThrows(IllegalArgumentException::class.java) { XrayConnectionPolicy(connectionIdle = 0) }
        assertThrows(IllegalArgumentException::class.java) { XrayConnectionPolicy(handshake = Int.MAX_VALUE) }
        assertThrows(IllegalArgumentException::class.java) { XrayConnectionPolicy(bufferKib = Int.MAX_VALUE) }
        assertEquals(0, XrayConnectionPolicy(bufferKib = 0).bufferKib)
    }
}
