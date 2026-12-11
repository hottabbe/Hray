package dev.xrayvpn.storage

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationSettingsInstrumentedTest {
    @Test fun missingFieldsDefaultToVisibleAndCanBeSaved() {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val prefsName = "notifications_instrumented_test"
        val prefs = target.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val context = object : ContextWrapper(target) {
            override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = prefs
        }
        try {
            assertTrue(prefs.edit().clear().putBoolean("speed", false).putBoolean("ping", true).commit())
            val store = NotificationSettingsStore(context)
            val legacy = NotificationSettings(speed = false, ping = true)
            assertEquals(legacy, store.read())

            val custom = legacy.copy(showServerName = false, showRoutingMode = false)
            store.write(custom)
            assertEquals(custom, NotificationSettingsStore(context).read())
        } finally {
            target.deleteSharedPreferences(prefsName)
        }
    }
}
