package dev.xrayvpn.storage

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.provider.Settings
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionDeviceBindingInstrumentedTest {
    @Test
    fun preservesTheExactLegacyAndCompactIdsWhenMigratingSavedSubscriptions() = withStore { context, prefs ->
        val url = "https://example.com/sub"
        val seed = "original-installation"
        assertTrue(prefs.edit().putString("seed", seed).commit())
        val oldRows = HwidFormat.entries.map { format ->
            SavedSubscription(format.name, url, "cached", bindDevice = true, hwidFormat = format)
        }
        val store = SubscriptionStore(context)
        store.write(oldRows)
        val migratedRows = SubscriptionStore(context).read().map { old ->
            val originalId = subscriptionDeviceId(seed, old.url, old.hwidFormat)
            assertEquals(originalId, store.deviceIdForRefresh(old))
            SavedSubscription(
                old.id, old.url, old.body, bindDevice = true, hwidFormat = old.hwidFormat,
                boundDeviceId = originalId,
            )
        }
        store.write(migratedRows)

        assertTrue(prefs.edit().putString("seed", "different-installation").commit())
        val reopened = SubscriptionStore(context)
        for (row in reopened.read()) {
            assertEquals(subscriptionDeviceId(seed, url, row.hwidFormat), reopened.deviceIdForRefresh(row))
            assertNotEquals(subscriptionDeviceId("different-installation", url, row.hwidFormat), row.boundDeviceId)
        }
    }

    @Test
    fun newBindingsUseAndroidIdAndSurviveLossOfAppPreferences() = withStore { context, prefs ->
        val url = "https://example.com/sub"
        val format = HwidFormat.COMPACT_UUID
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        assertTrue(!androidId.isNullOrBlank())
        val expected = subscriptionDeviceId("android-id:$androidId", url, format)

        assertTrue(prefs.edit().putString("seed", "legacy-installation")
            .putString("newBindingSeed", "previous-installation").commit())
        assertEquals(expected, SubscriptionStore(context).deviceIdForImport(url, format))

        assertTrue(prefs.edit().clear().commit())
        val reopened = SubscriptionStore(context)
        assertEquals(expected, reopened.deviceIdForImport(url, format))
        assertNotEquals(expected, reopened.deviceIdForImport("$url/other", format))
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun newImportsCannotSupplyAReplacementHwidForAnOlderSubscriptionWithALostSeed() = withStore { context, prefs ->
        val url = "https://example.com/sub"
        val old = SavedSubscription("old", url, "cached", bindDevice = true)
        val store = SubscriptionStore(context)
        assertThrows(MissingSubscriptionDeviceId::class.java) { store.deviceIdForRefresh(old) }
        val first = store.deviceIdForImport(url, HwidFormat.COMPACT_UUID)
        val reopened = SubscriptionStore(context)
        assertEquals(first, reopened.deviceIdForImport(url, HwidFormat.COMPACT_UUID))
        assertThrows(MissingSubscriptionDeviceId::class.java) { reopened.deviceIdForRefresh(old) }
        assertNull(prefs.getString("seed", null))
        assertNull(reopened.deviceIdForRefresh(SavedSubscription("unbound", url, "cached")))
    }

    @Test
    fun usesTheSuppliedOriginalIdOnlyForAnUnrecoverableBinding() = withStore { context, prefs ->
        val url = "https://example.com/sub"
        val store = SubscriptionStore(context)
        for (format in HwidFormat.entries) {
            val old = SavedSubscription(format.name, url, "cached", bindDevice = true, hwidFormat = format)
            val original = subscriptionDeviceId("lost-seed", url, format)
            assertThrows(MissingSubscriptionDeviceId::class.java) {
                store.deviceIdForRefresh(old, "not-an-original-id")
            }
            assertEquals(original, store.deviceIdForRefresh(old, original))
            val recovered = SavedSubscription(
                old.id, old.url, "refreshed", bindDevice = true, hwidFormat = format, boundDeviceId = original,
            )
            store.write(listOf(recovered))
            val reopened = SubscriptionStore(context)
            assertEquals(original, reopened.deviceIdForRefresh(reopened.read().single()))
            assertEquals(original, reopened.deviceIdForRefresh(reopened.read().single(), "not-an-original-id"))
        }
        assertNull(prefs.getString("seed", null))
    }

    private fun withStore(test: (Context, SharedPreferences) -> Unit) {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "subscription_test_${UUID.randomUUID()}"
        val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val directory = File(app.cacheDir, name)
        check(directory.mkdir())
        val context = object : ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = directory
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
        }
        try {
            test(context, prefs)
        } finally {
            app.deleteSharedPreferences(name)
            directory.deleteRecursively()
        }
    }
}
