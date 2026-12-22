package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.SubscriptionNode
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.SubscriptionPlan
import java.util.Base64
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppTcpPolicyInstrumentedTest {
    private val node = SubscriptionParser.parse(
        "vless://01234567-89ab-4cde-8fab-0123456789ab@vpn.example:443?security=tls&type=tcp",
    ).single()
    private val policy = listOf(AppTcpPolicy(10234, withoutMux = true, keepAlive = true, packageName = "test.example"))

    @Test fun selectedTcpDoesNotChangePrimaryOrDnsRoutes() {
        val config = XrayConfig.create(
            node, CoreTrafficOptions(muxEnabled = true), dns = CoreDnsOptions(enabled = true), appPolicies = policy,
        )
        val json = JSONObject(config)
        val outbounds = json.getJSONArray("outbounds")
        assertEquals(3, outbounds.length())
        assertEquals(128, outbounds.getJSONObject(0).getJSONObject("settings").getJSONObject("multiplex").getInt("maxInnerConns"))
        val variant = outbounds.getJSONObject(2)
        assertEquals("vless", variant.getString("protocol"))
        assertEquals(0, variant.getJSONObject("settings").getJSONObject("multiplex").getInt("maxInnerConns"))
        assertEquals(90, variant.getJSONObject("streamSettings").getJSONObject("sockopt").getInt("tcpKeepAliveIdle"))
        val rules = json.getJSONObject("routing").getJSONArray("rules")
        assertEquals("core-dns", rules.getJSONObject(1).getString("outboundTag"))
        val rule = rules.getJSONObject(2)
        assertEquals("tcp", rule.getString("network"))
        assertEquals("10234", rule.getJSONArray("process").getString(0))
        assertEquals(variant.getString("tag"), rule.getString("outboundTag"))
        val request = JSONObject().put("apiVersion", 3).put("method", "testXray")
            .put("payload", JSONObject().put("xrayJson", config))
        assertTrue(JSONObject(LibXray.invoke(request.toString())).optBoolean("success"))
    }

    @Test fun planWarmsEffectiveDefaultEvenWhenItIsNotFirst() {
        val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
        val first = SubscriptionParser.parse(
            "vless://01234567-89ab-4cde-8fab-0123456789ab@first.example:443?security=reality&type=tcp" +
                "&pbk=$key&sni=Cover.Example&flow=xtls-rprx-vision&fp=chrome",
        ).single()
        val second = SubscriptionParser.parse(
            "vless://01234567-89ab-4cde-8fab-0123456789ab@second.example:443?security=reality&type=tcp" +
                "&pbk=$key&sni=Cover.Example&flow=xtls-rprx-vision&fp=chrome",
        ).single()
        val plan = SubscriptionPlan(
            defaultTag = "second",
            nodes = listOf(
                SubscriptionNode("first", first, null, null),
                SubscriptionNode("second", second, null, null),
            ),
            blockTags = emptyList(),
            routes = emptyList(),
        )
        val selected = second.withSubscriptionPlan(second.id, plan)
        val config = JSONObject(
            XrayConfig.create(
                selected,
                CoreTrafficOptions(warmTelegramOnConnect = true),
                appPolicies = listOf(AppTcpPolicy(10234, false, false, "org.telegram.messenger", warmTelegram = true)),
            ),
        )
        val outbounds = config.getJSONArray("outbounds")
        val warm = (0 until outbounds.length()).map { outbounds.getJSONObject(it) }
            .first { it.optString("tag") == "hray-telegram-warm" }
        val address = warm.getJSONObject("settings").getString("address")
        assertEquals("second.example", address)
    }

    @Test fun destinationRewriteAndNoOpLeaveBaselineUnchanged() {
        val rewrite = CoreTrafficOptions(sniffing = true, routeOnly = false, muxEnabled = true)
        assertEquals(XrayConfig.create(node, rewrite), XrayConfig.create(node, rewrite, appPolicies = policy))
        val onlyDisable = policy.map { it.copy(keepAlive = false) }
        assertFalse(JSONObject(XrayConfig.create(node, appPolicies = onlyDisable)).has("routing"))
    }
}
