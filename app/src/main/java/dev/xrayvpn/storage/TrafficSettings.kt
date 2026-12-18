package dev.xrayvpn.storage

import android.content.Context
import dev.xrayvpn.profiles.GrpcSettings
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.MkcpSettings
import dev.xrayvpn.profiles.XhttpXmux
import dev.xrayvpn.vpn.CoreDnsOptions
import dev.xrayvpn.vpn.CoreTrafficOptions
import dev.xrayvpn.vpn.DnsQueryStrategy
import dev.xrayvpn.vpn.VpnInterfaceOptions
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.XrayConnectionPolicy

internal data class TrafficSettings(
    val vpn: VpnInterfaceOptions = VpnInterfaceOptions(),
    val core: CoreTrafficOptions = CoreTrafficOptions(),
    val dns: CoreDnsOptions = CoreDnsOptions(enabled = true),
    val advanced: XrayAdvancedOptions = XrayAdvancedOptions(),
)

internal class TrafficSettingsStore(context: Context, prefsName: String = "traffic") {
    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    val configured: Boolean get() = prefs.getBoolean("configured", false)

    fun markConfigured() = prefs.edit().putBoolean("configured", true).apply()

    fun read(): TrafficSettings {
        val defaults = TrafficSettings()
        val vpn = defaults.vpn
        val core = defaults.core
        val dns = defaults.dns
        return runCatching {
            TrafficSettings(
                vpn.copy(
                    mtu = prefs.getInt("mtu", vpn.mtu),
                    address = prefs.getString("address", null) ?: vpn.address,
                    dns = prefs.getString("dns", null) ?: vpn.dns,
                    bypassLan = prefs.getBoolean("bypassLan", vpn.bypassLan),
                ),
                core.copy(
                    sniffing = prefs.getBoolean("sniffing", core.sniffing),
                    routeOnly = prefs.getBoolean("routeOnly", core.routeOnly),
                    muxEnabled = prefs.getBoolean("muxEnabled", core.muxEnabled),
                    muxTcp = prefs.getInt("muxTcp", core.muxTcp),
                    muxXudp = prefs.getInt("muxXudp", core.muxXudp),
                    udp443 = prefs.getString("udp443", null) ?: core.udp443,
                    fragmentEnabled = prefs.getBoolean("fragmentEnabled", core.fragmentEnabled),
                    fragmentPackets = prefs.getString("fragmentPackets", null) ?: core.fragmentPackets,
                    fragmentLength = prefs.getString("fragmentLength", null) ?: core.fragmentLength,
                    fragmentInterval = prefs.getString("fragmentInterval", null) ?: core.fragmentInterval,
                    fragmentMaxSplit = prefs.getString("fragmentMaxSplit", null) ?: core.fragmentMaxSplit,
                    fastTcpHandshake = prefs.getBoolean("fastTcpHandshake", false),
                    warmTelegramOnConnect = prefs.getBoolean("warmTelegramOnConnect", false),
                    warmRefill = prefs.getBoolean("warmRefill", false),
                    warmMedia = prefs.getBoolean("warmMedia", false),
                    icmpUdp443 = prefs.getBoolean("icmpUdp443", false),
                    udpMux = prefs.getBoolean("udpMux", false),
                    fastDialBudget = prefs.getBoolean("fastDialBudget", false),
                    forceTls12 = prefs.getBoolean("forceTls12", core.forceTls12),
                    chimeraEnabled = prefs.getBoolean("chimeraEnabled", core.chimeraEnabled),
                    chimeraBreakerEnabled = prefs.getBoolean("chimeraBreakerEnabled", core.chimeraBreakerEnabled),
                    chimeraTls13 = prefs.getBoolean("chimeraTls13", core.chimeraTls13),
                    tcpUplinkKibPerSecond = prefs.getInt("tcpUplinkKibPerSecond", core.tcpUplinkKibPerSecond),
                    tcpKeepAliveIdle = prefs.getInt("keepAliveIdle", core.tcpKeepAliveIdle),
                    tcpKeepAliveInterval = prefs.getInt("keepAliveInterval", core.tcpKeepAliveInterval),
                    tcpUserTimeoutMs = prefs.getInt("tcpUserTimeoutMs", core.tcpUserTimeoutMs),
                ).also { it.validate() },
                dns.copy(
                    enabled = prefs.getBoolean("coreDns", dns.enabled),
                    upstream = prefs.getString("dnsUpstream", null) ?: dns.upstream,
                    port = prefs.getInt("dnsUpstreamPort", dns.port),
                    queryStrategy = DnsQueryStrategy.entries.firstOrNull {
                        it.wireName == prefs.getString("dnsQueryStrategy", null)
                    } ?: dns.queryStrategy,
                    cache = prefs.getBoolean("dnsCache", dns.cache),
                    serveStale = prefs.getBoolean("dnsServeStale", dns.serveStale),
                    staleTtl = prefs.getInt("dnsStaleTtl", dns.staleTtl).coerceIn(0, 86_400),
                ),
                readAdvanced(),
            )
        }.getOrDefault(defaults)
    }

