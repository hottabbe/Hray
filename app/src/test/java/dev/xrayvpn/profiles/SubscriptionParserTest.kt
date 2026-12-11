package dev.xrayvpn.profiles

import dev.xrayvpn.share.ProfileShare
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionParserTest {
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val uuid = "123e4567-e89b-12d3-a456-426614174000"
    private val endpoint = "vless://$uuid@Edge.Example:443"
    private val settings = "security=reality&pbk=$key&sni=Cover.Example"
    private val reality = "$endpoint?$settings"

    @Test
    fun readsRealityLinkWithPercentEncodedFields() {
        val profile = SubscriptionParser.parse(
            "\uFEFF# Title\r\nvmess://unsupported\r\n " +
                "$reality&encryption=none&type=tcp&sid=A1b2&fp=chrome&flow=xtls-rprx-vision" +
                "&spx=%2Fpath%3Fq%3Da+b#%D0%A3%D0%B7%D0%B5%D0%BB+1 ",
        ).single()
        assertEquals("Узел+1", profile.name)
        assertEquals("edge.example", profile.host)
        assertEquals(443, profile.port)
        assertEquals(uuid, profile.uuid)
        assertEquals("reality", profile.security)
        assertEquals("cover.example", profile.serverName)
        assertEquals(key, profile.publicKey)
        assertEquals("a1b2", profile.shortId)
        assertEquals("chrome", profile.fingerprint)
        assertEquals("xtls-rprx-vision", profile.flow)
        assertFalse(profile.toString().contains(uuid))
        assertFalse(profile.toString().contains(key))
        assertFalse(profile.toString().contains("edge.example"))
    }

    @Test
    fun decodesWrappedStandardAndUnpaddedUrlSafeBase64() {
        val text = "\uFEFF$reality#abc😊\r\n"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val standard = Base64.getEncoder().encodeToString(bytes).chunked(23).joinToString(" \r\n")
        val urlSafe = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        assertTrue('-' in urlSafe || '_' in urlSafe)
        assertEquals(SubscriptionParser.parse(text), SubscriptionParser.parse(standard))
        assertEquals(SubscriptionParser.parse(text), SubscriptionParser.parse(urlSafe))
        assertTrue(SubscriptionParser.parse("/w==").isEmpty()) // Invalid UTF-8 after Base64 decoding.
    }

    @Test
    fun normalizesAndDeduplicatesWithoutUsingDisplayNameAsIdentity() {
        val first = "$reality&sid=ABcd#first"
        val duplicate = "VLESS://${uuid.uppercase()}@edge.example.:0443?" +
            "fp=chrome&pbk=$key=&type=raw&encryption=none&sid=abcd&sni=cover.example.&security=reality#second"
        val different = "$reality&sid=dead#different"
        val result = SubscriptionParser.parse("$first\n$duplicate\n$different")
        assertEquals(listOf("first", "different"), result.map { it.name })
        assertEquals(result.first().id, SubscriptionParser.parse(duplicate).single().id)
        assertNotEquals(result[0].id, result[1].id)
    }

    @Test
    fun supportsTlsWithoutInsecureOverrideAndNormalizesIpv6AndIdn() {
        val ipv6 = "vless://$uuid@[2001:db8::1]:8443/?security=tls&alpn=h2,http%2F1.1"
        val profile = SubscriptionParser.parse(ipv6).single()
        assertEquals("2001:db8:0:0:0:0:0:1", profile.host)
        assertEquals(profile.host, profile.serverName)
        assertEquals(listOf("h2", "http/1.1"), profile.alpn)
        assertEquals("", profile.publicKey)
        val international = SubscriptionParser.parse("vless://$uuid@bücher.example:443?security=tls").single()
        assertEquals("xn--bcher-kva.example", international.host)
    }

    @Test
    fun realityOptionsSurviveLinkExportAndKeepLegacyPathOnlyIds() {
        val standard = SubscriptionParser.parse(reality).single()
        val withOptionalPath = SubscriptionParser.parse("$reality&spx=%2Fpath%3Fq%3Da+b").single()
        assertEquals(standard.id, withOptionalPath.id)
        assertEquals("/path?q=a+b", withOptionalPath.realitySpiderPath)
        val verify = Base64.getUrlEncoder().encodeToString(ByteArray(1952) { (it + 1).toByte() })
        val profile = SubscriptionParser.parse("$reality&pqv=$verify&spx=%2Fpath%3Fp%3D0-64").single()
        assertEquals(verify.removeSuffix("="), profile.realityMldsa65Verify)
        assertEquals(profile, SubscriptionParser.parse(ProfileShare.toUri(profile)).single())
        assertTrue(SubscriptionParser.parse("$reality&pqv=$key").isEmpty())
        for (path in listOf("%2F%25zz", "%2Fx%3Fc%3D9999", "%2Fx%3Ft%3D3-2", "%2Fx%3Fr%3D1%26%2572%3D2")) {
            assertTrue(SubscriptionParser.parse("$reality&spx=$path").isEmpty())
        }
    }

    @Test
    fun importsXhttpOverTlsAndRealityWithTheirOwnHostPathAndMode() {
        val tls = "$endpoint?security=tls&sni=cert.example&alpn=h2"
        val profile = SubscriptionParser.parse(
            "$tls&type=xhttp&host=BÜCHER.Example%3A8443&path=%2Fdownload%3Fid%3Da+b&mode=stream-up&extra=%7B%7D",
        ).single()
        assertEquals(VlessTransport.XHTTP, profile.transport)
        assertEquals("cert.example", profile.serverName)
        assertEquals("xn--bcher-kva.example:8443", profile.transportHost)
        assertEquals("/download?id=a+b", profile.transportPath)
        assertEquals("stream-up", profile.xhttpMode)
        for (mode in listOf("packet-up", "stream-up", "stream-one", "auto")) {
            val xhttpReality = SubscriptionParser.parse("$reality&type=splithttp&mode=$mode").single()
            assertEquals(VlessTransport.XHTTP, xhttpReality.transport)
            assertEquals("reality", xhttpReality.security)
            assertEquals(key, xhttpReality.publicKey)
            assertEquals("/", xhttpReality.transportPath)
            assertEquals(mode, xhttpReality.xhttpMode)
        }
    }

    @Test
    fun importsWebsocketWithTlsAndNativeEarlyData() {
        val profile = SubscriptionParser.parse(
            "$endpoint?security=tls&type=ws&alpn=http%2F1.1&host=cdn.example&path=%2Fws%3Ftoken%3Da+b%26ed%3D2048",
        ).single()
        assertEquals(VlessTransport.WEBSOCKET, profile.transport)
        assertEquals("edge.example", profile.serverName)
        assertEquals("cdn.example", profile.transportHost)
        assertEquals("/ws?token=a+b&ed=2048", profile.transportPath)
        assertEquals(listOf("http/1.1"), profile.alpn)
    }

    @Test
    fun ignoresOnlyEmptyTransportPlaceholdersOnTcpAndWebsocket() {
        val ws = "$endpoint?security=tls&type=ws"
        assertEquals(
            SubscriptionParser.parse(reality).single(),
            SubscriptionParser.parse("$reality&host=&path=&mode=&extra=").single(),
        )
        assertEquals(
            SubscriptionParser.parse(ws).single(),
            SubscriptionParser.parse("$ws&mode=&extra=").single(),
        )
        for (option in listOf("host=cdn.example", "path=%2F", "mode=auto", "extra=%7B%7D")) {
            assertTrue(SubscriptionParser.parse("$reality&$option").isEmpty())
        }
        assertTrue(SubscriptionParser.parse("$ws&extra=%7B%7D").isEmpty())
    }

    @Test
    fun transportAndPacketEncodingArePartOfIdentityButEquivalentSpellingsDeduplicate() {
        val tls = "$endpoint?security=tls"
        val xhttp = "$tls&type=xhttp"
        val ws = "$tls&type=ws"
        val profiles = SubscriptionParser.parse(
            """
                $tls#tcp
                $ws#ws
                $tls&type=websocket&path=%2F#duplicate
                $xhttp#xhttp
                $tls&type=splithttp&mode=auto&extra=%7B%20%7D#duplicate
                $xhttp&host=cdn.example#different-host
                $xhttp&path=%2Fother#different-path
                $xhttp&mode=stream-one#different-mode
                $xhttp&packetEncoding=xudp#xudp
                $xhttp&packetEncoding=#duplicate
            """.trimIndent(),
        )
        assertEquals(
            listOf("tcp", "ws", "xhttp", "different-host", "different-path", "different-mode", "xudp"),
            profiles.map { it.name },
        )
        assertFalse(profiles.first().xudp)
        assertTrue(profiles.last().xudp)
    }

    @Test
    fun doesNotImportUnsupportedTransportOverrides() {
        val tls = "$endpoint?security=tls"
        val xhttp = "$tls&type=xhttp"
        val ws = "$tls&type=ws"
        val invalid = listOf(
            "$ws&flow=xtls-rprx-vision",
            "$xhttp&flow=xtls-rprx-vision",
            "$ws&alpn=h2",
            "$ws&mode=auto",
            "$ws&path=%2Fws%3Fed%3D-1",
            "$ws&path=%2Fws%3Fe%2564%3D999999",
            "$ws&path=%2Fws%3Fed%3D1%26ed%3D2",
            "$ws&path=%2Fws%3Fed%3D1%3Bother%3D2",
            "$xhttp&mode=unrecognized",
            "$xhttp&extra=%7B%22downloadSettings%22%3A%7B%7D%7D",
            "$xhttp&host=example.org%2Fnot-a-host",
            "$xhttp&host=example.org%3A65536",
            "$xhttp&path=%2F%2Fother.example",
            "$xhttp&path=%2Fpath%23fragment",
            "$xhttp&path=%2Fbad%25zz",
            "$xhttp&path=%2Fbad%0Apath",
            "$xhttp&packetEncoding=packetaddr",
            "$xhttp&packetEncoding=xudp&%70acketEncoding=xudp",
            "$xhttp&unknown=value",
        )
        invalid.forEachIndexed { index, link ->
            assertTrue("invalid transport case $index accepted", SubscriptionParser.parse(link).isEmpty())
        }
    }

    @Test
    fun skipsMalformedAndUnsupportedLinks() {
        val invalid = listOf(
            reality.replace(uuid, "1-1-1-1-1"),
            reality.replace(":443", ":65536"),
            reality.replace("Edge.Example", "127.1"),
            reality.replace("Edge.Example", "192.000.2.1"),
            reality.replace("Edge.Example", "[fe80::1%25eth0]"),
            reality.replace("443?", "443/unexpected?"),
            reality.replace(key, "bad"),
            reality.replace(key, "A".repeat(43)),
            reality.replace(key, key.dropLast(1) + "B"),
            reality.substringBefore("&sni="),
            "$reality&sid=abc",
            "$reality&sid=0123456789abcdef00",
            "$reality&fp=unrecognized",
            "$reality&fp=android",
            "$reality&fp=360",
            "$reality&type=ws",
            "$reality&headerType=http",
            "$reality&path=%2Fws",
            "$reality&spx=%2F%2Fexample.net",
            "$reality&security=tls",
            "$reality&%73ni=other.example",
            "$reality#%FF",
            "$reality#Bad%0AName",
        )
        invalid.forEachIndexed { index, link ->
            assertTrue("invalid case $index accepted", SubscriptionParser.parse(link).isEmpty())
        }
    }

    @Test
    fun rejectsOversizeInputAndSkipsOversizeLines() {
        assertThrows(IllegalArgumentException::class.java) {
            SubscriptionParser.parse("s".repeat(MAX_SUBSCRIPTION_BYTES + 1))
        }
        assertEquals(
            "ok",
            SubscriptionParser.parse("$reality#${"a".repeat(9000)}\n$reality#ok").single().name,
        )
    }

    @Test
    fun rejectsExcessUniqueProfilesRatherThanReturningAPartialImport() {
        val manyProfiles = (10000..20000).joinToString("\n") { "$endpoint".replace(":443", ":$it") + "?$settings" }
        assertTrue(manyProfiles.length < MAX_SUBSCRIPTION_BYTES)
        assertThrows(IllegalArgumentException::class.java) { SubscriptionParser.parse(manyProfiles) }
    }
}
