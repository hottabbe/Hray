package dev.xrayvpn.profiles

import dev.xrayvpn.profiles.StrictSubscriptionJson.Number
import dev.xrayvpn.profiles.StrictSubscriptionJson.Object
import java.util.Locale

internal data class SubscriptionRoute(
    val outboundTag: String,
    val domains: List<String>,
    val ips: List<String>,
    val port: String,
    val network: String,
    val protocols: List<String> = emptyList(),
    val balancerTag: String = "",
)

internal enum class RoutingDomainStrategy(val wireName: String) {
    AsIs("AsIs"), IpIfNonMatch("IPIfNonMatch"), IpOnDemand("IPOnDemand"),
}

internal data class SubscriptionRouting(
    val rules: List<SubscriptionRoute>,
    val domainStrategy: RoutingDomainStrategy,
    val balancers: List<SubscriptionBalancer> = emptyList(),
)

/** Extracts ordered, typed destination rules. No provider routing JSON is forwarded. */
internal object SubscriptionRoutes {
    private const val MAX_RULES = 128
    private const val MAX_MATCHERS = 1024
    private const val MAX_PORT_RANGES = 32
    private val routingKeys = setOf("domainStrategy", "domainMatcher", "balancers", "rules")
    private val ruleKeys = setOf("type", "outboundTag", "balancerTag", "domain", "ip", "port", "network", "protocol")
    private val sniffProtocols = setOf("http", "tls", "quic", "bittorrent")
    private val domainLabel = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
    private val ipv6Group = Regex("[0-9a-fA-F]{1,4}")

    // A null input means routing was absent. The caller must reject a present non-object.
    fun parse(value: Object?, tags: Set<String>, proxyTags: Set<String> = emptySet()): SubscriptionRouting? {
        val fields = value?.fields.orEmpty()
        if (!routingKeys.containsAll(fields.keys)) return null
        val name = if ("domainStrategy" in fields) fields["domainStrategy"] as? String ?: return null else ""
        val strategy = if (name.isEmpty()) RoutingDomainStrategy.AsIs else
            RoutingDomainStrategy.entries.firstOrNull { it.wireName.equals(name, ignoreCase = true) } ?: return null
        // Current core chooses the matcher itself; legacy hybrid/linear are recognized hints.
        if ("domainMatcher" in fields) {
            val matcher = fields["domainMatcher"] as? String ?: return null
            if (matcher != "hybrid" && matcher != "linear") return null
        }
        val balancers = if ("balancers" in fields)
            SubscriptionBalancer.parse(fields["balancers"], proxyTags) ?: return null else emptyList()
        if ("rules" !in fields) return SubscriptionRouting(emptyList(), strategy, balancers)
        val rules = fields["rules"] as? List<*> ?: return null
        if (rules.size > MAX_RULES) return null
        val targets = balancers.mapTo(hashSetOf()) { it.tag }
        return SubscriptionRouting(rules.map { parseRule(it as? Object ?: return null, tags, targets) ?: return null },
            strategy, balancers)
    }

    private fun parseRule(value: Object, tags: Set<String>, balancers: Set<String>): SubscriptionRoute? {
        val fields = value.fields
        if (!ruleKeys.containsAll(fields.keys)) return null
        if ("type" in fields && fields["type"] != "field") return null
        if (("outboundTag" in fields) == ("balancerTag" in fields)) return null
        val tag = if ("outboundTag" in fields) (fields["outboundTag"] as? String)?.takeIf { it.isNotEmpty() && it in tags }
            ?: return null else ""
        val balancer = if ("balancerTag" in fields) (fields["balancerTag"] as? String)?.takeIf { it in balancers }
            ?: return null else ""
        val domains = if ("domain" in fields) {
            strings(fields["domain"], ::validRoutingDomain) ?: return null
        } else emptyList()
        val ips = if ("ip" in fields) {
            strings(fields["ip"], ::validIp) ?: return null
        } else emptyList()
        val port = if ("port" in fields) parsePort(fields["port"]) ?: return null else ""
        val network = if ("network" in fields) parseNetwork(fields["network"]) ?: return null else ""
        val protocols = if ("protocol" in fields)
            strings(fields["protocol"]) { it in sniffProtocols }?.distinct() ?: return null else emptyList()
        if (domains.isEmpty() && ips.isEmpty() && port.isEmpty() && network.isEmpty() && protocols.isEmpty()) return null
        return SubscriptionRoute(tag, domains, ips, port, network, protocols, balancer)
    }

