package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.StrictSubscriptionJson
import org.json.JSONArray
import org.json.JSONObject

internal data class AppListImport(
    val selected: Set<String>,
    val configured: Set<String> = emptySet(),
    val tuning: ConnectionTuning? = null,
) {
    val packages: Set<String> get() = selected + configured

    fun applyTo(
        routing: AppRoutingSettings,
        current: ConnectionTuning,
        ownPackage: String,
    ): Pair<AppRoutingSettings, ConnectionTuning> {
        val nextRouting = routing.copy(packages = routing.packages + (selected - ownPackage))
        val settings = tuning ?: return nextRouting to current
        val replace = configured - ownPackage
        return nextRouting to current.copy(
            withoutMux = (current.withoutMux - replace) + (settings.withoutMux - ownPackage),
            keepAlive = (current.keepAlive - replace) + (settings.keepAlive - ownPackage),
            servers = (current.servers - replace) + (settings.servers - ownPackage),
            fragmentation = (current.fragmentation - replace) + (settings.fragmentation - ownPackage),
        )
    }
}

internal object AppListTransfer {
    private const val VERSION = 1
    private val packageName = Regex("""(?:android|[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z][a-zA-Z0-9_]*)+)""")
    private val rowKeys = setOf("package", "selected", "withoutMux", "keepAlive", "serverId", "fragmentation")

    fun packagesForExport(routing: AppRoutingSettings, tuning: ConnectionTuning): Set<String> =
        routing.packages + tuning.withoutMux + tuning.keepAlive + tuning.servers.keys + tuning.fragmentation.keys

    fun export(routing: AppRoutingSettings, tuning: ConnectionTuning, withSettings: Boolean): String {
        if (!withSettings) return routing.packages.sorted().joinToString("\n", postfix = "\n")

        val apps = JSONArray()
        for (name in packagesForExport(routing, tuning).sorted()) {
            apps.put(JSONObject().apply {
                put("package", name)
                if (name !in routing.packages) put("selected", false)
                if (name in tuning.withoutMux) put("withoutMux", true)
                if (name in tuning.keepAlive) put("keepAlive", true)
                tuning.servers[name]?.let { put("serverId", it) }
                tuning.fragmentation[name]?.let { put("fragmentation", it) }
            })
        }
        return JSONObject().put("version", VERSION).put("apps", apps).toString(2) + "\n"
    }

    fun parse(text: String): AppListImport {
        val content = text.trim().removePrefix("\uFEFF").trim()
        if (content.startsWith('{')) return parseJson(content)

        val lines = content.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        // Some newline-delimited package lists end with a separate boolean flag.
        val packages = if (lines.lastOrNull() in setOf("true", "false")) lines.dropLast(1) else lines
        require(packages.isNotEmpty() && packages.all(::isPackageName))
        return AppListImport(packages.toSet())
    }

    private fun parseJson(text: String): AppListImport {
        val root = StrictSubscriptionJson.read(text) as? StrictSubscriptionJson.Object
        requireNotNull(root)
        require(root.fields.keys == setOf("version", "apps"))
        require((root.fields["version"] as? StrictSubscriptionJson.Number)?.literal == VERSION.toString())
        val apps = root.fields["apps"] as? List<*> ?: throw IllegalArgumentException()
        require(apps.isNotEmpty())

        val configured = mutableSetOf<String>()
        val selected = mutableSetOf<String>()
        val withoutMux = mutableSetOf<String>()
        val keepAlive = mutableSetOf<String>()
        val servers = mutableMapOf<String, String>()
        val fragmentation = mutableMapOf<String, Boolean>()
        for (item in apps) {
            val row = (item as? StrictSubscriptionJson.Object)?.fields ?: throw IllegalArgumentException()
            require(rowKeys.containsAll(row.keys))
            val name = row["package"] as? String ?: throw IllegalArgumentException()
            require(isPackageName(name) && configured.add(name))
            if (row.boolean("selected") != false) selected += name
            if (row.boolean("withoutMux") == true) withoutMux += name
            if (row.boolean("keepAlive") == true) keepAlive += name
            if ("serverId" in row) {
                val id = row["serverId"] as? String ?: throw IllegalArgumentException()
                require(id.isNotBlank() && id.length <= 128 && id.none(Char::isISOControl))
                servers[name] = id
            }
            row.boolean("fragmentation")?.let { fragmentation[name] = it }
            require(name in selected || name in withoutMux || name in keepAlive ||
                name in servers || name in fragmentation)
        }
        return AppListImport(selected, configured, ConnectionTuning(withoutMux, keepAlive, servers, fragmentation))
    }

    private fun isPackageName(name: String): Boolean = name.length <= 255 && packageName.matches(name)

    private fun Map<String, Any?>.boolean(key: String): Boolean? =
        if (key in this) this[key] as? Boolean ?: throw IllegalArgumentException() else null
}
