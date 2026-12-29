package dev.xrayvpn.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class Route12SettingsTest {
    private val key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    private val pin = "0000000000000000000000000000000000000000000000000000000000000000"

    private fun settings(json: String): ChimeraSettings? {
        val parsed = StrictSubscriptionJson.read("""{"route12":$json}""") as StrictSubscriptionJson.Object
        return try {
            ChimeraSettings.read(parsed)
        } catch (_: UnsupportedChimera) {
            null
        }
    }

    @Test
    fun readsRoute12AndKeepsItInSignature() {
        val parsed = settings(
            """{"version":1,"sni":"max.ru","key":"$key","spkiSha256":["$pin"],"direct":"full-or-resume","offer":"browser"}""",
        )
        val route = requireNotNull(parsed?.route12)
        assertEquals(1, route.version)
        assertEquals("max.ru", route.sni)
        assertEquals(key, route.key)
        assertEquals(listOf(pin), route.spkiSha256)
        assertEquals("full-or-resume", route.direct)
        assertEquals("browser", route.offer)
        assertFalse(requireNotNull(parsed).isEmpty)
        val other = requireNotNull(settings("""{"sni":"vk.ru","key":"$key"}""")?.route12)
        assertNotEquals(route.signature(), other.signature())
        assertNotEquals(requireNotNull(parsed).signature(), requireNotNull(settings("""{"sni":"vk.ru","key":"$key"}""")?.signature()))
    }

    @Test
    fun defaultsAndNoTls13Offer() {
        val parsed = settings("""{"sni":"max.ru","key":"$key","offer":"no-1.3-offer"}""")
        val route = requireNotNull(parsed?.route12)
        assertEquals("full-or-resume", route.direct)
        assertEquals(1, route.version)
        assertEquals("no-1.3-offer", route.offer)
        assertTrue(requireNotNull(parsed).wireFields().containsKey("route12"))
        val fields = route.toJsonFields()
        assertEquals(1, fields["version"])
        assertEquals("max.ru", fields["sni"])
        assertEquals(key, fields["key"])
        assertEquals("full-or-resume", fields["direct"])
        assertEquals("no-1.3-offer", fields["offer"])
        assertFalse(fields.containsKey("spkiSha256"))
    }

    @Test
    fun rejectsInvalidRoute12AndTls13Combination() {
        assertNull(settings("""{"sni":"155.212.204.5","key":"$key"}"""))
        assertNull(settings("""{"sni":"max.ru.","key":"$key"}"""))
        assertNull(settings("""{"sni":"max.ru","key":"short"}"""))
        assertNull(settings("""{"sni":"max.ru","key":"$key","direct":"resume-only"}"""))
        assertNull(settings("""{"sni":"max.ru","key":"$key","offer":"tls13"}"""))
        assertNull(settings("""{"sni":"max.ru","key":"$key","unknown":true}"""))
        assertNull(settings("""{"version":2,"sni":"max.ru","key":"$key"}"""))
        assertNull(settings("""{"sni":"max.ru","key":"$key","spkiSha256":["bad"]}"""))
        val parsed = StrictSubscriptionJson.read(
            """{"route12":{"sni":"max.ru","key":"$key"},"tls13":true}""",
        ) as StrictSubscriptionJson.Object
        assertThrows(UnsupportedChimera::class.java) { ChimeraSettings.read(parsed) }
        assertThrows(IllegalArgumentException::class.java) {
            ChimeraSettings(route12 = Route12Settings(sni = "max.ru", key = key), allowTls13 = true)
        }
    }

    @Test
    fun dedicatedTls13RequiresFullHandshakeAndMatchingNames() {
        val body = """
            {"outbounds":[{"tag":"proxy","protocol":"vless",
              "settings":{"address":"entry.test","port":443,
                "id":"00000000-0000-4000-8000-000000000001","encryption":"none"},
              "streamSettings":{"network":"chimera","security":"tls",
                "tlsSettings":{"serverName":"entry.test"},
                "chimeraSettings":{"host":"entry.test:443","token":"test-only","trafficProfile":"max-feed",
                  "route12":{"sni":"entry.test","key":"$key","direct":"tls13-full"}}}}]}
        """.trimIndent()
        val profile = SubscriptionParser.parse(body).single()
        val settings = requireNotNull(profile.chimeraSettings)
        assertTrue(profile.alpn.isEmpty() && profile.fingerprint.isEmpty())
        assertTrue(settings.allowTls13 && settings.tls13Tunnel)
        assertFalse(settings.enableSessionResumption)
        assertFalse(requireNotNull(settings.route12).toJsonFields().containsKey("offer"))
        assertEquals(ChimeraTrafficProfile.MAX_FEED, settings.trafficProfile)
        assertFalse(profile.canShareLink)
        fun tls(values: String) = body.replace("\"tlsSettings\":{", "\"tlsSettings\":{$values,")
        val explicit = tls(""""minVersion":"1.3","maxVersion":"1.3","enableSessionResumption":false""")
            .replace("\"token\":", "\"tls13\":true,\"token\":")
        assertEquals(profile.id, SubscriptionParser.parse(explicit).single().id)
        for (invalid in listOf(
            tls(""""enableSessionResumption":true"""), tls(""""minVersion":"1.2""""),
            tls(""""alpn":["h2"]"""), tls(""""fingerprint":"yandex""""), tls(""""allowInsecure":true"""),
            body.replace("test-only", ""), body.replace("entry.test:443", "other.test"),
            body.replace("sni\":\"entry", "sni\":\"other"), body.replace("serverName\":\"entry", "serverName\":\"other"),
            body.replace("\"direct\":", "\"offer\":\"browser\",\"direct\":"),
            body.replace("\"direct\":", "\"bootstrapPort\":8443,\"direct\":"),
            body.replace("\"token\":", "\"tls13\":false,\"token\":"),
            body.replace("\"token\":", "\"tls13Tunnel\":true,\"token\":"),
        )) assertTrue(SubscriptionParser.parse(invalid).isEmpty())
    }

    @Test
    fun resumeOnlyRequiresASeparatePortTicketsAndOneVerifiedName() {
        val body = """
            {"outbounds":[{"tag":"proxy","protocol":"vless",
              "settings":{"address":"entry.test","port":443,
                "id":"00000000-0000-4000-8000-000000000001","encryption":"none"},
              "streamSettings":{"network":"chimera","security":"tls",
                "tlsSettings":{"serverName":"entry.test","enableSessionResumption":true},
                "chimeraSettings":{"host":"entry.test:443","path":"/stream/",
                  "route12":{"sni":"entry.test","key":"$key","direct":"resume-only",
                    "bootstrapPort":8443,"ticketMaxUses":4,"ticketMaxAgeSeconds":240}}}}]}
        """.trimIndent()
        val profile = SubscriptionParser.parse(body).single()
        val route = requireNotNull(profile.chimeraSettings?.route12)
        assertEquals(8443, route.toJsonFields()["bootstrapPort"])
        assertEquals(4, route.toJsonFields()["ticketMaxUses"])
        assertEquals(240, route.toJsonFields()["ticketMaxAgeSeconds"])
        assertFalse(profile.canShareLink)
        // Programmatic profiles also pass through this check on export.
        for (host in listOf("entry.test:", "entry.test:65536", "entry.test:443:443", "entry.test:443@other.test")) {
            assertFalse(route.acceptsEndpoint(443, "entry.test", host))
        }
        for ((key, replacement) in listOf(
            "8443" to "8444", "Uses\":4" to "Uses\":1", "Seconds\":240" to "Seconds\":1",
        )) {
            assertNotEquals(profile.id, SubscriptionParser.parse(body.replace(key, replacement)).single().id)
        }
        for ((key, replacement) in listOf(
            "8443" to "443", "8443" to "0", "8443" to "65536", "8443" to "\"8443\"",
            "Uses\":4" to "Uses\":-1", "Uses\":4" to "Uses\":null", "Seconds\":240" to "Seconds\":604801",
            "true" to "false", "entry.test:443" to "other.test", "sni\":\"entry" to "sni\":\"other",
            "serverName\":\"entry" to "serverName\":\"other", "resume-only" to "full-or-resume",
        )) {
            assertTrue("$key -> $replacement", SubscriptionParser.parse(body.replace(key, replacement)).isEmpty())
        }
    }

    @Test
    fun subscriptionParserKeepsRoute12ProfileAndId() {
        fun body(sni: String = "site.test", policy: String = "") = """
            {"outbounds":[{"tag":"proxy","protocol":"vless",
              "settings":{"vnext":[{"address":"entry.test","port":443,
                "users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]},
              "streamSettings":{"network":"chimera","security":"tls",
                "tlsSettings":{"serverName":"entry.test","fingerprint":"yandex","alpn":["h2"]},
                "chimeraSettings":{"host":"entry.test","path":"/api/stream/","token":"relay-token",
                  "route12":{"sni":"$sni","key":"$key"$policy}}}}]}
        """.trimIndent()
        val profile = SubscriptionParser.parse(body()).single()
        assertEquals("site.test", profile.chimeraSettings?.route12?.sni)
        assertFalse(profile.canShareLink)
        fun withResumption(value: String) = SubscriptionParser.parse(
            body().replace("\"tlsSettings\":{", "\"tlsSettings\":{\"enableSessionResumption\":$value,"),
        )
        assertTrue(requireNotNull(profile.chimeraSettings).enableSessionResumption)
        assertEquals(profile.id, withResumption("true").single().id)
        val noTickets = withResumption("false").single()
        assertFalse(requireNotNull(noTickets.chimeraSettings).enableSessionResumption)
        assertNotEquals(profile.id, noTickets.id)
        assertTrue(withResumption("\"false\"").isEmpty())
        assertTrue(withResumption("null").isEmpty())
        fun bind(value: String) = body("entry.test", ""","requireSameName":$value""")
        val bound = SubscriptionParser.parse(bind("true")).single()
        assertNotEquals(bound.id, SubscriptionParser.parse(bind("false")).single().id)
        assertTrue(SubscriptionParser.parse(bind("\"true\"")).isEmpty())
        assertTrue(SubscriptionParser.parse(bind("true").replace("sni\":\"entry", "sni\":\"other")).isEmpty())
        val changed = SubscriptionParser.parse(body("other.test")).single()
        assertNotEquals(profile.id, changed.id)
        assertTrue(SubscriptionParser.parse(
            body().replace("\"token\":\"relay-token\",", "\"token\":\"relay-token\",\"tls13\":true,"),
        ).isEmpty())
    }
}
