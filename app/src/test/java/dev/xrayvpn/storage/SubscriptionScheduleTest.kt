package dev.xrayvpn.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionScheduleTest {
    @Test fun untimedAndClockRollbackSubscriptionsAreDue() {
        assertTrue(subscriptionRefreshDue(0, 100, 15))
        assertTrue(subscriptionRefreshDue(101, 100, 15))
    }

    @Test fun successfulManualOrAutomaticRefreshStartsANewInterval() {
        assertFalse(subscriptionRefreshDue(1000, 900_999, 15))
        assertTrue(subscriptionRefreshDue(1000, 901_000, 15))
    }

    @Test fun validSettingsEnforceIntervalBounds() {
        assertFalse(SubscriptionScheduleSettings().enabled)
        assertEquals(1440, SubscriptionScheduleSettings().intervalMinutes)
        assertEquals(10080, SubscriptionScheduleSettings(true, 10080).intervalMinutes)
        assertThrows(IllegalArgumentException::class.java) { SubscriptionScheduleSettings(true, 14) }
        assertThrows(IllegalArgumentException::class.java) { SubscriptionScheduleSettings(true, 10081) }
    }
}
