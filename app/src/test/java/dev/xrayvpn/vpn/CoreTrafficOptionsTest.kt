package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.ChimeraSettings
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings
import org.junit.Assert.assertThrows
import org.junit.Test

class CoreTrafficOptionsTest {
    private val defaults = CoreTrafficOptions()

    @Test
    fun allowsDocumentedMuxPoliciesAndAppRangeBounds() {
        defaults.validate()
        defaults.copy(muxTcp = -1, muxXudp = 1024, udp443 = "skip").validate()
        defaults.copy(muxTcp = 128, muxXudp = -1, udp443 = "allow").validate()
        defaults.copy(fragmentPackets = "1-32", fragmentLength = "1-4096", fragmentInterval = "0-100").validate()
        defaults.copy(tcpKeepAliveIdle = 32767, tcpKeepAliveInterval = 32767).validate()
        defaults.copy(tcpKeepAliveIdle = -1).validate()
    }

    @Test
    fun rejectsInvalidOrUnboundedValues() {
        for (options in listOf(
            defaults.copy(muxTcp = -2),
            defaults.copy(muxTcp = 129),
            defaults.copy(muxXudp = 1025),
            defaults.copy(udp443 = "direct"),
            defaults.copy(fragmentPackets = "0-3"),
            defaults.copy(fragmentPackets = "1-33"),
            defaults.copy(fragmentPackets = ""),
            defaults.copy(fragmentLength = "0"),
            defaults.copy(fragmentLength = "32-8"),
            defaults.copy(fragmentLength = "2147483648"),
            defaults.copy(fragmentInterval = "0-101"),
            defaults.copy(fragmentInterval = """0","other":"""),
            defaults.copy(tcpKeepAliveIdle = -1, tcpKeepAliveInterval = 30),
            defaults.copy(tcpKeepAliveIdle = 32768),
        )) {
            assertThrows(IllegalArgumentException::class.java) { options.validate() }
        }
    }

    @Test
    fun rejectsTcpOnlyOptionsForHttp3AndWriteRangeForVision() {
        val http3 = tcpProfile.copy(transport = VlessTransport.XHTTP, alpn = listOf("h3"))
        defaults.validateFor(http3)
        assertThrows(IllegalArgumentException::class.java) {
            defaults.copy(fragmentEnabled = true).validateFor(http3)
        }
        assertThrows(IllegalArgumentException::class.java) {
            defaults.copy(tcpKeepAliveIdle = 30).validateFor(http3)
        }
        defaults.copy(fragmentEnabled = true)
            .validateFor(http3.copy(alpn = listOf("h2", "h3")))
        val vision = tcpProfile.copy(flow = "xtls-rprx-vision")
        defaults.copy(fragmentEnabled = true).validateFor(vision)
        assertThrows(IllegalArgumentException::class.java) {
            defaults.copy(fragmentEnabled = true, fragmentPackets = "1-3").validateFor(vision)
        }
    }

    @Test
    fun legacyRelayTokenDrivesStrictProfileValidation() {
        val relay = tcpProfile.copy(
            transport = VlessTransport.XHTTP,
            alpn = listOf("h2"),
            xhttpSettings = XhttpSettings(relayBearerToken = "token"),
        )
        defaults.validateFor(relay)
        defaults.validateFor(relay.copy(xhttpMode = "chimera-16kb"))
        defaults.validateFor(tcpProfile)
        assertThrows(IllegalArgumentException::class.java) { defaults.validateFor(relay.copy(alpn = listOf("h3"))) }
        assertThrows(IllegalArgumentException::class.java) { defaults.validateFor(relay.copy(xhttpMode = "packet-up")) }
        assertThrows(IllegalArgumentException::class.java) {
            defaults.validateFor(relay.copy(xhttpSettings = XhttpSettings(mode = "chimera-16kb")))
        }
    }

    @Test
    fun standaloneChimeraProfileIsServerDrivenAndRejectsIncompatibleSettings() {
        val chimera = tcpProfile.copy(
            transport = VlessTransport.CHIMERA,
            alpn = listOf("h2"),
            chimeraSettings = ChimeraSettings(path = "/api/stream/", bearerToken = "token"),
        )
        defaults.validateFor(chimera)
        assertThrows(IllegalArgumentException::class.java) { defaults.validateFor(chimera.copy(alpn = listOf("h3"))) }
        assertThrows(IllegalArgumentException::class.java) { defaults.validateFor(chimera.copy(alpn = listOf("http/1.1"))) }
        assertThrows(IllegalArgumentException::class.java) { defaults.validateFor(chimera.copy(flow = "xtls-rprx-vision")) }
        assertThrows(IllegalArgumentException::class.java) { defaults.validateFor(chimera.copy(security = "reality")) }
    }

    private val tcpProfile = VlessProfile(
        id = "id", name = "name", host = "example.com", port = 443,
        uuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", security = "tls", serverName = "example.com",
        publicKey = "", shortId = "", fingerprint = "", flow = "",
    )
}
