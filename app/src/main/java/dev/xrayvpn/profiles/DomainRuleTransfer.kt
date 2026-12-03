package dev.xrayvpn.profiles

import org.json.JSONArray
import org.json.JSONObject

internal object DomainRuleTransfer {
    private const val VERSION = 1
    private val ruleKeys = setOf("kind", "value", "action", "includeSubdomains")

    fun supports(rule: UserRouteRule): Boolean = rule.kind != UserRouteKind.IP

    fun export(rules: List<UserRouteRule>): String {
        val entries = JSONArray()
        rules.filter(::supports).forEach { rule ->
            entries.put(JSONObject()
                .put("kind", rule.kind.name)
                .put("value", rule.value)
                .put("action", rule.action.name)
                .put("includeSubdomains", rule.includeSubdomains))
        }
        return JSONObject().put("version", VERSION).put("rules", entries).toString(2) + "\n"
    }

    fun parse(text: String): List<UserRouteRule> {
        val root = (StrictSubscriptionJson.read(text) as? StrictSubscriptionJson.Object)?.fields
            ?: throw IllegalArgumentException()
        require(root.keys == setOf("version", "rules"))
        require((root["version"] as? StrictSubscriptionJson.Number)?.literal == VERSION.toString())
        val entries = root["rules"] as? List<*> ?: throw IllegalArgumentException()
        require(entries.isNotEmpty())
        val seen = mutableSetOf<Pair<UserRouteKind, String>>()
        return entries.map { entry ->
            val row = (entry as? StrictSubscriptionJson.Object)?.fields ?: throw IllegalArgumentException()
            require(row.keys == ruleKeys)
            val kind = UserRouteKind.entries.firstOrNull { it.name == row["kind"] && it != UserRouteKind.IP }
                ?: throw IllegalArgumentException()
            val action = UserRouteAction.entries.firstOrNull { it.name == row["action"] }
                ?: throw IllegalArgumentException()
            val value = row["value"] as? String ?: throw IllegalArgumentException()
            val includeSubdomains = row["includeSubdomains"] as? Boolean ?: throw IllegalArgumentException()
            val rule = requireNotNull(UserRouteRule.normalize(kind, value, includeSubdomains))
            require(seen.add(rule.kind to rule.value))
            rule.copy(action = action)
        }
    }

    fun merge(current: List<UserRouteRule>, imported: List<UserRouteRule>): List<UserRouteRule> {
        val additions = imported.associateBy { it.kind to it.value }.toMutableMap()
        return current.map { existing ->
            additions.remove(existing.kind to existing.value)?.copy(id = existing.id) ?: existing
        } + additions.values
    }
}
