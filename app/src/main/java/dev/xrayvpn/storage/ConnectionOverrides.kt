package dev.xrayvpn.storage

import dev.xrayvpn.profiles.GrpcSettings
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.XrayConnectionPolicy

internal class ScopedSettings(val parent: TrafficSettings, overrides: ConnectionOverrides) {
    val current = overrides.applyTo(parent)
}

/** gRPC is a full replacement on the wire. Seed it in memory, not in preferences. */
internal fun TrafficSettings.withGrpcDefaults(imported: GrpcSettings?): TrafficSettings =
    if (imported == null || advanced.grpcOverride || advanced.grpc != GrpcSettings()) this
    else copy(advanced = advanced.copy(grpc = imported))

/**
 * Persist only the choices made at this level. Editing one timeout must not pin the
 * other defaults to yesterday's subscription, or copy a provider's values into preferences.
 * The TUN, DNS and app policies are owned by the active VPN, even during a hot switch.
 */
internal class ConnectionOverrides(val values: TrafficSettings, val fields: Set<String>) {
    fun applyTo(parent: TrafficSettings): TrafficSettings =
        if (fields.isEmpty()) parent else merge(parent, values) { name, _ -> name in fields }

    companion object {
        val empty = ConnectionOverrides(TrafficSettings(), emptySet())

        fun legacy(advanced: XrayAdvancedOptions): ConnectionOverrides {
            val defaults = TrafficSettings()
            val changes = between(defaults, defaults.copy(advanced = advanced))
            // v1's gRPC override replaced the entire block, including explicit zeros and blanks.
            if (!advanced.grpcOverride && advanced.grpc == GrpcSettings()) return changes
            return ConnectionOverrides(changes.values, changes.fields + "legacyGrpc")
        }

        fun between(parent: TrafficSettings, value: TrafficSettings): ConnectionOverrides {
            val fields = mutableSetOf<String>()
            merge(parent, value) { name, changed -> changed && fields.add(name) }
            return ConnectionOverrides(value, fields)
        }

        private fun merge(
            parent: TrafficSettings,
            value: TrafficSettings,
            use: (String, Boolean) -> Boolean,
        ): TrafficSettings {
            fun <T> pick(name: String, base: T, local: T): T = if (use(name, base != local)) local else base
            val core = parent.core
            val next = value.core
            val advanced = parent.advanced
            val other = value.advanced
            val policy = advanced.policy
            val updated = other.policy
            val grpc = advanced.grpc
            val custom = other.grpc
            // These values are validated as a pair; never mix halves from two levels.
            val keepAlive = pick(
                "keepAlive", core.tcpKeepAliveIdle to core.tcpKeepAliveInterval,
                next.tcpKeepAliveIdle to next.tcpKeepAliveInterval,
            )
            return parent.copy(
                core = core.copy(
                    sniffing = pick("sniffing", core.sniffing, next.sniffing),
                    muxEnabled = pick("mux", core.muxEnabled, next.muxEnabled),
                    muxTcp = pick("muxTcp", core.muxTcp, next.muxTcp),
                    muxXudp = pick("muxXudp", core.muxXudp, next.muxXudp),
                    udp443 = pick("udp443", core.udp443, next.udp443),
                    udpMux = pick("udpMux", core.udpMux, next.udpMux),
                    fragmentEnabled = pick("fragment", core.fragmentEnabled, next.fragmentEnabled),
                    fragmentPackets = pick("packets", core.fragmentPackets, next.fragmentPackets),
                    fragmentLength = pick("length", core.fragmentLength, next.fragmentLength),
                    fragmentInterval = pick("interval", core.fragmentInterval, next.fragmentInterval),
                    fragmentMaxSplit = pick("maxSplit", core.fragmentMaxSplit, next.fragmentMaxSplit),
                    tcpKeepAliveIdle = keepAlive.first,
                    tcpKeepAliveInterval = keepAlive.second,
                    tcpUserTimeoutMs = pick("timeout", core.tcpUserTimeoutMs, next.tcpUserTimeoutMs),
                ),
                advanced = advanced.copy(
                    policy = XrayConnectionPolicy(
                        handshake = pick("handshake", policy.handshake, updated.handshake),
                        connectionIdle = pick("idle", policy.connectionIdle, updated.connectionIdle),
                        uplinkOnly = pick("up", policy.uplinkOnly, updated.uplinkOnly),
                        downlinkOnly = pick("down", policy.downlinkOnly, updated.downlinkOnly),
                        bufferKib = pick("buffer", policy.bufferKib, updated.bufferKib),
                    ),
                    sniffHttp = pick("http", advanced.sniffHttp, other.sniffHttp),
                    sniffTls = pick("tls", advanced.sniffTls, other.sniffTls),
                    sniffQuic = pick("quic", advanced.sniffQuic, other.sniffQuic),
                    useSubscriptionFragment = pick("providerFragment", advanced.useSubscriptionFragment, other.useSubscriptionFragment),
                    tlsFingerprint = pick("tlsFp", advanced.tlsFingerprint, other.tlsFingerprint),
                    realityFingerprint = pick("realityFp", advanced.realityFingerprint, other.realityFingerprint),
                    chimeraTrafficProfile = pick("chimeraTraffic", advanced.chimeraTrafficProfile, other.chimeraTrafficProfile),
                    grpcOverride = pick("grpcOverride", advanced.grpcOverride, other.grpcOverride),
                    grpc = if (use("legacyGrpc", false)) custom else GrpcSettings(
                        serviceName = pick("grpcService", grpc.serviceName, custom.serviceName),
                        authority = pick("grpcAuthority", grpc.authority, custom.authority),
                        multiMode = pick("grpcMulti", grpc.multiMode, custom.multiMode),
                        idleTimeout = pick("grpcIdle", grpc.idleTimeout, custom.idleTimeout),
                        healthCheckTimeout = pick("grpcHealth", grpc.healthCheckTimeout, custom.healthCheckTimeout),
                        permitWithoutStream = pick("grpcPermit", grpc.permitWithoutStream, custom.permitWithoutStream),
                        initialWindowSize = pick("grpcWindow", grpc.initialWindowSize, custom.initialWindowSize),
                        userAgent = pick("grpcAgent", grpc.userAgent, custom.userAgent),
                    ),
                    webSocketHeartbeatOverride = pick("wsPing", advanced.webSocketHeartbeatOverride, other.webSocketHeartbeatOverride),
                    httpUpgradeHost = pick("upgradeHost", advanced.httpUpgradeHost, other.httpUpgradeHost),
                    httpUpgradePath = pick("upgradePath", advanced.httpUpgradePath, other.httpUpgradePath),
                    httpUpgradeEarlyData = pick("earlyData", advanced.httpUpgradeEarlyData, other.httpUpgradeEarlyData),
                    xhttp = pick("xhttp", advanced.xhttp, other.xhttp),
                    mkcp = pick("mkcp", advanced.mkcp, other.mkcp),
                ),
            )
        }
    }
}
