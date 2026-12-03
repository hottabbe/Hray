package dev.xrayvpn.profiles

import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionMetadataTest {
    @Test
    fun readsPlainProfileHeadersAndByteCounters() {
        val metadata = parse(
            "profile-title" to "  My plan ",
            "announce" to "Renew before Friday",
            "subscription-userinfo" to "upload=1; DOWNLOAD = 2; total=5000000000; expire=1900000000; other=9",
            "profile-web-page-url" to " https://example.com/account?q=demo#plan ",
            "profile-update-interval" to " 12 ",
        )

        assertEquals(
            SubscriptionMetadata(
                title = "My plan",
                announcement = "Renew before Friday",
                uploadBytes = 1,
                downloadBytes = 2,
                totalBytes = 5_000_000_000L,
                expiresAtEpochSeconds = 1_900_000_000L,
                webPageUrl = "https://example.com/account?q=demo#plan",
                updateIntervalHours = 12,
            ),
            metadata,
        )
    }

    @Test
    fun decodesExplicitUtf8Base64InBothAlphabets() {
        val title = "Мой тариф"
        val announcement = "Hi\r\n!!🌿"
        val metadata = parse(
            "profile-title" to "Base64:${Base64.getEncoder().encodeToString(title.encodeToByteArray())}",
            "announce" to "base64:${Base64.getUrlEncoder().withoutPadding().encodeToString(announcement.encodeToByteArray())}",
        )
        assertEquals(title, metadata.title)
        assertEquals("Hi\n!!🌿", metadata.announcement)
        assertEquals("TWVnYQ", parse("profile-title" to "TWVnYQ").title)
    }

    @Test
    fun ignoresInvalidCountersWithoutDiscardingTheirValidNeighbors() {
        val metadata = parse(
            "subscription-userinfo" to "upload=-1; download=9223372036854775808; total=${Long.MAX_VALUE}; expire=0",
            "profile-update-interval" to "1.5",
        )
        assertNull(metadata.uploadBytes)
        assertNull(metadata.downloadBytes)
        assertEquals(Long.MAX_VALUE, metadata.totalBytes)
        assertEquals(0L, metadata.expiresAtEpochSeconds)
        assertNull(metadata.updateIntervalHours)
        assertNull(parse("subscription-userinfo" to "total=1; TOTAL=2").totalBytes)
        assertNull(parse("subscription-userinfo" to "expire=${Long.MAX_VALUE}").expiresAtEpochSeconds)
        assertNull(parse("profile-update-interval" to "${Long.MAX_VALUE}").updateIntervalHours)
    }

    @Test
    fun dropsInvalidOrOversizedMetadataWithoutLeakingIt() {
        assertEquals(SubscriptionMetadata(), parse(
            "profile-title" to "base64:/w==",
            "announce" to "base64:invalid!!",
            "profile-web-page-url" to "javascript:alert(1)",
        ))
        assertEquals(SubscriptionMetadata(), parse(
            "profile-title" to "x".repeat(257),
            "announce" to "base64:${Base64.getEncoder().encodeToString(ByteArray(4097) { 'x'.code.toByte() })}",
            "subscription-userinfo" to "total=10;".padEnd(4097, ' '),
            "profile-web-page-url" to "https://example.com/${"x".repeat(2048)}",
        ))
        assertEquals(SubscriptionMetadata(), parse(
            "profile-title" to "title\u202E",
            "announce" to "message\u0000",
            "profile-web-page-url" to "https://user:secret@example.com/account",
        ))
        val metadata = SubscriptionMetadata(title = "private-title", webPageUrl = "https://example.com/private-url")
        val details = SubscriptionDetails("private-body", metadata)
        assertFalse(metadata.toString().contains("private"))
        assertFalse(details.toString().contains("private"))
    }

    private fun parse(vararg headers: Pair<String, String>) = SubscriptionMetadataParser.parse(mapOf(*headers)::get)
}
