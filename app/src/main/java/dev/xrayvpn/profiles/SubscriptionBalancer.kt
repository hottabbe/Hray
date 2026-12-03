package dev.xrayvpn.profiles

import dev.xrayvpn.profiles.StrictSubscriptionJson.Number
import dev.xrayvpn.profiles.StrictSubscriptionJson.Object
import java.net.URI
import java.util.Locale

internal data class SubscriptionBalancer(
    val tag: String, val selectors: List<String>, val fallback: String?, val strategy: String,
    val leastLoad: LeastLoad?,
) {
    data class LeastLoad(val baselines: List<String>, val expected: Int?, val maxRtt: String?, val tolerance: Double?)

    companion object {
        fun parse(value: Any?, nodes: Set<String>): List<SubscriptionBalancer>? {
            val entries = value as? List<*> ?: return null
            if (entries.size > 8) return null
            val tags = hashSetOf<String>()
            return entries.map { entry ->
                val item = (entry as? Object)?.fields ?: return null
                if (!item.keys.all { it in setOf("tag", "selector", "fallbackTag", "strategy") }) return null
                val tag = (item["tag"] as? String)?.takeIf { validTag.matches(it) && tags.add(it) } ?: return null
                val selectors = resolveSelectors(item["selector"], nodes) ?: return null
                val fallback = if ("fallbackTag" in item)
                    (item["fallbackTag"] as? String)?.takeIf { it in nodes } ?: return null else null
                val strategy = if ("strategy" in item) (item["strategy"] as? Object)?.fields ?: return null else emptyMap()
                if (!strategy.keys.all { it in setOf("type", "settings") }) return null
                val type = if ("type" in strategy) (strategy["type"] as? String)?.lowercase(Locale.ROOT) ?: return null else "random"
                val settings = if ("settings" in strategy) (strategy["settings"] as? Object)?.fields ?: return null else emptyMap()
                val load = when (type) {
                    "leastload" -> parseLoad(settings) ?: return null
                    "random", "roundrobin", "leastping" -> { if (settings.isNotEmpty()) return null; null }
                    else -> return null
                }
                SubscriptionBalancer(tag, selectors, fallback, type, load)
            }
        }

        private fun parseLoad(fields: Map<String, Any?>): LeastLoad? {
            if (!fields.keys.all { it in setOf("baselines", "expected", "maxRTT", "tolerance") }) return null
            val baselines = if ("baselines" in fields) {
                val list = fields["baselines"] as? List<*> ?: return null
                if (list.size > 16) return null
                list.map { duration(it, 1, 120_000) ?: return null }
            } else emptyList()
            val expected = if ("expected" in fields) integer(fields["expected"], 1..48) ?: return null else null
            val maxRtt = if ("maxRTT" in fields) duration(fields["maxRTT"], 1, 120_000) ?: return null else null
            val tolerance = if ("tolerance" in fields) (fields["tolerance"] as? Number)?.literal?.toDoubleOrNull()
                ?.takeIf { it in 0.0..1.0 } ?: return null else null
            return LeastLoad(baselines, expected, maxRtt, tolerance)
        }
    }
}

internal data class SubscriptionObservatory(
    val selectors: List<String>, val destination: String, val interval: String, val timeout: String,
    val sampling: Int, val method: String,
) {
    companion object {
        fun parse(input: Object, nodes: Set<String>): SubscriptionObservatory? {
            if (input.fields.keys != setOf("subjectSelector", "pingConfig")) return null
            val selectors = resolveSelectors(input.fields["subjectSelector"], nodes) ?: return null
            val ping = (input.fields["pingConfig"] as? Object)?.fields ?: return null
            if (!ping.keys.all { it in setOf("destination", "interval", "timeout", "sampling", "httpMethod") }) return null
            val destination = ping["destination"] as? String ?: return null
            if (destination.length !in 1..512 || destination.any { it !in '!'..'~' }) return null
            val uri = runCatching { URI(destination) }.getOrNull() ?: return null
            val host = uri.host ?: return null
            if (uri.scheme !in setOf("https", "http") || uri.port !in setOf(-1, 80, 443) ||
                uri.rawUserInfo != null || uri.rawFragment != null || uri.rawQuery != null ||
                !host.contains('.') || host.last().isDigit() ||
                host.lowercase(Locale.ROOT).endsWith(".local")
            ) return null
            val interval = duration(ping["interval"], 30_000, 3_600_000) ?: return null
            val timeout = duration(ping["timeout"], 500, 20_000) ?: return null
            val sampling = integer(ping["sampling"], 1..5) ?: return null
            val method = if ("httpMethod" in ping) (ping["httpMethod"] as? String)
                ?.takeIf { it in setOf("HEAD", "GET") } ?: return null else "HEAD"
            return SubscriptionObservatory(selectors, destination, interval, timeout, sampling, method)
        }
    }
}

private val validTag = Regex("[A-Za-z0-9_.:-]{1,64}")
private val durationPattern = Regex("([1-9][0-9]{0,6})(ms|s|m|h)")

private fun resolveSelectors(value: Any?, nodes: Set<String>): List<String>? {
    val list = value as? List<*> ?: return null
    if (list.size !in 1..48) return null
    val prefixes = list.map { (it as? String)?.takeIf(validTag::matches) ?: return null }
    if (prefixes.any { prefix -> nodes.none { it.startsWith(prefix) } }) return null
    return nodes.filter { tag -> prefixes.any(tag::startsWith) }
}

private fun duration(value: Any?, min: Long, max: Long): String? {
    val text = value as? String ?: return null
    val match = durationPattern.matchEntire(text) ?: return null
    val factor = when (match.groupValues[2]) { "ms" -> 1L; "s" -> 1000L; "m" -> 60_000L; else -> 3_600_000L }
    return text.takeIf { match.groupValues[1].toLong() * factor in min..max }
}

private fun integer(value: Any?, range: IntRange): Int? =
    (value as? Number)?.literal?.toIntOrNull()?.takeIf { it in range }
