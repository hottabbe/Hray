package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TunnelCoreSwitchTest {
    @Test fun stopsBeforeStartingAndRollsBackToMostRecentCommit() {
        val core = FakeCore()
        assertEquals(SwitchResult.Committed, core.switchTo("second") { false })
        core.failStart = { it == "bad" }
        assertEquals(SwitchResult.RolledBack, core.switchTo("bad") { false })
        assertEquals(
            listOf("start:first", "stop", "start:second", "stop", "start:bad", "stop", "start:second"),
            core.calls,
        )
    }

    @Test fun failureToStartBothProfilesCleansUpAndAllowsRetry() {
        val core = FakeCore()
        core.failStart = { true }
        assertEquals(SwitchResult.Blocked, core.switchTo("bad") { false })
        assertEquals(listOf("start:first", "stop", "start:bad", "stop", "start:first", "stop"), core.calls)

        core.failStart = { false }
        assertEquals(SwitchResult.Committed, core.switchTo("recovery") { false })
        assertEquals(listOf("stop", "start:recovery"), core.calls.takeLast(2))
    }

    @Test fun underlayRecoveryRestartsLastCommittedProfileAfterSwitch() {
        val core = FakeCore()
        assertEquals(SwitchResult.Committed, core.switchTo("second") { false })

        assertEquals(SwitchResult.Committed, core.manager.restartCurrent { false })
        assertEquals(listOf("start:first", "stop", "start:second", "stop", "start:second"), core.calls)
    }

    @Test fun unconfirmedStopPreventsStartingAnyCandidate() {
        val core = FakeCore()
        core.failStop = { true }
        assertEquals(SwitchResult.Blocked, core.switchTo("second") { false })
        assertEquals(listOf("start:first", "stop"), core.calls)
    }

    @Test fun unconfirmedCandidateCleanupPreventsRollback() {
        val core = FakeCore()
        core.failStart = { it == "bad" }
        core.failStop = { "start:bad" in core.calls }
        assertEquals(SwitchResult.Blocked, core.switchTo("bad") { false })
        assertEquals(listOf("start:first", "stop", "start:bad", "stop"), core.calls)
    }

    @Test fun disconnectDuringStopPreventsCandidateStart() {
        val core = FakeCore()
        assertEquals(SwitchResult.Cancelled, core.switchTo("second") { "stop" in core.calls })
        assertEquals(listOf("start:first", "stop"), core.calls)
    }

    @Test fun disconnectDuringCandidateFailurePreventsRollback() {
        val core = FakeCore()
        core.failStart = { it == "bad" }
        assertEquals(SwitchResult.Cancelled, core.switchTo("bad") { "start:bad" in core.calls })
        assertEquals(listOf("start:first", "stop", "start:bad"), core.calls)
    }

    @Test fun disconnectDuringSuccessfulCandidateDoesNotCommit() {
        val core = FakeCore()
        assertEquals(SwitchResult.Cancelled, core.switchTo("second") { "start:second" in core.calls })
        assertEquals(listOf("start:first", "stop", "start:second"), core.calls)
    }

    @Test fun failedInitializationNeverStartsTheCoreAndCanBeClosed() {
        val core = FakeCore(initializeSuccessfully = false)
        assertThrows(IllegalStateException::class.java) {
            core.manager.startInitial(CoreConfig("first"), null)
        }
        core.manager.close()
        assertEquals(listOf("close"), core.calls)
    }

    private class FakeCore(private val initializeSuccessfully: Boolean = true) : VpnCoreEngine {
        val calls = mutableListOf<String>()
        var failStart: (String) -> Boolean = { false }
        var failStop: () -> Boolean = { false }
        val manager = CoreManager(this).apply {
            if (initializeSuccessfully) startInitial(CoreConfig("first"), null)
        }

        fun switchTo(config: String, isClosing: () -> Boolean): SwitchResult =
            manager.switchTo(CoreConfig(config), isClosing, null)

        override fun initialize(capture: JournalCapture?) {
            check(initializeSuccessfully)
        }

        override fun start(config: CoreConfig, capture: JournalCapture?) {
            val name = config.json
            calls += "start:$name"
            check(!failStart(name))
        }

        override fun stop(capture: JournalCapture?) {
            calls += "stop"
            check(!failStop())
        }

        override fun close() {
            calls += "close"
        }
    }
}
