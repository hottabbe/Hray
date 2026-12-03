package dev.xrayvpn.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersionCompareTest {
    @Test
    fun detectsNewerPatchAndMinorVersions() {
        assertTrue(isNewerVersion("v0.9.10", "0.9.9"))
        assertTrue(isNewerVersion("v0.10.0", "0.9.9"))
        assertTrue(isNewerVersion("v1.0.0", "0.99.99"))
    }

    @Test
    fun ignoresSameAndOlderVersions() {
        assertFalse(isNewerVersion("v0.9.9", "0.9.9"))
        assertFalse(isNewerVersion("v0.9.8", "0.9.9"))
        assertFalse(isNewerVersion("v0.9.9", "0.9.10"))
    }

    @Test
    fun differentSuffixOnSameNumbersIsAnUpdate() {
        assertTrue(isNewerVersion("v0.9.9", "0.9.9-ui-test"))
        assertTrue(isNewerVersion("v0.9.9-ui-test.2", "0.9.9-ui-test"))
    }

    @Test
    fun handlesMissingSegmentsAndVPrefix() {
        assertTrue(isNewerVersion("v1.2", "1.1.9"))
        assertFalse(isNewerVersion("1.2", "1.2.0"))
    }
}
