package dev.xrayvpn.vpn

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreDnsOptionsInstrumentedTest {
    @Test fun dnsSettingsRespectTheCacheSwitchAndKeepTheUpstreamRoute() {
        val options = CoreDnsOptions(enabled = true, queryStrategy = DnsQueryStrategy.Ipv4, serveStale = true, staleTtl = 60)
        val config = baseConfig()
        options.applyTo(config, "9.9.9.9")
        val dns = config.getJSONObject("dns")
        assertEquals("UseIPv4", dns.getString("queryStrategy"))
        assertTrue(dns.getBoolean("serveStale"))
        assertEquals(60, dns.getInt("serveExpiredTTL"))
        assertEquals("proxy", config.getJSONObject("routing").getJSONArray("rules").getJSONObject(0).getString("outboundTag"))

        val withoutCache = baseConfig()
        options.copy(cache = false).applyTo(withoutCache, "9.9.9.9")
        assertTrue(withoutCache.getJSONObject("dns").getBoolean("disableCache"))
        assertFalse(withoutCache.getJSONObject("dns").has("serveStale"))
        assertFalse(withoutCache.getJSONObject("dns").has("serveExpiredTTL"))
    }

    @Test fun disabledDoesNotChangeTheConfig() {
        val config = baseConfig()
        val before = config.toString()
        CoreDnsOptions(enabled = false).applyTo(config, "9.9.9.9")
        assertEquals(before, config.toString())
    }

    @Test fun enabledInterceptsOnlyAdvertisedTunDnsAndUsesVlessForUpstream() {
        val config = baseConfig()
        CoreDnsOptions(enabled = true, upstream = "9.9.9.9", port = 5353).applyTo(config, "1.0.0.1")

        val outbounds = config.getJSONArray("outbounds")
        assertEquals(2, outbounds.length())
        assertEquals("proxy", outbounds.getJSONObject(0).getString("tag"))
        assertEquals("vless", outbounds.getJSONObject(0).getString("protocol"))
        val dnsOutbound = outbounds.getJSONObject(1)
        assertEquals("dns", dnsOutbound.getString("protocol"))
        assertFalse(dnsOutbound.has("streamSettings"))
        val queryRules = dnsOutbound.getJSONObject("settings").getJSONArray("rules")
        assertEquals(2, queryRules.length())
        assertEquals("hijack", queryRules.getJSONObject(0).getString("action"))
        assertEquals("1,28", queryRules.getJSONObject(0).getString("qType"))
        assertEquals("return", queryRules.getJSONObject(1).getString("action"))
        assertEquals(0, queryRules.getJSONObject(1).getInt("rCode"))

        val dns = config.getJSONObject("dns")
        assertTrue(dns.getBoolean("disableFallback"))
        assertEquals("UseIPv4", dns.getString("queryStrategy"))
        val servers = dns.getJSONArray("servers")
        assertEquals(1, servers.length())
        assertEquals("tcp://9.9.9.9:5353", servers.getJSONObject(0).getString("address"))
        assertFalse(servers.getJSONObject(0).has("port"))

        val routing = config.getJSONObject("routing")
        assertEquals("AsIs", routing.getString("domainStrategy"))
        val rules = routing.getJSONArray("rules")
        assertEquals(2, rules.length())
        val upstreamRule = rules.getJSONObject(0)
        assertEquals(1, upstreamRule.getJSONArray("inboundTag").length())
        assertEquals(dns.getString("tag"), upstreamRule.getJSONArray("inboundTag").getString(0))
        assertEquals("proxy", upstreamRule.getString("outboundTag"))
        val tunRule = rules.getJSONObject(1)
        assertEquals(1, tunRule.getJSONArray("inboundTag").length())
        assertEquals("android-tun", tunRule.getJSONArray("inboundTag").getString(0))
        assertEquals(1, tunRule.getJSONArray("ip").length())
        assertEquals("1.0.0.1/32", tunRule.getJSONArray("ip").getString(0))
        assertEquals(53, tunRule.getInt("port"))
        assertEquals("tcp,udp", tunRule.getString("network"))
        assertEquals(dnsOutbound.getString("tag"), tunRule.getString("outboundTag"))
    }

    @Test fun rejectsAnInvalidMatchAddressOrNonBaseConfigWithoutMutatingIt() {
        val options = CoreDnsOptions(enabled = true)
        val base = baseConfig()
        val unsafe = baseConfig().apply {
            getJSONArray("outbounds").getJSONObject(0).put("protocol", "freedom")
        }
        for ((config, vpnDns) in listOf(base to "1.1.1.1/24", unsafe to "1.1.1.1")) {
            val before = config.toString()
            assertThrows(IllegalArgumentException::class.java) { options.applyTo(config, vpnDns) }
            assertEquals(before, config.toString())
        }
    }

    private fun baseConfig() = JSONObject("""{"outbounds":[{"protocol":"vless","tag":"proxy"}]}""")
}
