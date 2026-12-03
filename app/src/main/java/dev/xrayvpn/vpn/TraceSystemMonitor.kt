package dev.xrayvpn.vpn

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import java.net.Inet4Address
import java.net.Inet6Address
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * PROFILE_TRACE system probes.
 *
 * The host starts this once and owns the returned [Job]. Mode changes inside the parent
 * coroutine register or unregister everything; no registration is kept for NORMAL/OFF.
 *
 * Only categorical and count fields are emitted. Network snapshots deliberately discard
 * interface names, addresses, DNS servers, routes, SSIDs/domains and other raw identifiers.
 * Queue events describe observed scheduling wait only; they never claim a cause.
 */
internal fun CoroutineScope.monitorTraceSystem(context: Context): Job {
    val appContext = context.applicationContext ?: context
    return launch(Dispatchers.IO) {
        try {
            TraceLogger.mode.collectLatest { mode ->
                if (mode != TraceMode.PROFILE_TRACE) return@collectLatest
                val session = TraceSystemSession(appContext)
                try {
                    session.run()
                } finally {
                    session.close()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The mode flow or the logger contract must not take the host down.
            try {
                TraceLogger.event(
                    TraceLayer.SYS,
                    "sys.monitor.failure",
                    "component=mode_flow,kind=${e.javaClass.simpleName}",
                    TraceLevel.ERROR,
                )
            } catch (_: Exception) {
                // A failed logger cannot report its own failure.
            }
        }
    }
}

private const val GC_INTERVAL_MS = 15_000L
private const val MEMORY_INTERVAL_MS = 60_000L
private const val QUEUE_INTERVAL_MS = 10_000L
private const val WORKER_PROBE_TIMEOUT_MS = 2_000L
private const val QUEUE_SUMMARY_EVERY = 6

private val TRANSPORT_ORDER = listOf("wifi", "cellular", "ethernet", "bluetooth", "vpn", "other")

// Ordered from least to most interesting. Timeout/unavailable are separate observed states.
private val QUEUE_BUCKETS = listOf(
    "lt16",
    "16-49",
    "50-99",
    "100-249",
    "250-499",
    "500-999",
    "gte1000",
    "overdue",
    "timeout",
    "unavailable",
)

private class TraceSystemSession(private val context: Context) {
    private val active = AtomicBoolean(true)
    private val closed = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainPending = AtomicBoolean(false)

    @Volatile
    private var mainProbe: Runnable? = null

    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private var handlerFailed = false

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val powerManager = context.getSystemService(PowerManager::class.java)
    private val activityManager = context.getSystemService(ActivityManager::class.java)

    private var defaultRegistered = false
    private var underlayRegistered = false
    private var powerRegistered = false

    private var lastDefaultCaps: String? = null
    private var lastDefaultLink: String? = null
    private var lastDefaultTransport: String? = null
    private var lastUnderlayCaps: String? = null
    private var lastPower: String? = null
    private var defaultUnderlay = false

    private val underlay = HashMap<Network, UnderlaySnapshot>()
    private val underlayRequest = NetworkRequest.Builder()
        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        .build()

    private val queueLock = Any()
    private val queueStats = HashMap<String, QueueStat>()

    suspend fun run(): Unit = supervisorScope {
        log(
            "sys.trace.start",
            "api=${Build.VERSION.SDK_INT},gc_interval_ms=$GC_INTERVAL_MS," +
                "memory_interval_ms=$MEMORY_INTERVAL_MS,queue_interval_ms=$QUEUE_INTERVAL_MS," +
                "queue_probe_timeout_ms=$WORKER_PROBE_TIMEOUT_MS",
            TraceLevel.INFO,
        )
        startConnectivity()
        startPower()
        launchSampler("gc") { gcLoop() }
        launchSampler("memory") { memoryLoop() }
        launchSampler("queue") { queueLoop() }
        awaitCancellation()
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        log("sys.trace.stop", "reason=session_end", TraceLevel.INFO)
        active.set(false)

        mainProbe?.let { mainHandler.removeCallbacks(it) }
        mainProbe = null
        mainPending.set(false)

        if (powerRegistered) {
            powerRegistered = false
            try {
                context.unregisterReceiver(powerReceiver)
            } catch (_: RuntimeException) {
                // The receiver may already have been removed with a dying context.
            }
        }

        val manager = connectivity
        if (defaultRegistered) {
            defaultRegistered = false
            if (manager != null) {
                try {
                    manager.unregisterNetworkCallback(defaultCallback)
                } catch (_: RuntimeException) {
                    // Unregistration is best effort during teardown.
                }
            }
        }
        if (underlayRegistered) {
            underlayRegistered = false
            if (manager != null) {
                try {
                    manager.unregisterNetworkCallback(underlayCallback)
                } catch (_: RuntimeException) {
                    // Unregistration is best effort during teardown.
                }
            }
        }

        handler?.removeCallbacksAndMessages(null)
        handlerThread?.quitSafely()
        handlerThread = null
        handler = null
    }

    private fun log(name: String, detail: String, level: TraceLevel) {
        if (!active.get()) return
        try {
            TraceLogger.event(TraceLayer.SYS, name, detail, level)
        } catch (_: Exception) {
            // Sampling must survive a logger that is temporarily unavailable.
        }
    }

    private fun CoroutineScope.launchSampler(component: String, block: suspend () -> Unit) {
        launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(
                    "sys.monitor.failure",
                    "component=$component,kind=${e.javaClass.simpleName}",
                    TraceLevel.ERROR,
                )
            }
        }
    }

    private fun ensureHandler(): Handler? {
        handler?.let { return it }
        if (handlerFailed) return null
        return try {
            val thread = HandlerThread("xray-trace-sys").apply { start() }
            val next = Handler(thread.looper)
            handlerThread = thread
            handler = next
            next
        } catch (_: RuntimeException) {
            handlerFailed = true
            log("sys.monitor.failure", "component=handler_thread,kind=thread", TraceLevel.ERROR)
            null
        }
    }

    // ------------------------------------------------------------------------------------
    // Network underlay/default observation
    // ------------------------------------------------------------------------------------

    private fun startConnectivity() {
        val callbackHandler = ensureHandler() ?: return
        val manager = connectivity
        if (manager == null) {
            log("net.unavailable", "reason=service", TraceLevel.WARN)
            return
        }
        defaultUnderlay = defaultIsUnderlay()
        try {
            manager.registerDefaultNetworkCallback(defaultCallback, callbackHandler)
            defaultRegistered = true
        } catch (_: RuntimeException) {
            log("net.default.unavailable", "reason=register", TraceLevel.WARN)
        }
        try {
            manager.registerNetworkCallback(underlayRequest, underlayCallback, callbackHandler)
            underlayRegistered = true
        } catch (_: RuntimeException) {
            log("net.underlay.unavailable", "reason=register", TraceLevel.WARN)
        }
    }

    private val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = guarded {
            val transport = transportLabel(caps)
            val transportChanged = transport != lastDefaultTransport
            lastDefaultTransport = transport
            val next = capsDetail(caps)
            if (next != lastDefaultCaps) {
                lastDefaultCaps = next
                log("net.default.capabilities", next, TraceLevel.INFO)
            }
            if (transportChanged) {
                defaultUnderlay = defaultIsUnderlay()
                publishUnderlay()
            }
        }

        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = guarded {
            val next = "transport=${lastDefaultTransport ?: "unknown"},${linkDetail(link)}"
            if (next != lastDefaultLink) {
                lastDefaultLink = next
                log("net.default.link", next, TraceLevel.INFO)
            }
        }

        override fun onLost(network: Network) = guarded {
            lastDefaultCaps = null
            lastDefaultLink = null
            lastDefaultTransport = null
            log("net.default.lost", "default=none", TraceLevel.INFO)
            defaultUnderlay = defaultIsUnderlay()
            publishUnderlay()
        }

        override fun onUnavailable() = guarded {
            log("net.default.unavailable", "reason=none", TraceLevel.WARN)
        }
    }

    private val underlayCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = guarded {
            val previous = underlay[network]
            underlay[network] = UnderlaySnapshot(
                transports = transportTokens(caps),
                validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                suspended = Build.VERSION.SDK_INT >= 28 &&
                    !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED),
                link = previous?.link,
            )
            publishUnderlay()
        }

        override fun onLinkPropertiesChanged(network: Network, link: LinkProperties) = guarded {
            val previous = underlay[network]
            val nextLink = linkDetail(link)
            if (previous?.link == nextLink) return@guarded
            val snapshot = previous?.copy(link = nextLink) ?: UnderlaySnapshot(
                transports = emptySet(),
                validated = false,
                metered = false,
                suspended = false,
                link = nextLink,
            )
            underlay[network] = snapshot
            val transport = if (snapshot.transports.isEmpty()) {
                "unknown"
            } else {
                snapshot.transports.joinToString("+")
            }
            log("net.underlay.link", "transport=$transport,$nextLink", TraceLevel.INFO)
        }

        override fun onLost(network: Network) = guarded {
            if (underlay.remove(network) != null) {
                log("net.underlay.lost", "remaining=${underlay.size}", TraceLevel.INFO)
                publishUnderlay()
            }
        }

        override fun onUnavailable() = guarded {
            log("net.underlay.unavailable", "reason=none", TraceLevel.WARN)
        }
    }

    private fun publishUnderlay() {
        val entries = underlay.values
        val transports = if (entries.isEmpty()) {
            "none"
        } else {
            TRANSPORT_ORDER
                .filter { token -> entries.any { token in it.transports } }
                .joinToString("+")
                .ifEmpty { "other" }
        }
        val detail = "networks=${entries.size}," +
            "validated=${entries.count { it.validated }}," +
            "metered=${entries.count { it.metered }}," +
            "suspended=${entries.count { it.suspended }}," +
            "transports=$transports," +
            "default_underlay=$defaultUnderlay"
        if (detail != lastUnderlayCaps) {
            lastUnderlayCaps = detail
            log("net.underlay.capabilities", detail, TraceLevel.INFO)
        }
    }

    private fun defaultIsUnderlay(): Boolean {
        val manager = connectivity ?: return false
        val network = manager.activeNetwork ?: return false
        return manager.getNetworkCapabilities(network)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true
    }

    private fun capsDetail(caps: NetworkCapabilities): String = buildString {
        append("transport=").append(transportLabel(caps))
        append(",validated=").append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        append(",internet=").append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        append(",not_metered=").append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        if (Build.VERSION.SDK_INT >= 28) {
            append(",not_suspended=")
                .append(caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED))
        }
        append(",vpn=").append(caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
    }

    private fun transportLabel(caps: NetworkCapabilities): String =
        transportTokens(caps).joinToString("+").ifEmpty { "other" }

    private fun transportTokens(caps: NetworkCapabilities): Set<String> {
        val tokens = linkedSetOf<String>()
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) tokens += "wifi"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) tokens += "cellular"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) tokens += "ethernet"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) tokens += "bluetooth"
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) tokens += "vpn"
        if (tokens.isEmpty()) tokens += "other"
        return tokens
    }

    // Counts only. Addresses, DNS servers, routes and interface names never leave this method.
    private fun linkDetail(link: LinkProperties): String {
        var ipv4 = 0
        var ipv6 = 0
        link.linkAddresses.forEach { address ->
            when (address.address) {
                is Inet4Address -> ipv4++
                is Inet6Address -> ipv6++
            }
        }
        val privateDns = if (Build.VERSION.SDK_INT >= 28) {
            when {
                !link.isPrivateDnsActive -> "off"
                link.privateDnsServerName != null -> "strict"
                else -> "opportunistic"
            }
        } else {
            "unknown"
        }
        return "ipv4=$ipv4,ipv6=$ipv6,dns_count=${link.dnsServers.size}," +
            "route_count=${link.routes.size},mtu=${link.mtu},private_dns=$privateDns"
    }

    private fun guarded(block: () -> Unit) {
        if (!active.get()) return
        try {
            block()
        } catch (_: RuntimeException) {
            // A malformed callback must not kill the dedicated callback thread.
        }
    }

    // ------------------------------------------------------------------------------------
    // Power state
    // ------------------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun startPower() {
        val callbackHandler = ensureHandler() ?: return
        val power = powerManager
        if (power == null) {
            log("power.unavailable", "reason=service", TraceLevel.WARN)
            return
        }
        publishPower(power, force = true)
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED).apply {
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(
                    powerReceiver,
                    filter,
                    null,
                    callbackHandler,
                    Context.RECEIVER_NOT_EXPORTED,
                )
            } else {
                context.registerReceiver(powerReceiver, filter, null, callbackHandler)
            }
            powerRegistered = true
        } catch (_: RuntimeException) {
            log("power.unavailable", "reason=register", TraceLevel.WARN)
        }
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context?, intent: Intent?) {
            if (!active.get()) return
            try {
                powerManager?.let { publishPower(it) }
            } catch (_: RuntimeException) {
                // Power callbacks are advisory; a failure must not stop other probes.
            }
        }
    }

    private fun publishPower(power: PowerManager, force: Boolean = false) {
        val detail = "idle=${power.isDeviceIdleMode}," +
            "saver=${power.isPowerSaveMode}," +
            "interactive=${power.isInteractive}"
        if (force || detail != lastPower) {
            lastPower = detail
            log("power.mode", detail, TraceLevel.INFO)
        }
    }

    // ------------------------------------------------------------------------------------
    // ART GC and memory
    // ------------------------------------------------------------------------------------

    private suspend fun gcLoop() {
        val initial = readGcCounters()
        if (initial == null) {
            log("gc.unavailable", "reason=no_art_stats", TraceLevel.INFO)
            return
        }
        var previous: GcCounters = initial
        while (true) {
            delay(GC_INTERVAL_MS)
            val current = readGcCounters() ?: continue
            if (current.hasResetFrom(previous)) {
                log("gc.counter-reset", "reason=decrease", TraceLevel.DEBUG)
                previous = current
                continue
            }
            val delta = current - previous
            previous = current
            if (!delta.hasActivity()) continue
            val detail = "gc_count=${delta.count}," +
                "gc_time_ms=${delta.timeMs}," +
                "blocking_count=${delta.blockingCount}," +
                "blocking_time_ms=${delta.blockingTimeMs}," +
                "alloc_kb=${delta.allocBytes / 1024}," +
                "freed_kb=${delta.freedBytes / 1024}"
            val level = if (delta.blockingCount > 0 || delta.blockingTimeMs >= 100) {
                TraceLevel.INFO
            } else {
                TraceLevel.DEBUG
            }
            log("gc.counter-delta", detail, level)
        }
    }

    private fun readGcCounters(): GcCounters? {
        var available = false
        fun read(key: String): Long {
            val value = Debug.getRuntimeStat(key)?.toLongOrNull()
            if (value != null) available = true
            return value ?: 0L
        }
        val counters = GcCounters(
            count = read("art.gc.gc-count"),
            timeMs = read("art.gc.gc-time"),
            blockingCount = read("art.gc.blocking-gc-count"),
            blockingTimeMs = read("art.gc.blocking-gc-time"),
            allocBytes = read("art.gc.bytes-allocated"),
            freedBytes = read("art.gc.bytes-freed"),
        )
        return if (available) counters else null
    }

    private suspend fun memoryLoop() {
        var first = true
        var lastLow: Boolean? = null
        while (true) {
            lastLow = sampleMemory(first, lastLow)
            first = false
            delay(MEMORY_INTERVAL_MS)
        }
    }

    private fun sampleMemory(first: Boolean, lastLow: Boolean?): Boolean? {
        val runtime = Runtime.getRuntime()
        val detail = StringBuilder()
        detail.append("java_used_kb=").append((runtime.totalMemory() - runtime.freeMemory()) / 1024)
        detail.append(",java_max_kb=").append(runtime.maxMemory() / 1024)

        var low: Boolean? = null
        val manager = activityManager
        if (manager != null) {
            try {
                val memory = ActivityManager.MemoryInfo()
                manager.getMemoryInfo(memory)
                low = memory.lowMemory
                detail.append(",system_avail_mb=").append(memory.availMem / (1024L * 1024L))
                detail.append(",low_memory=").append(memory.lowMemory)
            } catch (_: RuntimeException) {
                // System memory is optional; Java heap remains useful without it.
            }
        }

        try {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            val pss = info.getTotalPss()
            if (pss > 0) detail.append(",pss_kb=").append(pss)
        } catch (_: RuntimeException) {
            // PSS collection is best effort and must not break the memory loop.
        }

        val level = when {
            low == true && lastLow != true -> TraceLevel.WARN
            first -> TraceLevel.INFO
            else -> TraceLevel.DEBUG
        }
        log("mem.sample", detail.toString(), level)
        return low
    }

    // ------------------------------------------------------------------------------------
    // Queue wait observation
    // ------------------------------------------------------------------------------------

    private suspend fun queueLoop() {
        while (true) {
            delay(QUEUE_INTERVAL_MS)
            probeMainQueue()
            val defaultCompleted = probeDispatcher("default", Dispatchers.Default)
            if (defaultCompleted && active.get()) probeIoQueue()
        }
    }

    // Posts and returns immediately. A blocked main thread is reported as overdue on the
    // next tick instead of waiting here; this routine can never hang the sampler.
    private fun probeMainQueue() {
        if (!active.get()) return
        if (!mainPending.compareAndSet(false, true)) {
            recordQueue("main", "overdue", timedOut = true)
            return
        }
        val postedAt = SystemClock.elapsedRealtime()
        val probe = Runnable {
            mainProbe = null
            mainPending.set(false)
            if (active.get()) {
                val wait = (SystemClock.elapsedRealtime() - postedAt).coerceAtLeast(0L)
                recordQueue("main", waitBucket(wait), timedOut = false)
            }
        }
        mainProbe = probe
        if (!mainHandler.post(probe)) {
            mainProbe = null
            mainPending.set(false)
            recordQueue("main", "unavailable", timedOut = true)
        }
    }

    private suspend fun probeDispatcher(source: String, dispatcher: CoroutineDispatcher): Boolean {
        val started = SystemClock.elapsedRealtime()
        val completed = try {
            withTimeoutOrNull(WORKER_PROBE_TIMEOUT_MS) {
                withContext(dispatcher) { }
            } != null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!active.get()) return completed
        val wait = (SystemClock.elapsedRealtime() - started).coerceAtLeast(0L)
        recordQueue(source, if (completed) waitBucket(wait) else "timeout", timedOut = !completed)
        return completed
    }

    // Measured from Default so a same-dispatcher fast path on the monitor's IO worker cannot
    // hide IO admission delay. The outer timeout also bounds a Default dispatcher that is stuck.
    private suspend fun probeIoQueue() {
        val completed = try {
            withTimeoutOrNull(WORKER_PROBE_TIMEOUT_MS * 2) {
                withContext(Dispatchers.Default) {
                    probeDispatcher("io", Dispatchers.IO)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (completed == null && active.get()) {
            recordQueue("io", "timeout", timedOut = true)
        }
    }

    private fun waitBucket(waitMs: Long): String = when {
        waitMs < 16 -> "lt16"
        waitMs < 50 -> "16-49"
        waitMs < 100 -> "50-99"
        waitMs < 250 -> "100-249"
        waitMs < 500 -> "250-499"
        waitMs < 1000 -> "500-999"
        else -> "gte1000"
    }

    private fun recordQueue(source: String, bucket: String, timedOut: Boolean) {
        val rank = QUEUE_BUCKETS.indexOf(bucket).coerceAtLeast(0)
        var logNow = false
        var summary: String? = null
        var summaryIsInteresting = false
        synchronized(queueLock) {
            val stat = queueStats.getOrPut(source) { QueueStat() }
            stat.samples++
            if (rank > 0) stat.over16++
            if (rank >= 3) stat.over100++
            if (timedOut) stat.timeouts++
            if (rank > stat.maxRank) stat.maxRank = rank
            if (stat.lastBucket != bucket) {
                stat.lastBucket = bucket
                logNow = true
            }
            if (stat.samples >= QUEUE_SUMMARY_EVERY) {
                summary = "samples=${stat.samples}," +
                    "over16=${stat.over16}," +
                    "over100=${stat.over100}," +
                    "timeouts=${stat.timeouts}," +
                    "max_bucket=${QUEUE_BUCKETS[stat.maxRank.coerceIn(0, QUEUE_BUCKETS.lastIndex)]}"
                summaryIsInteresting = stat.over16 > 0
                stat.samples = 0
                stat.over16 = 0
                stat.over100 = 0
                stat.timeouts = 0
                stat.maxRank = 0
            }
        }
        if (logNow) {
            val level = when {
                timedOut || rank >= 7 -> TraceLevel.WARN
                rank >= 2 -> TraceLevel.INFO
                else -> TraceLevel.DEBUG
            }
            log("queue.$source.observed-wait", "wait_bucket=$bucket", level)
        }
        if (summary != null && summaryIsInteresting) {
            log("queue.$source.summary", summary!!, TraceLevel.INFO)
        }
    }
}

private data class UnderlaySnapshot(
    val transports: Set<String>,
    val validated: Boolean,
    val metered: Boolean,
    val suspended: Boolean,
    val link: String?,
)

private data class GcCounters(
    val count: Long,
    val timeMs: Long,
    val blockingCount: Long,
    val blockingTimeMs: Long,
    val allocBytes: Long,
    val freedBytes: Long,
) {
    fun hasActivity(): Boolean =
        count > 0 || timeMs > 0 || blockingCount > 0 || blockingTimeMs > 0 ||
            allocBytes > 0 || freedBytes > 0

    fun hasResetFrom(previous: GcCounters): Boolean =
        count < previous.count || timeMs < previous.timeMs ||
            blockingCount < previous.blockingCount || blockingTimeMs < previous.blockingTimeMs ||
            allocBytes < previous.allocBytes || freedBytes < previous.freedBytes

    operator fun minus(previous: GcCounters): GcCounters = GcCounters(
        count = count - previous.count,
        timeMs = timeMs - previous.timeMs,
        blockingCount = blockingCount - previous.blockingCount,
        blockingTimeMs = blockingTimeMs - previous.blockingTimeMs,
        allocBytes = allocBytes - previous.allocBytes,
        freedBytes = freedBytes - previous.freedBytes,
    )
}

private data class QueueStat(
    var samples: Int = 0,
    var over16: Int = 0,
    var over100: Int = 0,
    var timeouts: Int = 0,
    var maxRank: Int = 0,
    var lastBucket: String? = null,
)
