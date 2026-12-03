package dev.xrayvpn.profiles

import android.net.Uri
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionFetcherInstrumentedTest {
    @Test
    fun fetchesPublicHttpsBodyOnAndroid() {
        // Exercise Android's real HTTPS implementation without a subscription or device ID.
        val body = SubscriptionFetcher.fetch("https://example.com/")

        assertTrue("Expected the public example.com page", body.contains("<title>Example Domain</title>"))
    }

    @Test
    fun downloadsAndParsesSyntheticProfile() {
        val link = "vless://123e4567-e89b-12d3-a456-426614174000@edge.example:443" +
            "?type=xhttp&security=tls&extra=%7B%20%7D#fixture"
        val encoded = Base64.getEncoder().encodeToString(link.encodeToByteArray())
        val body = SubscriptionFetcher.fetch("https://httpbin.org/base64/${Uri.encode(encoded)}")

        val profile = SubscriptionParser.parse(body).single()
        assertEquals("fixture", profile.name)
        assertEquals(VlessTransport.XHTTP, profile.transport)
    }

    @Test
    fun reportsHwidRequirementBeforeParsingServerResponse() {
        val error = assertThrows(FetchFailure::class.java) {
            SubscriptionFetcher.fetch("https://httpbin.org/response-headers?x-hwid-not-supported=true&x-hwid-limit=true")
        }

        assertEquals(FetchProblem.DeviceIdRequired, error.problem)
    }
}