    private fun validRoutingDomain(value: String): Boolean {
        if (validDomain(value)) return true
        if (value == "geosite:category-ru") return true
        val suffix = value.removePrefix("regexp:")
        // Portable literal RE2 expressions (including escaped dots and optional anchors).
        // No operators that need a separate RE2 parser or external rule data.
        if (suffix != value) return suffix.length <= 255 && literalRegex.matches(suffix)
        val keyword = value.removePrefix("keyword:")
        return keyword.length in 1..253 && keyword.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in ".-_" }
    }

    private val literalRegex = Regex("""\^?(?:[a-zA-Z0-9_-]|\\[.])+[$]?""")

    private fun strings(value: Any?, valid: (String) -> Boolean): List<String>? {
        val entries = value as? List<*> ?: return null
        if (entries.size > MAX_MATCHERS) return null
        return entries.map { (it as? String)?.takeIf(valid) ?: return null }
    }

    internal fun validDomain(value: String): Boolean {
        if (value.length > 261) return false
        if (!value.startsWith("domain:") && !value.startsWith("full:")) return false
        val domain = value.substringAfter(':', "").removeSuffix(".")
        return domain.length in 1..253 && domain.split('.').all(domainLabel::matches)
    }

    private fun validIp(value: String): Boolean {
        if (value.length !in 1..49) return false
        val address = value.substringBefore('/')
        val width = when {
            ':' in address -> ipv6PrefixWidth(address) ?: return false
            ipv4Parts(address) != null -> 32
            else -> return false
        }
        if ('/' !in value) return true
        val prefix = decimal(value.substringAfter('/'), 3) ?: return false
        return prefix in 0..width
    }

    private fun ipv4Parts(value: String): List<Int>? {
        val parts = value.split('.')
        if (parts.size != 4) return null
        return parts.map { decimal(it, 3)?.takeIf { octet -> octet <= 255 } ?: return null }
    }

    // Literal-only parsing: in particular no DNS, brackets, zone IDs or inverse matches.
    private fun ipv6PrefixWidth(value: String): Int? {
        val address = if ('.' in value) {
            val octets = ipv4Parts(value.substringAfterLast(':')) ?: return null
            val high = (octets[0] * 256 + octets[1]).toString(16)
            val low = (octets[2] * 256 + octets[3]).toString(16)
            "${value.substringBeforeLast(':')}:$high:$low"
        } else {
            value
        }
        val halves = address.split("::", limit = 3)
        if (halves.size > 2) return null
        val left = ipv6Groups(halves[0]) ?: return null
        val groups = if (halves.size == 1) {
            if (left.size != 8) return null
            left
        } else {
            val right = ipv6Groups(halves[1]) ?: return null
            val missing = 8 - left.size - right.size
            if (missing <= 0) return null
            left + List(missing) { 0 } + right
        }
        // Xray treats IPv4-mapped IPv6 addresses as IPv4 when parsing CIDRs.
        return if (groups.take(5).all { it == 0 } && groups[5] == 0xffff) 32 else 128
    }

    private fun ipv6Groups(value: String): List<Int>? {
        if (value.isEmpty()) return emptyList()
        return value.split(':').map { if (ipv6Group.matches(it)) it.toInt(16) else return null }
    }

    private fun parsePort(value: Any?): String? {
        val text = when (value) {
            is String -> value
            is Number -> value.literal
            else -> return null
        }
        if (text.length !in 1..(MAX_PORT_RANGES * 12 - 1)) return null
        val ranges = text.split(',')
        if (ranges.size > MAX_PORT_RANGES) return null
        for (range in ranges) {
            val start = decimal(range.substringBefore('-'), 5) ?: return null
            if (start !in 1..65535) return null
            if ('-' in range) {
                val end = decimal(range.substringAfter('-'), 5) ?: return null
                if (end !in start..65535) return null
            }
        }
        return text
    }

    private fun parseNetwork(value: Any?): String? {
        val entries = when (value) {
            is String -> if (value.length <= 7) value.split(',') else return null
            is List<*> -> value
            else -> return null
        }
        if (entries.size !in 1..2) return null
        val networks = entries.map {
            val name = it as? String ?: return null
            if (name.length != 3) return null
            name.lowercase(Locale.ROOT).takeIf { network -> network == "tcp" || network == "udp" } ?: return null
        }
        return networks.distinct().joinToString(",")
    }

    private fun decimal(value: String, maxDigits: Int): Int? {
        if (value.length !in 1..maxDigits || (value.length > 1 && value[0] == '0')) return null
        if (!value.all { it in '0'..'9' }) return null
        return value.toInt()
    }
}
