package dev.xrayvpn.storage

import dev.xrayvpn.profiles.SubscriptionMetadata
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SavedSubscriptionJsonInstrumentedTest {
    @Test
    fun acceptsOldRowsAndLeavesTheirWireFormatIntact() {
        val row = JSONObject("""{"id":"id","url":"https://example.com/sub","body":"sample"}""")
        val source = SavedSubscriptionJson.decode(row)
        assertEquals("sample", source.body)
        assertFalse(source.bindDevice)
        assertFalse(source.nodesOnly)
        assertEquals(HwidFormat.LEGACY_HEX, source.hwidFormat)
        assertEquals(SubscriptionMetadata(), source.metadata)
        assertFalse(SavedSubscriptionJson.encode(source).has("metadata"))
        assertFalse(SavedSubscriptionJson.encode(source).has("hwidFormat"))
    }

    @Test
    fun preservesDeviceIdFormatOnResaveForBoundSubscriptions() {
        val old = SavedSubscriptionJson.decode(
            JSONObject("""{"id":"id","url":"https://example.com/sub","body":"sample","bindDevice":true}"""),
        )
        assertEquals(HwidFormat.LEGACY_HEX, old.hwidFormat)
        val fresh = SavedSubscription(
            "id", old.url, old.body, bindDevice = true, hwidFormat = HwidFormat.COMPACT_UUID, nodesOnly = true,
        )
        val restored = SavedSubscriptionJson.decode(JSONObject(SavedSubscriptionJson.encode(fresh).toString()))
        assertEquals(true, restored.nodesOnly)
        assertEquals(HwidFormat.COMPACT_UUID, restored.hwidFormat)
        assertEquals(
            subscriptionDeviceId("seed", fresh.url, fresh.hwidFormat),
            subscriptionDeviceId("seed", restored.url, restored.hwidFormat),
        )
    }

    @Test
    fun roundTripsMetadataAsPartOfTheEncryptedPayload() {
        // The store encrypts this entire JSON document. Exercise its codec without touching app data.
        val metadata = SubscriptionMetadata(
            title = "base64:literal",
            announcement = "line one\nline two",
            uploadBytes = Long.MAX_VALUE,
            downloadBytes = 0,
            totalBytes = 5_000_000_000L,
            expiresAtEpochSeconds = 1_900_000_000L,
            webPageUrl = "https://example.com/account?token=synthetic",
            updateIntervalHours = 12,
        )
        val source = SavedSubscription("id", "https://example.com/sub", "sample", true, metadata)
        val restored = SavedSubscriptionJson.decode(JSONObject(SavedSubscriptionJson.encode(source).toString()))
        assertEquals(source.id, restored.id)
        assertEquals(source.url, restored.url)
        assertEquals(source.body, restored.body)
        assertEquals(source.bindDevice, restored.bindDevice)
        assertEquals(metadata, restored.metadata)
    }

    @Test
    fun ignoresMalformedMetadataWithoutLosingSubscription() {
        val row = JSONObject(
            """{"id":"id","url":"https://example.com/sub","body":"sample","metadata":{
                "title":true,"uploadBytes":1.5,"downloadBytes":-2,"totalBytes":"123","updateIntervalHours":12,
                "webPageUrl":"https://user:secret@example.com"}}""",
        )
        assertEquals("sample", SavedSubscriptionJson.decode(row).body)
        assertEquals(SubscriptionMetadata(updateIntervalHours = 12), SavedSubscriptionJson.decode(row).metadata)
    }
}
