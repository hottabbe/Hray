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
        } catch (_: UnsupportedXhttp) {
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
        assertThrows(UnsupportedXhttp::class.java) { ChimeraSettings.read(parsed) }
        assertThrows(IllegalArgumentException::class.java) {
            ChimeraSettings(route12 = Route12Settings(sni = "max.ru", key = key), allowTls13 = true)
        }
    }

    @Test
    fun subscriptionParserKeepsRoute12ProfileAndId() {
        fun body(extra: String = "") = """
            {"outbounds":[{"tag":"proxy","protocol":"vless",
              "settings":{"vnext":[{"address":"entry.test","port":443,
                "users":[{"id":"00000000-0000-4000-8000-000000000001","encryption":"none"}]}]},
              "streamSettings":{"network":"chimera","security":"tls",
                "tlsSettings":{"serverName":"entry.test","fingerprint":"yandex","alpn":["h2"]},
                "chimeraSettings":{"host":"entry.test","path":"/api/stream/","token":"relay-token",
                  "route12":{"sni":"max.ru","key":"$key"}$extra}}}]}
        """.trimIndent()
        val profile = SubscriptionParser.parse(body()).single()
        assertEquals("max.ru", profile.chimeraSettings?.route12?.sni)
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
        val changed = SubscriptionParser.parse(
            body("").replace("\"sni\":\"max.ru\"", "\"sni\":\"vk.ru\""),
        ).single()
        assertNotEquals(profile.id, changed.id)
        assertTrue(SubscriptionParser.parse(
            body().replace("\"token\":\"relay-token\",", "\"token\":\"relay-token\",\"tls13\":true,"),
        ).isEmpty())
    }
}
