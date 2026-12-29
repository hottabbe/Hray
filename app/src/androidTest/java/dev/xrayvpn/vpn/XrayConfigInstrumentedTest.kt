package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.ChimeraSettings
import dev.xrayvpn.profiles.ChimeraTrafficProfile
import dev.xrayvpn.profiles.Route12Settings
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.GrpcSettings
import dev.xrayvpn.profiles.MkcpSettings
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.withA2Reality
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayConfigInstrumentedTest {
    @Test
    fun chimeraRelayConstrainsOnlyTheOuterHopAndPreservesTheConfiguredPath() {
        val body = """
            {"outbounds":[
              {"tag":"edge","protocol":"vless",
               "settings":{"address":"edge.example","port":443,
                 "id":"00000000-0000-4000-8000-000000000001","encryption":"none","flow":"xtls-rprx-vision"},
               "streamSettings":{"security":"reality","sockopt":{"dialerProxy":"relay"},
                 "realitySettings":{"serverName":"cover.example","fingerprint":"chrome",
                    "publicKey":"AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","shortId":"0123456789abcdef"}}},
              {"tag":"relay","protocol":"vless",
               "settings":{"address":"relay.example","port":443,
                 "id":"00000000-0000-4000-8000-000000000002","encryption":"none"},
               "streamSettings":{"network":"chimera","security":"tls",
                 "chimeraSettings":{"host":"relay.example","path":"/api/stream/?site=1","mode":"stream-one",
                    "token":"test-credential"},
                 "tlsSettings":{"serverName":"relay.example","alpn":["h2"]}}}
            ]}
        """.trimIndent()
        val profile = SubscriptionParser.parse(body).single()
        val outbounds = JSONObject(XrayConfig.create(profile)).getJSONArray("outbounds")
        val edge = outbounds.getJSONObject(0).getJSONObject("streamSettings")
        val relay = outbounds.getJSONObject(1)
        val relayStream = relay.getJSONObject("streamSettings")
        assertEquals(relay.getString("tag"), edge.getJSONObject("sockopt").getString("dialerProxy"))
        assertEquals("reality", edge.getString("security"))
        assertFalse(edge.has("tlsSettings"))
        val tls = relayStream.getJSONObject("tlsSettings")
        assertEquals("1.2", tls.getString("minVersion"))
        assertEquals("1.2", tls.getString("maxVersion"))
        assertEquals("yandex", tls.getString("fingerprint"))
        assertEquals("[\"h2\"]", tls.getJSONArray("alpn").toString())
        assertEquals(8_000, relayStream.getJSONObject("sockopt").getInt("tcpUserTimeout"))
        assertFalse(edge.getJSONObject("sockopt").has("tcpUserTimeout"))
        assertFalse(relayStream.has("xhttpSettings"))
        val rich = relayStream.getJSONObject("chimeraSettings")
        assertEquals("stream-one", rich.getString("mode"))
        assertEquals("test-credential", rich.getString("token"))
        assertFalse(rich.has("trafficProfile"))

        val withoutVision = SubscriptionParser.parse(
            body.replace(""","flow":"xtls-rprx-vision"""", ""),
        ).single()
        val noVisionOutbounds = JSONObject(XrayConfig.create(
            withoutVision,
            CoreTrafficOptions(tcpUserTimeoutMs = 12_000),
        )).getJSONArray("outbounds")
        val noVisionEdge = noVisionOutbounds.getJSONObject(0)
        val noVisionUser = noVisionEdge.getJSONObject("settings")
        assertEquals("", noVisionUser.optString("flow"))
        assertEquals(edge.toString(), noVisionEdge.getJSONObject("streamSettings").toString())
        assertEquals(12_000, noVisionOutbounds.getJSONObject(1).getJSONObject("streamSettings")
            .getJSONObject("sockopt").getInt("tcpUserTimeout"))
        val breakerOutbounds = JSONObject(XrayConfig.create(
            withoutVision,
            chimeraAutoBreaker = true,
        )).getJSONArray("outbounds")
        assertEquals(edge.toString(), breakerOutbounds.getJSONObject(0).getJSONObject("streamSettings").toString())
        val breakerRelay = breakerOutbounds.getJSONObject(1).getJSONObject("streamSettings").getJSONObject("chimeraSettings")
        assertEquals("/api/stream/?site=1", breakerRelay.getString("path"))
        assertEquals("chimera-16kb", breakerRelay.getString("mode"))
        val running = CoreConfig(
            XrayConfig.create(withoutVision, chimeraAutoBreaker = true,
                advanced = XrayAdvancedOptions(chimeraTrafficProfile = ChimeraTrafficProfile.MAX_FEED)),
            AutoChimeraBreaker(withoutVision.id, autoProbeTarget(withoutVision), enabled = true),
        )
        val disabled = requireNotNull(running.withAutoChimeraBreaker(false))
        val disabledOutbounds = JSONObject(disabled.json).getJSONArray("outbounds")
        val disabledRelay = disabledOutbounds.getJSONObject(1).getJSONObject("streamSettings")
            .getJSONObject("chimeraSettings")
        assertEquals(edge.toString(), disabledOutbounds.getJSONObject(0).getJSONObject("streamSettings").toString())
        assertEquals("stream-one", disabledRelay.getString("mode"))
        assertEquals("max-feed", disabledRelay.getString("trafficProfile"))
        assertEquals("/api/stream/?site=1", disabledRelay.getString("path"))
        assertFalse(requireNotNull(disabled.breaker).enabled)
        val plan = requireNotNull(profile.subscriptionPlan)
        val invalidPlan = plan.copy(nodes = plan.nodes.map { node ->
            if (node.tag == "relay") node.copy(profile = node.profile.copy(security = "none")) else node
        })
        assertThrows(ChimeraProfileIncompatible::class.java) {
            XrayConfig.create(profile.withSubscriptionPlan(profile.id, invalidPlan))
        }
    }

    @Test
    fun tls13RouteDoesNotInheritBrowserAlpnOrFingerprint() {
        val endpoint = profile.copy(
            transport = VlessTransport.CHIMERA, serverName = "relay.example", fingerprint = "", alpn = emptyList(),
            chimeraSettings = ChimeraSettings(
                host = "relay.example", bearerToken = "test-only", allowTls13 = true,
                route12 = Route12Settings(sni = "relay.example", key = "11".repeat(32), direct = "tls13-full"),
                trafficProfile = ChimeraTrafficProfile.MAX_CHAT,
            ),
        )
        fun stream(preset: ChimeraTrafficProfile?) = JSONObject(XrayConfig.create(
            endpoint, advanced = XrayAdvancedOptions(tlsFingerprint = "chrome", chimeraTrafficProfile = preset),
        )).proxy().getJSONObject("streamSettings")
        val tls = stream(null).getJSONObject("tlsSettings")
        assertEquals("1.3", tls.getString("minVersion"))
        assertEquals("1.3", tls.getString("maxVersion"))
        assertFalse(tls.getBoolean("enableSessionResumption"))
        assertFalse(tls.has("alpn") || tls.has("fingerprint"))
        assertEquals("max-chat", stream(null).getJSONObject("chimeraSettings").getString("trafficProfile"))
        val standard = stream(ChimeraTrafficProfile.STANDARD).getJSONObject("chimeraSettings")
        assertFalse(standard.has("trafficProfile"))
        assertEquals("tls13-full", standard.getJSONObject("route12").getString("direct"))
    }

    @Test
    fun ordinaryXhttpIgnoresChimeraAutoBreakerEvenWithYandexAndH2() {
        val endpoint = profile.copy(
            transport = VlessTransport.XHTTP, fingerprint = "yandex", alpn = listOf("h2"),
            transportPath = "/api/stream/?site=1", xhttpSettings = XhttpSettings(mode = "stream-one"),
        )
        val stream = JSONObject(XrayConfig.create(endpoint, chimeraAutoBreaker = true)).proxy()
            .getJSONObject("streamSettings")
        val tls = stream.getJSONObject("tlsSettings")
        assertFalse(stream.optJSONObject("sockopt")?.has("dialerProxy") == true)
        assertEquals("xhttp", stream.getString("network"))
        assertFalse(stream.has("chimeraSettings"))
        assertFalse(tls.has("minVersion"))
        assertFalse(tls.has("maxVersion"))
        assertFalse(stream.optJSONObject("sockopt")?.has("tcpUserTimeout") == true)
        val settings = stream.getJSONObject("xhttpSettings")
        assertFalse(settings.has("xmux"))
        assertFalse(settings.has("headers"))
        assertEquals("stream-one", settings.getString("mode"))
        assertEquals(endpoint.transportPath, settings.getString("path"))
    }

    @Test
    fun standaloneChimeraTransportBuildsProfileDrivenTlsAndBreakerConfig() {
        val endpoint = profile.copy(
            transport = VlessTransport.CHIMERA,
            alpn = listOf("h2"),
            transportHost = "relay.example",
            transportPath = "/api/stream/",
            chimeraSettings = ChimeraSettings(
                host = "relay.example", path = "/api/stream/", bearerToken = "test-credential",
            ),
        )
        val proxy = JSONObject(XrayConfig.create(endpoint)).proxy()
        val stream = proxy.getJSONObject("streamSettings")
        val tls = stream.getJSONObject("tlsSettings")
        assertEquals("chimera", stream.getString("network"))
        assertEquals("tls", stream.getString("security"))
        assertEquals("yandex", tls.getString("fingerprint"))
        assertEquals("1.2", tls.getString("minVersion"))
        assertEquals("1.2", tls.getString("maxVersion"))
        assertEquals("h2", tls.getJSONArray("alpn").getString(0))
        assertEquals(8_000, stream.getJSONObject("sockopt").getInt("tcpUserTimeout"))
        val chimera = stream.getJSONObject("chimeraSettings")
        assertEquals("relay.example", chimera.getString("host"))
        assertEquals("/api/stream/", chimera.getString("path"))
        assertEquals("test-credential", chimera.getString("token"))
        assertFalse(chimera.has("tcpNotSentLowat"))
        assertFalse(chimera.has("reuseTimeoutMs"))
        assertFalse(chimera.has("openTimeoutMs"))
        assertFalse(chimera.has("breakerPipeline"))
        assertFalse(stream.has("xhttpSettings"))
        val breakerEndpoint = endpoint.copy(
            chimeraSettings = endpoint.chimeraSettings?.copy(mode = "chimera-16kb", breakerPipeline = true),
        )
        val breaker = JSONObject(XrayConfig.create(breakerEndpoint)).proxy()
            .getJSONObject("streamSettings").getJSONObject("chimeraSettings")
        assertEquals("chimera-16kb", breaker.getString("mode"))
        assertEquals("test-credential", breaker.getString("token"))
        assertTrue(breaker.getBoolean("breakerPipeline"))
        val autoBreaker = JSONObject(XrayConfig.create(
            endpoint,
            chimeraAutoBreaker = true,
        )).proxy().getJSONObject("streamSettings").getJSONObject("chimeraSettings")
        assertEquals("chimera-16kb", autoBreaker.getString("mode"))
        val profileTls13 = endpoint.copy(
            chimeraSettings = endpoint.chimeraSettings?.copy(allowTls13 = true),
        )
        val tls13FromProfile = JSONObject(XrayConfig.create(profileTls13)).proxy()
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertEquals("1.2", tls13FromProfile.getString("minVersion"))
        assertEquals("1.3", tls13FromProfile.getString("maxVersion"))
        assertEquals("yandex", tls13FromProfile.getString("fingerprint"))
        assertEquals("h2", tls13FromProfile.getJSONArray("alpn").getString(0))
        assertTrue(tls13FromProfile.getBoolean("enableSessionResumption"))
        val noTickets = endpoint.copy(
            chimeraSettings = endpoint.chimeraSettings?.copy(enableSessionResumption = false),
        )
        val noTicketsTls = JSONObject(XrayConfig.create(noTickets)).proxy()
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertFalse(noTicketsTls.getBoolean("enableSessionResumption"))
        assertEquals("1.2", noTicketsTls.getString("maxVersion"))
        val route = dev.xrayvpn.profiles.Route12Settings(
            sni = "relay.example", key = "11".repeat(32), spkiSha256 = listOf("22".repeat(32)),
            direct = "resume-only", bootstrapPort = 8443, ticketMaxUses = 2,
            ticketMaxAgeSeconds = 120, requireSameName = true,
        )
        val resumed = endpoint.copy(
            serverName = route.sni, chimeraSettings = requireNotNull(endpoint.chimeraSettings).copy(route12 = route),
        )
        val resumedStream = JSONObject(XrayConfig.create(resumed)).proxy().getJSONObject("streamSettings")
        val policy = resumedStream.getJSONObject("chimeraSettings").getJSONObject("route12")
        assertEquals(8443, policy.getInt("bootstrapPort"))
        assertEquals(2, policy.getInt("ticketMaxUses"))
        assertEquals(120, policy.getInt("ticketMaxAgeSeconds"))
        assertTrue(policy.getBoolean("requireSameName"))
        assertEquals(route.spkiSha256.single(), policy.getJSONArray("spkiSha256").getString(0))
        assertEquals("1.2", resumedStream.getJSONObject("tlsSettings").getString("maxVersion"))
        assertThrows(IllegalArgumentException::class.java) {
            XrayConfig.create(resumed.copy(port = route.bootstrapPort))
        }
        assertFalse(stream.getJSONObject("sockopt").has("dialerProxy"))
        assertThrows(IllegalArgumentException::class.java) {
            XrayConfig.create(endpoint.copy(alpn = listOf("h3")))
        }
    }

    @Test
    fun standaloneChimeraCascadeKeepsEdgeReality13AndProxiesThroughChimeraRelay() {
        val body = """
            {"outbounds":[
              {"tag":"edge","protocol":"vless",
               "settings":{"address":"edge.example","port":443,
                 "id":"00000000-0000-4000-8000-000000000001","encryption":"none"},
               "streamSettings":{"network":"tcp","security":"reality","sockopt":{"dialerProxy":"relay"},
                 "realitySettings":{"serverName":"cover.example","fingerprint":"chrome",
                    "publicKey":"AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","shortId":"0123456789abcdef"}}},
              {"tag":"relay","protocol":"vless",
               "settings":{"address":"relay.example","port":443,
                 "id":"00000000-0000-4000-8000-000000000002","encryption":"none"},
               "streamSettings":{"network":"chimera","security":"tls",
                  "tlsSettings":{"serverName":"relay.example","fingerprint":"yandex","alpn":["h2"],
                    "enableSessionResumption":false},
                   "chimeraSettings":{"path":"/api/stream/","token":"relay-token",
                     "openTimeoutMs":15000,"reuseTimeoutMs":3000,"tcpNotSentLowat":16384}}}
            ]}
        """.trimIndent()
        val profile = SubscriptionParser.parse(body).single()
        val outbounds = JSONObject(XrayConfig.create(profile)).getJSONArray("outbounds")
        val edge = outbounds.getJSONObject(0).getJSONObject("streamSettings")
        val hop = outbounds.getJSONObject(1)
        val relay = hop.getJSONObject("streamSettings")
        assertEquals("reality", edge.getString("security"))
        assertFalse(edge.has("tlsSettings"))
        assertEquals(hop.getString("tag"), edge.getJSONObject("sockopt").getString("dialerProxy"))
        assertEquals("chimera", relay.getString("network"))
        assertEquals("yandex", relay.getJSONObject("tlsSettings").getString("fingerprint"))
        assertEquals("1.2", relay.getJSONObject("tlsSettings").getString("maxVersion"))
        assertFalse(relay.getJSONObject("tlsSettings").getBoolean("enableSessionResumption"))
        assertEquals(8_000, relay.getJSONObject("sockopt").getInt("tcpUserTimeout"))
        assertEquals("relay-token", relay.getJSONObject("chimeraSettings").getString("token"))
        assertEquals(15000, relay.getJSONObject("chimeraSettings").getInt("openTimeoutMs"))
        assertEquals(3000, relay.getJSONObject("chimeraSettings").getInt("reuseTimeoutMs"))
        assertEquals(16384, relay.getJSONObject("chimeraSettings").getInt("tcpNotSentLowat"))
        assertFalse(edge.has("chimeraSettings"))
    }

    @Test
    fun a1ChimeraWithSelectedExistingRealityBuildsA2Cascade() {
        val relay = VlessProfile(
            id = "a1-relay", name = "A1 Relay", host = "relay.example", port = 8443,
            uuid = "00000000-0000-4000-8000-000000000002", security = "tls", serverName = "relay.example",
            publicKey = "", shortId = "", fingerprint = "yandex", flow = "", alpn = listOf("h2"),
            transport = VlessTransport.CHIMERA,
            chimeraSettings = ChimeraSettings(host = "relay.example", path = "/api/a2/stream/", bearerToken = "token"),
        )
        val reality = profile.copy(
            id = "existing-reality", name = "Existing REALITY", host = "edge.example", port = 9443,
            uuid = "00000000-0000-4000-8000-000000000003", security = "reality", serverName = "www.microsoft.com",
            publicKey = "AQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", shortId = "0123456789abcdef",
            flow = "",
        )
        val chained = requireNotNull(relay.withA2Reality(reality))
        val outbounds = JSONObject(XrayConfig.create(chained)).getJSONArray("outbounds")
        val edge = outbounds.getJSONObject(0)
        val hop = outbounds.getJSONObject(1)
        val edgeStream = edge.getJSONObject("streamSettings")
        val hopStream = hop.getJSONObject("streamSettings")
        assertEquals("proxy", edge.getString("tag"))
        assertEquals("reality", edgeStream.getString("security"))
        assertEquals("subscription-node-1", edgeStream.getJSONObject("sockopt").getString("dialerProxy"))
        assertEquals("chimera", hopStream.getString("network"))
        assertEquals("yandex", hopStream.getJSONObject("tlsSettings").getString("fingerprint"))
        assertEquals("1.2", hopStream.getJSONObject("tlsSettings").getString("maxVersion"))
        assertEquals("token", hopStream.getJSONObject("chimeraSettings").getString("token"))
        assertEquals(8_000, hopStream.getJSONObject("sockopt").getInt("tcpUserTimeout"))
        assertEquals("a2-relay", chained.subscriptionPlan?.nodes?.first { it.tag == "a2-edge" }?.dialerTag)
    }

    @Test
    fun importedDirectRoutesAndScopedBootstrapKeepProviderRoutingSeparate() {
        val node = """{"address":"edge.example","port":443,
                 "id":"00000000-0000-4000-8000-000000000001","encryption":"none"}"""
        val body = """
            {"dns":{"servers":["192.0.2.2"]},
             "routing":{"rules":[{"outboundTag":"direct","domain":["geosite:category-ru"]},
               {"balancerTag":"choice","network":"tcp,udp"}],
               "balancers":[{"tag":"choice","selector":["edge"],"fallbackTag":"edge1",
               "strategy":{"type":"leastLoad","settings":{"expected":2}}}]},
             "burstObservatory":{"subjectSelector":["edge"],
               "pingConfig":{"destination":"https://example.org/check","timeout":"5s","interval":"1m","sampling":3}},
             "outbounds":[
               {"tag":"edge1","protocol":"vless","settings":$node,
                "streamSettings":{"security":"tls","sockopt":{"domainStrategy":"UseIP"}}},
               {"tag":"edge10","protocol":"vless","settings":${node.replace("edge.example", "other.example")},
                "streamSettings":{"security":"tls"}},
               {"tag":"direct","protocol":"freedom"}]}
        """.trimIndent()
        val parsed = SubscriptionParser.parse(body).single()
        val native = JSONObject(XrayConfig.create(parsed))
        assertEquals("UseIP", native.proxy().getJSONObject("streamSettings").getJSONObject("sockopt").getString("domainStrategy"))
        val bootstrap = native.getJSONObject("dns").getJSONArray("servers").getJSONObject(0)
        assertEquals(CORE_DNS_BOOTSTRAP_TAG, bootstrap.getString("tag"))
        assertEquals("[\"full:edge.example\"]", bootstrap.getJSONArray("domains").toString())
        assertTrue(bootstrap.getBoolean("finalQuery"))
        val routing = native.getJSONObject("routing")
        val rules = routing.getJSONArray("rules")
        assertEquals(CORE_DNS_BOOTSTRAP_TAG, rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("subscription-direct-0", rules.getJSONObject(3).getString("outboundTag"))
        val choice = routing.getJSONArray("balancers").getJSONObject(0)
        assertEquals(choice.getString("tag"), rules.getJSONObject(4).getString("balancerTag"))
        assertEquals("proxy", choice.getString("fallbackTag"))
        assertEquals("[\"proxy\",\"subscription-node-1-end\"]", choice.getJSONArray("selector").toString())
        assertEquals(3, native.getJSONObject("burstObservatory").getJSONObject("pingConfig").getInt("sampling"))
        val outbounds = native.getJSONArray("outbounds")
        for (index in 0..1) {
            val tls = outbounds.getJSONObject(index).getJSONObject("streamSettings").getJSONObject("tlsSettings")
            assertFalse(tls.has("minVersion"))
            assertFalse(tls.has("maxVersion"))
        }
    }

    @Test
    fun preservesSubscriptionRoutingStrategyAndProtocolRulesAfterAppDnsRules() {
        val parsed = SubscriptionParser.parse("""
            {"dns":{"servers":["192.0.2.2"]},
             "routing":{"domainStrategy":"IPIfNonMatch","domainMatcher":"hybrid","rules":[
                 {"type":"field","outboundTag":"block","protocol":["bittorrent"]},
                 {"outboundTag":"proxy","domain":["regexp:\\.test${'$'}"]}]},
             "outbounds":[{"tag":"proxy","protocol":"vless",
               "settings":{"address":"example.org","port":443,
                 "id":"00000000-0000-4000-8000-000000000001","encryption":"none"},
               "streamSettings":{"security":"tls"}},
               {"tag":"block","protocol":"blackhole"}]}
        """.trimIndent()).single()
        val native = JSONObject(XrayConfig.create(parsed))
        val routing = native.getJSONObject("routing")
        assertEquals("IPIfNonMatch", routing.getString("domainStrategy"))
        assertFalse(routing.has("domainMatcher"))
        val rules = routing.getJSONArray("rules")
        assertEquals(4, rules.length())
        assertEquals("bittorrent", rules.getJSONObject(2).getJSONArray("protocol").getString(0))
        assertEquals("subscription-block-0", rules.getJSONObject(2).getString("outboundTag"))
        assertEquals("regexp:\\.test$", rules.getJSONObject(3).getJSONArray("domain").getString(0))
        assertTrue(native.getJSONArray("inbounds").getJSONObject(0).getJSONObject("sniffing").getBoolean("routeOnly"))
    }

    @Test
    fun importedRouteOnlySniffingUsesTheExistingAndroidTun() {
        val parsed = SubscriptionParser.parse("""
            {"inbounds":[{"protocol":"http","listen":"127.0.0.1","port":1081,
               "settings":{"allowTransparent":false},
               "sniffing":{"enabled":true,"routeOnly":true,"destOverride":["tls"]}}],
             "outbounds":[{"protocol":"vless",
               "settings":{"address":"example.org","port":443,
                 "id":"00000000-0000-4000-8000-000000000001","encryption":"none"},
               "streamSettings":{"security":"tls"}}]}
        """.trimIndent()).single()
        val inbounds = JSONObject(XrayConfig.create(parsed, CoreTrafficOptions(sniffing = false)))
            .getJSONArray("inbounds")
        assertEquals(1, inbounds.length())
        val tun = inbounds.getJSONObject(0)
        assertEquals("tun", tun.getString("protocol"))
        val sniffing = tun.getJSONObject("sniffing")
        assertTrue(sniffing.getBoolean("routeOnly"))
        assertEquals("[\"tls\"]", sniffing.getJSONArray("destOverride").toString())
    }

    @Test
    fun importedDnsUsesTheAppOwnedDnsOutboundAndRoutesResolversThroughProxy() {
        val parsed = SubscriptionParser.parse("""
            {"dns":{"servers":["192.0.2.2"],"disableFallbackIfMatch":true},
             "outbounds":[{"protocol":"vless",
               "settings":{"vnext":[{"address":"example.org","port":443,
                 "users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]},
               "streamSettings":{"security":"tls"}}]}
        """.trimIndent()).single()
        val native = JSONObject(XrayConfig.create(parsed))
        val dns = native.getJSONObject("dns")
        assertEquals("192.0.2.2", dns.getJSONArray("servers").getJSONObject(0).getString("address"))
        assertTrue(dns.getBoolean("disableFallbackIfMatch"))
        val routes = native.getJSONObject("routing").getJSONArray("rules")
        assertEquals(dns.getString("tag"), routes.getJSONObject(0).getJSONArray("inboundTag").getString(0))
        assertEquals("proxy", routes.getJSONObject(0).getString("outboundTag"))
        assertEquals(native.getJSONArray("outbounds").getJSONObject(1).getString("tag"),
            routes.getJSONObject(1).getString("outboundTag"))
    }

    @Test
    fun mkcpMergesOverridesAndOmitsTcpOnlyOptions() {
        val node = profile.copy(transport = VlessTransport.MKCP, flow = "", security = "none",
            mkcp = MkcpSettings(mtu = 1200, tti = 30))
        val config = JSONObject(XrayConfig.create(node, CoreTrafficOptions(tcpKeepAliveIdle = 30),
            advanced = XrayAdvancedOptions(mkcp = MkcpSettings(tti = 20, uplinkCapacity = 0))))
        val stream = config.proxy().getJSONObject("streamSettings")
        val kcp = stream.getJSONObject("kcpSettings")
        assertEquals("mkcp", stream.getString("network"))
        assertEquals(1200, kcp.getInt("mtu"))
        assertEquals(20, kcp.getInt("tti"))
        assertEquals(0, kcp.getInt("uplinkCapacity"))
        assertFalse(stream.has("sockopt"))
        assertFalse(stream.has("tlsSettings"))
    }

    @Test
    fun xhttpSettingsCarryImportedAndOverrideValuesOnlyOnThePrimaryHop() {
        val node = profile.copy(transport = VlessTransport.XHTTP, xhttpMode = "packet-up",
            xhttpSettings = XhttpSettings(xPaddingBytes = "100-200", noSseHeader = true))
        val config = JSONObject(XrayConfig.create(node, advanced = XrayAdvancedOptions(
            xhttp = XhttpSettings(scMaxEachPostBytes = "5000"),
        )))
        val settings = config.proxy().getJSONObject("streamSettings").getJSONObject("xhttpSettings")
        assertEquals("packet-up", settings.getString("mode"))
        assertEquals("100-200", settings.getString("xPaddingBytes"))
        assertEquals("5000", settings.getString("scMaxEachPostBytes"))
        assertTrue(settings.getBoolean("noSSEHeader"))
    }

    @Test
    fun webSocketEarlyDataIsAppliedWithoutChangingTheStoredPath() {
        val ws = profile.copy(transport = VlessTransport.WEBSOCKET, transportPath = "/socket")
        val config = JSONObject(XrayConfig.create(ws, advanced = XrayAdvancedOptions(httpUpgradeEarlyData = 1024)))
        assertEquals("/socket?ed=1024",
            config.proxy().getJSONObject("streamSettings").getJSONObject("wsSettings").getString("path"))
        assertEquals("/socket", ws.transportPath)
    }

    @Test
    fun httpUpgradeOverridesDoNotChangeTheTlsServerName() {
        val node = profile.copy(transport = VlessTransport.HTTP_UPGRADE, security = "tls",
            transportHost = "front.example", transportPath = "/edge")
        val options = XrayAdvancedOptions(httpUpgradeHost = "ALT.example:443", httpUpgradePath = "/new")
        val stream = JSONObject(XrayConfig.create(node, advanced = options)).proxy().getJSONObject("streamSettings")
        assertEquals("httpupgrade", stream.getString("network"))
        assertEquals("alt.example:443", stream.getJSONObject("httpupgradeSettings").getString("host"))
        assertEquals("/new", stream.getJSONObject("httpupgradeSettings").getString("path"))
        assertEquals(node.serverName, stream.getJSONObject("tlsSettings").getString("serverName"))
    }

    @Test
    fun webSocketHeartbeatUsesTheProfileUnlessOverridden() {
        val ws = profile.copy(transport = VlessTransport.WEBSOCKET, transportPath = "/socket", webSocketHeartbeatSeconds = 30)
        fun settings(override: Int?) =
            JSONObject(XrayConfig.create(ws, advanced = XrayAdvancedOptions(webSocketHeartbeatOverride = override)))
                .proxy().getJSONObject("streamSettings").getJSONObject("wsSettings")
        assertEquals(30, settings(null).getInt("heartbeatPeriod"))
        assertEquals(60, settings(60).getInt("heartbeatPeriod"))
        assertFalse(settings(0).has("heartbeatPeriod"))
    }

    @Test
    fun advancedControlsChangeOnlyTheirTargetSections() {
        val imported = GrpcSettings(serviceName = "provider-service")
        val custom = GrpcSettings(serviceName = "custom", authority = "Front.Example:443", multiMode = true)
        val options = XrayAdvancedOptions(
            policy = XrayConnectionPolicy(6, 240, 4, 8, 64),
            grpcOverride = true,
            grpc = custom,
            sniffHttp = false,
            sniffTls = true,
            sniffQuic = false,
        )
        val grpcProfile = profile.copy(transport = VlessTransport.GRPC, grpc = imported)
        val config = JSONObject(XrayConfig.create(grpcProfile, CoreTrafficOptions(sniffing = true), advanced = options))
        val level = config.getJSONObject("policy").getJSONObject("levels").getJSONObject("0")
        assertEquals(6, level.getInt("handshake"))
        assertEquals(240, level.getInt("connIdle"))
        assertEquals(4, level.getInt("uplinkOnly"))
        assertEquals(8, level.getInt("downlinkOnly"))
        assertEquals(64, level.getInt("bufferSize"))
        assertEquals("""["tls"]""", config.tun().getJSONObject("sniffing").getJSONArray("destOverride").toString())
        val native = config.proxy().getJSONObject("streamSettings").getJSONObject("grpcSettings")
        assertEquals("custom", native.getString("serviceName"))
        assertEquals("front.example:443", native.getString("authority"))
        assertTrue(native.getBoolean("multiMode"))

        val disabled = options.copy(grpcOverride = false, sniffTls = false)
        val second = JSONObject(XrayConfig.create(grpcProfile, CoreTrafficOptions(sniffing = true), advanced = disabled))
        assertFalse(second.tun().has("sniffing"))
        assertEquals(imported.serviceName,
            second.proxy().getJSONObject("streamSettings").getJSONObject("grpcSettings").getString("serviceName"))
        val tcp = JSONObject(XrayConfig.create(profile, advanced = options))
        assertFalse(tcp.proxy().getJSONObject("streamSettings").has("grpcSettings"))
    }

    @Test
    fun grpcTransportPreservesThePinnedCoreSettings() {
        val grpc = GrpcSettings("demo", "front.example:443", true, 60, 15, true, 65536, "Demo Agent")
        val stream = JSONObject(XrayConfig.create(profile.copy(transport = VlessTransport.GRPC, grpc = grpc)))
            .proxy().getJSONObject("streamSettings")
        assertEquals("grpc", stream.getString("network"))
        val native = stream.getJSONObject("grpcSettings")
        assertEquals(grpc.serviceName, native.getString("serviceName"))
        assertEquals(grpc.authority, native.getString("authority"))
        assertEquals(grpc.multiMode, native.getBoolean("multiMode"))
        assertEquals(grpc.idleTimeout, native.getInt("idle_timeout"))
        assertEquals(grpc.healthCheckTimeout, native.getInt("health_check_timeout"))
        assertEquals(grpc.permitWithoutStream, native.getBoolean("permit_without_stream"))
        assertEquals(grpc.initialWindowSize, native.getInt("initial_windows_size"))
        assertEquals(grpc.userAgent, native.getString("user_agent"))
    }

    @Test
    fun defaultsDoNotAddCoreOptionsAndPreserveImportedXudp() {
        val config = JSONObject(XrayConfig.create(profile))
        assertEquals(1400, config.tun().getJSONObject("settings").getInt("mtu"))
        assertFalse(config.tun().has("sniffing"))
        assertFalse(config.proxy().getJSONObject("settings").has("multiplex"))
        assertFalse(config.proxy().getJSONObject("streamSettings").has("sockopt"))
        assertFalse(config.proxy().getJSONObject("streamSettings").has("finalmask"))
        assertFalse(config.has("routing"))
        assertFalse(config.has("dns"))

        val imported = profile.copy(xudp = true)
        val mux = JSONObject(XrayConfig.create(imported)).proxy().getJSONObject("settings").getJSONObject("multiplex")
        assertEquals(0, mux.getInt("maxInnerConns"))
        assertEquals(1, mux.getInt("xudpMaxInnerConns"))
        assertEquals("allow", mux.getString("xudpProxyUDP443"))
        val vision = imported.copy(flow = "xtls-rprx-vision")
        assertEquals(
            "reject",
            JSONObject(XrayConfig.create(vision)).proxy().getJSONObject("settings")
                .getJSONObject("multiplex").getString("xudpProxyUDP443"),
        )
    }

    @Test
    fun experimentalFlagsReachTheGeneratedConfig() {
        val options = CoreTrafficOptions(
            warmTelegramOnConnect = true, warmRefill = true, warmMedia = true,
            icmpUdp443 = true, udpMux = true, fastDialBudget = true,
        )
        val config = JSONObject(XrayConfig.create(profile.copy(flow = "xtls-rprx-vision"), options))
        val env = config.getJSONObject("env")
        assertEquals("true", env.getString("hray.warm.refill"))
        assertEquals("true", env.getString("hray.dial.fast"))
        assertEquals("true", env.getString("hray.icmp.reject443"))
        assertTrue(env.getString("hray.settings").contains("udpmux=true"))
        val mux = config.proxy().getJSONObject("settings").getJSONObject("multiplex")
        assertEquals(0, mux.getInt("maxInnerConns"))
        assertEquals(1, mux.getInt("xudpMaxInnerConns"))
        assertEquals("reject", mux.getString("xudpProxyUDP443"))

        val tls = JSONObject(XrayConfig.create(profile, options))
        assertEquals("false", tls.getJSONObject("env").getString("hray.icmp.reject443"))
    }

    @Test
    fun advancedSettingsKeepOnlyTheProxyOutbound() {
        val options = CoreTrafficOptions(
            sniffing = true, routeOnly = false,
            muxEnabled = true, muxTcp = 32, muxXudp = 64, udp443 = "skip",
            fragmentEnabled = true, fragmentPackets = "1-3", fragmentLength = "25", fragmentInterval = "0-5",
            tcpKeepAliveIdle = 45, tcpKeepAliveInterval = 15,
        )
        val config = JSONObject(XrayConfig.create(profile, options, mtu = 1280))
        val inbound = config.tun()
        assertEquals(1280, inbound.getJSONObject("settings").getInt("mtu"))
        val sniffing = inbound.getJSONObject("sniffing")
        assertTrue(sniffing.getBoolean("enabled"))
        assertFalse(sniffing.getBoolean("routeOnly"))
        assertEquals("""["http","tls","quic"]""", sniffing.getJSONArray("destOverride").toString())

        val proxy = config.proxy()
        assertEquals(1, config.getJSONArray("outbounds").length())
        assertEquals("vless", proxy.getString("protocol"))
        val mux = proxy.getJSONObject("settings").getJSONObject("multiplex")
        assertEquals(128, mux.getInt("maxInnerConns"))
        assertEquals(64, mux.getInt("xudpMaxInnerConns"))
        assertEquals("skip", mux.getString("xudpProxyUDP443"))
        val stream = proxy.getJSONObject("streamSettings")
        val sockopt = stream.getJSONObject("sockopt")
        assertEquals(45, sockopt.getInt("tcpKeepAliveIdle"))
        assertEquals(15, sockopt.getInt("tcpKeepAliveInterval"))
        assertFalse(sockopt.has("dialerProxy"))
        val mask = stream.getJSONObject("finalmask").getJSONArray("tcp").getJSONObject(0)
        assertEquals("fragment", mask.getString("type"))
        assertEquals("1-3", mask.getJSONObject("settings").getString("packets"))
        assertEquals("25", mask.getJSONObject("settings").getString("length"))
        assertEquals("0-5", mask.getJSONObject("settings").getString("delay"))
    }

    @Test
    fun visionForcesTcpMuxOffWithoutRemovingXudp() {
        val config = JSONObject(
            XrayConfig.create(profile.copy(flow = "xtls-rprx-vision"), CoreTrafficOptions(muxEnabled = true)),
        )
        val mux = config.proxy().getJSONObject("settings").getJSONObject("multiplex")
        assertEquals(0, mux.getInt("maxInnerConns"))
        assertEquals(8, mux.getInt("xudpMaxInnerConns"))
        assertEquals("reject", mux.getString("xudpProxyUDP443"))
        assertThrows(IllegalArgumentException::class.java) { XrayConfig.create(profile, mtu = 1279) }
    }

    @Test
    fun visionIgnoresFastTcpOpenOnTheOuterSocket() {
        val vision = JSONObject(
            XrayConfig.create(profile.copy(flow = "xtls-rprx-vision"), CoreTrafficOptions(fastTcpHandshake = true)),
        )
        val visionSockopt = vision.proxy().getJSONObject("streamSettings").optJSONObject("sockopt")
        assertTrue(visionSockopt == null || !visionSockopt.has("tcpFastOpen"))
        val plain = JSONObject(XrayConfig.create(profile, CoreTrafficOptions(fastTcpHandshake = true)))
        assertTrue(plain.proxy().getJSONObject("streamSettings").getJSONObject("sockopt").getBoolean("tcpFastOpen"))
    }

    @Test
    fun kernelTcpUserTimeoutIsEmittedOnlyWhenEnabled() {
        val tuned = JSONObject(XrayConfig.create(profile, CoreTrafficOptions(tcpUserTimeoutMs = 8_000)))
        assertEquals(8_000, tuned.proxy().getJSONObject("streamSettings").getJSONObject("sockopt").getInt("tcpUserTimeout"))
        val plain = JSONObject(XrayConfig.create(profile))
        assertFalse(plain.proxy().getJSONObject("streamSettings").optJSONObject("sockopt")?.has("tcpUserTimeout") == true)
        assertThrows(IllegalArgumentException::class.java) {
            CoreTrafficOptions(tcpUserTimeoutMs = 600_001).validate()
        }
    }

    @Test
    fun strictTlsIsAppliedOnlyByChimeraProfiles() {
        for (transport in VlessTransport.entries.filter { it != VlessTransport.CHIMERA }) {
            val endpoint = profile.copy(transport = transport, grpc = GrpcSettings(), fingerprint = "chrome")
            val tls = JSONObject(XrayConfig.create(endpoint)).proxy()
                .getJSONObject("streamSettings").getJSONObject("tlsSettings")
            assertFalse(tls.has("minVersion"))
            assertFalse(tls.has("maxVersion"))
        }
        val standalone = profile.copy(
            transport = VlessTransport.CHIMERA,
            alpn = listOf("h2"),
            chimeraSettings = ChimeraSettings(path = "/api/stream/", bearerToken = "token"),
        )
        val tls = JSONObject(XrayConfig.create(standalone)).proxy()
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertEquals("1.2", tls.getString("minVersion"))
        assertEquals("1.2", tls.getString("maxVersion"))
        assertEquals("yandex", tls.getString("fingerprint"))
    }

    @Test
    fun incompatibleChimeraProfilesAreRejectedWithoutChangingTheSelectedTransport() {
        val endpoint = profile.copy(
            transport = VlessTransport.CHIMERA,
            chimeraSettings = ChimeraSettings(path = "/api/stream/"),
        )
        val incompatible = listOf(
            endpoint.copy(alpn = listOf("h3")) to "HTTP/2",
            endpoint.copy(flow = "xtls-rprx-vision") to "Vision",
            endpoint.copy(security = "reality") to "TLS",
        )
        for ((bad, reason) in incompatible) {
            val error = assertThrows(ChimeraProfileIncompatible::class.java) { XrayConfig.create(bad) }
            assertTrue(error.message.orEmpty().contains(reason))
        }
        val plain = JSONObject(XrayConfig.create(profile.copy(security = "none"))).proxy()
            .getJSONObject("streamSettings")
        assertEquals("none", plain.getString("security"))
        assertFalse(plain.has("tlsSettings"))
    }

    @Test
    fun ordinaryTlsEnablesTicketResumption() {
        val tls = JSONObject(XrayConfig.create(profile)).proxy()
            .getJSONObject("streamSettings").getJSONObject("tlsSettings")
        assertTrue(tls.getBoolean("enableSessionResumption"))
    }

    private fun JSONObject.tun() = getJSONArray("inbounds").getJSONObject(0)
    private fun JSONObject.proxy() = getJSONArray("outbounds").getJSONObject(0)

    private val profile = VlessProfile(
        id = "id", name = "name", host = "example.com", port = 443,
        uuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", security = "tls", serverName = "example.com",
        publicKey = "", shortId = "", fingerprint = "", flow = "",
    )
}
