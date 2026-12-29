package dev.xrayvpn.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    private val hour = 60L * 60L * 1000L

    @Test fun attemptsAreRateLimitedIncludingFailures() {
        val lastAttempt = 10 * hour
        assertFalse(UpdatePolicy.shouldCheckNow(true, lastAttempt, lastAttempt + 59 * 60_000L))
        assertTrue(UpdatePolicy.shouldCheckNow(true, lastAttempt, lastAttempt + hour))
        assertTrue(UpdatePolicy.shouldCheckNow(true, 0L, lastAttempt))
        assertFalse(UpdatePolicy.shouldCheckNow(false, 0L, lastAttempt))
    }

    @Test fun prefetchSkipsExistingAndDisabledUpdates() {
        assertTrue(UpdatePolicy.shouldPrefetch(true, "v1.3.0", null))
        assertTrue(UpdatePolicy.shouldPrefetch(true, "v1.3.0", "v1.2.4"))
        assertFalse(UpdatePolicy.shouldPrefetch(true, "v1.3.0", "v1.3.0"))
        assertFalse(UpdatePolicy.shouldPrefetch(false, "v1.3.0", null))
        assertFalse(UpdatePolicy.shouldPrefetch(true, null, null))
    }

    @Test fun workerAcceptsOnlyBoundedReleaseTags() {
        assertTrue(UpdatePolicy.validTag("v1.2.4-preview.1"))
        assertTrue(UpdatePolicy.validTag("v26.12.22"))
        assertFalse(UpdatePolicy.validTag(""))
        assertFalse(UpdatePolicy.validTag("../../apk"))
        assertFalse(UpdatePolicy.validTag("v1 /2"))
        assertFalse(UpdatePolicy.validTag("v".repeat(65)))
    }
}
