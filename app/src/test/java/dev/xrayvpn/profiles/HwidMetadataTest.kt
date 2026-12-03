package dev.xrayvpn.profiles

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Test

class HwidMetadataTest {
    private val origin = SubscriptionFetcher.httpsTarget("https://example.org/sub")
    private val id = "a".repeat(64) // Shape of the existing generated ID.

    @Test
    fun sendsOnlyDocumentedDeviceHeadersToTheOriginalOrigin() {
        val metadata = HwidMetadata(osVersion = "  15\t ", deviceModel = " Pixel  \t 8 Pro ")
        val target = SubscriptionFetcher.redirectTarget(origin, "//EXAMPLE.ORG:443/next")
        assertEquals(
            mapOf("x-hwid" to id, "x-device-os" to "Android", "x-ver-os" to "15", "x-device-model" to "Pixel 8 Pro"),
            SubscriptionFetcher.deviceHeaders(origin, target, id, metadata),
        )
        assertEquals(mapOf("x-hwid" to id), SubscriptionFetcher.deviceHeaders(origin, target, id, null))
    }

    @Test
    fun omitsAllDeviceHeadersWithoutAValidOptInOrOnAnotherOrigin() {
        val metadata = HwidMetadata(osVersion = "15", deviceModel = "Pixel 8")
        for (deviceId in listOf(null, "", "short", "a".repeat(65), "invalid\r\nhwid")) {
            assertEquals(emptyMap<String, String>(), SubscriptionFetcher.deviceHeaders(origin, origin, deviceId, metadata))
        }
        for (target in listOf("https://cdn.example.org/next", "https://example.org:8443/", "http://example.org:443/")) {
            assertEquals(emptyMap<String, String>(), SubscriptionFetcher.deviceHeaders(origin, URI(target), id, metadata))
        }
    }

    @Test
    fun emitsBoundedAsciiAndOmitsBlankOrControlContainingFields() {
        val metadata = HwidMetadata(osVersion = "1".repeat(128), deviceModel = "Pixel\u00a0${"X".repeat(128)}")
        assertEquals(
            mapOf("x-device-os" to "Android", "x-ver-os" to "1".repeat(32), "x-device-model" to "Pixel ${"X".repeat(58)}"),
            metadata.headers(),
        )
        assertEquals(
            mapOf("x-device-os" to "Android"),
            HwidMetadata(osVersion = " \t\u00a0 ", deviceModel = "Pixel\r\nInjected: header").headers(),
        )
    }
}
