package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.UserRouteRule
import dev.xrayvpn.profiles.VlessProfile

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
        ),
    )
}
