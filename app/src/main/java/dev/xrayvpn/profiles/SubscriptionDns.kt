package dev.xrayvpn.profiles

import dev.xrayvpn.profiles.StrictSubscriptionJson.Number
import dev.xrayvpn.profiles.StrictSubscriptionJson.Object

/** Numeric UDP resolvers only: no direct/local transports, scripts or provider-controlled tags. */
internal data class SubscriptionDns(
    val servers: List<Server>,
    val strategy: String,
    val disableCache: Boolean,
    val disableFallback: Boolean,
    val disableFallbackIfMatch: Boolean,
) {
    data class Server(val address: String, val port: Int, val domains: List<String>,
        val strategy: String, val skipFallback: Boolean)

    companion object {
        fun parse(root: Object): SubscriptionDns? {
            val fields = root.fields
            if (fields.keys.any { it !in setOf("servers", "queryStrategy", "disableCache", "disableFallback", "disableFallbackIfMatch") }) return null
            val items = fields["servers"] as? List<*> ?: return null
            if (items.size !in 1..16) return null
            val servers = items.map { server(it) ?: return null }
            return SubscriptionDns(servers, strategy(fields) ?: return null,
                flag(fields, "disableCache") ?: return null, flag(fields, "disableFallback") ?: return null,
                flag(fields, "disableFallbackIfMatch") ?: return null)
        }

        private fun server(item: Any?): Server? {
            if (item is String) return if (numericAddress(item)) Server(item, 53, emptyList(), "", false) else null
            val fields = (item as? Object)?.fields ?: return null
            if (fields.keys.any { it !in setOf("address", "port", "domains", "queryStrategy", "skipFallback") }) return null
            val address = (fields["address"] as? String)?.takeIf(::numericAddress) ?: return null
            val port = if ("port" in fields) (fields["port"] as? Number)?.literal?.toIntOrNull()
                ?.takeIf { it in 1..65535 } ?: return null else 53
            val domains = if ("domains" in fields) {
                val list = fields["domains"] as? List<*> ?: return null
                if (list.size > 128) return null
                list.map { (it as? String)?.takeIf(SubscriptionRoutes::validDomain) ?: return null }
            } else emptyList()
            return Server(address, port, domains, strategy(fields) ?: return null,
                flag(fields, "skipFallback") ?: return null)
        }

        private fun numericAddress(text: String): Boolean {
            val parts = text.split('.')
            if (parts.size != 4 || parts.any { !it.matches(octet) }) return false
            val bytes = parts.map(String::toInt)
            return bytes.all { it <= 255 } && bytes[0] in 1..223 && bytes[0] != 127 &&
                !(bytes[0] == 169 && bytes[1] == 254)
        }

        private val octet = Regex("0|[1-9][0-9]{0,2}")
        private fun flag(fields: Map<String, Any?>, key: String): Boolean? =
            if (key in fields) fields[key] as? Boolean else false
        private fun strategy(fields: Map<String, Any?>): String? =
            if ("queryStrategy" !in fields) "" else
                (fields["queryStrategy"] as? String)?.takeIf { it in setOf("UseIP", "UseIPv4", "UseIPv6") }
    }
}
