package dev.xrayvpn.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SubscriptionDeviceIdTest {
    @Test
    fun legacyDerivationKeepsTheExistingServerIdentity() {
        assertEquals(
            "d6b8fd83c690a002e0352ba8cadf6c25530c0593222e8fafea9c06e8f3160220",
            subscriptionDeviceId("seed", "https://example.com/sub", HwidFormat.LEGACY_HEX),
        )
    }

    @Test
    fun compactIdentityFitsTypicalTelegramButtonsAndIsScopedToInstallAndUrl() {
        fun id(seed: String = "seed", url: String = "https://example.com/sub") =
            subscriptionDeviceId(seed, url, HwidFormat.COMPACT_UUID)
        val value = id()
        assertEquals(36, value.length)
        assertTrue(("delete_device_" + value).encodeToByteArray().size <= 64)
        val parsed = UUID.fromString(value)
        assertEquals(8, parsed.version())
        assertEquals(2, parsed.variant())
        assertEquals(value, id())
        assertNotEquals(value, id(seed = "another seed"))
        assertNotEquals(value, id(url = "https://example.com/sub/"))
    }
}
