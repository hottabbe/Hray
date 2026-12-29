package dev.xrayvpn.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import dev.xrayvpn.MainActivity
import dev.xrayvpn.R
import dev.xrayvpn.storage.NotificationSettings
import dev.xrayvpn.storage.NotificationSettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

// Failed means no VPN; Blocked means the route is retained but the core is not confirmed usable.
internal enum class TunnelStatus { Idle, Starting, Active, Switching, Blocked, Stopping, Failed }

internal data class VpnInterfaceOptions(
    val mtu: Int = TunnelService.TUN_MTU,
    val address: String = "10.111.0.2",
    val dns: String = "1.1.1.1",
    val bypassLan: Boolean = false,
    val appRouting: AppRoutingSettings = AppRoutingSettings(),
) {
    init {
        require(mtu in 1280..9000)
        val interfaceIp = parseUnicastIpv4(address)
        val resolver = parseUnicastIpv4(dns)
        require(interfaceIp != resolver)
        require(interfaceIp.address.last().toInt().and(3) in 1..2)
        val first = resolver.address[0].toInt() and 255
        val second = resolver.address[1].toInt() and 255
        require(!bypassLan || !(first == 10 || first == 172 && second in 16..31 || first == 192 && second == 168))
    }
}

internal class TunnelRequest(val config: CoreConfig, val options: VpnInterfaceOptions, val policies: List<AppTcpPolicy>)

// The profile and interface options are handed to the service together in memory.
internal data class TunnelTelemetry(val speed: String? = null, val pingMillis: Int? = null)

internal object TunnelSession {
    private val mutableStatus = MutableStateFlow(TunnelStatus.Idle)
    val status = mutableStatus.asStateFlow()
    private val mutableTelemetry = MutableStateFlow(TunnelTelemetry())
    val telemetry = mutableTelemetry.asStateFlow()
    val telemetrySubscribers = mutableTelemetry.subscriptionCount
    private val telemetryLock = Any()
    private val mutableServerTarget = MutableStateFlow<TunnelServerTarget?>(null)
    val serverTarget = mutableServerTarget.asStateFlow()
    val breakerNotice = MutableStateFlow<String?>(null)
    var autoBreakerProfiles by mutableStateOf(emptySet<String>()) // Main-thread only.
    val disabledBreakerProfiles = mutableSetOf<String>() // Main-thread only.

    var pendingRequest: TunnelRequest? = null // Main-thread only.
    var startupJournal: JournalSpan? = null // Main-thread only.
    var serverName: String? = null
        private set
    var serverHost: String? = null
        private set
    var serverPort: Int? = null
        private set
    var activeSinceMillis: Long? = null
        private set

    fun setServer(name: String?, host: String?, port: Int?) {
        serverName = name
        serverHost = host
        serverPort = port
        mutableServerTarget.value = if (host != null && port != null) TunnelServerTarget(host, port) else null
    }

    /** Merge one field under the same lock so speed and ping producers cannot overwrite each other. */
    fun updateSpeed(speed: String?): Boolean {
        return synchronized(telemetryLock) {
            if (mutableStatus.value != TunnelStatus.Active) return@synchronized false
            val previous = mutableTelemetry.value
            val next = previous.copy(speed = speed)
            if (next == previous) return@synchronized false
            mutableTelemetry.value = next
            true
        }
    }

    fun updatePing(pingMillis: Int?): Boolean {
        return synchronized(telemetryLock) {
            if (mutableStatus.value != TunnelStatus.Active) return@synchronized false
            val previous = mutableTelemetry.value
            val next = previous.copy(pingMillis = pingMillis)
            if (next == previous) return@synchronized false
            mutableTelemetry.value = next
            true
        }
    }

    fun update(status: TunnelStatus) {
        val previousStatus: TunnelStatus
        synchronized(telemetryLock) {
            if (status == TunnelStatus.Active && activeSinceMillis == null) {
                activeSinceMillis = SystemClock.elapsedRealtime()
            } else if (status == TunnelStatus.Idle || status == TunnelStatus.Failed) {
                activeSinceMillis = null
            }
            if (status != TunnelStatus.Active) mutableTelemetry.value = TunnelTelemetry()
            previousStatus = mutableStatus.value
            mutableStatus.value = status
        }
        if (previousStatus != status) {
            TunnelJournal.record(TunnelJournalEvent.StatusChanged(status))
            TraceLogger.event(TraceLayer.VPN_SVC, "status", status.name)
        }
    }
}

