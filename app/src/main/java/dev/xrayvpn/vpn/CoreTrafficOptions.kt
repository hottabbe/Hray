package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport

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
    val forceTls12: Boolean = false,
    val chimeraEnabled: Boolean = false,
    val chimeraBreakerEnabled: Boolean = false,
    val chimeraTls13: Boolean = false,
) {
    val requireOuterTls12: Boolean get() = forceTls12 || chimeraEnabled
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
        if (profile.transport == VlessTransport.CHIMERA && !profile.supportsChimera) {
            throw Tls12IncompatibleProfile(
                "профиль Chimera должен использовать TLS 1.2 + HTTP/2 без Vision",
                "Chimera",
            )
        }
        if (chimeraEnabled) {
            val plan = profile.subscriptionPlan
            val node = plan?.nodes?.firstOrNull { it.tag == plan.defaultTag }
            val relay = node?.dialerTag?.let { tag -> plan.nodes.firstOrNull { it.tag == tag } }
            val compatible = when {
                profile.transport == VlessTransport.CHIMERA -> profile.supportsChimera
                plan == null -> profile.supportsChimera
                node?.dialerTag == null -> node?.profile?.supportsChimera == true
                else -> relay?.dialerTag == null && relay?.profile?.supportsChimera == true &&
                    node.profile.transport == VlessTransport.TCP && node.profile.security == "reality" &&
                    node.profile.flow.isEmpty()
            }
            if (!compatible) throw Tls12IncompatibleProfile(
                "нужен XHTTP/TLS-ретранслятор A1 или каскад A2 с REALITY без Vision",
                "Chimera",
            )
        }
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

internal val VlessProfile.supportsChimera: Boolean
    get() = when (transport) {
        VlessTransport.CHIMERA -> isHttp2Tls && flow.isEmpty()
        VlessTransport.XHTTP -> isHttp2Tls && flow.isEmpty() &&
            (xhttpSettings?.mode.orEmpty().ifEmpty { xhttpMode } in setOf("", "auto", "stream-one"))
        else -> false
    }

internal class Tls12IncompatibleProfile(reason: String, option: String = "Только TLS 1.2") :
    IllegalArgumentException("Для этого подключения нельзя включить «$option»: $reason.")
