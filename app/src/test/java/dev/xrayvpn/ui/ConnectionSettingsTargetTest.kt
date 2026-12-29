package dev.xrayvpn.ui

import dev.xrayvpn.profiles.ChimeraSettings
import dev.xrayvpn.profiles.ChimeraTrafficProfile
import dev.xrayvpn.profiles.Route12Settings
import dev.xrayvpn.profiles.SubscriptionFragment
import dev.xrayvpn.profiles.SubscriptionNode
import dev.xrayvpn.profiles.SubscriptionPlan
import dev.xrayvpn.profiles.UserRouteKind
import dev.xrayvpn.profiles.UserRouteRule
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessSourceFormat
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.XhttpXmux
import dev.xrayvpn.profiles.withA2Reality
import dev.xrayvpn.storage.TrafficSettings
import dev.xrayvpn.vpn.CoreTrafficOptions
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.clientHello
import dev.xrayvpn.vpn.muxFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionSettingsTargetTest {
    private val node = VlessProfile(
        id = "node", name = "Test", host = "node.example", port = 443, uuid = "private-id",
        security = "tls", serverName = "cover.example", publicKey = "", shortId = "",
        fingerprint = "chrome", flow = "", sourceFormat = VlessSourceFormat.XRAY_JSON,
    )
    private val relay = node.copy(
        id = "relay", transport = VlessTransport.CHIMERA, port = 8443, fingerprint = "yandex",
        chimeraSettings = ChimeraSettings(bearerToken = "test-only", allowTls13 = true),
    )
    private val reality = node.copy(id = "edge", security = "reality", serverName = "edge-cover.example")
    private fun target(profile: VlessProfile) = ConnectionSettingsTarget(listOf(node, relay, reality), profile)

    @Test fun onlyTheSelectedTransportAndCompatibleSecurityAreEditable() {
        for (transport in VlessTransport.entries) {
            val settings = target(node.copy(transport = transport))
            assertEquals(transport, settings.transport)
            assertEquals(transport !in setOf(VlessTransport.MKCP, VlessTransport.CHIMERA), settings.tlsFingerprint)
            assertFalse(settings.realityFingerprint)
            assertEquals(transport != VlessTransport.MKCP, settings.directTcp)
            assertFalse(settings.providerFragment)
        }
        val plain = target(node.copy(security = "none", fingerprint = ""))
        assertFalse(plain.tlsFingerprint || plain.realityFingerprint)
        assertFalse(plain.details(TrafficSettings()).toMap().containsKey("SNI"))
        val group = ConnectionSettingsTarget(listOf(reality, relay))
        assertTrue(group.realityFingerprint)
        assertFalse(group.tlsFingerprint)
        assertNull(group.transport)
    }

    @Test fun advancedXhttpOverridesHaveTheSamePrecedenceAndExclusionsAsTheCore() {
        val imported = XhttpSettings(
            mode = "packet-up", uplinkHttpMethod = "GET", uplinkDataPlacement = "cookie", xPaddingObfsMode = false,
            xPaddingBytes = "20-80", xmux = XhttpXmux(maxConcurrency = "10", hKeepAlivePeriod = 0),
        )
        val settings = target(node.copy(transport = VlessTransport.XHTTP, xhttpSettings = imported))
        assertEquals(imported, settings.xhttp(XrayAdvancedOptions()))
        val override = XhttpSettings(mode = "stream-up", xmux = XhttpXmux(maxConnections = "5"))
        val actual = settings.xhttp(XrayAdvancedOptions(xhttp = override))
        assertEquals("stream-up", actual.mode)
        assertEquals("", actual.uplinkHttpMethod)
        assertEquals("", actual.uplinkDataPlacement)
        assertEquals("20-80", actual.xPaddingBytes)
        assertEquals("Выключено · профиль", inheritedLabel(actual.xPaddingObfsMode))
        assertEquals("0 · профиль", inheritedLabel(actual.xmux.hKeepAlivePeriod))
        assertEquals("", actual.xmux.maxConcurrency)
        assertEquals("5", actual.xmux.maxConnections)
        assertEquals(imported.forMode("stream-up").uplinkHttpMethod, actual.uplinkHttpMethod)
        val link = target(node.copy(transport = VlessTransport.XHTTP, xhttpMode = "stream-one"))
        assertEquals("stream-one", link.xhttp(XrayAdvancedOptions()).mode)
    }

    @Test fun automaticBreakerAndFixedTlsOnlyApplyToChimera() {
        val xhttp = node.copy(
            transport = VlessTransport.XHTTP, fingerprint = "yandex", alpn = listOf("h2"),
            xhttpSettings = XhttpSettings(mode = "stream-one"),
        )
        val advanced = XrayAdvancedOptions(tlsFingerprint = "firefox")
        val ordinary = ConnectionSettingsTarget(listOf(xhttp), xhttp, autoBreaker = true)
        assertEquals(VlessTransport.XHTTP, ordinary.transport)
        assertTrue(ordinary.tlsFingerprint)
        assertTrue(ordinary.chimeraDetails(advanced).isEmpty())
        assertEquals("stream-one", ordinary.xhttp(advanced).mode)
        val target = target(relay)
        assertEquals(VlessTransport.CHIMERA, target.transport)
        assertFalse(target.tlsFingerprint)
        val normal = target.chimeraDetails(advanced).toMap()
        assertEquals("stream-one", normal["Режим"])
        assertEquals("1.2–1.3", normal["Версии TLS"])
        assertEquals("yandex", normal["Отпечаток TLS"])
        assertFalse(normal.toString().contains("test-only"))
        val runtime = ConnectionSettingsTarget(listOf(relay), relay, autoBreaker = true)
        assertEquals("chimera-16kb", runtime.chimeraDetails(advanced).toMap()["Режим"])
    }

    @Test fun muxDetailsRespectUdpOnlyProfilesAndVision() {
        val udp = node.copy(xudp = true)
        val vision = reality.copy(flow = "xtls-rprx-vision", xudp = true)
        val traffic = TrafficSettings()
        assertNull(traffic.core.muxFor(node))
        assertEquals("Через Mux", target(udp).details(traffic).toMap()["UDP/443"])
        assertEquals("Блокировать", target(vision).details(traffic).toMap()["UDP/443"])
        val custom = traffic.copy(core = CoreTrafficOptions(muxEnabled = true, muxXudp = 4, udp443 = "skip"))
        assertEquals(-1, custom.core.muxFor(vision)?.tcp)
        val details = target(vision).details(custom).toMap()
        assertFalse("TCP Mux" in details)
        assertEquals("4", details["XUDP"])
        assertEquals("Через VLESS без Mux", details["UDP/443"])
    }

    @Test fun customA2ResolvesTheActualPrimaryEvenWhenTheWrapperIsTheRelay() {
        val chained = requireNotNull(relay.withA2Reality(reality))
        val settings = target(chained)
        assertEquals(VlessTransport.TCP, settings.transport)
        assertTrue(settings.realityFingerprint)
        assertFalse(settings.tlsFingerprint || settings.directTcp)
        val traffic = TrafficSettings(advanced = XrayAdvancedOptions(realityFingerprint = "firefox"))
        val inside = settings.details(traffic).toMap()
        val outside = settings.chimeraDetails(traffic.advanced).toMap()
        assertEquals("edge-cover.example", inside["SNI"])
        assertEquals("443", inside["Внутренний порт"])
        assertEquals("8000 мс", inside["Тайм-аут TCP"])
        assertEquals("firefox", settings.primary?.clientHello(traffic.advanced, true))
        assertEquals("8443", outside["Внешний порт"])
        assertEquals("1.2–1.3", outside["Версии TLS"])
        assertEquals("h2", outside["ALPN"])
        assertEquals("Задан", outside["Токен доступа"])
    }

    @Test fun trafficSelectorAndTunnelDetailsFollowThePhysicalRelay() {
        val special = relay.copy(
            fingerprint = "", chimeraSettings = ChimeraSettings(
                route12 = Route12Settings(sni = relay.serverName, key = "a".repeat(64), direct = "tls13-full"),
                allowTls13 = true, bearerToken = "test-only", trafficProfile = ChimeraTrafficProfile.MAX_CHAT,
            ),
        )
        val chain = requireNotNull(special.withA2Reality(reality))
        val editor = target(chain)
        assertFalse(target(node).hasChimera)
        assertTrue(ConnectionSettingsTarget(listOf(node, chain)).hasChimera)
        assertTrue(editor.hasChimera)
        assertEquals(ChimeraTrafficProfile.MAX_CHAT, editor.importedTraffic)
        val values = editor.chimeraDetails(XrayAdvancedOptions(tlsFingerprint = "firefox")).toMap()
        assertEquals("Только 1.3", values["Версии TLS"])
        assertEquals("Не передаётся", values["ALPN"])
        assertEquals("Включено", values["Совпадение имён"])
        assertFalse("Предложение TLS" in values)
        assertTrue(ConnectionSettingsTarget(listOf(chain), chain, autoBreaker = true).breakerActive)
    }

    @Test fun route12ShowsConfiguredLimitsButNoCredentialsOrJsonAddress() {
        val route = Route12Settings(
            sni = relay.host, key = "a".repeat(64), spkiSha256 = listOf("b".repeat(64)),
            direct = "resume-only", bootstrapPort = 9443, ticketMaxUses = 3, ticketMaxAgeSeconds = 120,
        )
        val special = relay.copy(
            serverName = relay.host,
            chimeraSettings = ChimeraSettings(
                route12 = route, bearerToken = "test-only", host = "${relay.host}:8443",
                openTimeoutMs = 3000, reuseTimeoutMs = 1500, tcpNotSentLowat = 4096,
            ),
        )
        val values = target(special).chimeraDetails(XrayAdvancedOptions()).toMap()
        assertEquals("Только 1.2", values["Версии TLS"])
        assertEquals("v1 · resume-only", values["route12"])
        assertEquals("9443", values["Порт bootstrap"])
        assertEquals("3", values["Использований билета"])
        assertEquals("120 с", values["Срок билета"])
        assertEquals("3000 мс", values["Открытие соединения"])
        for (secret in listOf(route.key, route.spkiSha256.first(), special.uuid, special.host, "test-only")) {
            assertFalse(values.toString().contains(secret))
        }
    }

    @Test fun providerFragmentAndEnforcedSniffingWinUntilOverridden() {
        val hop = SubscriptionNode("proxy", node, null, SubscriptionFragment("tlshello", "20-30", "1", "3"))
        val plan = SubscriptionPlan("proxy", listOf(hop), emptyList(), emptyList(), routeOnlySniffing = listOf("tls"))
        val profile = node.withSubscriptionPlan("plan", plan)
        val rules = listOf(requireNotNull(UserRouteRule.normalize(UserRouteKind.DOMAIN, "test.example", true)))
        val settings = ConnectionSettingsTarget(listOf(profile), profile, rules)
        assertEquals(listOf("tls"), settings.requiredSniffing)
        assertEquals(listOf("http", "tls", "quic"), ConnectionSettingsTarget(listOf(node), node, rules).requiredSniffing)
        assertTrue(settings.providerFragment)
        val enabled = TrafficSettings(core = CoreTrafficOptions(fragmentEnabled = true, fragmentLength = "16"))
        assertTrue(settings.fragmentSummary(enabled).contains("20-30 Б"))
        val disabled = enabled.copy(advanced = XrayAdvancedOptions(useSubscriptionFragment = false))
        assertTrue(settings.fragmentSummary(disabled).contains("16 Б"))
        assertFalse(settings.fragmentSummary(disabled).contains("20-30 Б"))
        assertEquals("Выключено", settings.fragmentSummary(disabled.copy(core = CoreTrafficOptions())))
    }

    @Test fun pathQueryStaysPrivateButItsEarlyDataTakesPrecedence() {
        val path = "/ws?session=private&ed=512"
        val ws = node.copy(transport = VlessTransport.WEBSOCKET, transportPath = path)
        assertEquals("/ws?…", target(ws).details(TrafficSettings()).toMap()["Путь"])
        assertEquals("512 Б", earlyDataIn(path))
        assertNull(earlyDataIn("/ws?used=12"))
    }

    @Test fun jsonAddressesStayOutOfFallbackTitlesAndEditableAuthorityText() {
        val unnamed = node.copy(name = node.host, serverName = node.host)
        assertFalse(unnamed.displayName.contains(node.host))
        assertFalse(unnamed.visibleName("NODE.EXAMPLE.:443").contains("NODE.EXAMPLE"))
        assertEquals("", unnamed.editableName("NODE.EXAMPLE.:443"))
        assertEquals("cover.example:443", unnamed.editableName("cover.example:443"))
        val ipv6 = node.copy(host = "2001:db8::1")
        assertEquals("", ipv6.editableName("[2001:db8::1]:443"))
        assertEquals("", ipv6.editableName("2001:db8::1"))
        val link = unnamed.copy(sourceFormat = VlessSourceFormat.LINK)
        assertEquals(link.host, link.displayName)
    }
}
