package dev.xrayvpn.profiles

import dev.xrayvpn.share.ProfileShare
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Test

class XrayJsonSubscriptionTest {
    /**
     * Local-only aggregate report. Exact counts are intentionally not pinned here: the same test
     * must work with any locally supplied subscription. Run:
     *
     * HRAY_LOCAL_SUBSCRIPTION_REPLAY=/absolute/path/to/subscription \
     *   ./gradlew :app:testDebugUnitTest \
     *   --tests 'dev.xrayvpn.profiles.XrayJsonSubscriptionTest.optionalLocalSubscriptionReplay' \
     *   --rerun-tasks --info
     *
     * Every line starts with HRAY_REPORT. Only fixed labels, enum names and counts are printed;
     * names, profile IDs, hosts, addresses, credentials, paths and raw JSON are never emitted.
     */
    @Test
    fun optionalLocalSubscriptionReplay() {
        // Explicit local-only opt-in. Never copy a subscription into the test fixtures or print its contents.
        val path = System.getenv("HRAY_LOCAL_SUBSCRIPTION_REPLAY") ?: return
        val body = java.io.File(path).readText()
        assertTrue("HRAY_LOCAL_SUBSCRIPTION_REPLAY file is empty", body.isNotBlank())
        for (nodesOnly in listOf(false, true)) {
            val reasons = mutableListOf<XrayJsonSubscription.Rejection>()
            val profiles = SubscriptionParser.parse(body, nodesOnly) { reasons += it }
            capabilityReport(profiles, reasons, nodesOnly).forEach { println("HRAY_REPORT $it") }
            // Report first, then only generic invariants: a different subscription must not fail on
            // the old fixture's exact node count.
            assertEquals(
                "nodesOnly=$nodesOnly duplicate profile identities",
                profiles.size,
                profiles.distinctBy { it.id }.size,
            )
            assertTrue(
                "nodesOnly=$nodesOnly no profiles or rejection codes; check the local file format",
                profiles.isNotEmpty() || reasons.isNotEmpty(),
            )
        }
    }

    @Test
    fun readsTypedXhttpExtraAndRejectsUnknownOrInconsistentSettings() {
        fun xhttp(extra: String, mode: String = "packet-up") =
            outbound(stream = """"security":"tls","tlsSettings":{"serverName":"Cert.Example"},
                "network":"xhttp","xhttpSettings":{"host":"edge.example","path":"/x","mode":"$mode","extra":$extra}""")
        val profile = SubscriptionParser.parse(config(xhttp(
            """{"xPaddingBytes":"100-200","uplinkHTTPMethod":"GET","noSSEHeader":true,
               "xmux":{"maxConnections":"3","hKeepAlivePeriod":30}}""",
        ))).single()
        val settings = requireNotNull(profile.xhttpSettings)
        assertEquals("packet-up", settings.mode)
        assertEquals("100-200", settings.xPaddingBytes)
        assertEquals("GET", settings.uplinkHttpMethod)
        assertEquals(true, settings.noSseHeader)
        assertEquals("3", settings.xmux.maxConnections)
        assertEquals(30L, settings.xmux.hKeepAlivePeriod ?: -1L)
        assertTrue(SubscriptionParser.parse(config(xhttp("""{"serverMaxHeaderBytes":1}"""))).isEmpty())
        assertTrue(SubscriptionParser.parse(config(xhttp("""{"xPaddingBytes":"0-10"}"""))).isEmpty())
        assertTrue(SubscriptionParser.parse(config(xhttp("""{"uplinkHTTPMethod":"GET"}""", mode = "auto"))).isEmpty())
    }

