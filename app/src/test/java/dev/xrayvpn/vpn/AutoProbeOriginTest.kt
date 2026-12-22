package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.ChimeraSettings
import dev.xrayvpn.profiles.Route12Settings
import dev.xrayvpn.profiles.SubscriptionNode
import dev.xrayvpn.profiles.SubscriptionPlan
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoProbeOriginTest {
    private val relay = VlessProfile(
        id = "relay", name = "Relay", host = "192.0.2.10", port = 8443,
        uuid = "11111111-1111-4111-8111-111111111111", security = "tls", serverName = "192.0.2.10",
        publicKey = "", shortId = "", fingerprint = "yandex", flow = "", alpn = listOf("h2"),
        transport = VlessTransport.CHIMERA,
        chimeraSettings = ChimeraSettings(host = "192.0.2.10", path = "/api/a2/stream/", bearerToken = "token"),
    )

    private val edge = VlessProfile(
        id = "edge", name = "Edge", host = "192.0.2.11", port = 9443,
        uuid = "22222222-2222-4222-8222-222222222222", security = "reality",
        serverName = "edge.example", publicKey = "key", shortId = "sid",
        fingerprint = "chrome", flow = "",
    )

    private fun a2(outer: VlessProfile): VlessProfile {
        val plan = SubscriptionPlan(
            defaultTag = "edge",
            nodes = listOf(
                SubscriptionNode("edge", edge, dialerTag = "relay", fragment = null),
                SubscriptionNode("relay", outer, dialerTag = null, fragment = null),
            ),
            blockTags = emptyList(), routes = emptyList(),
        )
        return edge.withSubscriptionPlan("a2", plan)
    }

    @Test
    fun derivesProbeOriginFromOuterChimeraEndpointForA1AndA2() {
        val a1 = requireNotNull(autoProbeTarget(relay.copy(port = 443)))
        assertEquals("https://192.0.2.10", a1.origin.toString())
        assertEquals("/api/a2/stream/probe/204", a1.healthPath)
        assertEquals("/api/a2/stream/probe/64k", a1.payloadPath)
        assertEquals("token", a1.authorization)
        val target = requireNotNull(autoProbeTarget(a2(relay)))
        assertEquals("https://192.0.2.10:8443", target.origin.toString())
        assertEquals("/api/a2/stream/probe/204", target.healthPath)
        assertEquals("/api/a2/stream/probe/64k", target.payloadPath)
        assertEquals("token", target.authorization)
        assertNull(autoProbeTarget(edge))
    }

    @Test
    fun route12NeverBuildsAnAuthenticatedProbeForTheGuestBranch() {
        val routed = relay.copy(
            serverName = "relay.example",
            chimeraSettings = requireNotNull(relay.chimeraSettings).copy(
                host = "relay.example",
                route12 = Route12Settings(sni = "relay.example", key = "ab".repeat(32)),
            ),
        )
        assertNull(autoProbeTarget(routed))
        assertNull(autoProbeTarget(a2(routed)))
    }
}
