package dev.xrayvpn.profiles

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionFetcherTest {
    @Test
    fun sendsDeviceIdOnlyToTheOriginalHttpsOrigin() {
        val origin = SubscriptionFetcher.httpsTarget("https://example.org/sub")
        val id = "test-device-12345"
        assertEquals(id, SubscriptionFetcher.deviceIdHeader(origin, SubscriptionFetcher.httpsTarget("https://EXAMPLE.ORG:443/next"), id))
        assertNull(SubscriptionFetcher.deviceIdHeader(origin, SubscriptionFetcher.httpsTarget("https://cdn.example.org/next"), id))
        assertNull(SubscriptionFetcher.deviceIdHeader(origin, SubscriptionFetcher.httpsTarget("https://example.org:8443/next"), id))
        assertNull(SubscriptionFetcher.deviceIdHeader(origin, origin, null))
        assertNull(SubscriptionFetcher.deviceIdHeader(origin, origin, "invalid\nheader"))
    }

    @Test
    fun missingDeviceIdTakesPrecedenceOverGenericDeviceLimit() {
        val fields = mapOf("x-hwid-not-supported" to "true", "x-hwid-limit" to "true")
        assertEquals(FetchProblem.DeviceIdRequired, SubscriptionFetcher.deviceProblem(fields::get))
        assertEquals(FetchProblem.DeviceLimit, SubscriptionFetcher.deviceProblem(mapOf("x-hwid-max-devices-reached" to "TRUE")::get))
        assertNull(SubscriptionFetcher.deviceProblem(mapOf("x-hwid-active" to "true")::get))
    }

    @Test
    fun acceptsGzipAndLimitsDecompressedBody() {
        fun compressed(bytes: ByteArray): ByteArrayInputStream {
            val output = ByteArrayOutputStream()
            GZIPOutputStream(output).use { it.write(bytes) }
            return ByteArrayInputStream(output.toByteArray())
        }
        assertEquals("Узел", SubscriptionFetcher.readEncodedBody(compressed("Узел".toByteArray()), "gzip"))
        val error = assertThrows(FetchFailure::class.java) {
            SubscriptionFetcher.readEncodedBody(compressed(ByteArray(MAX_SUBSCRIPTION_BYTES + 1)), "gzip")
        }
        assertEquals(FetchProblem.Size, error.problem)
    }

    @Test
    fun followsHttpsRedirectsWithoutCarryingOriginalQueryToAnotherOrigin() {
        val origin = SubscriptionFetcher.httpsTarget("https://example.com/path/sub?token=original")
        assertEquals(
            "https://example.com/path/sub?token=new",
            SubscriptionFetcher.redirectTarget(origin, "?token=new").toString(),
        )
        assertEquals(
            "https://EXAMPLE.COM:443/updated",
            SubscriptionFetcher.redirectTarget(origin, "//EXAMPLE.COM:443/updated").toString(),
        )
        assertEquals(
            "https://example.com/path/next",
            SubscriptionFetcher.redirectTarget(origin, "next").toString(),
        )
        assertEquals(
            "https://cdn.example:8443/list",
            SubscriptionFetcher.redirectTarget(origin, "//cdn.example:8443/list").toString(),
        )
        for (location in listOf(null, "", "http://example.com/next",
            "//user:secret@example.com/path", "/next#secret")) {
            val error = assertThrows(IOException::class.java) {
                SubscriptionFetcher.redirectTarget(origin, location)
            }
            assertNull(error.cause)
            assertFalse(error.toString().contains("example.com"))
            assertFalse(error.toString().contains("secret"))
        }
    }

    @Test
    fun rejectsAmbiguousOrInsecureUrlsWithoutLeakingThem() {
        for (url in listOf("http://example.com/secret", "file:///secret", "https://user:secret@example.com/",
            "https://example.com/#secret", "https://example.com:65536/secret", "https://example.com:/secret",
            "https://example.com/secret%zz", "https://[fe80::1%25wlan0]/secret")) {
            val error = assertThrows(IOException::class.java) { SubscriptionFetcher.fetch(url) }
            assertFalse(error.toString().contains("secret"))
            assertFalse(error.toString().contains("example.com"))
            assertNull(error.cause)
        }
    }

    @Test
    fun blocksNonPublicAddressRanges() {
        for (host in listOf("0.0.0.0", "127.0.0.1", "10.0.0.1", "100.64.0.1", "169.254.169.254",
            "172.16.0.1", "192.168.1.1", "192.0.2.1", "198.18.1.1", "224.0.0.1", "::1", "fc00::1",
            "fe80::1", "::ffff:192.168.1.1", "2001:db8::1", "2002:7f00:1::1")) {
            assertFalse(host, SubscriptionFetcher.isPublicAddress(InetAddress.getByName(host)))
        }
        assertTrue(SubscriptionFetcher.isPublicAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(SubscriptionFetcher.isPublicAddress(InetAddress.getByName("2606:4700::1111")))
        val error = assertThrows(IOException::class.java) {
            SubscriptionFetcher.fetch("https://127.0.0.1/secret")
        }
        assertEquals("Subscription destination is not public.", error.message)
    }

    @Test
    fun enforcesLimitWhileStreamingAndRequiresUtf8() {
        val exact = ByteArray(MAX_SUBSCRIPTION_BYTES) { 'x'.code.toByte() }
        assertEquals(exact.size, SubscriptionFetcher.readBody(ByteArrayInputStream(exact)).length)
        val tooLarge = exact.copyOf(exact.size + 1)
        assertThrows(IOException::class.java) { SubscriptionFetcher.readBody(ByteArrayInputStream(tooLarge)) }
        assertThrows(IOException::class.java) {
            SubscriptionFetcher.readBody(ByteArrayInputStream(byteArrayOf(0xC0.toByte(), 0x80.toByte())))
        }
        assertEquals("Узел", SubscriptionFetcher.readBody(ByteArrayInputStream("Узел".toByteArray(Charsets.UTF_8))))
    }
}