    @Test
    fun rejectsChimeraModesAndAuthorizationInsteadOfDowngradingToOrdinaryXhttp() {
        for (network in listOf("xhttp", "splithttp")) {
            fun parse(fields: String) = SubscriptionParser.parse(config(outbound(
                stream = """$tls,"network":"$network","${network}Settings":{$fields}""",
            )))
            val auth = """"headers":{"Authorization":"Bearer test-credential"}"""
            val ordinary = parse(""""mode":"stream-one","headers":{}""").single()
            assertEquals(VlessTransport.XHTTP, ordinary.transport)
            assertEquals("stream-one", ordinary.xhttpMode)
            assertTrue(parse(""""mode":"stream-one",$auth""").isEmpty())
            assertTrue(parse(""""mode":"chimera-16kb",$auth""").isEmpty())
            assertTrue(parse(""""mode":"chimera-16kb"""").isEmpty())
            assertTrue(parse(""""extra":{$auth}""").isEmpty())
            assertTrue(parse(""""extra":{"mode":"chimera-16kb"}""").isEmpty())
            val link = "vless://$uuid@edge.example:443?security=tls&type=$network&mode=chimera-16kb"
            assertTrue(SubscriptionParser.parse(link).isEmpty())
        }
    }

    @Test
    fun importsStandaloneChimeraTransportWithItsOwnSettings() {
        fun chimera(settings: String) =
            config(outbound(stream = """$tls,"network":"chimera","chimeraSettings":$settings"""))
        val profile = SubscriptionParser.parse(chimera("""{"path":"/api/stream/","token":"relay-token"}""")).single()
        assertEquals(VlessTransport.CHIMERA, profile.transport)
        assertEquals("cert.example", profile.serverName)
        assertEquals("", profile.transportHost)
        assertEquals("yandex", profile.fingerprint)
        assertEquals("tls", profile.security)
        assertEquals("/api/stream/", profile.transportPath)
        assertEquals("relay-token", profile.chimeraSettings?.bearerToken)
        assertFalse(profile.canShareLink)
        assertFalse(profile.toString().contains("relay-token"))
        assertFalse(profile.chimeraSettings.toString().contains("relay-token"))

        val breaker = SubscriptionParser.parse(chimera(
            """{"host":"Relay.Example","path":"/api/stream/","token":"relay-token","mode":"chimera-16kb"}""",
        )).single()
        assertEquals("chimera-16kb", breaker.chimeraSettings?.mode)
        val tls13 = SubscriptionParser.parse(chimera(
            """{"host":"Relay.Example","path":"/api/stream/","token":"relay-token","tls13":true}""",
        )).single()
        assertEquals(true, tls13.chimeraSettings?.allowTls13)
        assertTrue(SubscriptionParser.parse(chimera("""{"tls13":"yes"}""")).isEmpty())

        val viaHeader = SubscriptionParser.parse(chimera(
            """{"host":"Relay.Example","path":"/api/stream/","headers":{"Authorization":"Bearer header-token"}}""",
        )).single()
        assertEquals("relay.example", viaHeader.transportHost)
        assertEquals("relay.example", viaHeader.chimeraSettings?.host)
        assertEquals("header-token", viaHeader.chimeraSettings?.bearerToken)

        assertTrue(SubscriptionParser.parse(chimera(
            """{"path":"/api/stream/","token":"a","headers":{"Authorization":"Bearer b"}}""",
        )).isEmpty())
        assertEquals("stream-one", SubscriptionParser.parse(chimera("""{"mode":"stream-one"}""")).single().chimeraSettings?.mode)
        assertTrue(SubscriptionParser.parse(chimera("""{"mode":"unknown"}""")).isEmpty())
        assertTrue(SubscriptionParser.parse(chimera(
            """{"path":"/api/stream/","token":"a\r\nX: y"}""",
        )).isEmpty())
        assertTrue(SubscriptionParser.parse(chimera(
            """{"path":"relative"}""",
        )).isEmpty())
        val wrongFingerprint = config(outbound(stream = """"security":"tls",
            "tlsSettings":{"serverName":"cert.example","fingerprint":"chrome","alpn":["h2"]},
            "network":"chimera","chimeraSettings":{"path":"/api/stream/"}"""))
        assertTrue(SubscriptionParser.parse(wrongFingerprint).isEmpty())
        val reality = config(outbound(stream = """"security":"reality",
            "realitySettings":{"serverName":"cover.example","password":"$key","shortId":"ab","fingerprint":"chrome"},
            "network":"chimera","chimeraSettings":{"path":"/api/stream/"}"""))
        assertTrue(SubscriptionParser.parse(reality).isEmpty())
    }

    private val uuid = "123e4567-e89b-12d3-a456-426614174000"
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val node = """{"address":"Edge.Example","port":443,"users":[{"id":"$uuid","encryption":"none"}]}"""
    @Test
    fun chimeraNetworkOptionsAreTypedPerProfileAndKeepLegacyIds() {
        fun profiles(values: String) = SubscriptionParser.parse(
            config(outbound(stream = """$tls,"network":"chimera","chimeraSettings":{$values}""")),
        )
        val legacy = profiles("").single()
        val standard = profiles(""""trafficProfile":"standard"""").single()
        assertEquals(legacy.id, standard.id)
        val chat = profiles(""""trafficProfile":"max-chat"""").single()
        val feed = profiles(""""trafficProfile":"max-feed"""").single()
        assertEquals(3, setOf(legacy.id, chat.id, feed.id).size)
        val settings = requireNotNull(chat.chimeraSettings)
        assertEquals("max-chat", settings.wireFields()["trafficProfile"])
        assertEquals("max-feed", settings.wireFields(ChimeraTrafficProfile.MAX_FEED)["trafficProfile"])
        assertFalse(settings.wireFields(ChimeraTrafficProfile.STANDARD).containsKey("trafficProfile"))
        assertEquals(ChimeraTrafficProfile.MAX_CHAT, settings.trafficProfile)
        val disabled = profiles(
            """"openTimeoutMs":0,"reuseTimeoutMs":0,"tcpNotSentLowat":0,"breakerPipeline":false""",
        ).single()
        assertEquals(legacy.id, disabled.id)
        assertFalse(requireNotNull(disabled.chimeraSettings).wireFields().containsKey("openTimeoutMs"))
        val tuned = profiles(
            """"openTimeoutMs":15000,"reuseTimeoutMs":3000,"tcpNotSentLowat":16384,"breakerPipeline":true""",
        ).single()
        assertNotEquals(legacy.id, tuned.id)
        val opts = requireNotNull(tuned.chimeraSettings)
        assertEquals(15000, opts.openTimeoutMs)
        assertEquals(3000, opts.reuseTimeoutMs)
        assertEquals(16384, opts.tcpNotSentLowat)
        assertTrue(opts.breakerPipeline)
        assertFalse(ChimeraSettings(tcpNotSentLowat = 4096).isEmpty)
        for (invalid in listOf(
            """"openTimeoutMs":999""", """"openTimeoutMs":120001""", """"openTimeoutMs":"15000"""",
            """"reuseTimeoutMs":499""", """"reuseTimeoutMs":60001""", """"reuseTimeoutMs":null""",
            """"openTimeoutMs":1000,"reuseTimeoutMs":1000""", """"tcpNotSentLowat":4095""",
            """"tcpNotSentLowat":262145""", """"tcpNotSentLowat":4096.0""", """"breakerPipeline":1""",
            """"trafficProfile":"custom"""", """"trafficProfile":true""", """"trafficProfile":null""",
        )) assertTrue(invalid, profiles(invalid).isEmpty())
    }

    private val tls = """"security":"tls","tlsSettings":{"serverName":"Cert.Example","alpn":["h2"]}"""
    private val reality = """"security":"reality","realitySettings":{"serverName":"Cover.Example","password":"$key","shortId":"Ab12","fingerprint":"chrome","spiderX":"/"}"""

    private fun outbound(
        stream: String = tls,
        nodeSettings: String = """{"vnext":[$node]}""",
        protocol: String = "vless",
        extra: String = "",
    ): String =
        """{"tag":"proxy","protocol":"$protocol","settings":$nodeSettings,"streamSettings":{$stream}$extra}"""

    private fun config(outbounds: String = outbound(), extra: String = "", name: String = "Example"): String =
        """{"remarks":"$name","outbounds":[$outbounds]$extra}"""

    @Test
    fun oldAndNewXudpSubscriptionsKeepTheSameProfileIdentity() {
        val legacy = config(outbound(
            extra = ""","mux":{"enabled":true,"concurrency":-1,"xudpConcurrency":1,"xudpProxyUDP443":"allow"}""",
        ))
        val current = config(outbound(
            nodeSettings = """{"address":"Edge.Example","port":443,"id":"$uuid","encryption":"none",
                "multiplex":{"maxInnerConns":0,"xudpMaxInnerConns":1,"xudpProxyUDP443":"allow"}}""",
        ))
        val oldProfile = SubscriptionParser.parse(legacy).single()
        val newProfile = SubscriptionParser.parse(current).single()
        assertTrue(oldProfile.xudp)
        assertTrue(newProfile.xudp)
        assertEquals(oldProfile.id, newProfile.id)
        assertTrue(SubscriptionParser.parse(current.replace("\"xudpMaxInnerConns\":1", "\"xudpMaxInnerConns\":-1")).isEmpty())
    }

    @Test
    fun usesFollowedIncompleteDescriptionsAsSectionsButKeepsStandaloneBrokenRecordsVisible() {
        val broken = outbound(nodeSettings = """{"vnext":[${node.replace(uuid, "secret")}]}""")
        val second = outbound(nodeSettings = """{"vnext":[${node.replace(":443", ":8443")}]}""")
        val routed = config(second, extra = ""","dns":{"servers":["1.1.1.1"]}""", name = "Второй")
        val body = "[${config(broken, name = "Север")},${config(name = "Первый")}," +
            "${config(broken, name = "Юг")},$routed]"
        val reasons = mutableListOf<XrayJsonSubscription.Rejection>()
        val profiles = SubscriptionParser.parse(body) { reasons += it }
        assertEquals(listOf("Первый", "Второй"), profiles.map { it.name })
        assertEquals(listOf("Север", "Юг"), profiles.map { it.section })
        val standalone = SubscriptionParser.parse(routed).single()
        assertTrue(profiles.last().subscriptionPlan?.dns != null)
        assertEquals(standalone.id, profiles.last().id)
        assertTrue(reasons.isEmpty())

        val alone = mutableListOf<XrayJsonSubscription.Rejection>()
        assertTrue(SubscriptionParser.parse(config(broken)) { alone += it }.isEmpty())
        assertEquals(listOf(XrayJsonSubscription.Rejection.VLESS_PARAMS), alone)
    }

    @Test
    fun reportsOnlyFixedRejectionCodesWithoutAcceptingUnsupportedProfiles() {
        val cases = listOf(
            config(extra = ""","dns":{"servers":["localhost"]}""") to XrayJsonSubscription.Rejection.DNS,
            config(extra = ""","private-key-name":"secret"""") to XrayJsonSubscription.Rejection.ROOT,
            config(extra = ""","inbounds":[{"listen":"0.0.0.0"}]""") to XrayJsonSubscription.Rejection.INBOUND,
            config(outbound(protocol = "trojan")) to XrayJsonSubscription.Rejection.OUTBOUND,
            config(outbound(nodeSettings = "{}")) to XrayJsonSubscription.Rejection.VLESS_SETTINGS,
            config(outbound(stream = """"network":"grpc","grpcSettings":{"unknown":true},$tls""")) to
                XrayJsonSubscription.Rejection.TRANSPORT,
            config(outbound(stream = """"security":"quantum"""")) to XrayJsonSubscription.Rejection.SECURITY,
            config(outbound(nodeSettings = """{"vnext":[${node.replace(uuid, "secret")}]}""")) to
                XrayJsonSubscription.Rejection.VLESS_PARAMS,
            config(extra = ""","routing":{"domainStrategy":"invalid"}""") to XrayJsonSubscription.Rejection.ROUTING,
            "{" to XrayJsonSubscription.Rejection.JSON,
        )
        for ((body, expected) in cases) {
            val reasons = mutableListOf<XrayJsonSubscription.Rejection>()
            assertTrue(SubscriptionParser.parse(body) { reasons.add(it) }.isEmpty())
            assertEquals(listOf(expected), reasons)
        }
        val base64 = Base64.getEncoder().encodeToString(cases.first().first.toByteArray())
        val reasons = mutableListOf<XrayJsonSubscription.Rejection>()
        assertTrue(SubscriptionParser.parse(base64) { reasons.add(it) }.isEmpty())
        assertEquals(listOf(XrayJsonSubscription.Rejection.DNS), reasons)
    }

    @Test
    fun preservesBoundedSplitDnsOnlyInFullImport() {
        val body = config(extra = ""","dns":{"queryStrategy":"UseIPv4","disableFallbackIfMatch":true,
            "servers":[{"address":"192.0.2.1","port":5353,"domains":["domain:example.org"]},"192.0.2.2"]}""")
        val profile = SubscriptionParser.parse(body).single()
        val dns = requireNotNull(profile.subscriptionPlan?.dns)
        assertEquals(listOf("192.0.2.1", "192.0.2.2"), dns.servers.map { it.address })
        assertEquals(listOf("domain:example.org"), dns.servers.first().domains)
        assertEquals(5353, dns.servers.first().port)
        assertTrue(dns.disableFallbackIfMatch)
        assertNotEquals(profile.id, SubscriptionParser.parse(body, nodesOnly = true).single().id)
        assertFalse(profile.canShareLink)
        assertTrue(SubscriptionParser.parse(body.replace("192.0.2.1", "https+local://example.org/dns-query")).isEmpty())
    }

    @Test
    fun normalizesLegacyFinalMaskIntervalAndRejectsAmbiguousDelay() {
        val fragment = """{"type":"fragment","settings":{"packets":"tlshello","length":"10-20","interval":"10-20"}}"""
        val body = config(outbound(stream = """$tls,"finalmask":{"tcp":[$fragment]}"""))
        val imported = SubscriptionParser.parse(body).single()
        assertEquals("10-20", imported.subscriptionPlan?.nodes?.single()?.fragment?.delay)
        val canonical = SubscriptionParser.parse(body.replace("\"interval\"", "\"delay\"")).single()
        assertEquals(canonical.id, imported.id)
        val ambiguous = body.replace("\"interval\":\"10-20\"", "\"interval\":\"10-20\",\"delay\":\"0\"")
        val diagnostics = mutableListOf<XrayJsonSubscription.Rejection>()
        assertTrue(SubscriptionParser.parse(ambiguous) { diagnostics += it }.isEmpty())
        assertEquals(listOf(XrayJsonSubscription.Rejection.MASK), diagnostics)
    }

    @Test
    fun transfersMatchingRouteOnlyLoopbackSniffingWithoutImportingListeners() {
        val sniff = """{"enabled":true,"routeOnly":true,"destOverride":["http","tls","quic"]}"""
        val body = config(extra = ""","inbounds":[
            {"protocol":"socks","listen":"127.0.0.1","port":1080,"settings":{"auth":"noauth","udp":true},"sniffing":$sniff},
            {"protocol":"http","listen":"127.0.0.1","port":1081,"settings":{"allowTransparent":false},"sniffing":$sniff}
        ]""")
        val profile = SubscriptionParser.parse(body).single()
        assertEquals(listOf("http", "tls", "quic"), profile.subscriptionPlan?.routeOnlySniffing)
        assertEquals(null, SubscriptionParser.parse(body, nodesOnly = true).single().subscriptionPlan)
        assertTrue(SubscriptionParser.parse(body.replace("\"allowTransparent\":false", "\"allowTransparent\":true")).isEmpty())
        assertTrue(SubscriptionParser.parse(body.replace("\"routeOnly\":true", "\"routeOnly\":false")).isEmpty())
        assertTrue(SubscriptionParser.parse(body.replaceFirst("[\"http\",\"tls\",\"quic\"]", "[\"tls\"]")).isEmpty())
    }

    @Test
    fun reportsEveryRejectedJsonEntryAlongsideCompatibleProfiles() {
        val invalidDns = config(extra = ""","dns":{"servers":["localhost"]}""")
        val unsupportedProtocol = config(outbound(protocol = "trojan"))
        val body = "[${config()},$invalidDns,$unsupportedProtocol,$unsupportedProtocol]"
        val reasons = mutableListOf<XrayJsonSubscription.Rejection>()
        assertEquals(1, SubscriptionParser.parse(body) { reasons += it }.size)
        assertEquals(mapOf(XrayJsonSubscription.Rejection.DNS to 1, XrayJsonSubscription.Rejection.OUTBOUND to 2),
            reasons.groupingBy { it }.eachCount())
        reasons.clear()
        assertEquals(1, SubscriptionParser.parse(body, nodesOnly = true) { reasons += it }.size)
        assertEquals(List(2) { XrayJsonSubscription.Rejection.OUTBOUND }, reasons)
    }

    @Test
    fun nodesOnlyRequiresOptInAndNeverEmitsProviderDnsInboundsOrRules() {
        val direct = """{"protocol":"freedom","tag":"direct","settings":{"domainStrategy":"UseIPv4"}}"""
        val wrapper = ""","dns":{"servers":[{"address":"192.0.2.1","domains":["domain:example.org"]}]},
            "inbounds":[{"protocol":"socks","listen":"0.0.0.0","port":1080,"sniffing":{"enabled":true}}],
            "routing":{"rules":[{"protocol":["bittorrent"],"outboundTag":"direct"}]},
            "policy":{"system":{"statsOutboundDownlink":true}}"""
        val body = config("${outbound()},$direct", wrapper)
        assertTrue(SubscriptionParser.parse(body).isEmpty())
        assertEquals(SubscriptionParser.parse(config()), SubscriptionParser.parse(body, nodesOnly = true))

        val dependsOnDirect = outbound("$tls,\"sockopt\":{\"dialerProxy\":\"direct\"}")
        assertTrue(SubscriptionParser.parse(config("$dependsOnDirect,$direct", wrapper), nodesOnly = true).isEmpty())
        val unknownSecurity = outbound(stream = """"security":"quantum"""")
        assertTrue(SubscriptionParser.parse(config(unknownSecurity, wrapper), nodesOnly = true).isEmpty())
        assertTrue(SubscriptionParser.parse(config(extra = ""","env":{"xray.tun.fd":"7"}"""), nodesOnly = true).isEmpty())
    }

    @Test
    fun importsGrpcLinkAndJsonAndKeepsAdvancedGrpcFields() {
        val linked = SubscriptionParser.parse("vless://$uuid@edge.example:443?type=grpc&security=tls" +
            "&sni=cert.example&mode=multi&serviceName=service").single()
        val plain = """"network":"grpc","grpcSettings":{"serviceName":"service","multiMode":true},
            "security":"tls","tlsSettings":{"serverName":"cert.example"}"""
        val json = SubscriptionParser.parse(config(outbound(plain))).single()
        assertEquals(linked.id, json.id)
        assertEquals(VlessTransport.GRPC, json.transport)
        assertEquals(GrpcSettings(serviceName = "service", multiMode = true), json.grpc)
        assertTrue(json.canShareLink)
        val advanced = plain.replace("\"multiMode\":true", """
            "multiMode":true,"authority":"front.example:443","idle_timeout":60,"health_check_timeout":15,
            "permit_without_stream":true,"initial_windows_size":65536,"user_agent":"Example Client"
        """.trimIndent())
        val custom = SubscriptionParser.parse(config(outbound(advanced))).single()
        assertEquals(GrpcSettings("service", "front.example:443", true, 60, 15, true, 65536, "Example Client"),
            custom.grpc)
        assertNotEquals(json.id, custom.id)
        assertTrue(!custom.canShareLink)
        assertTrue(SubscriptionParser.parse(config(outbound(plain.replace("service\"", "//service\"")))).isEmpty())
    }

    @Test
    fun importsPlainObjectAndBothKindsOfBase64ArrayWithSameIdentityAsLink() {
        val plain = "\uFEFF  ${config(name = """Wire \uD83D\uDE0A""")}"
        val profile = SubscriptionParser.parse(plain).single()
        val link = SubscriptionParser.parse(
            "vless://$uuid@edge.example:443?security=tls&sni=cert.example&alpn=h2#Wire%20%F0%9F%98%8A",
        ).single()
        assertEquals(VlessSourceFormat.LINK, link.sourceFormat)
        assertEquals(VlessSourceFormat.XRAY_JSON, profile.sourceFormat)
        assertEquals(link.copy(sourceFormat = VlessSourceFormat.XRAY_JSON), profile)
        val array = "\uFEFF \r\n[${plain.removePrefix("\uFEFF")}]"
        val bytes = array.toByteArray(Charsets.UTF_8)
        val standard = Base64.getEncoder().encodeToString(bytes).chunked(71).joinToString(" \r\n")
        val urlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertEquals(listOf(profile), SubscriptionParser.parse(standard))
        assertEquals(listOf(profile), SubscriptionParser.parse(urlSafe))
        assertEquals(listOf(link), SubscriptionParser.parse("[legacy header]\n" +
            "vless://$uuid@edge.example:443?security=tls&sni=cert.example&alpn=h2#Wire%20%F0%9F%98%8A"))
    }

    @Test
    fun importsTheSameHttpUpgradeEndpointFromJsonAndShareLinks() {
        val parsed = SubscriptionParser.parse(config(outbound(
            stream = """"network":"httpupgrade","httpupgradeSettings":{"host":"front.example","path":"/edge?ed=128"},
                "security":"tls","tlsSettings":{"serverName":"cert.example","alpn":["http/1.1"]}""",
        ))).single()
        val link = "vless://$uuid@edge.example:443?type=httpupgrade&security=tls&sni=cert.example&" +
            "alpn=http%2F1.1&host=front.example&path=%2Fedge%3Fed%3D128"
        assertEquals(VlessTransport.HTTP_UPGRADE, parsed.transport)
        assertEquals(SubscriptionParser.parse(link).single().id, parsed.id)
        assertTrue(SubscriptionParser.parse(link.replace("http%2F1.1", "h2")).isEmpty())
        assertTrue(SubscriptionParser.parse(link.replace("%3D128", "%3D-1")).isEmpty())
    }

    @Test
    fun preservesWebSocketHeartbeatAndDoesNotSilentlyDropItOnLinkExport() {
        fun withHeartbeat(seconds: Int) = config(outbound(
            stream = """"network":"ws","wsSettings":{"path":"/socket","heartbeatPeriod":$seconds},
                "security":"tls","tlsSettings":{"serverName":"Cert.Example"}""",
        ))
        val baseline = SubscriptionParser.parse(withHeartbeat(0)).single()
        val heartbeat = SubscriptionParser.parse(withHeartbeat(30)).single()
        assertEquals(30, heartbeat.webSocketHeartbeatSeconds)
        assertNotEquals(baseline.id, heartbeat.id)
        assertTrue(baseline.canShareLink)
        assertTrue(!heartbeat.canShareLink)
        assertTrue(SubscriptionParser.parse(withHeartbeat(-1)).isEmpty())
        assertTrue(SubscriptionParser.parse(withHeartbeat(86_401)).isEmpty())
    }

    @Test
    fun importsMkcpEffectiveFieldsAndDoesNotDropLegacyMaskParameters() {
        val basic = config(outbound(stream = """"network":"mkcp""""), name = "KCP")
        val link = SubscriptionParser.parse("vless://$uuid@edge.example:443?type=kcp&security=none#KCP").single()
        assertEquals(link.copy(sourceFormat = VlessSourceFormat.XRAY_JSON), SubscriptionParser.parse(basic).single())
        assertEquals(link, SubscriptionParser.parse(ProfileShare.toUri(link)).single())
        fun withSettings(settings: String) = config(outbound(stream = """"network":"kcp","kcpSettings":$settings"""))
        val advanced = SubscriptionParser.parse(withSettings(
            """{"mtu":1200,"tti":20,"uplinkCapacity":0,"downlinkCapacity":12,"cwndMultiplier":2,"maxSendingWindow":524288}""",
        )).single()
        assertEquals(MkcpSettings(1200, 20, 0, 12, 2, 524288), advanced.mkcp)
        assertNotEquals(link.id, advanced.id)
        assertFalse(advanced.canShareLink)
        assertTrue(SubscriptionParser.parse(withSettings("""{"seed":"legacy"}""")).isEmpty())
        assertTrue(SubscriptionParser.parse(withSettings("""{"tti":9}""")).isEmpty())
        assertTrue(SubscriptionParser.parse(withSettings("""{"mtu":1200,"maxSendingWindow":1100}""")).isEmpty())
    }

    @Test
    fun acceptsPlaintextVlessAndDoesNotInventTlsParameters() {
        val plain = config(outbound(stream = """"security":"none""""), name = "Plain")
        val imported = SubscriptionParser.parse(plain).single()
        assertEquals("none", imported.security)
        assertEquals("edge.example", imported.serverName)
        assertTrue(imported.publicKey.isEmpty() && imported.alpn.isEmpty())
        val link = SubscriptionParser.parse("vless://$uuid@edge.example:443?security=none#Plain").single()
        assertEquals(link.copy(sourceFormat = VlessSourceFormat.XRAY_JSON), imported)
        val uri = ProfileShare.toUri(imported)
        assertTrue(uri, uri.startsWith("vless://$uuid@edge.example:443?encryption=none&type=tcp&security=none"))
        assertFalse(uri.contains("sni="))
        assertTrue(SubscriptionParser.parse(
            "vless://$uuid@edge.example:443?security=none&sni=example.com#Plain",
        ).isEmpty())
    }

    @Test
    fun rejectsRemovedAllowInsecureSettingInsteadOfPassingItToTheCore() {
        val insecure = outbound(stream = """"security":"tls","tlsSettings":{"serverName":"Cert.Example","allowInsecure":true}""")
        val reasons = mutableListOf<XrayJsonSubscription.Rejection>()
        assertTrue(SubscriptionParser.parse(config(insecure)) { reasons += it }.isEmpty())
        assertEquals(listOf(XrayJsonSubscription.Rejection.SECURITY), reasons)
        assertTrue(SubscriptionParser.parse(
            "vless://$uuid@edge.example:443?security=tls&sni=cert.example&allowInsecure=1#Demo",
        ).isEmpty())
        assertTrue(SubscriptionParser.parse(
            "vless://$uuid@edge.example:443?security=tls&allowInsecure=maybe#Demo",
        ).isEmpty())
        assertTrue(SubscriptionParser.parse(
            "vless://$uuid@edge.example:443?security=reality&allowInsecure=1&pbk=$key&sid=ab#Demo",
        ).isEmpty())
    }

    @Test
    fun importsRealityClientOptionsAndRejectsServerAndKeyLoggingFields() {
        val verify = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(1952) { 1 })
        val settings = reality.replace("\"spiderX\":\"/\"", "\"spiderX\":\"/docs?p=0-64\",\"mldsa65Verify\":\"$verify\"")
        val profile = SubscriptionParser.parse(config(outbound(""""network":"tcp",$settings"""))).single()
        assertEquals("/docs?p=0-64", profile.realitySpiderPath)
        assertEquals(verify, profile.realityMldsa65Verify)
        for (field in listOf("\"masterKeyLog\":\"/tmp/tls.log\"", "\"privateKey\":\"$key\"")) {
            val unsafe = settings.replace("\"mldsa65Verify\"", "$field,\"mldsa65Verify\"")
            assertTrue(SubscriptionParser.parse(config(outbound(""""network":"tcp",$unsafe"""))).isEmpty())
        }
    }

    @Test
    fun convertsRawRealityWsTlsAndXhttpAliases() {
        val raw = outbound(
            stream = """"method":"raw","rawSettings":{"header":{"type":"none"}},$reality""",
            nodeSettings = """{"address":"2001:db8::1","port":443,"id":"$uuid","flow":"xtls-rprx-vision","encryption":"none"}""",
        )
        val ws = outbound(
            stream = """"network":"ws","wsSettings":{"headers":{"hOsT":"cdn.example:8443"},"path":"/socket?q=a+b&ed=1024"},
                "security":"tls","tlsSettings":{"alpn":"http/1.1","allowInsecure":false}""",
        )
        val transport = """"network":"splithttp","splithttpSettings":{"host":"cdn.example","path":"/stream","mode":"stream-up","extra":{}}"""
        val mux = ""","mux":{"enabled":true,"concurrency":-1,"xudpConcurrency":1,"xudpProxyUDP443":"allow"}"""
        val xhttp = outbound("$transport,${reality.replace("\"password\"", "\"publicKey\"")}", extra = mux)
        val xhttpTls = outbound("$transport,$tls")
        val profiles = SubscriptionParser.parse("[${config(raw)},${config(ws)},${config(xhttp)},${config(xhttpTls)}]")
        assertEquals(
            listOf(VlessTransport.TCP, VlessTransport.WEBSOCKET, VlessTransport.XHTTP, VlessTransport.XHTTP),
            profiles.map { it.transport },
        )
        assertEquals("2001:db8:0:0:0:0:0:1", profiles[0].host)
        assertEquals("cover.example", profiles[0].serverName)
        assertEquals("ab12", profiles[0].shortId)
        assertEquals("xtls-rprx-vision", profiles[0].flow)
        assertEquals("cdn.example:8443", profiles[1].transportHost)
        assertEquals("/socket?q=a+b&ed=1024", profiles[1].transportPath)
        assertEquals(listOf("http/1.1"), profiles[1].alpn)
        assertEquals("stream-up", profiles[2].xhttpMode)
        assertEquals(key, profiles[2].publicKey)
        assertTrue(profiles[2].xudp)
        assertEquals("tls", profiles[3].security)
    }

    @Test
    fun skipsUnsupportedArrayEntriesAndDeduplicatesInOrder() {
        val direct = """{"protocol":"freedom","tag":"direct","settings":{}}"""
        val block = """{"protocol":"blackhole","tag":"block"}"""
        val accepted = config(
            "${outbound()},$direct,$block",
            ""","routing":{"domainStrategy":"AsIs","rules":[],"balancers":[]},
                "inbounds":[{"protocol":"socks","listen":"127.0.0.1","port":1080,"settings":{"auth":"noauth","udp":true}}],
                "log":{"loglevel":"warning"}""",
            name = "First",
        )
        val unsupported = config(outbound(protocol = "trojan"))
        val different = config(outbound(nodeSettings = """{"vnext":[${node.replace(":443", ":8443")}]}"""), name = "Second")
        val result = SubscriptionParser.parse("[null,17,[],{},$accepted,$unsupported,${config()},$different]")
        assertEquals(listOf("First", "Second"), result.map { it.name })
        assertEquals(listOf(443, 8443), result.map { it.port })
    }

    @Test
    fun rejectsUnsafeRoutingAndMeaningfulUnsupportedSettings() {
        val good = outbound()
        val direct = """{"protocol":"direct","tag":"direct"}"""
        val invalid = listOf(
            config("$good,$good"),
            config("$direct,$good"),
            config("$good,$direct,$direct"),
            config(extra = ""","routing":{"rules":[{"type":"field","network":"udp","outboundTag":"missing"}]}"""),
            config(extra = ""","routing":{"balancers":[{"tag":"b","selector":["missing"]}]}"""),
            config(extra = ""","routing":{"domainStrategy":"invalid"}"""),
            config(extra = ""","dns":{"servers":["example.test"]}"""),
            config(extra = ""","env":{"xray.tun.fd":"7"}"""),
            config(extra = ""","inbounds":[{"protocol":"tun","settings":{"name":"test"}}]"""),
            config(extra = ""","inbounds":[{"protocol":"socks","listen":"0.0.0.0","port":1080}]"""),
            config(extra = ""","inbounds":[{"protocol":"socks","listen":"127.0.0.1","port":1080,"sniffing":{"enabled":true}}]"""),
            config(outbound(extra = ",\"sendThrough\":\"192.0.2.1\"")),
            config(outbound(extra = ",\"targetStrategy\":\"UseIP\"")),
            config(outbound(extra = ""","proxySettings":{"tag":"direct"}""")),
            config(outbound("$tls,\"sockopt\":{\"interface\":\"tun0\",\"dialerProxy\":\"direct\"}")),
            config(outbound(extra = ""","mux":{"enabled":true,"concurrency":8}""")),
            config(outbound(extra = ""","mux":{"enabled":true,"concurrency":-1,"xudpConcurrency":1}""")),
            config(outbound(nodeSettings = """{"vnext":[$node,$node]}""")),
            config(outbound(nodeSettings = """{"vnext":[{"address":"Edge.Example","port":443,"users":[{"id":"$uuid","encryption":"none"},{"id":"$uuid","encryption":"none"}]}]}""")),
        )
        invalid.forEachIndexed { index, json ->
            assertEquals("invalid config $index", listOf("Good"), SubscriptionParser.parse(
                "[$json,${config(name = "Good")}]",
            ).map { it.name })
        }
    }

    @Test
    fun parsesDirectRoutingGeoSiteBalancerAndSocketBootstrapFieldsTogether() {
        val entry = outbound("$tls,\"sockopt\":{\"domainStrategy\":\"UseIP\"}")
        val peer = outbound().replace("\"proxy\"", "\"proxy-second\"").replace("Edge.Example", "Other.Example")
        val direct = """{"protocol":"freedom","tag":"direct"}"""
        val options = ""","routing":{"domainStrategy":"IPIfNonMatch","rules":[
            {"outboundTag":"direct","domain":["geosite:category-ru"]},
            {"balancerTag":"choice","network":"tcp,udp"}],
            "balancers":[{"tag":"choice","selector":["proxy"],"fallbackTag":"proxy",
              "strategy":{"type":"leastLoad","settings":{"expected":2,"tolerance":0.1,"baselines":["1s","2s"],"maxRTT":"3s"}}}]},
            "burstObservatory":{"subjectSelector":["proxy"],"pingConfig":{"destination":"https://example.org/check",
              "timeout":"5s","interval":"1m","sampling":3}}"""
        val body = config("$entry,$peer,$direct", options)
        val profile = SubscriptionParser.parse(body).single()
        val plan = requireNotNull(profile.subscriptionPlan)
        assertEquals(listOf("direct"), plan.directTags)
        assertEquals(SocketDomainStrategy.UseIp, plan.nodes.first().socketStrategy)
        assertEquals(listOf("proxy", "proxy-second"), plan.balancers.single().selectors)
        assertEquals("choice", plan.routes.last().balancerTag)
        assertEquals(3, plan.observatory?.sampling)
        val simplified = requireNotNull(SubscriptionParser.parse(body, nodesOnly = true).single().subscriptionPlan)
        assertTrue(simplified.directTags.isEmpty())
        assertEquals(null, simplified.observatory)
        assertTrue(SubscriptionParser.parse(body.replace("\"sampling\":3", "\"sampling\":100")).isEmpty())
        assertTrue(SubscriptionParser.parse(body.replace("geosite:category-ru", "ext:other.dat:category-ru")).isEmpty())
    }

    @Test
    fun preservesChainOrderedRulesAndPhysicalHopFragment() {
        val first = outbound("$tls,\"sockopt\":{\"dialerProxy\":\"entry\"}")
        val mask = """"finalmask":{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"20-40","delay":"1-2","maxSplit":"32-64"}}]}"""
        val second = outbound("$tls,$mask").replace("\"proxy\"", "\"entry\"").replace("Edge.Example", "Entry.Example")
        val block = """{"protocol":"blackhole","tag":"block"}"""
        val routing = ""","routing":{"rules":[{"domain":["domain:example.org"],"outboundTag":"block"},{"network":"udp","port":443,"outboundTag":"entry"}]}"""
        val profile = SubscriptionParser.parse(config("$first,$second,$block", routing)).single()
        val plan = requireNotNull(profile.subscriptionPlan)
        assertEquals("entry.example", plan.entryProfile().host)
        assertEquals("entry", plan.nodes.first().dialerTag)
        assertEquals("32-64", plan.nodes.last().fragment?.maxSplit)
        assertEquals(listOf("block", "entry"), plan.routes.map { it.outboundTag })
        val changed = SubscriptionParser.parse(config("$first,${second.replace("20-40", "30-40")},$block", routing)).single()
        assertNotEquals(profile.id, changed.id)
    }

    @Test
    fun migratesBoundedLegacyFragmentDetourWithoutAnAppDirectRoute() {
        val main = outbound(extra = ""","proxySettings":{"tag":"splitter","transportLayer":true}""")
        val splitter = """{"tag":"splitter","protocol":"freedom","settings":{"fragment":{"packets":"tlshello","length":"10-20","interval":"1-2"}}}"""
        val plan = requireNotNull(SubscriptionParser.parse(config("$main,$splitter")).single().subscriptionPlan)
        assertEquals(listOf("proxy"), plan.nodes.map { it.tag })
        assertEquals(null, plan.nodes.single().dialerTag)
        assertEquals("1-2", plan.nodes.single().fragment?.delay)
        val directRule = ""","routing":{"rules":[{"network":"tcp","outboundTag":"splitter"}]}"""
        assertTrue(SubscriptionParser.parse(config("$main,$splitter", directRule)).isEmpty())
    }

    @Test
    fun rejectsCyclicDanglingAndOverlongChains() {
        fun link(from: String, to: String) = outbound("$tls,\"sockopt\":{\"dialerProxy\":\"$to\"}")
            .replace("\"tag\":\"proxy\"", "\"tag\":\"$from\"")
        assertTrue(SubscriptionParser.parse(config(link("proxy", "missing"))).isEmpty())
        assertTrue(SubscriptionParser.parse(config("${link("proxy", "entry")},${link("entry", "proxy")}")).isEmpty())
        val tail = outbound().replace("\"tag\":\"proxy\"", "\"tag\":\"fourth\"")
        assertTrue(SubscriptionParser.parse(config("${link("proxy", "entry")},${link("entry", "third")},${link("third", "fourth")},$tail")).isEmpty())
    }

    @Test
    fun importsStandaloneXhttpOverHttp3FromJsonAndVlessLinks() {
        val http3 = """"security":"tls","tlsSettings":{"alpn":["h3"]}"""
        val xhttp = """"mode":"stream-one","path":"/api/stream""""
        val json = config(outbound(""""network":"xhttp",$http3,"xhttpSettings":{$xhttp}"""))
        val profile = SubscriptionParser.parse("[$json]").single()
        val link = "vless://$uuid@edge.example:443?security=tls&type=xhttp&alpn=h3&mode=stream-one&path=%2Fapi%2Fstream"
        assertEquals(VlessTransport.XHTTP, profile.transport)
        assertEquals(listOf("h3"), profile.alpn)
        assertEquals("stream-one", profile.xhttpMode)
        assertEquals(profile.id, SubscriptionParser.parse(link).single().id)
        assertTrue(SubscriptionParser.parse(link.replace("alpn=h3", "alpn=h3,h2")).isEmpty())
        assertTrue(SubscriptionParser.parse(json.replace("""["h3"]""", """["h3","h2"]""")).isEmpty())
        val relay = config(outbound(
            """"network":"xhttp",$http3,"xhttpSettings":{$xhttp,"headers":{"Authorization":"Bearer test-credential"}}""",
        ))
        assertTrue(SubscriptionParser.parse(relay).isEmpty())
    }

    @Test
    fun rejectsUnrepresentableTransportAndSecurityOverrides() {
        val invalidStreams = listOf(
            """"network":"grpc","grpcSettings":{"unknown":true},$tls""",
            """"network":"tcp","rawSettings":{"header":{"type":"http"}},$tls""",
            """"network":"raw","rawSettings":{},"tcpSettings":{},$tls""",
            """"network":"ws",$reality""",
            """"network":"ws","security":"tls","wsSettings":{"headers":{"X-Override":"secret"}}""",
            """"network":"ws","security":"tls","wsSettings":{"path":"/p?ed=999999"}""",
            """"network":"ws","security":"tls","wsSettings":{"host":"one.example","headers":{"Host":"two.example"}}""",
            """"network":"xhttp",$tls,"xhttpSettings":{"extra":{"downloadSettings":{}}}""",
            """"security":"tls","tlsSettings":{"pinnedPeerCertSha256":"unknown"}""",
            """"security":"tls","tlsSettings":{"alpn":["h2,http/1.1"]}""",
            """"security":"tls","tlsSettings":{"alpn":["h3"]}""",
            reality.replace("\"/\"", "\"//external.example/path\""),
            reality.replace("\"password\":", "\"publicKey\":\"$key\",\"password\":"),
        )
        invalidStreams.forEachIndexed { index, stream ->
            assertTrue("invalid stream $index", SubscriptionParser.parse(config(outbound(stream))).isEmpty())
        }
    }

    @Test
    fun enforcesStrictSyntaxTypesAndDepth() {
        val good = config()
        val invalid = listOf(
            "$good trailing",
            "[$good,]",
            good.replace("\"remarks\"", "remarks"),
            good.replace("\"port\":443", "\"port\":\"443\""),
            good.replace("\"port\":443", "\"port\":443.0"),
            good.replace("\"port\":443", "\"port\":443e0"),
            good.replace("\"port\":443", "\"port\":0443"),
            good.replace("\"port\":443", "\"port\":null"),
            good.replace("\"port\":443", """"port":444,"\u0070ort":443"""),
            config(name = "\\uD83D"),
            config(name = "\\u000a"),
            config(name = "\\u２０２Ｅ"),
        )
        invalid.forEachIndexed { index, json ->
            assertTrue("invalid JSON case $index", SubscriptionParser.parse(json).isEmpty())
        }
        assertThrows(IllegalArgumentException::class.java) {
            SubscriptionParser.parse("[".repeat(40) + "]".repeat(40))
        }
    }

    @Test
    fun aggregateReportClassifiesSyntheticFeaturesWithoutLeakingValues() {
        val primary = outbound(
            stream = """"security":"reality","realitySettings":{"serverName":"Cover.Example","password":"$key","shortId":"Ab12","fingerprint":"chrome","spiderX":"/"},
                "sockopt":{"dialerProxy":"entry"}""",
        )
        val entry = outbound(
            stream = """$tls,"finalmask":{"tcp":[{"type":"fragment","settings":{"packets":"tlshello","length":"20-40","delay":"1-2","maxSplit":"32-64"}}]},"sockopt":{"domainStrategy":"UseIP"}""",
        ).replace("\"tag\":\"proxy\"", "\"tag\":\"entry\"").replace("Edge.Example", "Entry.Example")
        val direct = """{"protocol":"freedom","tag":"direct"}"""
        val dns = """{"queryStrategy":"UseIPv4","disableFallbackIfMatch":true,
            "servers":[{"address":"192.0.2.1","port":5353,"domains":["domain:example.org"]},"192.0.2.2"]}"""
        val sniff = """{"enabled":true,"routeOnly":true,"destOverride":["http","tls","quic"]}"""
        val options = ""","dns":$dns,
            "inbounds":[{"protocol":"socks","listen":"127.0.0.1","port":1080,"settings":{"auth":"noauth","udp":true},"sniffing":$sniff}],
            "routing":{"domainStrategy":"IPIfNonMatch","rules":[
                {"outboundTag":"direct","domain":["geosite:category-ru"]},
                {"balancerTag":"choice","network":"tcp,udp"}],
                "balancers":[{"tag":"choice","selector":["proxy"],"fallbackTag":"proxy",
                  "strategy":{"type":"leastLoad","settings":{"expected":2,"tolerance":0.1,"baselines":["1s","2s"],"maxRTT":"3s"}}}]},
            "burstObservatory":{"subjectSelector":["proxy"],"pingConfig":{"destination":"https://example.org/check",
                "timeout":"5s","interval":"1m","sampling":3}}"""
        val full = config("$primary,$entry,$direct", options, name = "Synthetic-Primary-Z9")
        val xhttp = config(outbound(
            stream = """"network":"xhttp","xhttpSettings":{"host":"front.example","path":"/stream","mode":"packet-up","extra":{"xPaddingBytes":"100-200","uplinkHTTPMethod":"GET","noSSEHeader":true,"xmux":{"maxConnections":"3","hKeepAlivePeriod":30}}},
                $reality""",
            extra = ""","mux":{"enabled":true,"concurrency":-1,"xudpConcurrency":1,"xudpProxyUDP443":"allow"}""",
        ), name = "Synthetic-Xhttp-Z9")
        val ws = config(outbound(
            stream = """"network":"ws","wsSettings":{"path":"/socket","heartbeatPeriod":30},
                "security":"tls","tlsSettings":{"serverName":"cert.example"}""",
        ), name = "Synthetic-Ws-Z9")
        val grpc = config(outbound(
            stream = """"network":"grpc","grpcSettings":{"serviceName":"synthetic-grpc-service-Z9","multiMode":true,"authority":"front.example:443","idle_timeout":60,"health_check_timeout":15,"permit_without_stream":true,"initial_windows_size":65536,"user_agent":"Synthetic-Client-Z9"},
                "security":"tls","tlsSettings":{"serverName":"cert.example"}""",
        ), name = "Synthetic-Grpc-Z9")
        val mkcp = config(outbound(
            stream = """"network":"kcp","kcpSettings":{"mtu":1200,"tti":20,"uplinkCapacity":0,"downlinkCapacity":12,"cwndMultiplier":2,"maxSendingWindow":524288}""",
        ), name = "Synthetic-Mkcp-Z9")

        val reasons = mutableListOf<XrayJsonSubscription.Rejection>()
        val profiles = SubscriptionParser.parse("[$full,$xhttp,$ws,$grpc,$mkcp]") { reasons += it }
        assertTrue("synthetic fixture rejected: ${reasons.map { it.code }}", reasons.isEmpty())
        assertEquals(5, profiles.size)

        val report = capabilityReport(profiles, reasons, nodesOnly = false).joinToString("\n")
        listOf(
            "mode=full; profiles=5; sections=0; rejected=0",
            "protocol: vless=5",
            "security: reality=2, tls=2, none=1",
            "transport: GRPC=1, MKCP=1, TCP=1, WEBSOCKET=1, XHTTP=1, CHIMERA=0, HTTP_UPGRADE=0",
            "flow: absent=5, present=0",
            "fingerprint: absent=3, present=2",
            "xhttp mode: packet-up=1",
            "xhttp advanced: present=1, absent=0",
            "xhttp advanced groups: header-flags=1, padding=1, uplink-method=1, xmux=1",
            "finalmask primary: none=5",
            "finalmask primary shape: none=5",
            "finalmask profile (any node): none=4, tcp-fragment=1",
            "finalmask effective nodes: none=5, tcp-fragment=1",
            "chain depth: 0=4, 1=1",
            "chain links (nodes): none=5, present=1",
            "socket domain strategy: AsIs=5, UseIp=1",
            "xudp: absent=4, present=1",
            "shareable link: no=5, yes=0",
            "grpc mode: multi=1, gun=0",
            "grpc advanced: service+authority+multi+idle+health+permit+window+user-agent=1",
            "websocket heartbeat: present=1, absent=0",
            "mkcp advanced: mtu+tti+uplinkCapacity+downlinkCapacity+cwndMultiplier+maxSendingWindow=1",
            "subscription plan: single=4, plan=1",
            "routing domain strategy: IPIfNonMatch=1",
            "route domain kinds: geosite=1",
            "route-only sniffing: none=4, http+tls+quic=1",
            "dns: absent=4, present=1",
            "dns query strategy: UseIPv4=1",
            "dns flags: disableFallbackIfMatch=1",
            "balancer strategy: leastload=1",
            "balancer leastload shape: baselines+expected+maxRtt+tolerance=1",
            "burst observatory: absent=4, present=1",
            "burst method: HEAD=1",
            "TCP TLS/REALITY comparison shape: outside-tcp-cohort=4, finalmask=1, plain-endpoint=0, provider-policy=0",
            "anonymous profile combinations:",
            "anonymous plan combinations:",
        ).forEach { expected ->
            assertTrue("missing aggregate line: $expected\n$report", report.contains(expected))
        }

        val forbidden = listOf(
            uuid, key, "edge.example", "cert.example", "cover.example", "entry.example",
            "front.example", "example.org", "192.0.2.1", "192.0.2.2", "domain:example.org",
            "synthetic", "z9", "ab12", "chrome", "synthetic-grpc-service", "synthetic-client",
            "choice", "proxy", "/stream", "20-40", "32-64", "https://", "vless://",
        )
        forbidden.forEachIndexed { index, token ->
            assertFalse("report leaked a source value at index $index", report.contains(token, ignoreCase = true))
        }
        profiles.forEach { profile ->
            assertFalse("report leaked a profile id", report.contains(profile.id))
        }
        assertFalse("report contains raw JSON", report.contains("{") || report.contains("}") || report.contains("\""))
    }
}

/**
 * Aggregate-only view of a parsed subscription. Only fixed labels, enum names, buckets and
 * counts are emitted. Provider values (names, IDs, hosts, addresses, credentials, paths,
 * tags, selectors, destinations and raw JSON) are deliberately never read into the report.
 */
private fun capabilityReport(
    profiles: List<VlessProfile>,
    reasons: List<XrayJsonSubscription.Rejection>,
    nodesOnly: Boolean,
): List<String> {
    val lines = mutableListOf<String>()

    fun histogram(
        label: String,
        values: Iterable<String>,
        universe: List<String> = emptyList(),
        limit: Int = 0,
    ) {
        val counts = linkedMapOf<String, Int>()
        universe.forEach { counts[it] = 0 }
        values.forEach { counts[it] = (counts[it] ?: 0) + 1 }
        val sorted = counts.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key },
        )
        val shown = if (limit > 0) sorted.take(limit) else sorted
        val suffix = if (limit > 0 && sorted.size > limit) " (top $limit/${sorted.size})" else ""
        val body = shown.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { "none" }
        lines += "$label$suffix: $body"
    }

    val plans = profiles.mapNotNull { it.subscriptionPlan }
    // Simple profiles have no plan object; synthesize one internal node so node-level
    // histograms still cover every profile. The tag is never printed.
    val nodes = profiles.flatMap { profile ->
        profile.subscriptionPlan?.nodes ?: listOf(SubscriptionNode("", profile, null, null))
    }
    val xhttpProfiles = profiles.filter { it.transport == VlessTransport.XHTTP }
    val grpcProfiles = profiles.mapNotNull { it.grpc }
    val mkcpProfiles = profiles.mapNotNull { it.mkcp }
    val dnsPlans = profiles.mapNotNull { it.subscriptionPlan?.dns }
    val balancers = plans.flatMap { it.balancers }
    val observatories = plans.mapNotNull { it.observatory }
    val primaryMasks = profiles.map(::primaryFragment)

    lines += "=== Hray aggregate subscription capability report ==="
    lines += "mode=${if (nodesOnly) "nodes-only" else "full"}; profiles=${profiles.size}; " +
        "sections=${profiles.mapNotNull { it.section }.distinct().size}; rejected=${reasons.size}"
    histogram("rejections", reasons.map { it.code })
    histogram("source format", profiles.map { it.sourceFormat.name },
        VlessSourceFormat.entries.map { it.name })
    histogram("protocol", profiles.map { "vless" }, listOf("vless"))
    histogram("security", profiles.map { it.security }, listOf("none", "tls", "reality"))
    histogram("transport", profiles.map { it.transport.name }, VlessTransport.entries.map { it.name })
    histogram("transport+security", profiles.map { "${it.transport.name}+${it.security}" })
    histogram("transport+security+flow+fingerprint", profiles.map {
        "${it.transport.name}+${it.security}+flow:${presence(it.flow.isNotEmpty())}" +
            "+fp:${presence(it.fingerprint.isNotEmpty())}"
    })
    histogram("flow", profiles.map { if (it.flow.isEmpty()) "absent" else "present" },
        listOf("absent", "present"))
    histogram("fingerprint", profiles.map { if (it.fingerprint.isEmpty()) "absent" else "present" },
        listOf("absent", "present"))
    histogram("alpn", profiles.map { if (it.alpn.isEmpty()) "none" else it.alpn.joinToString("+") })

    lines += "xhttp profiles: ${xhttpProfiles.size}"
    histogram("xhttp mode", xhttpProfiles.map { it.xhttpMode.ifEmpty { "unset" } },
        XhttpSettings.MODES.toList())
    histogram("xhttp advanced", xhttpProfiles.map {
        if (it.xhttpSettings?.isEmpty == false) "present" else "absent"
    }, listOf("absent", "present"))
    histogram("xhttp mode+advanced", xhttpProfiles.map {
        "${it.xhttpMode}+advanced:${presence(it.xhttpSettings?.isEmpty == false)}"
    })
    histogram("xhttp advanced groups", xhttpProfiles.flatMap {
        xhttpAdvancedGroups(it.xhttpSettings)
    })
    histogram("xhttp advanced fields/profile", xhttpProfiles.map {
        bucket(xhttpAdvancedGroups(it.xhttpSettings).size)
    })

    histogram("finalmask primary", primaryMasks.map { if (it == null) "none" else "tcp-fragment" },
        listOf("none", "tcp-fragment"))
    histogram("finalmask primary shape", primaryMasks.map(::fragmentShape))
    histogram("finalmask profile (any node)", profiles.map {
        if (profileHasMask(it)) "tcp-fragment" else "none"
    }, listOf("none", "tcp-fragment"))
    histogram("finalmask effective nodes", nodes.map {
        if (it.fragment == null) "none" else "tcp-fragment"
    }, listOf("none", "tcp-fragment"))
    histogram("chain depth", profiles.map { chainDepth(it).toString() },
        listOf("0", "1", "2", "3"))
    histogram("chain links (nodes)", nodes.map { if (it.dialerTag == null) "none" else "present" },
        listOf("none", "present"))
    histogram("socket domain strategy", nodes.map { it.socketStrategy.name },
        SocketDomainStrategy.entries.map { it.name })

    histogram("xudp", profiles.map { if (it.xudp) "present" else "absent" },
        listOf("absent", "present"))
    histogram("shareable link", profiles.map { if (it.canShareLink) "yes" else "no" },
        listOf("no", "yes"))
    histogram("grpc mode", grpcProfiles.map { if (it.multiMode) "multi" else "gun" },
        listOf("gun", "multi"))
    histogram("grpc advanced", grpcProfiles.map(::grpcShape))
    histogram("websocket heartbeat",
        profiles.filter { it.transport == VlessTransport.WEBSOCKET }.map {
            if (it.webSocketHeartbeatSeconds > 0) "present" else "absent"
        }, listOf("absent", "present"))
    histogram("mkcp advanced", mkcpProfiles.map(::mkcpShape))

    histogram("subscription plan", profiles.map {
        if (it.subscriptionPlan == null) "single" else "plan"
    }, listOf("single", "plan"))
    histogram("routing domain strategy", plans.map { it.domainStrategy.wireName },
        RoutingDomainStrategy.entries.map { it.wireName })
    histogram("route rules", plans.map { bucket(it.routes.size) })
    histogram("route domain kinds", plans.flatMap { plan ->
        plan.routes.flatMap { route -> route.domains.map(::domainKind) }
    })
    histogram("route matcher kinds", plans.flatMap { plan ->
        plan.routes.flatMap(::routeMatcherKinds)
    })
    histogram("direct tags", profiles.map {
        if (it.subscriptionPlan?.directTags?.isNotEmpty() == true) "present" else "absent"
    }, listOf("absent", "present"))
    histogram("block tags", profiles.map {
        if (it.subscriptionPlan?.blockTags?.isNotEmpty() == true) "present" else "absent"
    }, listOf("absent", "present"))
    histogram("route-only sniffing", profiles.map {
        val targets = it.subscriptionPlan?.routeOnlySniffing.orEmpty()
        if (targets.isEmpty()) "none" else targets.joinToString("+")
    })
    histogram("dns", profiles.map {
        if (it.subscriptionPlan?.dns == null) "absent" else "present"
    }, listOf("absent", "present"))
    histogram("dns query strategy", dnsPlans.map { it.strategy.ifEmpty { "default" } })
    histogram("dns server count", dnsPlans.map { bucket(it.servers.size) })
    histogram("dns flags", dnsPlans.flatMap { dns ->
        buildList {
            if (dns.disableCache) add("disableCache")
            if (dns.disableFallback) add("disableFallback")
            if (dns.disableFallbackIfMatch) add("disableFallbackIfMatch")
        }
    })
    histogram("dns split rules", dnsPlans.map {
        if (it.servers.any { server -> server.domains.isNotEmpty() }) "present" else "absent"
    }, listOf("absent", "present"))
    histogram("dns custom port", dnsPlans.map {
        if (it.servers.any { server -> server.port != 53 }) "present" else "absent"
    }, listOf("absent", "present"))
    histogram("balancer count", plans.map { bucket(it.balancers.size) })
    histogram("balancer strategy", balancers.map { it.strategy },
        listOf("random", "roundrobin", "leastping", "leastload"))
    histogram("balancer leastload shape", balancers.mapNotNull { it.leastLoad }.map(::leastLoadShape))
    histogram("burst observatory", profiles.map {
        if (it.subscriptionPlan?.observatory == null) "absent" else "present"
    }, listOf("absent", "present"))
    histogram("burst method", observatories.map { it.method })
    histogram("burst scope", observatories.map { presence(it.selectors.isNotEmpty()) },
        listOf("absent", "present"))

    val xhttpAdvanced = profiles.count { it.xhttpSettings?.isEmpty == false }
    val finalmask = profiles.count(::profileHasMask)
    val chained = profiles.count { chainDepth(it) > 0 }
    val geosite = plans.count { plan ->
        plan.routes.any { route -> route.domains.any { it == "geosite:category-ru" } }
    }
    val leastLoad = plans.count { plan -> plan.balancers.any { it.leastLoad != null } }
    val burst = profiles.count { it.subscriptionPlan?.observatory != null }
    lines += "capability totals: flow=${profiles.count { it.flow.isNotEmpty() }}, " +
        "fingerprint=${profiles.count { it.fingerprint.isNotEmpty() }}, " +
        "xhttp=${xhttpProfiles.size}, xhttpAdvanced=$xhttpAdvanced, finalmask=$finalmask, " +
        "chain=$chained, dns=${dnsPlans.size}, geosite=$geosite, leastload=$leastLoad, " +
        "burst=$burst, xudp=${profiles.count { it.xudp }}"

    histogram("anonymous profile combinations", profiles.map(::profileCombo), limit = 24)
    histogram("anonymous plan combinations", plans.map(::planCombo), limit = 16)
    histogram("TCP TLS/REALITY comparison shape", profiles.map(::comparisonShape),
        listOf("outside-tcp-cohort", "finalmask", "plain-endpoint", "provider-policy"))
    histogram("plain TCP endpoint security", profiles.filter { comparisonShape(it) == "plain-endpoint" }
        .map { it.security }, listOf("tls", "reality"))
    val unfragmentedPlans = profiles.filter { comparisonShape(it) == "provider-policy" }
        .mapNotNull { it.subscriptionPlan }
    lines += "unfragmented TCP plan: profiles=${unfragmentedPlans.size}, " +
        "dns=${unfragmentedPlans.count { it.dns != null }}, " +
        "split-dns=${unfragmentedPlans.count { it.dns?.servers?.any { server -> server.domains.isNotEmpty() } == true }}, " +
        "direct=${unfragmentedPlans.count { it.directTags.isNotEmpty() }}, " +
        "ip-if-non-match=${unfragmentedPlans.count { it.domainStrategy == RoutingDomainStrategy.IpIfNonMatch }}, " +
        "bittorrent=${unfragmentedPlans.count { plan -> plan.routes.any { "bittorrent" in it.protocols } }}, " +
        "geosite=${unfragmentedPlans.count { plan -> plan.routes.any { it.domains.any { domain -> domain.startsWith("geosite:") } } }}, " +
        "socket-strategy=${unfragmentedPlans.count { plan -> plan.nodes.any { it.socketStrategy != SocketDomainStrategy.AsIs } }}"
    lines += "privacy: aggregate counts only; no names, ids, addresses, keys, credentials or raw JSON."
    return lines
}

// Structural cohorts, not compatibility verdicts. Local settings and wire parity need a separate check.
private fun comparisonShape(profile: VlessProfile): String = when {
    profile.transport != VlessTransport.TCP || profile.security !in setOf("tls", "reality") ->
        "outside-tcp-cohort"
    profileHasMask(profile) -> "finalmask"
    profile.subscriptionPlan != null -> "provider-policy"
    else -> "plain-endpoint"
}

private fun primaryFragment(profile: VlessProfile): SubscriptionFragment? =
    profile.subscriptionPlan?.nodes?.firstOrNull()?.fragment

private fun profileHasMask(profile: VlessProfile): Boolean {
    val planNodes = profile.subscriptionPlan?.nodes
    return if (planNodes == null) primaryFragment(profile) != null else planNodes.any { it.fragment != null }
}

private fun chainDepth(profile: VlessProfile): Int {
    val plan = profile.subscriptionPlan ?: return 0
    val byTag = plan.nodes.associateBy { it.tag }
    var node = byTag[plan.defaultTag] ?: return 0
    val seen = mutableSetOf(node.tag)
    var depth = 0
    while (true) {
        val next = node.dialerTag ?: return depth
        if (!seen.add(next)) return depth
        node = byTag[next] ?: return depth
        depth++
    }
}

private fun fragmentShape(fragment: SubscriptionFragment?): String {
    if (fragment == null) return "none"
    return buildList {
        add("tcp-fragment")
        add(if (fragment.packets == "tlshello") "packets=tlshello" else "packets=range")
        add(if (fragment.length.isNotEmpty()) "length=set" else "length=default")
        add(if (fragment.delay != "0") "delay=set" else "delay=default")
        add(if (fragment.maxSplit != "128") "maxSplit=set" else "maxSplit=default")
    }.joinToString("+")
}

private fun xhttpAdvancedGroups(settings: XhttpSettings?): List<String> {
    if (settings == null) return emptyList()
    return buildList {
        if (settings.xPaddingBytes.isNotEmpty() || settings.xPaddingObfsMode != null ||
            settings.xPaddingKey.isNotEmpty() || settings.xPaddingHeader.isNotEmpty() ||
            settings.xPaddingPlacement.isNotEmpty() || settings.xPaddingMethod.isNotEmpty()) add("padding")
        if (settings.uplinkHttpMethod.isNotEmpty()) add("uplink-method")
        if (settings.sessionIdPlacement.isNotEmpty() || settings.sessionIdKey.isNotEmpty()) add("session-id")
        if (settings.seqPlacement.isNotEmpty() || settings.seqKey.isNotEmpty()) add("sequence")
        if (settings.uplinkDataPlacement.isNotEmpty() || settings.uplinkDataKey.isNotEmpty() ||
            settings.uplinkChunkSize.isNotEmpty()) add("uplink-data")
        if (settings.noGrpcHeader != null || settings.noSseHeader != null) add("header-flags")
        if (settings.scMaxEachPostBytes.isNotEmpty() || settings.scMinPostsIntervalMs.isNotEmpty() ||
            settings.scMaxBufferedPosts != null || settings.scStreamUpServerSecs.isNotEmpty()) add("sc-limits")
        if (!settings.xmux.isEmpty) add("xmux")
    }
}

private fun grpcShape(grpc: GrpcSettings): String = buildList {
    if (grpc.serviceName.isNotEmpty()) add("service")
    if (grpc.authority.isNotEmpty()) add("authority")
    if (grpc.multiMode) add("multi")
    if (grpc.idleTimeout > 0) add("idle")
    if (grpc.healthCheckTimeout > 0) add("health")
    if (grpc.permitWithoutStream) add("permit")
    if (grpc.initialWindowSize > 0) add("window")
    if (grpc.userAgent.isNotEmpty()) add("user-agent")
}.joinToString("+").ifEmpty { "defaults" }

private fun mkcpShape(settings: MkcpSettings): String = buildList {
    if (settings.mtu != null) add("mtu")
    if (settings.tti != null) add("tti")
    if (settings.uplinkCapacity != null) add("uplinkCapacity")
    if (settings.downlinkCapacity != null) add("downlinkCapacity")
    if (settings.cwndMultiplier != null) add("cwndMultiplier")
    if (settings.maxSendingWindow != null) add("maxSendingWindow")
}.joinToString("+").ifEmpty { "defaults" }

private fun leastLoadShape(load: SubscriptionBalancer.LeastLoad): String = buildList {
    if (load.baselines.isNotEmpty()) add("baselines")
    if (load.expected != null) add("expected")
    if (load.maxRtt != null) add("maxRtt")
    if (load.tolerance != null) add("tolerance")
}.joinToString("+").ifEmpty { "defaults" }

private fun domainKind(value: String): String = when {
    value == "geosite:category-ru" -> "geosite"
    value.startsWith("domain:") -> "domain"
    value.startsWith("full:") -> "full"
    value.startsWith("keyword:") -> "keyword"
    value.startsWith("regexp:") -> "regexp"
    else -> "other"
}

private fun routeMatcherKinds(route: SubscriptionRoute): List<String> = buildList {
    if (route.domains.isNotEmpty()) add("domain")
    if (route.ips.isNotEmpty()) add("ip")
    if (route.port.isNotEmpty()) add("port")
    if (route.network.isNotEmpty()) add("network")
    route.protocols.forEach { add("protocol:$it") }
    if (route.balancerTag.isNotEmpty()) add("balancer") else if (route.outboundTag.isNotEmpty()) add("outbound")
}

private fun presence(value: Boolean): String = if (value) "present" else "absent"

private fun bucket(count: Int): String = when {
    count <= 0 -> "0"
    count == 1 -> "1"
    count <= 4 -> "2-4"
    count <= 16 -> "5-16"
    else -> "17+"
}

private fun profileCombo(profile: VlessProfile): String {
    val plan = profile.subscriptionPlan
    val alpn = if (profile.alpn.isEmpty()) "none" else profile.alpn.joinToString("+")
    return listOf(
        "t=${profile.transport.name}",
        "sec=${profile.security}",
        "flow=${presence(profile.flow.isNotEmpty())}",
        "fp=${presence(profile.fingerprint.isNotEmpty())}",
        "alpn=$alpn",
        "xhttp=${profile.xhttpMode.ifEmpty { "none" }}",
        "xadv=${presence(profile.xhttpSettings?.isEmpty == false)}",
        "mask=${presence(profileHasMask(profile))}",
        "chain=${chainDepth(profile)}",
        "xudp=${presence(profile.xudp)}",
        "routes=${presence(plan?.routes?.isNotEmpty() == true)}",
        "dns=${presence(plan?.dns != null)}",
        "bal=${presence(plan?.balancers?.isNotEmpty() == true)}",
        "burst=${presence(plan?.observatory != null)}",
    ).joinToString("|")
}

private fun planCombo(plan: SubscriptionPlan): String {
    val geosite = plan.routes.any { route -> route.domains.any { it == "geosite:category-ru" } }
    val leastLoad = plan.balancers.any { it.leastLoad != null }
    val sniff = if (plan.routeOnlySniffing.isEmpty()) "none" else plan.routeOnlySniffing.joinToString("+")
    return listOf(
        "strategy=${plan.domainStrategy.wireName}",
        "rules=${bucket(plan.routes.size)}",
        "geosite=${presence(geosite)}",
        "direct=${presence(plan.directTags.isNotEmpty())}",
        "block=${presence(plan.blockTags.isNotEmpty())}",
        "sniff=$sniff",
        "dns=${presence(plan.dns != null)}",
        "bal=${bucket(plan.balancers.size)}",
        "leastload=${presence(leastLoad)}",
        "burst=${presence(plan.observatory != null)}",
    ).joinToString("|")
}
