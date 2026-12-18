package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.ChimeraSettings
import dev.xrayvpn.profiles.SubscriptionNode
import dev.xrayvpn.profiles.SubscriptionPlan
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoProbeOriginTest {
    private val relay = VlessProfile(
        id = "relay", name = "Relay", host = "83.141.76.165", port = 8443,
        uuid = "11111111-1111-4111-8111-111111111111", security = "tls", serverName = "83.141.76.165",
        publicKey = "", shortId = "", fingerprint = "yandex", flow = "", alpn = listOf("h2"),
        transport = VlessTransport.CHIMERA,
        chimeraSettings = ChimeraSettings(host = "83.141.76.165", path = "/api/a2/stream/", bearerToken = "token"),
    )

    @Test
    fun derivesProbeOriginFromOuterChimeraEndpointForA1AndA2() {
        assertEquals("https://83.141.76.165", autoProbeOrigin(relay.copy(port = 443)).toString())
        val edge = VlessProfile(
            id = "edge", name = "Edge", host = "83.141.76.165", port = 9443,
            uuid = "22222222-2222-4222-8222-222222222222", security = "reality",
            serverName = "www.microsoft.com", publicKey = "key", shortId = "sid",
            fingerprint = "chrome", flow = "",
        )
        val plan = SubscriptionPlan(
            defaultTag = "edge",
            nodes = listOf(
                SubscriptionNode("edge", edge, dialerTag = "relay", fragment = null),
                SubscriptionNode("relay", relay, dialerTag = null, fragment = null),
            ),
            blockTags = emptyList(), routes = emptyList(),
        )
        val a2 = edge.withSubscriptionPlan("a2", plan)
        assertEquals("https://83.141.76.165:8443", autoProbeOrigin(a2).toString())
        assertNull(autoProbeOrigin(edge))
    }
}
