package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TunnelJournalTest {
    @Test
    fun captureIsOptInAndDisablingStopsCollectionWithoutDiscardingEntries() {
        val journal = TunnelJournalStore { 17L }
        val event = TunnelJournalEvent.StatusChanged(TunnelStatus.Starting)

        journal.record(event)
        assertFalse(journal.state.value.capturing)
        assertTrue(journal.state.value.entries.isEmpty())

        journal.setCapturing(true)
        journal.record(event)
        journal.setCapturing(true)
        assertEquals(event, journal.state.value.entries.single().event)

        journal.setCapturing(false)
        journal.record(event)
        journal.setCapturing(true)
        assertEquals(listOf(event, TunnelJournalEvent.CaptureStopped), journal.state.value.entries.map { it.event })
    }

    @Test
    fun ringDropsOldestEntriesAndKeepsNondecreasingTimes() {
        var elapsed = 0L
        val journal = TunnelJournalStore { elapsed }
        journal.setCapturing(true)
        repeat(260) {
            journal.record(TunnelJournalEvent.StatusChanged(TunnelStatus.Active))
            elapsed++
        }
        elapsed = 1L
        journal.record(TunnelJournalEvent.StatusChanged(TunnelStatus.Stopping))

        val entries = journal.state.value.entries
        assertEquals(256, entries.size)
        assertEquals(5L, entries.first().elapsedMillis)
        assertEquals(259L, entries.last().elapsedMillis)
        assertTrue(entries.zipWithNext().all { (a, b) -> a.elapsedMillis <= b.elapsedMillis })
    }

    @Test
    fun editsChangeTheLiveJournalButNotAnExportSnapshot() {
        var elapsed = 23L
        val journal = TunnelJournalStore { elapsed++ }
        journal.setCapturing(true)
        journal.record(TunnelJournalEvent.StatusChanged(TunnelStatus.Starting))
        journal.record(TunnelJournalEvent.UserMarkedDelay)
        journal.record(TunnelJournalEvent.StartFinished(TunnelStartOutcome.Started, 80))
        journal.record(TunnelJournalEvent.SwitchFinished(SwitchResult.RolledBack, 140))

        val removedId = journal.state.value.entries.first().id
        journal.remove(removedId)
        val snapshot = journal.state.value
        assertEquals(
            "+24 ms\tuser.delay_observed\n+25 ms\tstart.Started duration_ms=80\n" +
                "+26 ms\tswitch.RolledBack duration_ms=140\n",
            snapshot.exportText().lines().drop(3).joinToString("\n"),
        )

        journal.clear()
        assertTrue(journal.state.value.capturing)
        assertTrue(journal.state.value.entries.isEmpty())
        assertEquals(3, snapshot.entries.size)

        journal.record(TunnelJournalEvent.StatusChanged(TunnelStatus.Idle))
        journal.remove(removedId)
        assertEquals(
            "+27 ms\tstatus.Idle\n",
            journal.state.value.exportText().lines().drop(3).joinToString("\n"),
        )
    }

    @Test
    fun monotonicSpanCannotBleedIntoLaterOptIn() {
        var now = 200L
        val journal = TunnelJournalStore { now }
        journal.setCapturing(true)
        val first = checkNotNull(journal.begin(journal.capture.value))
        now = 247
        journal.finish(first) { TunnelJournalEvent.PhaseFinished(JournalPhase.CoreStartup, it, true) }
        assertEquals(
            TunnelJournalEvent.PhaseFinished(JournalPhase.CoreStartup, 47, true),
            journal.state.value.entries.single().event,
        )
        journal.setCapturing(false)
        journal.setCapturing(true)
        journal.finish(first) { TunnelJournalEvent.StartFinished(TunnelStartOutcome.Started, it) }
        assertTrue(journal.state.value.entries.none { it.event is TunnelJournalEvent.StartFinished })
    }

    @Test
    fun restoredEntriesUseDistinctKeysAndRestartMarker() {
        val previous = decodeJournalArchive("+34 ms\tstatus.Active\nbad\n+80 ms\tuser.delay_observed")
        val marker = TunnelJournalEvent.CaptureStarted(TunnelStatus.Idle, 16, 36, restored = true)
        val journal = TunnelJournalStore { 3L }
        var persisted: TunnelJournalState? = null
        journal.installPersistence({ TunnelJournalState(true, previous) }, { persisted = it }, marker)
        assertTrue(journal.state.value.capturing)
        assertEquals(listOf(0L, 1L, 2L), journal.state.value.entries.map { it.id })
        assertEquals(marker, persisted?.entries?.last()?.event)
        assertTrue(journal.state.value.exportText().contains("[previous process]\t+34 ms\tstatus.Active"))
        journal.clear()
        assertTrue(persisted?.entries?.isEmpty() == true)
    }
}