    private fun readAdvanced() = runCatching {
        fun optional(key: String) = prefs.getInt(key, -1).takeIf { it != -1 }
        XrayAdvancedOptions(
            XrayConnectionPolicy(
                optional("xrayHandshake"), prefs.getInt("xrayConnIdle", 120),
                optional("xrayUplinkOnly"), optional("xrayDownlinkOnly"), optional("xrayBufferKib"),
            ),
            grpcOverride = prefs.getBoolean("grpcOverride", false),
            grpc = GrpcSettings(
                serviceName = prefs.getString("grpcServiceName", null).orEmpty(),
                authority = prefs.getString("grpcAuthority", null).orEmpty(),
                multiMode = prefs.getBoolean("grpcMultiMode", false),
                idleTimeout = prefs.getInt("grpcIdleTimeout", 0),
                healthCheckTimeout = prefs.getInt("grpcHealthTimeout", 0),
                permitWithoutStream = prefs.getBoolean("grpcPermitWithoutStream", false),
                initialWindowSize = prefs.getInt("grpcWindow", 0),
                userAgent = prefs.getString("grpcUserAgent", null).orEmpty(),
            ),
            sniffHttp = prefs.getBoolean("sniffHttp", true),
            sniffTls = prefs.getBoolean("sniffTls", true),
            sniffQuic = prefs.getBoolean("sniffQuic", true),
            webSocketHeartbeatOverride = optional("wsHeartbeatOverride"),
            mkcp = MkcpSettings(optional("mkcpMtu"), optional("mkcpTti"), optional("mkcpUplink"),
                optional("mkcpDownlink"), optional("mkcpCwnd"), optional("mkcpWindow")),
            httpUpgradeHost = prefs.getString("httpUpgradeHost", null).orEmpty(),
            httpUpgradePath = prefs.getString("httpUpgradePath", null).orEmpty(),
            tlsFingerprint = prefs.getString("tlsFingerprint", null).orEmpty(),
            realityFingerprint = prefs.getString("realityFingerprint", null).orEmpty(),
            httpUpgradeEarlyData = prefs.getInt("earlyData", 0),
            useSubscriptionFragment = prefs.getBoolean("useSubscriptionFragment", true),
            xhttp = XhttpSettings(
                mode = prefs.getString("xhMode", null).orEmpty(),
                xPaddingBytes = prefs.getString("xhPaddingBytes", null).orEmpty(),
                xPaddingObfsMode = prefs.getString("xhPaddingObfs", null)?.toBooleanStrictOrNull(),
                xPaddingKey = prefs.getString("xhPaddingKey", null).orEmpty(),
                xPaddingHeader = prefs.getString("xhPaddingHeader", null).orEmpty(),
                xPaddingPlacement = prefs.getString("xhPaddingPlacement", null).orEmpty(),
                xPaddingMethod = prefs.getString("xhPaddingMethod", null).orEmpty(),
                uplinkHttpMethod = prefs.getString("xhUplinkMethod", null).orEmpty(),
                sessionIdPlacement = prefs.getString("xhSessionPlacement", null).orEmpty(),
                sessionIdKey = prefs.getString("xhSessionKey", null).orEmpty(),
                seqPlacement = prefs.getString("xhSeqPlacement", null).orEmpty(),
                seqKey = prefs.getString("xhSeqKey", null).orEmpty(),
                uplinkDataPlacement = prefs.getString("xhDataPlacement", null).orEmpty(),
                uplinkDataKey = prefs.getString("xhDataKey", null).orEmpty(),
                uplinkChunkSize = prefs.getString("xhChunkSize", null).orEmpty(),
                noGrpcHeader = prefs.getString("xhNoGrpc", null)?.toBooleanStrictOrNull(),
                noSseHeader = prefs.getString("xhNoSse", null)?.toBooleanStrictOrNull(),
                scMaxEachPostBytes = prefs.getString("xhMaxPost", null).orEmpty(),
                scMinPostsIntervalMs = prefs.getString("xhPostInterval", null).orEmpty(),
                scMaxBufferedPosts = prefs.getString("xhBufferedPosts", null)?.toLongOrNull(),
                scStreamUpServerSecs = prefs.getString("xhStreamSecs", null).orEmpty(),
                xmux = XhttpXmux(
                    prefs.getString("xhXmuxConcurrency", null).orEmpty(),
                    prefs.getString("xhXmuxConnections", null).orEmpty(),
                    prefs.getString("xhXmuxReuse", null).orEmpty(),
                    prefs.getString("xhXmuxRequests", null).orEmpty(),
                    prefs.getString("xhXmuxReusable", null).orEmpty(),
                    prefs.getString("xhXmuxKeepalive", null)?.toLongOrNull(),
                ),
            ),
        )
    }.getOrDefault(XrayAdvancedOptions())

