package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class CoreDnsOptionsTest {
    @Test fun defaultsPreserveExistingDns() {
        val options = CoreDnsOptions()
        assertFalse(options.enabled)
        assertEquals("1.1.1.1", options.upstream)
        assertEquals(53, options.port)
        assertEquals(DnsQueryStrategy.Ipv4, options.queryStrategy)
    }

    @Test fun acceptsOnlyCanonicalUsableIpv4Literals() {
        for (value in listOf(
            "", "localhost", "https://1.1.1.1/dns-query", "1.1.1.1:53", "::1", "1.1.1",
            "01.1.1.1", "1.1.1.256", "1.1.1.١", "1.1.1.1\n", "0.0.0.0", "127.0.0.1",
            "169.254.1.1", "224.0.0.1", "255.255.255.255",
        )) {
            assertThrows(value, IllegalArgumentException::class.java) { CoreDnsOptions(upstream = value) }
        }
        assertEquals("9.9.9.9", CoreDnsOptions(upstream = "9.9.9.9").upstream)
        assertEquals("192.168.1.53", CoreDnsOptions(upstream = "192.168.1.53").upstream)
    }

    @Test fun validatesUdpPort() {
        for (port in listOf(-1, 0, 65536)) {
            assertThrows(IllegalArgumentException::class.java) { CoreDnsOptions(port = port) }
        }
        assertEquals(1, CoreDnsOptions(port = 1).port)
        assertEquals(65535, CoreDnsOptions(port = 65535).port)
    }
}
