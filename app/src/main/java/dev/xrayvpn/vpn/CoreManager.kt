package dev.xrayvpn.vpn

internal data class CoreConfig(val json: String, val breaker: AutoChimeraBreaker? = null) {
    override fun toString(): String = "Xray([redacted])"
}

/**
 * One core bound to the TUN borrowed from the service. Only the tunnel worker calls this.
 * A failed start may have acquired resources; a failed stop never confirms they were released.
 */
internal interface VpnCoreEngine : AutoCloseable {
    fun initialize(capture: JournalCapture?)
    fun start(config: CoreConfig, capture: JournalCapture?)
    fun stop(capture: JournalCapture?)

    /** Replaces the protected bootstrap resolver while the core keeps running. */
    fun updateBootstrapDns(server: String) = Unit
}

internal enum class SwitchResult { Committed, RolledBack, Blocked, Cancelled }

// Worker-only transaction; the service remains responsible for creating and closing the TUN.
internal class CoreManager(private val engine: VpnCoreEngine) : AutoCloseable {
    private var committedConfig: CoreConfig? = null

    fun startInitial(config: CoreConfig, capture: JournalCapture?) {
        check(committedConfig == null)
        engine.initialize(capture)
        TraceLogger.measure(TraceLayer.ADAPTER, "core_start") { engine.start(config, capture) }
        committedConfig = config
    }

    fun switchTo(config: CoreConfig, isClosing: () -> Boolean, span: JournalSpan?): SwitchResult =
        TraceLogger.measure(TraceLayer.ADAPTER, "core_switch") { switchCore(config, isClosing, span) }

    fun restartCurrent(isClosing: () -> Boolean): SwitchResult =
        switchTo(checkNotNull(committedConfig), isClosing, null)

    fun updateBootstrapDns(server: String) = engine.updateBootstrapDns(server)

    private fun switchCore(config: CoreConfig, isClosing: () -> Boolean, span: JournalSpan?): SwitchResult {
        if (isClosing()) return SwitchResult.Cancelled
        val previous = checkNotNull(committedConfig)
        val capture = span?.capture
        if (!attempt { span.measure(JournalPhase.PreviousCoreStop) { engine.stop(capture) } }) {
            return blockedOrCancelled(isClosing)
        }
        if (isClosing()) return SwitchResult.Cancelled

        if (attempt { span.measure(JournalPhase.CandidateCoreStart) { engine.start(config, capture) } }) {
            if (isClosing()) return SwitchResult.Cancelled
            committedConfig = config
            return SwitchResult.Committed
        }

        if (isClosing()) return SwitchResult.Cancelled
        if (!attempt { span.measure(JournalPhase.CandidateCleanup) { engine.stop(capture) } }) {
            return blockedOrCancelled(isClosing)
        }
        if (isClosing()) return SwitchResult.Cancelled

        if (attempt { span.measure(JournalPhase.RollbackCoreStart) { engine.start(previous, capture) } }) {
            return if (isClosing()) SwitchResult.Cancelled else SwitchResult.RolledBack
        }

        if (isClosing()) return SwitchResult.Cancelled
        attempt { span.measure(JournalPhase.RollbackCleanup) { engine.stop(capture) } }
        return blockedOrCancelled(isClosing)
    }

    override fun close() {
        try {
            engine.close()
        } finally {
            committedConfig = null
        }
    }

    private fun blockedOrCancelled(isClosing: () -> Boolean): SwitchResult =
        if (isClosing()) SwitchResult.Cancelled else SwitchResult.Blocked

    private inline fun attempt(operation: () -> Unit): Boolean = try {
        operation()
        true
    } catch (_: Exception) {
        false
    } catch (_: LinkageError) {
        false
    }
}
