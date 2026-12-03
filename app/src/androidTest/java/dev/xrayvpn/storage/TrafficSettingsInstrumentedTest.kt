package dev.xrayvpn.storage

import androidx.test.platform.app.InstrumentationRegistry
import dev.xrayvpn.profiles.GrpcSettings
import dev.xrayvpn.vpn.DnsQueryStrategy
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.XrayConnectionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrafficSettingsInstrumentedTest {
    @Test fun xrayControlsSurviveWriteAndRead() {
        val store = TrafficSettingsStore(InstrumentationRegistry.getInstrumentation().targetContext)
        val original = store.read()
        try {
            val value = original.copy(
                advanced = XrayAdvancedOptions(
                    XrayConnectionPolicy(8, 240, 3, 9, 64),
                    grpcOverride = true, grpc = GrpcSettings("demo", "front.example:443", true, 60, 15, true, 65_536, "Example"),
                    sniffHttp = false, sniffQuic = false,
                ),
                dns = original.dns.copy(queryStrategy = DnsQueryStrategy.Ipv4, serveStale = true, staleTtl = 60),
            )
            store.write(value)
            assertEquals(value, store.read())
        } finally {
            store.write(original)
        }
    }

    @Test fun experimentalFlagsSurviveWriteAndRead() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store = TrafficSettingsStore(context)
        val original = store.read()
        try {
            val value = TrafficSettings(
                core = original.core.copy(
                    warmTelegramOnConnect = true,
                    warmRefill = true,
                    warmMedia = true,
                    icmpUdp443 = true,
                    udpMux = true,
                    fastDialBudget = true,
                ),
            )
            store.write(value)
            val read = store.read().core
            assertTrue(read.warmTelegramOnConnect)
            assertTrue(read.warmRefill)
            assertTrue(read.warmMedia)
            assertTrue(read.icmpUdp443)
            assertTrue(read.udpMux)
            assertTrue(read.fastDialBudget)
        } finally {
            store.write(original)
        }
    }
}
