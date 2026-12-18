package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings

internal data class CoreTrafficOptions(
    val sniffing: Boolean = false,
    val routeOnly: Boolean = true,
    val muxEnabled: Boolean = false,
    val muxTcp: Int = 8,
    val muxXudp: Int = 8,
    val udp443: String = "reject",
    val fragmentEnabled: Boolean = false,
    val fragmentPackets: String = "tlshello",
    val fragmentLength: String = "10-30",
    val fragmentInterval: String = "0-0",
    val tcpKeepAliveIdle: Int = 0,
    val tcpKeepAliveInterval: Int = 0,
    val tcpUserTimeoutMs: Int = 0,
    val fragmentMaxSplit: String = "128",
    val fastTcpHandshake: Boolean = false,
    val warmTelegramOnConnect: Boolean = false,
    val warmRefill: Boolean = false,
    val warmMedia: Boolean = false,
    val icmpUdp443: Boolean = false,
    val udpMux: Boolean = false,
    val fastDialBudget: Boolean = false,
    val tcpUplinkKibPerSecond: Int = 0,
) {
    fun validate() {
        require(muxTcp in -1..128) { "TCP Mux concurrency must be between -1 and 128" }
        require(muxXudp in -1..1024) { "XUDP concurrency must be between -1 and 1024" }
        require(udp443 in setOf("reject", "allow", "skip")) { "Unsupported UDP/443 policy" }
        require(fragmentPackets.trim() == "tlshello" || validRange(fragmentPackets, 1..32)) {
            "Fragment packets must be tlshello or a write range between 1 and 32"
        }
        require(validRange(fragmentLength, 1..4096)) { "Fragment length must be between 1 and 4096 bytes" }
        require(validRange(fragmentInterval, 0..100)) { "Fragment interval must be between 0 and 100 ms" }
        require(validRange(fragmentMaxSplit, 1..128)) { "Maximum fragment count must be between 1 and 128" }
        require(tcpKeepAliveIdle in -1..32767 && tcpKeepAliveInterval in -1..32767) {
            "TCP keepalive values must be between -1 and 32767 seconds"
        }
        require(tcpKeepAliveIdle * tcpKeepAliveInterval >= 0) {
            "TCP keepalive cannot be disabled and overridden at the same time"
        }
        require(tcpUserTimeoutMs in 0..600_000) { "TCP user timeout must be between 0 and 600000 ms" }
        require(tcpUplinkKibPerSecond == 0 || tcpUplinkKibPerSecond in 32..32_768) {
            "TCP uplink limit must be zero or between 32 and 32768 KiB/s"
        }
    }

    internal fun validateFor(profile: VlessProfile) {
        validate()
        profile.validateChimeraProfile()
        profile.subscriptionPlan?.nodes?.forEach { it.profile.validateChimeraProfile() }
        val http3 = profile.transport == VlessTransport.XHTTP &&
            profile.security == "tls" && profile.alpn == listOf("h3")
        require(!http3 || (!fragmentEnabled && tcpKeepAliveIdle == 0 && tcpKeepAliveInterval == 0)) {
            "XHTTP over HTTP/3 does not support TCP fragmentation or TCP keepalive"
        }
        require(!fragmentEnabled || profile.flow.isEmpty() || fragmentPackets.trim() == "tlshello") {
            "Vision supports ClientHello fragmentation only"
        }
    }

    private fun validRange(value: String, allowed: IntRange): Boolean {
        val match = NUMBER_OR_RANGE.matchEntire(value.trim()) ?: return false
        val first = match.groupValues[1].toIntOrNull() ?: return false
        val last = match.groups[2]?.value?.let { it.toIntOrNull() ?: return false } ?: first
        return first in allowed && last in allowed && first <= last
    }

    private companion object {
        val NUMBER_OR_RANGE = Regex("([0-9]{1,4})(?:-([0-9]{1,4}))?")
    }
}

/** Standalone `chimera` and the token-bearing legacy XHTTP relay are strict TLS/HTTP/2 profiles. */
internal val VlessProfile.isChimeraStrictProfile: Boolean
    get() = transport == VlessTransport.CHIMERA ||
        (transport == VlessTransport.XHTTP && xhttpSettings?.relayBearerToken?.isNotEmpty() == true)

/** Effective legacy XHTTP relay mode. Empty means the core profile default (`auto`). */
internal val VlessProfile.legacyRelayMode: String
    get() = xhttpSettings?.mode.orEmpty().ifEmpty { xhttpMode }.ifEmpty { "auto" }

internal fun VlessProfile.validateChimeraProfile() {
    when (transport) {
        VlessTransport.CHIMERA -> {
            if (security != "tls" || flow.isNotEmpty() || alpn.any { it != "h2" }) {
                throw ChimeraProfileIncompatible("транспорт chimera требует TLS и HTTP/2 без Vision")
            }
        }
        VlessTransport.XHTTP -> {
            val relayToken = xhttpSettings?.relayBearerToken.orEmpty()
            val mode = legacyRelayMode
            if (relayToken.isNotEmpty()) {
                if (security != "tls" || flow.isNotEmpty() || (alpn.isNotEmpty() && alpn != listOf("h2"))) {
                    throw ChimeraProfileIncompatible("токен ретранслятора требует XHTTP поверх TLS и HTTP/2 без Vision")
                }
                if (mode !in setOf("auto", "stream-one", XhttpSettings.CHIMERA_BREAKER_MODE)) {
                    throw ChimeraProfileIncompatible("ретранслятор поддерживает только режимы stream-one и chimera-16kb")
                }
            } else if (mode == XhttpSettings.CHIMERA_BREAKER_MODE) {
                throw ChimeraProfileIncompatible("режим chimera-16kb требует Bearer-токен ретранслятора")
            }
        }
        else -> Unit
    }
}

internal class ChimeraProfileIncompatible(reason: String) :
    IllegalArgumentException("Профиль Chimera несовместим: $reason.")
