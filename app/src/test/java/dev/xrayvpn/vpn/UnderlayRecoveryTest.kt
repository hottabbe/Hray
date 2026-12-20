package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnderlayRecoveryTest {
    @Test fun repeatedSignalUpdatesDoNotPostponeTheHandoff() {
        val selection = UnderlaySelection<String>()
        assertTrue(selection.update("cell", false))
        assertEquals("cell", selection.settle())
        assertTrue(selection.update("wifi", true))
        repeat(30) { assertFalse(selection.update("wifi", true)) }
        assertTrue(selection.update("wifi", false))
        assertTrue(selection.pending)
        assertEquals("wifi", selection.settle())
        assertTrue(selection.update("cell", false))
        assertTrue(selection.update("wifi", false))
        assertFalse(selection.pending)
        assertTrue(selection.update(null, false))
        assertNull(selection.settle())
    }

    @Test fun appliesLatestSettledNetworkAfterCooldownAndBusyWorker() {
        val recovery = UnderlayRecovery<String>(2500)
        recovery.select("cell")
        assertNull(recovery.delayMs(0))
        recovery.select("wifi")
        assertEquals("wifi", recovery.start(100))
        recovery.select("cell")
        assertNull(recovery.delayMs(300))
        recovery.finish("wifi", skipped = false, SwitchResult.Committed)
        assertEquals(2000L, recovery.delayMs(600))
        recovery.select("wifi2")
        assertEquals(100L, recovery.delayMs(2500))
        assertEquals("wifi2", recovery.start(2600))
        recovery.select("cell")
        recovery.finish("wifi2", skipped = false, SwitchResult.RolledBack)
        assertEquals("cell", recovery.start(5500))
        recovery.finish("cell", skipped = false, SwitchResult.Committed)
        assertNull(recovery.delayMs(9000))
    }

    @Test fun cancelsLostOrSupersededTargetsAndBoundsResolverRetry() {
        val recovery = UnderlayRecovery<String>(2500)
        recovery.select("cell")
        recovery.select("wifi")
        recovery.start(0)
        recovery.select(null)
        recovery.finish("wifi", skipped = true, null)
        assertNull(recovery.delayMs(5000))
        recovery.select("cell")
        assertNull(recovery.delayMs(5000))
        recovery.select("wifi")
        recovery.start(5000)
        recovery.finish("wifi", skipped = false, null)
        assertEquals(1500L, recovery.delayMs(6000))
        recovery.start(7500)
        recovery.finish("wifi", skipped = false, null)
        assertNull(recovery.delayMs(10500))
        recovery.select("cell2")
        assertEquals("cell2", recovery.start(11000))
    }
}
