package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.SubscriptionFragment
import dev.xrayvpn.profiles.UserRouteKind
import dev.xrayvpn.profiles.UserRouteRule
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.chimeraBreakerConfigured

/** Values shared by the connection editor and the native configuration builder. */
internal val VlessProfile.primaryHop: VlessProfile
    get() {
        val plan = subscriptionPlan ?: return this
        return plan.nodes.firstOrNull { it.tag == plan.defaultTag }?.profile ?: plan.nodes.firstOrNull()?.profile ?: this
    }

internal fun VlessProfile.requiredSniffing(userRules: List<UserRouteRule>): List<String>? {
    val plan = subscriptionPlan
    plan?.routeOnlySniffing?.takeIf { it.isNotEmpty() }?.let { return it }
    return if (userRules.any { it.kind != UserRouteKind.IP } ||
        plan?.routes?.any { it.domains.isNotEmpty() || it.protocols.isNotEmpty() } == true
    ) listOf("http", "tls", "quic") else null
}

internal val VlessProfile.allowsChimeraTls13: Boolean
    get() = transport == VlessTransport.CHIMERA && chimeraSettings?.allowTls13 == true && chimeraSettings.route12 == null

internal fun VlessProfile.clientHello(advanced: XrayAdvancedOptions, primary: Boolean): String = when {
    transport == VlessTransport.MKCP || security == "none" -> ""
    isChimeraStrictProfile && security == "tls" -> "yandex"
    else -> advanced.fingerprintFor(fingerprint, security, primary)
}

internal fun VlessProfile.xhttpModeFor(effective: XhttpSettings, autoBreaker: Boolean): String {
    val configured = effective.mode.ifEmpty { xhttpMode }.ifEmpty { "auto" }
    if (!isChimeraStrictProfile) return configured
    return if (chimeraBreakerConfigured || autoBreaker || configured == XhttpSettings.CHIMERA_BREAKER_MODE) {
        XhttpSettings.CHIMERA_BREAKER_MODE
    } else "stream-one"
}

internal fun VlessProfile.tcpTimeout(options: CoreTrafficOptions): Int =
    options.tcpUserTimeoutMs.takeIf { it > 0 } ?: if (isChimeraStrictProfile) 8_000 else 0

internal fun CoreTrafficOptions.fragmentFor(profile: VlessProfile, direct: Boolean): SubscriptionFragment? =
    if (fragmentEnabled && direct && profile.transport != VlessTransport.MKCP) {
        SubscriptionFragment(fragmentPackets.trim(), fragmentLength.trim(), fragmentInterval.trim(), fragmentMaxSplit.trim())
    } else null

internal data class MuxValues(val tcp: Int, val xudp: Int, val udp443: String)

internal fun CoreTrafficOptions.muxFor(profile: VlessProfile): MuxValues? {
    // Vision rejects multiplexed TCP. With only packetEncoding, use a UDP-only Mux.
    if (muxEnabled) return MuxValues(if (profile.flow.isEmpty()) muxTcp else -1, muxXudp, udp443)
    if (!udpMux && !profile.xudp) return null
    val policy = when {
        profile.flow.isNotEmpty() -> "reject"
        profile.xudp -> "allow"
        else -> udp443
    }
    return MuxValues(-1, 1, policy)
}
