package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.UserRouteRule
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.chimeraBreakerConfigured
import dev.xrayvpn.profiles.chimeraMode
import org.json.JSONObject

/** Validated app state needed to build a core config. Never log its default representation. */
internal data class CoreConfigInput(
    val profile: VlessProfile,
    val options: CoreTrafficOptions,
    val mtu: Int,
    val dns: CoreDnsOptions,
    val vpnDns: String,
    val appPolicies: List<AppTcpPolicy>,
    val advanced: XrayAdvancedOptions,
    val userRules: List<UserRouteRule>,
    /** Runtime-only auto fallback for the selected Chimera profile; never persisted in traffic settings. */
    val chimeraAutoBreaker: Boolean = false,
) {
    override fun toString(): String = "CoreConfigInput([redacted])"
}

/** Delegates to the validated [XrayConfig] builder so core behavior stays in one place. */
internal object XrayConfigTranslator {
    fun translate(input: CoreConfigInput): CoreConfig = CoreConfig(
        XrayConfig.create(
            profile = input.profile,
            options = input.options,
            mtu = input.mtu,
            dns = input.dns,
            vpnDns = input.vpnDns,
            appPolicies = input.appPolicies,
            advanced = input.advanced,
            userRules = input.userRules,
            chimeraAutoBreaker = input.chimeraAutoBreaker,
        ),
        breaker = input.profile.takeIf { it.chimeraMode != null && !it.chimeraBreakerConfigured }?.let {
            AutoChimeraBreaker(it.id, autoProbeTarget(it), input.chimeraAutoBreaker)
        },
    )
}

/** The native TUN stack must use the MTU of the actual descriptor on every core start. */
internal fun JSONObject.applyEstablishedTunMtu(mtu: Int) {
    val inbounds = getJSONArray("inbounds")
    val tun = (0 until inbounds.length()).asSequence().map(inbounds::getJSONObject).first {
        it.optString("protocol") == "tun" && it.optString("tag") == "android-tun"
    }
    tun.getJSONObject("settings").put("mtu", mtu)
}
