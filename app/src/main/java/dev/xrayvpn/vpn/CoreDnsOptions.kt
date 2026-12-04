package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.SubscriptionDns
import org.json.JSONArray
import org.json.JSONObject

internal data class CoreDnsOptions(
    val enabled: Boolean = false,
    val upstream: String = "1.1.1.1",
    val port: Int = 53,
    val queryStrategy: DnsQueryStrategy = DnsQueryStrategy.Both,
    val cache: Boolean = true,
    val serveStale: Boolean = false,
    val staleTtl: Int = 0,
) {
    init {
        require(isDnsIpv4(upstream)) { "Core DNS upstream must be a numeric unicast IPv4 address" }
        require(port in 1..65535) { "Core DNS upstream port must be between 1 and 65535" }
        require(staleTtl in 0..86_400) { "Maximum DNS stale TTL is 86400 seconds" }
    }
}

internal enum class DnsQueryStrategy(val wireName: String, val label: String) {
    Both("UseIP", "Записи A и AAAA"),
    Ipv4("UseIPv4", "Только записи A"),
}

/**
 * Adds A/AAAA interception to the app-owned config. Other record types get an empty response.
 * The upstream uses DNS-over-TCP: providers commonly drop UDP/53 through a proxy, while
 * TCP resolves reliably. The connection runs inside the tunnel but is not encrypted by DNS itself.
 */
internal fun CoreDnsOptions.applyTo(
    config: JSONObject, vpnDns: String, imported: SubscriptionDns? = null, bootstrapHosts: List<String> = emptyList(),
) {
    val intercept = enabled || imported != null
    if (!intercept && bootstrapHosts.isEmpty()) return
    require(isDnsIpv4(vpnDns)) { "VPN DNS must be a numeric unicast IPv4 address" }
    require(!config.has("dns") && !config.has("routing")) { "Core DNS requires the app's base config" }
    val outbounds = config.getJSONArray("outbounds")
    val proxy = outbounds.optJSONObject(0)
    require(proxy?.optString("tag") == "proxy" && proxy.optString("protocol") == "vless") {
        "Core DNS requires a default VLESS proxy outbound"
    }

    val dns = if (imported == null) JSONObject()
        .put("tag", CORE_DNS_UPSTREAM_TAG)
        .put("queryStrategy", queryStrategy.wireName)
        .put("disableFallback", true)
        .put("servers", JSONArray().put(JSONObject().put("address", "tcp://$upstream:$port")))
        .apply {
            if (!cache) put("disableCache", true)
            if (cache && serveStale) {
                put("serveStale", true)
                if (staleTtl > 0) put("serveExpiredTTL", staleTtl)
            }
        }
    else JSONObject()
        .put("tag", CORE_DNS_UPSTREAM_TAG)
        .put("disableCache", imported.disableCache)
        .put("disableFallback", imported.disableFallback)
        .put("disableFallbackIfMatch", imported.disableFallbackIfMatch)
        .put("servers", JSONArray().apply {
            imported.servers.forEach { server ->
                put(JSONObject().put("address", server.address).put("port", server.port)
                    .put("skipFallback", server.skipFallback).apply {
                        if (server.strategy.isNotEmpty()) put("queryStrategy", server.strategy)
                        if (server.domains.isNotEmpty()) put("domains", JSONArray(server.domains))
                    })
            }
        }).apply { if (imported.strategy.isNotEmpty()) put("queryStrategy", imported.strategy) }

    val rules = JSONArray()
    if (bootstrapHosts.isNotEmpty()) {
        val servers = dns.getJSONArray("servers")
        dns.put("servers", JSONArray().put(JSONObject()
            .put("address", "1.1.1.1") // Replaced with Android's protected bootstrap resolver at start.
            .put("tag", CORE_DNS_BOOTSTRAP_TAG)
            .put("domains", JSONArray(bootstrapHosts.map { "full:$it" }))
            .put("skipFallback", true)
            .put("finalQuery", true)).apply { for (i in 0 until servers.length()) put(servers.get(i)) })
        outbounds.put(JSONObject().put("tag", CORE_DNS_BOOTSTRAP_TAG).put("protocol", "freedom"))
        rules.put(JSONObject().put("type", "field").put("inboundTag", JSONArray().put(CORE_DNS_BOOTSTRAP_TAG))
            .put("outboundTag", CORE_DNS_BOOTSTRAP_TAG))
    }
    val queryRules = JSONArray()
        .put(JSONObject().put("action", "hijack").put("qType", "1,28"))
        // No "direct" action: the DNS outbound would open its own socket.
        .put(JSONObject().put("action", "return").put("rCode", 0))
    val dnsOutbound = JSONObject()
        .put("tag", CORE_DNS_OUTBOUND_TAG)
        .put("protocol", "dns")
        .put("settings", JSONObject().put("rules", queryRules))

    rules.put(JSONObject()
            .put("type", "field")
            .put("inboundTag", JSONArray().put(CORE_DNS_UPSTREAM_TAG))
            .put("outboundTag", "proxy"))
    if (intercept) rules.put(JSONObject()
            .put("type", "field")
            .put("inboundTag", JSONArray().put("android-tun"))
            .put("ip", JSONArray().put("$vpnDns/32"))
            .put("network", "tcp,udp")
            .put("port", 53)
            .put("outboundTag", CORE_DNS_OUTBOUND_TAG))

    // Keep VLESS first so unmatched traffic still uses the selected proxy.
    if (intercept) outbounds.put(dnsOutbound)
    config.put("dns", dns)
    config.put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", rules))
}

private const val CORE_DNS_UPSTREAM_TAG = "core-dns-upstream"
internal const val CORE_DNS_BOOTSTRAP_TAG = "hray-dns-bootstrap"
private const val CORE_DNS_OUTBOUND_TAG = "core-dns"
private val DNS_IPV4 = Regex("(?:0|[1-9][0-9]{0,2})(?:\\.(?:0|[1-9][0-9]{0,2})){3}")

private fun isDnsIpv4(address: String): Boolean {
    if (!DNS_IPV4.matches(address)) return false
    val octets = address.split('.').map(String::toInt)
    val first = octets[0]
    return octets.all { it <= 255 } && first in 1..223 && first != 127 && !(first == 169 && octets[1] == 254)
}
