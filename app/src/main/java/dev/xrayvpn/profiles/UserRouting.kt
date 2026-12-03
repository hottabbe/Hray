package dev.xrayvpn.profiles

import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.util.UUID

internal enum class UserRouteKind(val label: String) {
    DOMAIN("Домен"),
    IP("IP-адрес"),
    GEOSITE("Готовый список"),
}

internal enum class UserRouteAction(val label: String) {
    PROXY("Через прокси"),
    DIRECT("Напрямую"),
    BLOCK("Заблокировать"),
}

internal data class UserRouteRule(
    val id: String = UUID.randomUUID().toString(),
    val kind: UserRouteKind,
    val value: String,
    val action: UserRouteAction,
    val includeSubdomains: Boolean = true,
) {
    fun selector(): String = when (kind) {
        UserRouteKind.DOMAIN -> if (includeSubdomains) "domain:$value" else "full:$value"
        UserRouteKind.IP -> value
        UserRouteKind.GEOSITE -> "geosite:$value"
    }

    companion object {
        /** The only GeoData group bundled with the app (see assets/xray/geosite.dat). */
        const val CATEGORY_RU = "category-ru"

        private val label = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

        fun normalize(kind: UserRouteKind, raw: String, includeSubdomains: Boolean): UserRouteRule? {
            val value = when (kind) {
                UserRouteKind.DOMAIN -> domain(raw)
                UserRouteKind.IP -> ip(raw)
                UserRouteKind.GEOSITE -> geosite(raw)
            } ?: return null
            return UserRouteRule(kind = kind, value = value, action = UserRouteAction.PROXY,
                includeSubdomains = includeSubdomains)
        }

        private fun geosite(raw: String): String? {
            val text = raw.trim().lowercase().removePrefix("geosite:")
            return text.takeIf { it == CATEGORY_RU }
        }

        private fun domain(raw: String): String? {
            val text = raw.trim().lowercase().removePrefix(".").removeSuffix(".")
            if (text.length !in 1..253 || text.any { it.isWhitespace() || it in "/:@?#[]*" }) return null
            if (text.split('.').any { !label.matches(it) }) return null
            return text
        }

        private fun ip(raw: String): String? {
            val text = raw.trim()
            if (text.isEmpty() || text.length > 64) return null
            val address = text.substringBefore('/')
            val hasPrefix = '/' in text
            val prefixText = text.substringAfter('/', "")
            if (hasPrefix && prefixText.isEmpty()) return null
            if (':' !in address) {
                val octets = address.split('.')
                if (octets.size != 4 || octets.any { it.isEmpty() || it.length > 3 || it.any { char -> !char.isDigit() } }) return null
                if (octets.any { it.toInt() !in 0..255 }) return null
                val prefix = if (hasPrefix) prefixText.toIntOrNull() ?: return null else 32
                if (prefix !in 0..32) return null
                return if (hasPrefix) "$address/$prefix" else address
            }
            if (address.any { it !in "0123456789abcdefABCDEF:." }) return null
            val parsed = runCatching { InetAddress.getByName(address) }.getOrNull() ?: return null
            if (parsed !is Inet6Address) return null
            val prefix = if (hasPrefix) prefixText.toIntOrNull() ?: return null else 128
            if (prefix !in 0..128) return null
            return if (hasPrefix) "$address/$prefix" else address
        }
    }
}
