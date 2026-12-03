package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class VpnInterfaceOptionsTest {
    @Test fun defaultsMatchExistingTunnel() {
        val options = VpnInterfaceOptions()
        assertEquals(1400, options.mtu)
        assertEquals("10.111.0.2", options.address)
        assertEquals("1.1.1.1", options.dns)
        assertEquals(false, options.bypassLan)
    }

    @Test fun rejectsInvalidInterfaceAddressesAndMtu() {
        for (value in listOf("localhost", "10.0.0.0", "10.0.0.3", "169.254.0.2", "224.0.0.2")) {
            assertThrows(IllegalArgumentException::class.java) { VpnInterfaceOptions(address = value) }
        }
        assertThrows(IllegalArgumentException::class.java) { VpnInterfaceOptions(mtu = 1279) }
        assertThrows(IllegalArgumentException::class.java) { VpnInterfaceOptions(mtu = 9001) }
    }

    @Test fun bypassCannotExcludeConfiguredDns() {
        for (value in listOf("10.0.0.1", "172.16.0.1", "192.168.0.1", "010.0.0.1")) {
            assertThrows(IllegalArgumentException::class.java) { VpnInterfaceOptions(dns = value, bypassLan = true) }
        }
        VpnInterfaceOptions(dns = "192.168.0.1", bypassLan = false)
        VpnInterfaceOptions(dns = "9.9.9.9", bypassLan = true)
    }
}
