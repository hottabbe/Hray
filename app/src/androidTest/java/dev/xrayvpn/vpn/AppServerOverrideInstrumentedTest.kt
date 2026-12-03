package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.VlessProfile
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppServerOverrideInstrumentedTest {
    @Test
    fun perAppServerAndFragmentGetTheirOwnOutboundAndProcessRule() {
        val config = JSONObject(
            XrayConfig.create(
                profile = profile("a.example"),
                appPolicies = listOf(
                    AppTcpPolicy(
                        uid = 10_123,
                        withoutMux = false,
                        keepAlive = true,
                        packageName = "com.example.app",
                        server = profile("b.example"),
                        fragment = true,
                    ),
                ),
            ),
        )
        val outbounds = config.getJSONArray("outbounds")
        val tags = buildMap {
            for (i in 0 until outbounds.length()) {
                val outbound = outbounds.getJSONObject(i)
                put(outbound.getString("tag"), outbound)
            }
        }
        assertEquals("a.example", tags.getValue("proxy").host())
        val override = tags.getValue("app-tcp-0")
        assertEquals("b.example", override.host())
        assertTrue(override.toString(), override.getJSONObject("streamSettings").has("finalmask"))
        assertEquals(90, override.getJSONObject("streamSettings").getJSONObject("sockopt").getInt("tcpKeepAliveIdle"))

        val rules = config.getJSONObject("routing").getJSONArray("rules")
        val appRule = (0 until rules.length()).map { rules.getJSONObject(it) }
            .first { it.optString("outboundTag") == "app-tcp-0" }
        assertEquals("[\"10123\"]", appRule.getJSONArray("process").toString())
    }

    @Test
    fun fragmentationOverrideCanDisableTheGlobalSetting() {
        val config = JSONObject(
            XrayConfig.create(
                profile = profile("a.example"),
                options = CoreTrafficOptions(fragmentEnabled = true),
                appPolicies = listOf(
                    AppTcpPolicy(10_124, false, false, "com.example.direct", fragment = false),
                ),
            ),
        )
        val outbounds = config.getJSONArray("outbounds")
        val override = (0 until outbounds.length()).map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "app-tcp-0" }
        assertTrue(override.toString(), !override.getJSONObject("streamSettings").has("finalmask"))
    }

    private fun JSONObject.host(): String = getJSONObject("settings").getJSONArray("vnext")
        .getJSONObject(0).getString("address")

    private fun profile(host: String) = VlessProfile(
        id = host, name = host, host = host, port = 443,
        uuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", security = "tls", serverName = host,
        publicKey = "", shortId = "", fingerprint = "", flow = "",
    )
}
