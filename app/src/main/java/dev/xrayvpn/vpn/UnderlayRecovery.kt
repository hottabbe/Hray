package dev.xrayvpn.vpn

/** A new settle deadline is needed only if the choice or its validation class changes. */
internal class UnderlaySelection<N : Any> {
    private var candidate: N? = null
    private var freshWifi = false
    private var settled: N? = null

    fun update(network: N?, unvalidatedWifi: Boolean): Boolean {
        if (network == candidate && unvalidatedWifi == freshWifi) return false
        candidate = network
        freshWifi = unvalidatedWifi
        return true
    }

    val pending: Boolean get() = candidate != settled

    fun settle(): N? {
        settled = candidate
        return settled
    }
}

/** Main-thread handoff state. The worker may check the latest target before touching DNS. */
internal class UnderlayRecovery<N : Any>(private val intervalMs: Long) {
    @Volatile
    var current: N? = null
        private set
    private var applied: N? = null
    private var busy = false
    private var nextAt = 0L
    private var failures = 0

    fun select(network: N?) {
        if (network != current) failures = 0
        current = network
        // The core was already started on the initial network.
        if (applied == null) applied = network
    }

    fun delayMs(now: Long): Long? {
        if (busy || current == null || current == applied || failures >= 2) return null
        return (nextAt - now).coerceAtLeast(0L)
    }

    fun start(now: Long): N {
        check(delayMs(now) == 0L)
        busy = true
        nextAt = now + intervalMs
        return checkNotNull(current)
    }

    fun finish(network: N, skipped: Boolean, result: SwitchResult?) {
        busy = false
        if (skipped) return
        if (result == SwitchResult.Committed || result == SwitchResult.RolledBack) {
            applied = network
        } else if (result == null && network == current) {
            // DNS may not be ready yet. Allow one retry, never a restart loop.
            failures++
        }
    }
}
