package dev.xrayvpn.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChimeraModeTest {
    private val relay = VlessProfile(
        id = "relay-profile", name = "Relay", host = "relay.example", port = 8443,
        uuid = "11111111-1111-4111-8111-111111111111", security = "tls", serverName = "relay.example",
        publicKey = "", shortId = "", fingerprint = "yandex", flow = "", alpn = listOf("h2"),
        transport = VlessTransport.CHIMERA,
        chimeraSettings = ChimeraSettings(host = "relay.example", path = "/api/a2/stream/", bearerToken = "token"),
    )
    private val reality = VlessProfile(
        id = "reality-profile", name = "Edge REALITY", host = "edge.example", port = 9443,
        uuid = "22222222-2222-4222-8222-222222222222", security = "reality", serverName = "www.microsoft.com",
        publicKey = "public-key", shortId = "0123456789abcdef", fingerprint = "chrome", flow = "",
    )
    private val reality2 = reality.copy(id = "reality-profile-2", name = "Edge REALITY 2", host = "edge2.example")

    private fun importedA2(outer: VlessProfile = relay): VlessProfile {
        val edge = SubscriptionNode("edge", reality, dialerTag = "relay", fragment = null)
        val hop = SubscriptionNode("relay", outer, dialerTag = null, fragment = null)
        val plan = SubscriptionPlan(
            defaultTag = "edge", nodes = listOf(edge, hop), blockTags = emptyList(), routes = emptyList(),
            domainStrategy = RoutingDomainStrategy.IpIfNonMatch,
        )
        return reality.copy(name = "A2 plan", sourceFormat = VlessSourceFormat.XRAY_JSON)
            .withSubscriptionPlan("a2-profile", plan)
    }

    @Test
    fun labelsStandaloneRelayAsA1AndChainedPlanAsA2() {
        assertEquals(ChimeraMode.A1, relay.chimeraMode)
        assertEquals("Chimera A1", relay.chimeraMode?.displayName)
        val a2 = importedA2()
        assertEquals(ChimeraMode.A2, a2.chimeraMode)
        assertEquals("Chimera A2", a2.chimeraMode?.displayName)
        assertNull(reality.chimeraMode)
    }

    @Test
    fun onlyTheOuterChimeraTransportSelectsBreakerForA1AndA2() {
        val xhttp = relay.copy(
            transport = VlessTransport.XHTTP, chimeraSettings = null,
            xhttpSettings = XhttpSettings(mode = "stream-one"),
        )
        assertNull(xhttp.chimeraMode)
        assertNull(importedA2(xhttp).chimeraMode)
        assertFalse(xhttp.chimeraBreakerConfigured)
        assertFalse(relay.chimeraBreakerConfigured)
        val breaker = relay.copy(chimeraSettings = relay.chimeraSettings?.copy(mode = "chimera-16kb"))
        assertTrue(breaker.chimeraBreakerConfigured)
        assertTrue(importedA2(breaker).chimeraBreakerConfigured)
    }

    @Test
    fun selectingExistingRealityTurnsA1IntoA2Chain() {
        val chained = relay.withA2Reality(reality)
        assertNotNull(chained)
        val chainedProfile = chained!!
        assertEquals(relay.id, chainedProfile.id)
        assertEquals(relay.name, chainedProfile.name)
        assertEquals(ChimeraMode.A2, chainedProfile.chimeraMode)
        val plan = requireNotNull(chainedProfile.subscriptionPlan)
        assertEquals("a2-edge", plan.defaultTag)
        assertEquals(2, plan.nodes.size)
        val edge = plan.nodes.first { it.tag == plan.defaultTag }
        assertEquals(reality.id, edge.profile.id)
        assertEquals("a2-relay", edge.dialerTag)
        assertNull(edge.profile.subscriptionPlan)
        val hop = plan.nodes.first { it.tag == edge.dialerTag }
        assertEquals(VlessTransport.CHIMERA, hop.profile.transport)
        assertEquals("token", hop.profile.chimeraSettings?.bearerToken)
        assertNull(hop.dialerTag)
        assertFalse(chainedProfile.canShareLink)
    }

    @Test
    fun selectingRealityReplacesEdgeOfExistingA2PlanAndKeepsMetadata() {
        val original = importedA2()
        val replaced = original.withA2Reality(reality2)
        assertNotNull(replaced)
        val replacedProfile = replaced!!
        assertEquals(original.id, replacedProfile.id)
        val plan = requireNotNull(replacedProfile.subscriptionPlan)
        assertEquals(RoutingDomainStrategy.IpIfNonMatch, plan.domainStrategy)
        val edge = plan.nodes.first { it.tag == plan.defaultTag }
        assertEquals(reality2.id, edge.profile.id)
        assertEquals("relay", edge.dialerTag)
        assertEquals(relay.id, plan.entryProfile().id)
        assertEquals(ChimeraMode.A2, replacedProfile.chimeraMode)
    }

    @Test
    fun acceptsOnlyStandaloneRealityWithoutVisionAsA2Candidate() {
        assertTrue(reality.isA2RealityCandidate)
        assertFalse(reality.copy(flow = "xtls-rprx-vision").isA2RealityCandidate)
        assertFalse(reality.copy(security = "tls").isA2RealityCandidate)
        assertFalse(relay.isA2RealityCandidate)
        assertFalse(importedA2().isA2RealityCandidate)
        assertNull(relay.withA2Reality(relay))
        assertNull(relay.withA2Reality(reality.copy(flow = "xtls-rprx-vision")))
        assertNull(reality.withA2Reality(reality2))
    }
}