    fun write(settings: TrafficSettings) {
        val (vpn, core, dns, advanced) = settings
        val (policy, grpcOverride, grpc) = advanced
        prefs.edit()
            .putInt("mtu", vpn.mtu)
            .putString("address", vpn.address)
            .putString("dns", vpn.dns)
            .putBoolean("bypassLan", vpn.bypassLan)
            .putBoolean("sniffing", core.sniffing)
            .putBoolean("routeOnly", core.routeOnly)
            .putBoolean("muxEnabled", core.muxEnabled)
            .putInt("muxTcp", core.muxTcp)
            .putInt("muxXudp", core.muxXudp)
            .putString("udp443", core.udp443)
            .putBoolean("fragmentEnabled", core.fragmentEnabled)
            .putString("fragmentPackets", core.fragmentPackets)
            .putString("fragmentLength", core.fragmentLength)
            .putString("fragmentInterval", core.fragmentInterval)
            .putString("fragmentMaxSplit", core.fragmentMaxSplit)
            .putBoolean("fastTcpHandshake", core.fastTcpHandshake)
            .putBoolean("warmTelegramOnConnect", core.warmTelegramOnConnect)
            .putBoolean("warmRefill", core.warmRefill)
            .putBoolean("warmMedia", core.warmMedia)
            .putBoolean("icmpUdp443", core.icmpUdp443)
            .putBoolean("udpMux", core.udpMux)
            .putBoolean("fastDialBudget", core.fastDialBudget)
            .putBoolean("forceTls12", core.forceTls12)
            .putBoolean("chimeraEnabled", core.chimeraEnabled)
            .putBoolean("chimeraBreakerEnabled", core.chimeraBreakerEnabled)
            .putBoolean("chimeraTls13", core.chimeraTls13)
            .putInt("tcpUplinkKibPerSecond", core.tcpUplinkKibPerSecond)
            .putInt("keepAliveIdle", core.tcpKeepAliveIdle)
            .putInt("keepAliveInterval", core.tcpKeepAliveInterval)
            .putInt("tcpUserTimeoutMs", core.tcpUserTimeoutMs)
            .putBoolean("coreDns", dns.enabled)
            .putString("dnsUpstream", dns.upstream)
            .putInt("dnsUpstreamPort", dns.port)
            .putString("dnsQueryStrategy", dns.queryStrategy.wireName)
            .putBoolean("dnsCache", dns.cache)
            .putBoolean("dnsServeStale", dns.serveStale)
            .putInt("dnsStaleTtl", dns.staleTtl)
            .putInt("xrayHandshake", policy.handshake ?: -1)
            .putInt("xrayConnIdle", policy.connectionIdle)
            .putInt("xrayUplinkOnly", policy.uplinkOnly ?: -1)
            .putInt("xrayDownlinkOnly", policy.downlinkOnly ?: -1)
            .putInt("xrayBufferKib", policy.bufferKib ?: -1)
            .putBoolean("grpcOverride", grpcOverride)
            .putString("grpcServiceName", grpc.serviceName)
            .putString("grpcAuthority", grpc.authority)
            .putBoolean("grpcMultiMode", grpc.multiMode)
            .putInt("grpcIdleTimeout", grpc.idleTimeout)
            .putInt("grpcHealthTimeout", grpc.healthCheckTimeout)
            .putBoolean("grpcPermitWithoutStream", grpc.permitWithoutStream)
            .putInt("grpcWindow", grpc.initialWindowSize)
            .putString("grpcUserAgent", grpc.userAgent)
            .putBoolean("sniffHttp", advanced.sniffHttp)
            .putBoolean("sniffTls", advanced.sniffTls)
            .putBoolean("sniffQuic", advanced.sniffQuic)
            .putBoolean("useSubscriptionFragment", advanced.useSubscriptionFragment)
            .putBoolean("configured", true)
            .putInt("wsHeartbeatOverride", advanced.webSocketHeartbeatOverride ?: -1)
            .putInt("mkcpMtu", advanced.mkcp.mtu ?: -1)
            .putInt("mkcpTti", advanced.mkcp.tti ?: -1)
            .putInt("mkcpUplink", advanced.mkcp.uplinkCapacity ?: -1)
            .putInt("mkcpDownlink", advanced.mkcp.downlinkCapacity ?: -1)
            .putInt("mkcpCwnd", advanced.mkcp.cwndMultiplier ?: -1)
            .putInt("mkcpWindow", advanced.mkcp.maxSendingWindow ?: -1)
            .putString("httpUpgradeHost", advanced.httpUpgradeHost)
            .putString("httpUpgradePath", advanced.httpUpgradePath)
            .putString("tlsFingerprint", advanced.tlsFingerprint)
            .putString("realityFingerprint", advanced.realityFingerprint)
            .putInt("earlyData", advanced.httpUpgradeEarlyData)
            .putString("xhMode", advanced.xhttp.mode)
            .putString("xhPaddingBytes", advanced.xhttp.xPaddingBytes)
            .putString("xhPaddingObfs", advanced.xhttp.xPaddingObfsMode?.toString())
            .putString("xhPaddingKey", advanced.xhttp.xPaddingKey)
            .putString("xhPaddingHeader", advanced.xhttp.xPaddingHeader)
            .putString("xhPaddingPlacement", advanced.xhttp.xPaddingPlacement)
            .putString("xhPaddingMethod", advanced.xhttp.xPaddingMethod)
            .putString("xhUplinkMethod", advanced.xhttp.uplinkHttpMethod)
            .putString("xhSessionPlacement", advanced.xhttp.sessionIdPlacement)
            .putString("xhSessionKey", advanced.xhttp.sessionIdKey)
            .putString("xhSeqPlacement", advanced.xhttp.seqPlacement)
            .putString("xhSeqKey", advanced.xhttp.seqKey)
            .putString("xhDataPlacement", advanced.xhttp.uplinkDataPlacement)
            .putString("xhDataKey", advanced.xhttp.uplinkDataKey)
            .putString("xhChunkSize", advanced.xhttp.uplinkChunkSize)
            .putString("xhNoGrpc", advanced.xhttp.noGrpcHeader?.toString())
            .putString("xhNoSse", advanced.xhttp.noSseHeader?.toString())
            .putString("xhMaxPost", advanced.xhttp.scMaxEachPostBytes)
            .putString("xhPostInterval", advanced.xhttp.scMinPostsIntervalMs)
            .putString("xhBufferedPosts", advanced.xhttp.scMaxBufferedPosts?.toString())
            .putString("xhStreamSecs", advanced.xhttp.scStreamUpServerSecs)
            .putString("xhXmuxConcurrency", advanced.xhttp.xmux.maxConcurrency)
            .putString("xhXmuxConnections", advanced.xhttp.xmux.maxConnections)
            .putString("xhXmuxReuse", advanced.xhttp.xmux.cMaxReuseTimes)
            .putString("xhXmuxRequests", advanced.xhttp.xmux.hMaxRequestTimes)
            .putString("xhXmuxReusable", advanced.xhttp.xmux.hMaxReusableSecs)
            .putString("xhXmuxKeepalive", advanced.xhttp.xmux.hKeepAlivePeriod?.toString())
            .apply()
    }
}
