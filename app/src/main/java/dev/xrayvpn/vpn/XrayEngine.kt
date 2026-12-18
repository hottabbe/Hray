package dev.xrayvpn.vpn

import android.net.VpnService
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import libXray.DialerController
import libXray.LibXray
import libXray.ProcessFinder
import java.net.InetSocketAddress
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

// Both Android's descriptor and this engine are owned by the service's single worker.
// Xray duplicates the descriptor on each start; this class never closes the original.
internal class XrayEngine(
    private val service: VpnService,
    private val tun: ParcelFileDescriptor,
    private val tunMtu: Int,
    bootstrapDns: String,
    policies: List<AppTcpPolicy>,
) : VpnCoreEngine {
    private val appOwners = policies.associate { it.uid to it.packageName }
    private var rawLogging = false
    private var traceLogging = false
    @Volatile
    private var bootstrapDns = bootstrapDns

    override fun initialize(capture: JournalCapture?) {
        stop(capture) // Recover any unfinished cleanup from a previous service before starting.
        NativeXrayJournal.endTraceSession()
        if (NativeXrayJournal.active.value) NativeXrayJournal.endSession()
        rawLogging = NativeXrayJournal.startSession()
        traceLogging = NativeXrayJournal.startTraceSession()
    }

    override fun start(config: CoreConfig, capture: JournalCapture?) {
        check(!nativeMayBeRunning && !dnsNeedsReset)
        val xrayConfig = TraceLogger.measure(TraceLayer.TRANS, "xray_config_parse") { JSONObject(config.json) }
        xrayConfig.applyEstablishedTunMtu(tunMtu)
        val environment = xrayConfig.optJSONObject("env") ?: JSONObject()
        TraceLogger.measure(TraceLayer.ADAPTER, "geodata_prepare") {
            SubscriptionGeoData.installIfNeeded(service, xrayConfig)
        }?.let { environment.put("xray.location.asset", it) }
        xrayConfig.optJSONObject("dns")?.optJSONArray("servers")?.let { servers ->
            for (i in 0 until servers.length()) {
                val server = servers.optJSONObject(i) ?: continue
                if (server.optString("tag") == CORE_DNS_BOOTSTRAP_TAG) {
                    server.put("address", bootstrapDns.substringBeforeLast(':'))
                    server.put("port", bootstrapDns.substringAfterLast(':').toInt())
                }
            }
        }
        environment.put("xray.tun.fd", tun.fd.toString())
        xrayConfig.put("env", environment)
        if (rawLogging) {
            NativeXrayJournal.configure(xrayConfig)
            NativeXrayJournal.note("hray.settings " + environment.optString("hray.settings"))
        }
        if (traceLogging) NativeXrayJournal.configureTrace(xrayConfig)
        val tunedUids = buildSet {
            val rules = xrayConfig.optJSONObject("routing")?.optJSONArray("rules")
            if (rules != null) for (i in 0 until rules.length()) {
                val process = rules.optJSONObject(i)?.optJSONArray("process") ?: continue
                for (j in 0 until process.length()) process.optString(j).toIntOrNull()?.let { add(it) }
            }
        }
        check(activeService.compareAndSet(null, service))
        val tunedApps = if (tunedUids.isEmpty()) emptyMap() else appOwners.filterKeys { it in tunedUids }
        activeAppOwners.set(tunedApps)
        recognizedIn.set(null)
        capture?.let { capture ->
            TunnelJournal.record(capture, xrayConfig.journalCoreSettings(tunedApps.size))
        }
        val span = capture?.let(TunnelJournal::begin)
        span.measure(JournalPhase.CoreSocketCallbacks) {
            if (!registered) {
                TraceLogger.measure(TraceLayer.IPC_JNI, "register_socket_protector") {
                    LibXray.registerDialerController(protector)
                }
                registered = true
            }
            if (Build.VERSION.SDK_INT >= 30 && !finderRegistered && tunedUids.isNotEmpty()) {
                TraceLogger.measure(TraceLayer.IPC_JNI, "register_process_finder") {
                    LibXray.registerProcessFinder(finder, Build.VERSION.SDK_INT.toLong())
                }
                finderRegistered = true
            }
        }
        dnsNeedsReset = true
        span.measure(JournalPhase.CoreBootstrapResolver) {
            TraceLogger.measure(TraceLayer.IPC_JNI, "bootstrap_dns_setup") { LibXray.setDNS(protector, bootstrapDns) }
        }
        // A failed or malformed reply does not prove that native startup did nothing.
        nativeMayBeRunning = true
        span.measure(JournalPhase.CoreRunApi) {
            val payload = TraceLogger.measure(TraceLayer.TRANS, "xray_config_serialize") {
                JSONObject().put("xrayJson", xrayConfig.toString())
            }
            invoke("runXray", payload)
        }
    }

    override fun stop(capture: JournalCapture?) {
        // Never start another core after an unconfirmed stop. Keep the protector usable
        // until a stop succeeds or the user explicitly releases this Android VPN.
        val span = capture?.let(TunnelJournal::begin) ?: TunnelJournal.begin()
        if (nativeMayBeRunning) {
            span.measure(JournalPhase.CoreStopApi) { invoke("stopXray") }
            nativeMayBeRunning = false
        }
        try {
            if (dnsNeedsReset) {
                span.measure(JournalPhase.CoreResetResolver) {
                    TraceLogger.measure(TraceLayer.IPC_JNI, "bootstrap_dns_reset") { LibXray.resetDNS() }
                }
                dnsNeedsReset = false
            }
        } finally {
            activeAppOwners.set(emptyMap())
            activeService.set(null)
        }
    }

    /**
     * Swaps the process-wide Go resolver without restarting the core. The wiring
     * stays protected; only the upstream server changes after a handoff.
     */
    override fun updateBootstrapDns(server: String) {
        if (server == bootstrapDns && nativeMayBeRunning) {
            // The resolver already points at this endpoint; re-installing it would
            // only race in-flight lookups.
            return
        }
        if (nativeMayBeRunning) {
            TraceLogger.measure(TraceLayer.IPC_JNI, "bootstrap_dns_refresh") { LibXray.setDNS(protector, server) }
        }
        bootstrapDns = server
    }

    override fun close() {
        try {
            stop(null)
        } catch (e: Exception) {
            TunnelJournal.failure(JournalFailureStage.NativeShutdown, e)
            throw e
        } catch (e: LinkageError) {
            TunnelJournal.failure(JournalFailureStage.NativeShutdown, e)
            throw e
        } finally {
            if (traceLogging && !nativeMayBeRunning) {
                NativeXrayJournal.endTraceSession()
                traceLogging = false
            }
            if (rawLogging && !nativeMayBeRunning) {
                NativeXrayJournal.endSession()
                rawLogging = false
            }
            activeAppOwners.set(emptyMap())
            activeService.compareAndSet(service, null)
        }
    }

    private companion object {
        private val activeService = AtomicReference<VpnService>()
        private val activeAppOwners = AtomicReference<Map<Int, String>>(emptyMap())
        private val recognizedIn = AtomicReference<JournalCapture>()
        private val protector = DialerController { fd ->
            TraceLogger.measure(TraceLayer.VPN_SVC, "protect_socket") {
                fd in 0L..Int.MAX_VALUE.toLong() && activeService.get()?.protect(fd.toInt()) == true
            }.also { protected ->
                if (!protected) {
                    TraceLogger.event(TraceLayer.VPN_SVC, "protect_socket_rejected", level = TraceLevel.WARN)
                }
            }
        }
        // The binding is process-global. Access these only on the serialized tunnel worker.
        private var registered = false
        private var finderRegistered = false
        private val finder = ProcessFinder { network, src, srcPort, dst, dstPort ->
            if (Build.VERSION.SDK_INT < 30 || network != "tcp" ||
                srcPort !in 1L..65535L || dstPort !in 1L..65535L
            ) -1L else {
                val service = activeService.get()
                if (service == null) -1L else {
                    try {
                        val local = InetSocketAddress(InetAddresses.parseNumericAddress(src), srcPort.toInt())
                        val remote = InetSocketAddress(InetAddresses.parseNumericAddress(dst), dstPort.toInt())
                        val uid = service.getSystemService(ConnectivityManager::class.java)
                            .getConnectionOwnerUid(OsConstants.IPPROTO_TCP, local, remote)
                        val expected = activeAppOwners.get()[uid]
                        if (expected != null && service.packageManager.getPackagesForUid(uid)?.singleOrNull() == expected) {
                            val capture = TunnelJournal.capture.value
                            val previous = recognizedIn.get()
                            if (capture != null && previous !== capture && recognizedIn.compareAndSet(previous, capture)) {
                                TunnelJournal.record(capture, TunnelJournalEvent.TunedTcpOwnerRecognized)
                            }
                            uid.toLong()
                        } else -1L
                    } catch (_: RuntimeException) {
                        -1L
                    }
                }
            }
        }
        private var nativeMayBeRunning = false
        private var dnsNeedsReset = false

        private fun invoke(method: String, payload: JSONObject? = null) {
            val request = JSONObject().put("apiVersion", 3).put("method", method)
            if (payload != null) request.put("payload", payload)
            TraceLogger.event(TraceLayer.ADAPTER, "native_operation_requested", method)
            val serialized = request.toString()
            val reply = TraceLogger.measure(TraceLayer.IPC_JNI, method) { LibXray.invoke(serialized) }
            val success = JSONObject(reply).optBoolean("success")
            TraceLogger.event(
                TraceLayer.ADAPTER, "native_operation_result", "method=$method success=$success",
                if (success) TraceLevel.INFO else TraceLevel.WARN,
            )
            check(success) { "Native tunnel operation failed" }
        }
    }
}

