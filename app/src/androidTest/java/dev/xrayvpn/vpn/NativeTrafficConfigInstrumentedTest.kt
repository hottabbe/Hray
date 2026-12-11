package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.SubscriptionParser
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class NativeTrafficConfigInstrumentedTest {
    private val node = SubscriptionParser.parse(
        "vless://01234567-89ab-4cde-8fab-0123456789ab@vpn.example:443?security=tls&type=tcp",
    ).single()

    @Test fun yandexFingerprintIsAcceptedForTlsAndReality() {
        val link = "vless://01234567-89ab-4cde-8fab-0123456789ab@vpn.example:443?type=tcp&fp=yandex"
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
        for ((security, parameters) in listOf("tls" to "", "reality" to "&sni=cover.example&pbk=$key")) {
            val profile = SubscriptionParser.parse("$link&security=$security$parameters").single()
            val config = XrayConfig.create(profile)
            assertTrue(config.contains("\"fingerprint\":\"yandex\""))
            validate(config, "$security with the Yandex fingerprint")
        }
    }

    @Test fun pinnedCoreAcceptsRealityFallbackPathAndVerificationKey() {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
        val verify = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(1952) { 1 })
        val profile = SubscriptionParser.parse(
            "vless://${node.uuid}@vpn.example:443?security=reality&sni=cover.example&pbk=$key" +
                "&spx=%2Fdocs%3Fp%3D0-64&pqv=$verify",
        ).single()
        val config = XrayConfig.create(profile)
        val settings = JSONObject(config).getJSONArray("outbounds").getJSONObject(0)
            .getJSONObject("streamSettings").getJSONObject("realitySettings")
        assertEquals("/docs?p=0-64", settings.getString("spiderX"))
        assertEquals(verify, settings.getString("mldsa65Verify"))
        validate(config, "REALITY fallback path and ML-DSA-65")
    }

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

    @Test fun uplinkPacingExportsAnExplicitOffValueForTheNextCoreStart() {
        fun limit(config: String) = JSONObject(config).getJSONObject("env").getString("hray.uplink.kibps")
        val paced = XrayConfig.create(node, CoreTrafficOptions(tcpUplinkKibPerSecond = 470))
        assertEquals("470", limit(paced))
        assertEquals("0", limit(XrayConfig.create(node)))
        validate(paced, "TCP uplink pacing")
    }

    @Test fun fastOpenIsOptInAndDisabledWithFragmentation() {
        val vision = node.copy(flow = "xtls-rprx-vision")
        val experiment = CoreTrafficOptions(fastTcpHandshake = true)
        val config = XrayConfig.create(node, experiment, dns = CoreDnsOptions(enabled = true))
        val json = JSONObject(config)
        assertTrue(json.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings")
            .getJSONObject("sockopt").getBoolean("tcpFastOpen"))
        assertTrue(!XrayConfig.create(node).contains("tcpFastOpen"))
        assertTrue(!XrayConfig.create(vision, experiment).contains("tcpFastOpen"))
        assertTrue(!XrayConfig.create(node, experiment.copy(fragmentEnabled = true)).contains("tcpFastOpen"))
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
        assertTrue(XrayConfig.create(reality, experimental.copy(fastTcpHandshake = true), appPolicies = owners)
            .contains(TELEGRAM_WARM_TAG))
        validate(config, "Telegram startup warm")
    }

    @Test fun appOverridesDoNotShareTheWarmOutboundTag() {
        val reality = node.copy(security = "reality", flow = "xtls-rprx-vision",
            fingerprint = "chrome", serverName = "example.com",
            publicKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        val owners = listOf(
            AppTcpPolicy(10200, false, false, "org.telegram.messenger", warmTelegram = true),
            AppTcpPolicy(10201, false, false, "org.hgram", warmTelegram = true, server = node),
            AppTcpPolicy(10202, false, false, "com.android.chrome", warmTelegram = true, fragment = true),
        )
        val config = XrayConfig.create(reality, CoreTrafficOptions(warmTelegramOnConnect = true), appPolicies = owners)
        val root = JSONObject(config)
        val outbounds = root.getJSONArray("outbounds")
        val tags = (0 until outbounds.length()).map { outbounds.getJSONObject(it).getString("tag") }
        assertEquals(tags.size, tags.toSet().size)
        assertTrue(TELEGRAM_WARM_TAG in tags)
        val rules = root.getJSONObject("routing").getJSONArray("rules")
        val warmRules = (0 until rules.length()).map(rules::getJSONObject)
            .filter { it.optString("outboundTag") == TELEGRAM_WARM_TAG }
        assertEquals(1, warmRules.size)
        assertEquals("10200", warmRules.single().getJSONArray("process").getString(0))
        validate(config, "warm and app overrides")
    }

    private fun validate(config: String, label: String) {
        val request = JSONObject().put("apiVersion", 3).put("method", "testXray")
            .put("payload", JSONObject().put("xrayJson", config))
        val result = JSONObject(LibXray.invoke(request.toString()))
        assertTrue("Pinned core rejected $label configuration", result.optBoolean("success"))
    }
}
