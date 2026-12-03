package dev.xrayvpn.storage

import android.content.Context
import dev.xrayvpn.profiles.UserRouteAction
import dev.xrayvpn.profiles.UserRouteKind
import dev.xrayvpn.profiles.UserRouteRule
import org.json.JSONArray
import org.json.JSONObject

internal class UserRoutingStore(context: Context) {
    private val prefs = context.getSharedPreferences("user_routing", Context.MODE_PRIVATE)

    fun load(): List<UserRouteRule> {
        val raw = prefs.getString("rules", null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            List(array.length()) { index ->
                val row = array.getJSONObject(index)
                UserRouteRule(
                    id = row.getString("id"),
                    kind = UserRouteKind.valueOf(row.getString("kind")),
                    value = row.getString("value"),
                    action = UserRouteAction.valueOf(row.getString("action")),
                    includeSubdomains = row.optBoolean("includeSubdomains", true),
                )
            }
        }.getOrDefault(emptyList())
    }

    fun save(rules: List<UserRouteRule>) {
        val array = JSONArray()
        rules.forEach { rule ->
            array.put(JSONObject()
                .put("id", rule.id)
                .put("kind", rule.kind.name)
                .put("value", rule.value)
                .put("action", rule.action.name)
                .put("includeSubdomains", rule.includeSubdomains))
        }
        prefs.edit().putString("rules", array.toString()).apply()
    }
}
