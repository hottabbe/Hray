package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.ChimeraTrafficProfile
import dev.xrayvpn.profiles.GrpcSettings
import dev.xrayvpn.profiles.MkcpSettings
import dev.xrayvpn.profiles.MAX_WEB_SOCKET_HEARTBEAT_SECONDS
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings

internal data class XrayAdvancedOptions(
    val policy: XrayConnectionPolicy = XrayConnectionPolicy(),
    val grpcOverride: Boolean = false,
    val grpc: GrpcSettings = GrpcSettings(),
    val sniffHttp: Boolean = true,
    val sniffTls: Boolean = true,
    val sniffQuic: Boolean = true,
    val webSocketHeartbeatOverride: Int? = null,
    val httpUpgradeHost: String = "",
    val httpUpgradePath: String = "",
    val tlsFingerprint: String = "",
    val realityFingerprint: String = "",
    val httpUpgradeEarlyData: Int = 0,
    val xhttp: XhttpSettings = XhttpSettings(),
    val mkcp: MkcpSettings = MkcpSettings(),
    val useSubscriptionFragment: Boolean = true,
    val chimeraTrafficProfile: ChimeraTrafficProfile? = null,
) {
    init {
        require(httpUpgradeEarlyData in 0..65_535)
        require(SubscriptionParser.validFingerprint(tlsFingerprint, reality = false))
        require(SubscriptionParser.validFingerprint(realityFingerprint, reality = true))
        require(validHttpUpgradeHost(httpUpgradeHost))
        require(validHttpUpgradePath(httpUpgradePath))
        require(webSocketHeartbeatOverride == null || webSocketHeartbeatOverride in 0..MAX_WEB_SOCKET_HEARTBEAT_SECONDS)
        require(validService(grpc.serviceName))
        require(grpc.authority.isEmpty() || SubscriptionParser.normalizeHttpAuthority(grpc.authority) != null)
        require(validUserAgent(grpc.userAgent))
        require(grpc.idleTimeout >= 0 && grpc.healthCheckTimeout >= 0 && grpc.initialWindowSize >= 0)
    }

    fun grpcFor(imported: GrpcSettings, primary: Boolean): GrpcSettings =
        if (grpcOverride && primary) grpc.copy(
            authority = SubscriptionParser.normalizeHttpAuthority(grpc.authority).orEmpty(),
        ) else imported

    fun xhttpFor(profile: VlessProfile, primary: Boolean): XhttpSettings {
        val imported = profile.xhttpSettings ?: XhttpSettings()
        val effective = if (primary) imported.overlay(xhttp) else imported
        return if (effective.mode.isNotEmpty()) effective
        else effective.copy(mode = profile.xhttpMode.ifEmpty { "auto" })
    }

    fun webSocketHeartbeat(imported: Int, primary: Boolean): Int =
        if (primary) webSocketHeartbeatOverride ?: imported else imported

    fun fingerprintFor(imported: String, security: String, primary: Boolean): String {
        if (!primary) return imported
        return when (security) {
            "tls" -> tlsFingerprint
            "reality" -> realityFingerprint
            else -> ""
        }.ifEmpty { imported }
    }

    // The core reads ?ed= from the path on both client transports and removes it before the request.
    fun withEarlyData(path: String, enabled: Boolean): String {
        if (!enabled || httpUpgradeEarlyData <= 0 || path.isEmpty()) return path
        if (Regex("(?:^|&)ed=").containsMatchIn(path.substringAfter('?', ""))) return path
        return path + (if ('?' in path) '&' else '?') + "ed=$httpUpgradeEarlyData"
    }

    fun sniffProtocols(): List<String> = buildList {
        if (sniffHttp) add("http")
        if (sniffTls) add("tls")
        if (sniffQuic) add("quic")
    }

    companion object {
        fun validHttpUpgradeHost(value: String) =
            value.isEmpty() || SubscriptionParser.normalizeHttpAuthority(value) != null

        fun validHttpUpgradePath(value: String) =
            value.isEmpty() || SubscriptionParser.isTransportPath(value, VlessTransport.HTTP_UPGRADE)

        fun validService(value: String) =
            value.length <= 256 && !value.startsWith("//") && value.all { it in ' '..'~' }

        fun validUserAgent(value: String) = value.length <= 256 && value.all { it in ' '..'~' }
    }
}

internal data class XrayConnectionPolicy(
    val handshake: Int? = null,
    val connectionIdle: Int = 120,
    val uplinkOnly: Int? = null,
    val downlinkOnly: Int? = null,
    val bufferKib: Int? = null,
) {
    init {
        require(connectionIdle in 1..MAX_SECONDS)
        require(listOfNotNull(handshake, uplinkOnly, downlinkOnly).all { it in 1..MAX_SECONDS })
        require(bufferKib == null || bufferKib in 0..MAX_BUFFER_KIB)
    }

    companion object {
        const val MAX_SECONDS = 86_400
        const val MAX_BUFFER_KIB = 16_384
    }
}