// Only inspect fixed, app-generated config fields. Values outside the allowlist become categories.
private fun JSONObject.journalCoreSettings(tunedAppCount: Int): TunnelJournalEvent.CoreSettings {
    val outbounds = optJSONArray("outbounds")
    val all = (0 until (outbounds?.length() ?: 0)).mapNotNull { outbounds?.optJSONObject(it) }
    val vless = all.filter { it.optString("protocol") == "vless" }
    val proxy = vless.firstOrNull { it.optString("tag") == "proxy" } ?: vless.firstOrNull()
    val stream = proxy?.optJSONObject("streamSettings")
    val mux = proxy?.optJSONObject("mux")?.takeIf { it.optBoolean("enabled") }
    val tcpMux = mux?.optInt("concurrency", -1)?.let { it >= 0 } == true
    val udpMux = mux?.optInt("xudpConcurrency", -1)?.let { it >= 0 } == true
    val keepalive = stream?.optJSONObject("sockopt")
    val dialerTag = keepalive?.optString("dialerProxy").orEmpty()
    val relay = if (dialerTag.isEmpty()) stream else
        vless.firstOrNull { it.optString("tag") == dialerTag }?.optJSONObject("streamSettings")
    val relayTls = relay?.optJSONObject("tlsSettings")
    val chimera = when {
        relay?.optString("network") == "chimera" -> if (dialerTag.isNotEmpty()) JournalChimera.A2 else JournalChimera.A1
        relay?.optString("network") != "xhttp" || relayTls?.optString("fingerprint") != "yandex" ||
            relayTls.optString("minVersion") != "1.2" || relayTls.optString("maxVersion") != "1.2" ||
            relayTls.optJSONArray("alpn")?.optString(0) != "h2" -> JournalChimera.Off
        relay.optJSONObject("xhttpSettings")?.optString("mode") == "chimera-16kb" -> JournalChimera.Breaker
        dialerTag.isNotEmpty() -> JournalChimera.A2
        else -> JournalChimera.A1
    }
    val user = proxy?.optJSONObject("settings")?.optJSONArray("vnext")?.optJSONObject(0)
        ?.optJSONArray("users")?.optJSONObject(0)
    val idle = keepalive?.optInt("tcpKeepAliveIdle") ?: 0
    val interval = keepalive?.optInt("tcpKeepAliveInterval") ?: 0
    val sniffing = optJSONArray("inbounds")?.optJSONObject(0)?.optJSONObject("sniffing")
    return TunnelJournalEvent.CoreSettings(
        transport = when (stream?.optString("network")) {
            "tcp" -> JournalTransport.Tcp
            "ws" -> JournalTransport.WebSocket
            "xhttp" -> JournalTransport.XHttp
            "chimera" -> JournalTransport.Chimera
            else -> JournalTransport.Other
        },
        security = when (stream?.optString("security")) {
            "tls" -> JournalSecurity.Tls
            "reality" -> JournalSecurity.Reality
            else -> JournalSecurity.Other
        },
        vision = when (user?.optString("flow")) {
            "xtls-rprx-vision" -> JournalVision.Standard
            "xtls-rprx-vision-udp443" -> JournalVision.Udp443Allowed
            else -> JournalVision.Off
        },
        mux = when {
            mux == null -> JournalMux.Off
            tcpMux && udpMux -> JournalMux.TcpAndUdp
            tcpMux -> JournalMux.TcpOnly
            udpMux -> JournalMux.UdpOnly
            else -> JournalMux.EnabledWithoutConcurrency
        },
        udp443 = when (mux?.optString("xudpProxyUDP443")) {
            "allow" -> JournalUdp443.Allow
            "reject" -> JournalUdp443.Reject
            "skip" -> JournalUdp443.Skip
            else -> JournalUdp443.Default
        },
        fragmentation = stream?.has("finalmask") == true,
        keepalive = when {
            idle < 0 || interval < 0 -> JournalKeepalive.Disabled
            idle > 0 || interval > 0 -> JournalKeepalive.Custom
            else -> JournalKeepalive.Default
        },
        keepaliveIdleSeconds = idle,
        keepaliveIntervalSeconds = interval,
        sniffing = when {
            sniffing?.optBoolean("enabled") != true -> JournalSniffing.Off
            sniffing.optBoolean("routeOnly") -> JournalSniffing.RouteOnly
            else -> JournalSniffing.DestinationOverride
        },
        coreDns = has("dns"),
        tunedAppCount = tunedAppCount,
        vlessOutbounds = vless.size,
        chainedOutbounds = vless.count { it.optJSONObject("streamSettings")?.optJSONObject("sockopt")?.has("dialerProxy") == true },
        fragmentedOutbounds = vless.count { it.optJSONObject("streamSettings")?.has("finalmask") == true },
        routeCount = optJSONObject("routing")?.optJSONArray("rules")?.length() ?: 0,
        tcpFastOpen = vless.any {
            it.optJSONObject("streamSettings")?.optJSONObject("sockopt")?.optBoolean("tcpFastOpen") == true
        },
        telegramWarm = vless.any { it.optString("tag") == TELEGRAM_WARM_TAG },
        chimera = chimera,
    )
}
