package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.UserRouteAction
import dev.xrayvpn.profiles.UserRouteKind
import dev.xrayvpn.profiles.UserRouteRule
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ConfigTranslatorInstrumentedTest {
    private val profile = SubscriptionParser.parse(
        "vless://01234567-89ab-4cde-8fab-0123456789ab@vpn.example:443?security=tls&type=tcp",
    ).single()

    @Test fun establishedMtuOverridesTheRequestedMtuForTheNativeTun() {
        val config = JSONObject(XrayConfig.create(profile, mtu = 1600))
        config.applyEstablishedTunMtu(1400)

        assertEquals(1400, config.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getInt("mtu"))
    }

    @Test fun translatePreservesXrayConfigCreateOutput() {
        val options = CoreTrafficOptions(sniffing = true)
        val dns = CoreDnsOptions(enabled = true)
        val advanced = XrayAdvancedOptions(httpUpgradeEarlyData = 1024)
        val policies = listOf(AppTcpPolicy(10234, withoutMux = true, keepAlive = true, packageName = "test.example"))
        val rules = listOf(
            UserRouteRule(kind = UserRouteKind.DOMAIN, value = "example.org", action = UserRouteAction.DIRECT),
        )
        val input = CoreConfigInput(profile, options, 1400, dns, "1.1.1.1", policies, advanced, rules)

        val translated = XrayConfigTranslator.translate(input)

        assertEquals(
            XrayConfig.create(profile, options, 1400, dns, "1.1.1.1", policies, advanced, rules),
            translated.json,
        )
    }

    @Test fun inputAndOutputToStringRedactConfig() {
        val input = CoreConfigInput(
            profile, CoreTrafficOptions(), 1400, CoreDnsOptions(), "1.1.1.1",
            emptyList(), XrayAdvancedOptions(), emptyList(),
        )

        assertEquals("CoreConfigInput([redacted])", input.toString())
        assertFalse(input.toString().contains(profile.host))
        assertEquals("Xray([redacted])", XrayConfigTranslator.translate(input).toString())
    }
}
