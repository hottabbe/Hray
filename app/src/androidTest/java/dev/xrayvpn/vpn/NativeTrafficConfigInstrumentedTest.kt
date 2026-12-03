package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.SubscriptionParser
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeTrafficConfigInstrumentedTest {
    private val node = SubscriptionParser.parse(
        "vless://01234567-89ab-4cde-8fab-0123456789ab@vpn.example:443?security=tls&type=tcp",
    ).single()

    @Test fun pinnedCoreAcceptsDefaultAndAdvancedConfigsWithoutStartingTunnel() {
        validate(XrayConfig.create(node), "baseline")
        validate(
            XrayConfig.create(
                node,
                CoreTrafficOptions(
                    sniffing = true, muxEnabled = true, muxTcp = -1, udp443 = "skip",
                    fragmentEnabled = true, tcpKeepAliveIdle = 90, tcpKeepAliveInterval = 20,
                ),
                1280,
                CoreDnsOptions(enabled = true, upstream = "9.9.9.9", port = 5353),
                "1.1.1.1",
            ),
            "advanced",
        )
    }

    @Test fun pinnedCoreAcceptsCompiledSubscriptionGraph() {
        val json = """
            {"outbounds":[
                {"tag":"exit","protocol":"vless","settings":{"address":"exit.example","port":443,"id":"${node.uuid}","encryption":"none"},
                 "streamSettings":{"network":"tcp","security":"tls","sockopt":{"dialerProxy":"entry"}}},
                {"tag":"entry","protocol":"vless","settings":{"address":"entry.example","port":443,"id":"${node.uuid}","encryption":"none"},
                 "streamSettings":{"network":"tcp","security":"tls","finalmask":{"tcp":[
                  {"type":"fragment","settings":{"packets":"tlshello","length":"16-32","delay":"0-1","maxSplit":"32-64"}}
                 ]}}},
                {"tag":"direct","protocol":"freedom"},
                {"tag":"block","protocol":"blackhole"}
            ],"routing":{"rules":[
                {"type":"field","domain":["full:blocked.example"],"outboundTag":"block"},
                {"type":"field","network":"udp","port":443,"outboundTag":"entry"}
            ]}}
        """.trimIndent()
        val compiled = XrayConfig.create(SubscriptionParser.parse(json).single(), dns = CoreDnsOptions(enabled = true))
        val config = JSONObject(compiled)
        val outbounds = config.getJSONArray("outbounds")
        assertEquals("subscription-node-1", outbounds.getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("sockopt").getString("dialerProxy"))
        assertTrue((0 until outbounds.length()).none { outbounds.getJSONObject(it).getString("protocol") == "freedom" })
        val rules = config.getJSONObject("routing").getJSONArray("rules")
        assertEquals("subscription-block-0", rules.getJSONObject(rules.length() - 2).getString("outboundTag"))
        assertEquals("subscription-node-1", rules.getJSONObject(rules.length() - 1).getString("outboundTag"))
        validate(compiled, "imported graph")
    }

    @Test fun fastOpenIsOptInAndDisabledWithFragmentation() {
        val vision = node.copy(flow = "xtls-rprx-vision")
        val experiment = CoreTrafficOptions(fastTcpHandshake = true)
        val config = XrayConfig.create(vision, experiment, dns = CoreDnsOptions(enabled = true))
        val json = JSONObject(config)
        assertTrue(json.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings")
            .getJSONObject("sockopt").getBoolean("tcpFastOpen"))
        assertTrue(!XrayConfig.create(vision).contains("tcpFastOpen"))
        assertTrue(!XrayConfig.create(vision, experiment.copy(fragmentEnabled = true)).contains("tcpFastOpen"))
        validate(config, "TCP Fast Open")
    }

    @Test fun telegramWarmIsRestrictedToEligibleVerifiedTcpOwner() {
        val reality = node.copy(security = "reality", flow = "xtls-rprx-vision",
            fingerprint = "chrome", serverName = "example.com",
            publicKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        val owners = listOf(
            AppTcpPolicy(10200, false, false, "org.telegram.messenger", warmTelegram = true),
            AppTcpPolicy(10201, false, false, "example.other"),
        )
        val experimental = CoreTrafficOptions(warmTelegramOnConnect = true)
        val config = XrayConfig.create(reality, experimental, appPolicies = owners)
        val root = JSONObject(config)
        assertEquals("proxy", root.getJSONArray("outbounds").getJSONObject(0).getString("tag"))
        val rule = root.getJSONObject("routing").getJSONArray("rules").getJSONObject(0)
        assertEquals(TELEGRAM_WARM_TAG, rule.getString("outboundTag"))
        assertEquals("tcp", rule.getString("network"))
        assertEquals(1, rule.getJSONArray("process").length())
        assertEquals("10200", rule.getJSONArray("process").getString(0))
        assertTrue(!XrayConfig.create(reality, appPolicies = owners).contains(TELEGRAM_WARM_TAG))
        assertTrue(!XrayConfig.create(reality, experimental.copy(fastTcpHandshake = true), appPolicies = owners)
            .contains(TELEGRAM_WARM_TAG))
        validate(config, "Telegram startup warm")
    }

    private fun validate(config: String, label: String) {
        val request = JSONObject().put("apiVersion", 3).put("method", "testXray")
            .put("payload", JSONObject().put("xrayJson", config))
        val result = JSONObject(LibXray.invoke(request.toString()))
        assertTrue("Pinned core rejected $label configuration", result.optBoolean("success"))
    }
}