class TunnelService : VpnService() {
    private val main = Handler(Looper.getMainLooper())
    private val closing = AtomicBoolean()
    private val journalScope = CoroutineScope(Dispatchers.Main)
    private var statusScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var statusJob: Job? = null
    private val notificationSettingsStore by lazy { NotificationSettingsStore(this) }
    private val liveNotificationSettings by lazy { MutableStateFlow(notificationSettingsStore.read()) }
    private var foregroundRoutingMode: AppRoutingMode? = null // Main-thread only.
    private var lastNotificationDetails: String? = null // Main-thread only.
    private var activeConfig: CoreConfig? = null // Main-thread only.
    private var breakerProbe: Job? = null
    private var underlayCallback: ConnectivityManager.NetworkCallback? = null // Main-thread only.
    private var underlayMonitor: UnderlayNetworkMonitor? = null // Main-thread only.
    private val recovery = UnderlayRecovery<Network>(MIN_UNDERLAY_RECOVERY_INTERVAL_MS)
    private val resumeRecovery = Runnable { scheduleUnderlayRecovery() }
    private val devicePower = MutableStateFlow(DevicePowerState())
    private var devicePowerRegistered = false // Main-thread only.
    private val devicePowerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = updateDevicePower()
    }
    private var started = false // Main-thread only.
    private var tun: ParcelFileDescriptor? = null // Worker-thread only.
    private var coreManager: CoreManager? = null // Worker-thread only.

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                if (!started && !closing.get()) {
                    started = true
                    currentService = this
                    observeUnderlayDuringCapture()
                    val request = TunnelSession.pendingRequest
                    TunnelSession.pendingRequest = null
                    try {
                        TraceLogger.measure(TraceLayer.VPN_SVC, "foreground_notification") {
                            showNotification(request?.options?.appRouting?.mode ?: AppRoutingMode.ALL)
                        }
                        if (request == null || prepare(this) != null) {
                            TunnelJournal.record(TunnelJournalEvent.Failure(
                                if (request == null) JournalFailureStage.RequestMissing else JournalFailureStage.Consent,
                                JournalFailureKind.Rejected,
                            ))
                            finish(TunnelStatus.Failed)
                        } else {
                            val startup = TunnelSession.startupJournal
                            val queue = TraceLogger.begin(TraceLayer.VPN_SVC, "start_worker_queue")
                            worker.execute {
                                TraceLogger.end(queue)
                                establishTunnel(request, startup)
                            }
                        }
                    } catch (e: Exception) {
                        TraceLogger.event(TraceLayer.VPN_SVC, "foreground_failed", level = TraceLevel.ERROR)
                        TunnelJournal.failure(JournalFailureStage.Foreground, e)
                        finish(TunnelStatus.Failed)
                    }
                }
            }
            ACTION_STOP -> finish(TunnelStatus.Idle)
            ACTION_DISABLE_BREAKER -> disableAutoBreaker()
            else -> finish(TunnelStatus.Idle)
        }
        return START_NOT_STICKY
    }

    private fun establishTunnel(request: TunnelRequest, startup: JournalSpan?) {
        var failureStage = JournalFailureStage.Interface
        try {
            if (closing.get()) return
            TunnelJournal.finishPhase(startup, JournalPhase.StartQueue)
            val (descriptor, bootstrapDns, mtu) = TraceLogger.measure(TraceLayer.VPN_SVC, "interface_setup") {
                startup.measure(JournalPhase.InterfaceSetup) {
                    establishInterface(request, startup?.capture)
                }
            }
            if (closing.get()) return
            failureStage = JournalFailureStage.NativeStartup
            startup.measure(JournalPhase.CoreStartup) {
                val engine = XrayEngine(this, descriptor, mtu, bootstrapDns, request.policies)
                val manager = CoreManager(engine)
                coreManager = manager
                manager.startInitial(request.config, startup?.capture)
            }
            val dispatch = startup?.let { TunnelJournal.begin(it.capture) }
            val mainQueue = TraceLogger.begin(TraceLayer.VPN_SVC, "start_main_queue")
            main.post {
                TraceLogger.end(mainQueue)
                if (!closing.get()) {
                    TunnelJournal.finishPhase(dispatch, JournalPhase.StartResultDispatch)
                    TunnelSession.update(TunnelStatus.Active)
                    onConfigCommitted(request.config)
                    startUnderlayMonitor()
                    finishStartupJournal(TunnelStartOutcome.Started)
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("HrayTunnel", "stage=$failureStage", e)
            TraceLogger.event(TraceLayer.VPN_SVC, "start_failed", failureStage.name, TraceLevel.ERROR)
            TunnelJournal.failure(failureStage, e)
            main.post { finish(TunnelStatus.Failed) }
        } catch (e: LinkageError) {
            android.util.Log.e("HrayTunnel", "linkage stage=$failureStage", e)
            TraceLogger.event(TraceLayer.VPN_SVC, "start_linkage_failed", failureStage.name, TraceLevel.ERROR)
            TunnelJournal.failure(failureStage, e)
            main.post { finish(TunnelStatus.Failed) }
        }
    }

    private data class EstablishedInterface(
        val descriptor: ParcelFileDescriptor,
        val bootstrapDns: String,
        val mtu: Int,
    )

    private fun establishInterface(request: TunnelRequest, capture: JournalCapture?): EstablishedInterface {
            val options = request.options
            val address = parseUnicastIpv4(options.address)
            val dns = parseUnicastIpv4(options.dns)
            require(address != dns) { "VPN interface and DNS addresses must differ" }
            val mtu = cappedMtu(options.mtu)
            val builder = Builder()
                .setSession(getString(R.string.app_name))
                .setMtu(mtu)
                .addAddress(address, 30)
                .addRoute("0.0.0.0", 0)
                .addDnsServer(dns)
            // Inherit the underlying network's meteredness (API 29+). Without
            // this Android reports the VPN as metered even on Wi-Fi, which
            // changes Telegram autodownload and video quality decisions.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) builder.setMetered(false)
            // API 26–32 keep the default route with no exclusions, even if requested.
            if (options.bypassLan && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val excludedRoutes = listOf(
                    IpPrefix(parseUnicastIpv4("10.0.0.0"), 8),
                    IpPrefix(parseUnicastIpv4("172.16.0.0"), 12),
                    IpPrefix(parseUnicastIpv4("192.168.0.0"), 16),
                )
                require(excludedRoutes.none { it.contains(dns) }) {
                    "VPN DNS must not be in an excluded LAN subnet"
                }
                excludedRoutes.forEach { builder.excludeRoute(it) }
            }
            AppRouting.applyTo(this, builder, options.appRouting)
            val bootstrapDns = TraceLogger.measure(TraceLayer.VPN_SVC, "bootstrap_dns_selection") { bootstrapDns() }
            // No IPv6 address, routes, DNS, or allowFamily: Android blocks IPv6.
            val descriptor = TraceLogger.measure(TraceLayer.IPC_JNI, "tun_establish") {
                builder.establish() ?: error("VPN permission unavailable")
            }
            tun = descriptor
            if (capture != null) {
                TunnelJournal.record(capture, TunnelJournalEvent.InterfaceSettings(
                    appRouting = options.appRouting.mode,
                    selectedAppCount = if (options.appRouting.mode == AppRoutingMode.ALL) 0 else options.appRouting.packages.size,
                    mtu = mtu,
                    lan = when {
                        !options.bypassLan -> JournalLan.RoutedThroughVpn
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> JournalLan.Bypassed
                        else -> JournalLan.BypassUnsupported
                    },
                    customVpnDns = options.dns != "1.1.1.1",
                    networkBootstrapDns = bootstrapDns.fromNetwork,
                ))
            }
            return EstablishedInterface(descriptor, bootstrapDns.address, mtu)
    }

    private fun queueSwitch(
        config: CoreConfig,
        probeOnCommit: Boolean = true,
        onResult: (SwitchResult) -> Unit,
    ): Boolean {
        val status = TunnelSession.status.value
        if (closing.get() || (status != TunnelStatus.Active && status != TunnelStatus.Blocked)) return false

        val switching = TunnelJournal.begin()
        breakerProbe?.cancel()
        TunnelSession.update(TunnelStatus.Switching)
        val queue = TraceLogger.begin(TraceLayer.VPN_SVC, "switch_worker_queue")
        worker.execute {
            TraceLogger.end(queue)
            TunnelJournal.finishPhase(switching, JournalPhase.SwitchQueue)
            val result = if (closing.get()) SwitchResult.Cancelled
            else coreManager?.switchTo(config, closing::get, switching) ?: SwitchResult.Blocked
            val dispatch = switching?.let { TunnelJournal.begin(it.capture) }
            val mainQueue = TraceLogger.begin(TraceLayer.VPN_SVC, "switch_main_queue")
            main.post {
                TraceLogger.end(mainQueue)
                TunnelJournal.finishPhase(dispatch, JournalPhase.SwitchResultDispatch)
                if (closing.get()) {
                    TraceLogger.event(TraceLayer.VPN_SVC, "switch_result", SwitchResult.Cancelled.name)
                    if (switching != null) TunnelJournal.finish(switching) {
                        TunnelJournalEvent.SwitchFinished(SwitchResult.Cancelled, it)
                    }
                    onResult(SwitchResult.Cancelled)
                } else {
                    TraceLogger.event(TraceLayer.VPN_SVC, "switch_result", result.name)
                    when (result) {
                        SwitchResult.Committed, SwitchResult.RolledBack ->
                            TunnelSession.update(TunnelStatus.Active)
                        SwitchResult.Blocked -> TunnelSession.update(TunnelStatus.Blocked)
                        SwitchResult.Cancelled -> Unit
                    }
                    scheduleUnderlayRecovery()
                    if (switching != null) TunnelJournal.finish(switching) { TunnelJournalEvent.SwitchFinished(result, it) }
                    onResult(result)
                    if (result == SwitchResult.Committed) onConfigCommitted(config, probeOnCommit)
                }
            }
        }
        return true
    }

    private fun onConfigCommitted(config: CoreConfig, probe: Boolean = true) {
        activeConfig = config
        val state = config.breaker
        TunnelSession.breakerNotice.value = if (state?.enabled == true) {
            "16KB-Breaker включён автоматически для этого профиля."
        } else null
        refreshForegroundNotification(liveNotificationSettings.value)
        if (!probe || state == null || state.enabled || state.profileId in TunnelSession.disabledBreakerProfiles) return
        breakerProbe = journalScope.launch {
            delay(1_200)
            val stalled = withContext(Dispatchers.IO) {
                try {
                    config.chimeraDownloadStalls()
                } catch (_: IllegalArgumentException) {
                    false
                } catch (_: org.json.JSONException) {
                    false
                } catch (_: LinkageError) {
                    false
                }
            }
            if (!stalled || closing.get() || activeConfig !== config ||
                TunnelSession.status.value != TunnelStatus.Active
            ) return@launch
            val candidate = config.withAutoChimeraBreaker(true) ?: return@launch
            queueSwitch(candidate, probeOnCommit = false) { result ->
                if (result == SwitchResult.Committed) {
                    TunnelSession.autoBreakerProfiles += state.profileId
                    TraceLogger.event(TraceLayer.APP, "auto_16kb_breaker_enabled")
                } else if (result == SwitchResult.RolledBack || result == SwitchResult.Blocked) {
                    TunnelSession.breakerNotice.value = "Не удалось включить 16KB-Breaker."
                }
            }
        }
    }

    private fun disableAutoBreaker() {
        val config = activeConfig ?: return
        val state = config.breaker?.takeIf { it.enabled } ?: return
        val candidate = config.withAutoChimeraBreaker(false) ?: return
        queueSwitch(candidate, probeOnCommit = false) { result ->
            if (result == SwitchResult.Committed) {
                TunnelSession.autoBreakerProfiles -= state.profileId
                TunnelSession.disabledBreakerProfiles += state.profileId
            } else if (result == SwitchResult.RolledBack || result == SwitchResult.Blocked) {
                TunnelSession.breakerNotice.value = "Не удалось отключить 16KB-Breaker."
            }
        }
    }

    private data class BootstrapDns(val address: String, val fromNetwork: Boolean)

    /**
     * A TUN packet larger than the underlay path MTU is fragmented or dropped on the
     * way out; oversized datagrams are what break UDP/QUIC first. Keep 100 bytes of
     * headroom for the outer IP/TCP or IP/UDP wrapper instead of trusting the request.
     */
    private fun cappedMtu(requested: Int): Int {
        val underlay = runCatching {
            val connectivity = getSystemService(ConnectivityManager::class.java) ?: return@runCatching 0
            val network = underlayNetwork() ?: return@runCatching 0
            connectivity.getLinkProperties(network)?.mtu ?: 0
        }.getOrDefault(0)
        if (underlay <= 0) return requested
        return requested.coerceAtMost((underlay - 100).coerceAtLeast(1280))
    }

    private fun bootstrapDns(): BootstrapDns {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val network = connectivity.activeNetwork ?: return BootstrapDns("1.1.1.1:53", false)
        if (connectivity.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) != true) {
            return BootstrapDns("1.1.1.1:53", false)
        }
        return dnsFor(connectivity, network)
    }

    private fun dnsFor(connectivity: ConnectivityManager, network: Network): BootstrapDns {
        val dns = connectivity.getLinkProperties(network)?.dnsServers
            ?.firstOrNull { it is Inet4Address }?.hostAddress
        return BootstrapDns("${dns ?: "1.1.1.1"}:53", dns != null)
    }

    private fun startUnderlayMonitor() {
        if (underlayMonitor != null || closing.get()) return
        val monitor = UnderlayNetworkMonitor(this, main, ::onUnderlayChanged)
        if (monitor.start()) underlayMonitor = monitor
    }

    // Main thread. A settled Wi-Fi/cellular change is applied to the VPN route and
    // triggers one serialized core restart on the worker that owns the tunnel.
    private fun onUnderlayChanged(network: Network?) {
        if (closing.get()) return
        if (network != null) runCatching { setUnderlyingNetworks(arrayOf(network)) }
        recovery.select(network)
        scheduleUnderlayRecovery()
    }

    private fun scheduleUnderlayRecovery() {
        main.removeCallbacks(resumeRecovery)
        if (closing.get() || TunnelSession.status.value != TunnelStatus.Active) return
        val now = SystemClock.elapsedRealtime()
        val delay = recovery.delayMs(now) ?: return
        if (delay > 0) {
            main.postDelayed(resumeRecovery, delay)
            return
        }
        val network = recovery.start(now)
        worker.execute {
            val skipped = closing.get() || recovery.current != network || TunnelSession.status.value != TunnelStatus.Active
            val result = if (skipped) null else recoverOnUnderlay(network)
            main.post {
                recovery.finish(network, skipped, result)
                if (!closing.get() && result == SwitchResult.Blocked && TunnelSession.status.value == TunnelStatus.Active) {
                    TunnelSession.update(TunnelStatus.Blocked)
                }
                scheduleUnderlayRecovery()
            }
        }
    }

    private fun recoverOnUnderlay(network: Network): SwitchResult? {
        TraceLogger.event(TraceLayer.VPN_SVC, "underlay_handoff")
        val manager = coreManager ?: return null
        val dns = runCatching { dnsFor(getSystemService(ConnectivityManager::class.java), network) }
            .getOrNull() ?: return null
        // Refresh the process resolver first: the restarted core reuses the same
        // engine and must not dial the proxy through the previous network's DNS.
        try {
            manager.updateBootstrapDns(dns.address)
        } catch (_: Exception) {
            return null
        } catch (_: LinkageError) {
            return null
        }
        return TraceLogger.measure(TraceLayer.ADAPTER, "underlay_core_restart") {
            manager.restartCurrent(closing::get)
        }
    }

    private fun observeUnderlayDuringCapture() {
        journalScope.launch {
            TunnelJournal.capture.collect { capture ->
                stopUnderlayObservation()
                if (capture != null && !closing.get()) startUnderlayObservation(capture)
            }
        }
    }

    private fun startUnderlayObservation(capture: JournalCapture) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            // Network handles are transient keys for deduplication only and are never journaled.
            private val networks = mutableMapOf<Network, TunnelJournalEvent.Underlay>()
            private var last: TunnelJournalEvent.Underlay? = null

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (underlayCallback !== this || TunnelJournal.capture.value !== capture) return
                val wifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                val mobile = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                val state = if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                    JournalConnectivity.Validated else JournalConnectivity.Unvalidated
                val absent = JournalConnectivity.Absent
                networks[network] = TunnelJournalEvent.Underlay(
                    if (wifi) state else absent, if (mobile) state else absent, if (!wifi && !mobile) state else absent,
                )
                publish()
            }

            override fun onLost(network: Network) {
                if (underlayCallback !== this || TunnelJournal.capture.value !== capture) return
                if (networks.remove(network) != null) publish()
            }

            private fun publish() {
                val next = networks.values.fold(
                    TunnelJournalEvent.Underlay(JournalConnectivity.Absent, JournalConnectivity.Absent, JournalConnectivity.Absent),
                ) { a, b -> TunnelJournalEvent.Underlay(maxOf(a.wifi, b.wifi), maxOf(a.mobile, b.mobile), maxOf(a.other, b.other)) }
                if (next != last) {
                    last = next
                    TunnelJournal.record(capture, next)
                }
            }
        }
        try {
            // A passive callback (not requestNetwork): no routing change or active probes.
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, callback, main)
            underlayCallback = callback
        } catch (_: RuntimeException) {
            TunnelJournal.record(capture, TunnelJournalEvent.UnderlayUnavailable)
        }
    }

    private fun stopUnderlayObservation() {
        val callback = underlayCallback ?: return
        underlayCallback = null
        try {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(callback)
        } catch (_: RuntimeException) {
            // Journal observation must not prevent VPN cleanup.
        }
    }

    override fun onRevoke() {
        TraceLogger.event(TraceLayer.VPN_SVC, "vpn_revoked", level = TraceLevel.WARN)
        // Revocation can arrive off-main. Cancel worker progress before posting cleanup.
        if (closing.compareAndSet(false, true)) {
            main.post { finishOnMain(TunnelStatus.Idle) }
        }
    }

    override fun onDestroy() {
        if (closing.compareAndSet(false, true)) {
            finishOnMain(TunnelStatus.Idle, stopService = false)
        }
        super.onDestroy()
    }

    private fun finish(finalStatus: TunnelStatus) {
        if (closing.compareAndSet(false, true)) finishOnMain(finalStatus)
    }

    private fun finishOnMain(finalStatus: TunnelStatus, stopService: Boolean = true) {
        journalScope.cancel()
        TunnelSession.breakerNotice.value = null
        statusJob?.cancel()
        statusJob = null
        stopDevicePowerObservation()
        stopUnderlayObservation()
        underlayMonitor?.stop()
        underlayMonitor = null
        main.removeCallbacks(resumeRecovery)
        recovery.select(null)
        if (TunnelSession.status.value == TunnelStatus.Starting) {
            val outcome = if (finalStatus == TunnelStatus.Failed) TunnelStartOutcome.Failed else TunnelStartOutcome.Cancelled
            finishStartupJournal(outcome)
        }
        TunnelSession.pendingRequest = null
        TunnelSession.update(TunnelStatus.Stopping)
        val queue = TraceLogger.begin(TraceLayer.VPN_SVC, "stop_worker_queue")
        worker.execute {
            TraceLogger.end(queue)
            release()
            val mainQueue = TraceLogger.begin(TraceLayer.VPN_SVC, "stop_main_queue")
            main.post {
                TraceLogger.end(mainQueue)
                if (currentService === this) currentService = null
                if (stopService) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
                TunnelSession.update(finalStatus)
                if (notificationSettingsStore.read().enabled) {
                    StatusNotification.post(this@TunnelService, false, TunnelSession.serverName)
                }
            }
        }
    }

    private fun release() {
        try {
            TraceLogger.measure(TraceLayer.ADAPTER, "engine_close") { coreManager?.close() }
        } catch (_: Exception) {
            // Continue releasing the Android route even if native shutdown failed.
        } catch (_: LinkageError) {
            // A broken native binding must not keep the Android route open.
        } finally {
            coreManager = null
            runCatching { TraceLogger.measure(TraceLayer.VPN_SVC, "tun_close") { tun?.close() } }
            tun = null
        }
    }

    private fun showNotification(mode: AppRoutingMode) {
        StatusNotification.cancel(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_LOW),
        )
        val details = vpnNotificationDetails(
            liveNotificationSettings.value, TunnelSession.serverName, mode, TunnelTelemetry(),
        )
        startForeground(FOREGROUND_NOTIFICATION_ID, buildNotification(details))
        foregroundRoutingMode = mode
        lastNotificationDetails = details
        startDevicePowerObservation()
        startStatusUpdates()
    }

    private fun startDevicePowerObservation() {
        updateDevicePower()
        if (devicePowerRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        try {
            ContextCompat.registerReceiver(this, devicePowerReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            devicePowerRegistered = true
        } catch (_: RuntimeException) {
            // Keep the previous state; missing screen events must not stop the tunnel service.
        }
    }

    private fun updateDevicePower() {
        val power = getSystemService(PowerManager::class.java)
        devicePower.value = DevicePowerState(
            interactive = power?.isInteractive ?: true,
            powerSave = power?.isPowerSaveMode ?: false,
        )
    }

    private fun stopDevicePowerObservation() {
        if (!devicePowerRegistered) return
        devicePowerRegistered = false
        runCatching { unregisterReceiver(devicePowerReceiver) }
    }

    private fun refreshForegroundNotification(settings: NotificationSettings) {
        val mode = foregroundRoutingMode ?: return
        if (closing.get()) return
        val base = vpnNotificationDetails(settings, TunnelSession.serverName, mode, TunnelSession.telemetry.value)
        val details = if (activeConfig?.breaker?.enabled == true) {
            listOfNotNull("16KB-Breaker включён", base).joinToString("\n")
        } else base
        if (details == lastNotificationDetails) return
        getSystemService(NotificationManager::class.java).notify(FOREGROUND_NOTIFICATION_ID, buildNotification(details))
        lastNotificationDetails = details
    }

    private fun buildNotification(details: String?): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TunnelService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("Hray · VPN активен")
            .apply {
                if (details != null) setContentText(details).setStyle(Notification.BigTextStyle().bigText(details))
            }
            .setSmallIcon(R.drawable.ic_hray_vpn_status)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setContentIntent(open)
            .apply {
                if (activeConfig?.breaker?.enabled == true) {
                    val disable = PendingIntent.getService(
                        this@TunnelService, 2, Intent(this@TunnelService, TunnelService::class.java)
                            .setAction(ACTION_DISABLE_BREAKER), PendingIntent.FLAG_IMMUTABLE,
                    )
                    addAction(Notification.Action.Builder(null, "Выключить 16KB-Breaker", disable).build())
                }
            }
            .addAction(Notification.Action.Builder(null, "Отключить", stop).build())
            .build()
    }

    private data class SpeedDemand(
        val active: Boolean,
        val hasServer: Boolean,
        val speedInNotification: Boolean,
        val hasVisibleConsumer: Boolean,
        val power: DevicePowerState,
    )

    private data class PingDemand(
        val enabled: Boolean,
        val host: String?,
        val port: Int?,
        val intervalMs: Long,
    )

    private fun startStatusUpdates() {
        statusJob?.cancel()
        statusJob = statusScope.launch {
            coroutineScope {
                launch { runSpeedTelemetry() }
                launch { runPingTelemetry() }
            }
        }
    }

    /** Speed sampling runs only for a visible consumer or an interactive notification. */
    private suspend fun runSpeedTelemetry() {
        combine(
            TunnelSession.status,
            liveNotificationSettings,
            TunnelSession.telemetrySubscribers,
            devicePower,
            TunnelSession.serverTarget,
        ) { status, settings, subscribers, power, server ->
            SpeedDemand(
                active = status == TunnelStatus.Active,
                hasServer = server != null,
                speedInNotification = settings.speed,
                hasVisibleConsumer = subscribers > 0,
                power = power,
            )
        }.distinctUntilChanged().collectLatest { demand ->
            val interval = TelemetryPolicy.speedIntervalMs(
                active = demand.active,
                hasServer = demand.hasServer,
                speedInNotification = demand.speedInNotification,
                uiSubscribers = if (demand.hasVisibleConsumer) 1 else 0,
                power = demand.power,
            )
            if (TunnelSession.updateSpeed(null) && liveNotificationSettings.value.speed) {
                publishTelemetryIfActive()
            }
            if (interval == null) return@collectLatest

            var lastRx = uidRx()
            var lastTx = uidTx()
            var lastAt = SystemClock.elapsedRealtime()
            var lastSpeed: String? = null
            while (currentCoroutineContext().isActive) {
                delay(interval)
                val sampleAt = SystemClock.elapsedRealtime()
                val rx = uidRx()
                val tx = uidTx()
                val elapsed = (sampleAt - lastAt).coerceAtLeast(1L)
                val speed = if (rx >= 0 && tx >= 0 && lastRx >= 0 && lastTx >= 0) {
                    val down = (rx - lastRx).coerceAtLeast(0L) * 1000L / elapsed
                    val up = (tx - lastTx).coerceAtLeast(0L) * 1000L / elapsed
                    "↓ ${rate(down)} · ↑ ${rate(up)}"
                } else null
                lastRx = rx
                lastTx = tx
                lastAt = sampleAt
                if (speed != lastSpeed) {
                    lastSpeed = speed
                    if (TunnelSession.updateSpeed(speed) && liveNotificationSettings.value.speed) {
                        publishTelemetryIfActive()
                    }
                }
            }
        }
    }

    /** The optional probe sleeps until its next interval instead of polling for completion. */
    private suspend fun runPingTelemetry() {
        combine(
            TunnelSession.status,
            liveNotificationSettings,
            TunnelSession.serverTarget,
            devicePower,
        ) { status, settings, server, power ->
            val enabled = TelemetryPolicy.pingEnabled(
                active = status == TunnelStatus.Active,
                hasServer = server != null,
                pingInNotification = settings.ping,
                power = power,
            )
            PingDemand(
                enabled = enabled,
                host = server?.host.takeIf { enabled },
                port = server?.port.takeIf { enabled },
                intervalMs = if (enabled) TelemetryPolicy.pingIntervalMs(settings.pingIntervalSeconds) else 0L,
            )
        }.distinctUntilChanged().collectLatest { demand ->
            if (!demand.enabled) {
                if (TunnelSession.updatePing(null)) publishTelemetryIfActive()
                return@collectLatest
            }
            val host = demand.host ?: return@collectLatest
            val port = demand.port ?: return@collectLatest
            while (currentCoroutineContext().isActive) {
                val ping = withContext(Dispatchers.IO) {
                    TraceLogger.measure(TraceLayer.VPN_SVC, "server_tcp_probe") {
                        measureServerPing(host, port)
                    }
                }
                if (TunnelSession.updatePing(ping) && liveNotificationSettings.value.ping) {
                    publishTelemetryIfActive()
                }
                delay(demand.intervalMs)
            }
        }
    }

    private suspend fun publishTelemetryIfActive() {
        withContext(Dispatchers.Main) {
            if (!closing.get() && TunnelSession.status.value == TunnelStatus.Active) {
                refreshForegroundNotification(liveNotificationSettings.value)
            }
        }
    }

    private fun measureServerPing(host: String?, port: Int?): Int? {
        if (host == null || port == null) return null
        val network = underlayNetwork() ?: return null
        return try {
            Socket().use { socket ->
                val bound = try {
                    network.bindSocket(socket)
                    true
                } catch (_: Exception) {
                    protect(socket)
                }
                if (!bound) return null
                val started = SystemClock.elapsedRealtime()
                val resolved = TraceLogger.measure(TraceLayer.VPN_SVC, "server_probe_resolve") {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) network.getAllByName(host) else InetAddress.getAllByName(host)
                }
                val address = resolved.firstOrNull { it is Inet4Address } ?: resolved.firstOrNull() ?: return null
                TraceLogger.measure(TraceLayer.VPN_SVC, "server_probe_connect") {
                    socket.connect(InetSocketAddress(address, port), 2_000)
                }
                (SystemClock.elapsedRealtime() - started).toInt().coerceAtLeast(1)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun underlayNetwork(): Network? {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return null
        val active = manager.activeNetwork
        if (manager.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true) {
            return active
        }
        return manager.allNetworks.firstOrNull { network ->
            manager.getNetworkCapabilities(network)?.let { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            } == true
        }
    }

    private fun uidRx(): Long = TrafficStats.getUidRxBytes(Process.myUid())

    private fun uidTx(): Long = TrafficStats.getUidTxBytes(Process.myUid())

    private fun rate(bytesPerSecond: Long): String {
        val units = arrayOf("Б/с", "КБ/с", "МБ/с", "ГБ/с")
        var value = bytesPerSecond.toDouble()
        var unit = 0
        while (value >= 1000.0 && unit < units.lastIndex) {
            value /= 1000.0
            unit++
        }
        return String.format(Locale.ROOT, if (unit == 0) "%.0f %s" else "%.1f %s", value, units[unit])
    }

    internal companion object {
        const val TUN_MTU = 1400
        private const val CHANNEL = "vpn"
        private const val FOREGROUND_NOTIFICATION_ID = 1
        private const val ACTION_START = "dev.xrayvpn.START_TUNNEL"
        internal const val ACTION_STOP = "dev.xrayvpn.STOP_TUNNEL"
        private const val ACTION_DISABLE_BREAKER = "dev.xrayvpn.DISABLE_BREAKER"
        private const val MIN_UNDERLAY_RECOVERY_INTERVAL_MS = 2_500L
        private val worker = Executors.newSingleThreadExecutor()
        private var currentService: TunnelService? = null // Main-thread only.

        fun refreshNotification(settings: NotificationSettings) {
            check(Looper.myLooper() == Looper.getMainLooper())
            currentService?.let { service ->
                service.liveNotificationSettings.value = settings
                service.refreshForegroundNotification(settings)
            }
        }

        private fun finishStartupJournal(outcome: TunnelStartOutcome) {
            val startup = TunnelSession.startupJournal
            TunnelSession.startupJournal = null
            if (startup != null) TunnelJournal.finish(startup) { TunnelJournalEvent.StartFinished(outcome, it) }
        }

        fun start(context: Context, request: TunnelRequest): Boolean {
            check(Looper.myLooper() == Looper.getMainLooper())
            val status = TunnelSession.status.value
            if (status != TunnelStatus.Idle && status != TunnelStatus.Failed) return false
            TunnelSession.startupJournal = TunnelJournal.begin()
            TunnelSession.pendingRequest = request
            TunnelSession.update(TunnelStatus.Starting)
            return try {
                TraceLogger.measure(TraceLayer.IPC_JNI, "start_foreground_service") {
                    context.startForegroundService(Intent(context, TunnelService::class.java).setAction(ACTION_START))
                }
                true
            } catch (_: Exception) {
                TunnelSession.pendingRequest = null
                TunnelSession.update(TunnelStatus.Failed)
                finishStartupJournal(TunnelStartOutcome.Failed)
                false
            }
        }

        // Main-thread API. A true return means one result will be delivered on main.
        // Persist the selected profile only after Committed.
        @Suppress("UNUSED_PARAMETER") // Unlike start(), switching does not send a service intent.
        fun switch(
            context: Context,
            config: CoreConfig,
            onResult: (SwitchResult) -> Unit,
        ): Boolean {
            check(Looper.myLooper() == Looper.getMainLooper())
            return currentService?.queueSwitch(config, onResult = onResult) ?: false
        }

        fun stop(context: Context) {
            check(Looper.myLooper() == Looper.getMainLooper())
            TraceLogger.event(TraceLayer.APP, "disconnect_requested")
            currentService?.finish(TunnelStatus.Idle)
                ?: context.startService(Intent(context, TunnelService::class.java).setAction(ACTION_STOP))
        }
    }
}

private fun parseUnicastIpv4(value: String): InetAddress {
    val parts = value.split('.')
    require(parts.size == 4) { "Expected a numeric IPv4 address" }
    val octets = parts.map {
        require(it.length in 1..3 && (it.length == 1 || it.first() != '0') && it.all { char -> char in '0'..'9' }) {
            "Invalid IPv4 octet"
        }
        it.toInt().also { octet -> require(octet <= 255) { "Invalid IPv4 octet" } }
    }
    require(octets[0] in 1..223 && octets[0] != 127 && !(octets[0] == 169 && octets[1] == 254)) {
        "Expected a unicast IPv4 address"
    }
    return InetAddress.getByAddress(octets.map { it.toByte() }.toByteArray())
}
