package dev.xrayvpn.vpn

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import org.json.JSONArray
import org.json.JSONObject

internal data class ConnectionTuning(
    val withoutMux: Set<String> = emptySet(),
    val keepAlive: Set<String> = emptySet(),
    /** package → profile id of a server used only by that application. */
    val servers: Map<String, String> = emptyMap(),
    /** package → forced fragmentation; absent keeps the global value. */
    val fragmentation: Map<String, Boolean> = emptyMap(),
) {
    fun resolve(
        context: Context,
        routing: AppRoutingSettings,
        warmTelegram: Boolean = false,
        warmMedia: Boolean = false,
        profiles: Map<String, VlessProfile> = emptyMap(),
    ): List<AppTcpPolicy> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val warmApps = buildSet {
            if (warmTelegram) addAll(telegramPackages)
            if (warmTelegram && warmMedia) addAll(mediaPackages)
        }
        return (withoutMux + keepAlive + servers.keys + fragmentation.keys + warmApps).sorted().mapNotNull { name ->
            if (name == context.packageName || !routing.covers(name)) return@mapNotNull null
            val uid = try {
                pm.getPackageUid(name, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                return@mapNotNull null
            }
            if (uid < 10000 || pm.getPackagesForUid(uid)?.toList() != listOf(name)) return@mapNotNull null
            AppTcpPolicy(
                uid = uid,
                withoutMux = name in withoutMux,
                keepAlive = name in keepAlive,
                packageName = name,
                warmTelegram = name in warmApps,
                server = servers[name]?.let(profiles::get),
                fragment = fragmentation[name],
            )
        }
    }

    companion object {
        private val telegramPackages = setOf("org.telegram.messenger", "org.telegram.messenger.web", "org.hgram")
        private val mediaPackages = setOf(
            "com.google.android.youtube",
            "com.google.android.apps.youtube.music",
            "com.android.chrome",
            "org.mozilla.firefox",
            "com.brave.browser",
            "com.sec.android.app.sbrowser",
        )
        fun load(context: Context): ConnectionTuning {
            val prefs = context.getSharedPreferences("connection_tuning", Context.MODE_PRIVATE)
            return ConnectionTuning(
                prefs.getStringSet("no_tcp_mux", null)?.toSet().orEmpty(),
                prefs.getStringSet("keepalive", null)?.toSet().orEmpty(),
                readMap(prefs.getString("app_servers", null)),
                readBooleans(prefs.getString("app_fragmentation", null)),
            )
        }

        fun save(context: Context, settings: ConnectionTuning) {
            context.getSharedPreferences("connection_tuning", Context.MODE_PRIVATE).edit()
                .putStringSet("no_tcp_mux", settings.withoutMux)
                .putStringSet("keepalive", settings.keepAlive)
                .putString("app_servers", JSONObject(settings.servers).toString())
                .putString("app_fragmentation", JSONObject(settings.fragmentation).toString())
                .apply()
        }

        private fun readMap(raw: String?): Map<String, String> = runCatching {
            val json = JSONObject(raw ?: "{}")
            buildMap {
                json.keys().forEach { key -> json.optString(key).takeIf { it.isNotEmpty() }?.let { put(key, it) } }
            }
        }.getOrDefault(emptyMap())

        private fun readBooleans(raw: String?): Map<String, Boolean> = runCatching {
            val json = JSONObject(raw ?: "{}")
            buildMap { json.keys().forEach { key -> put(key, json.optBoolean(key)) } }
        }.getOrDefault(emptyMap())
    }
}

private fun AppRoutingSettings.covers(app: String): Boolean = when (mode) {
    AppRoutingMode.ALL -> true
    AppRoutingMode.INCLUDE -> app in packages
    AppRoutingMode.EXCLUDE -> app !in packages
}

internal data class AppTcpPolicy(
    val uid: Int,
    val withoutMux: Boolean,
    val keepAlive: Boolean,
    val packageName: String,
    val warmTelegram: Boolean = false,
    /** Optional server used only for this application; null keeps the selected server. */
    val server: VlessProfile? = null,
    /** Optional fragmentation override; null keeps the global value. */
    val fragment: Boolean? = null,
)

internal const val TELEGRAM_WARM_TAG = "hray-telegram-warm"

private data class AppVariantKey(
    val serverId: String?,
    val withoutMux: Boolean,
    val keepAlive: Boolean,
    val fragment: Boolean?,
    val warm: Boolean,
)

/**
 * Only exact app-owned TCP flows can match. Unidentified flows keep the original VLESS outbound.
 *
 * [buildOutbound] renders a standalone outbound for a per-app server or fragmentation override;
 * the lambda lives in XrayConfig so transport encoding stays in one place.
 */
internal fun List<AppTcpPolicy>.applyTo(
    config: JSONObject,
    profile: VlessProfile,
    core: CoreTrafficOptions,
    buildOutbound: (VlessProfile, CoreTrafficOptions, String) -> JSONObject,
) {
    // Destination replacement can erase the IP needed by Android's socket-owner lookup.
    if (isEmpty() || (core.sniffing && !core.routeOnly)) return
    val hasServerOverride = any { it.server != null }
    if (profile.transport != VlessTransport.TCP && !hasServerOverride) return
    val outbounds = config.getJSONArray("outbounds")
    val primary = (0 until outbounds.length())
        .map { outbounds.getJSONObject(it) }
        .firstOrNull { it.optString("tag") == "proxy" } ?: outbounds.getJSONObject(0)
    val primaryStream = primary.optJSONObject("streamSettings")
    val primarySocket = primaryStream?.optJSONObject("sockopt")
    // A plan is eligible when its effective default hop is the same direct
    // REALITY+Vision TCP node; chains and imported fragmentation stay excluded.
    val warmEligible = core.warmTelegramOnConnect &&
        profile.transport == VlessTransport.TCP &&
        (profile.security == "reality" || profile.security == "tls") &&
        profile.flow == "xtls-rprx-vision" &&
        !core.fragmentEnabled &&
        primaryStream?.optString("network") == "tcp" &&
        primaryStream.optJSONObject("finalmask") == null &&
        primarySocket?.optString("dialerProxy").isNullOrEmpty()
    val primaryTcpMux = (primary.optJSONObject("settings")?.optJSONObject("multiplex")
        ?.optInt("maxInnerConns") ?: 0) > 0
    var index = 0
    val grouped = filter { it.uid >= 10000 }
        .distinctBy { it.uid }
        .groupBy { policy ->
            val custom = policy.server != null || policy.fragment != null
            AppVariantKey(
                serverId = policy.server?.id,
                withoutMux = policy.withoutMux && (custom || primaryTcpMux),
                keepAlive = policy.keepAlive,
                fragment = policy.fragment,
                warm = policy.warmTelegram && warmEligible && !custom && !policy.keepAlive,
            )
        }
        .filterKeys { it.withoutMux || it.keepAlive || it.warm || it.serverId != null || it.fragment != null }
    if (grouped.isEmpty()) return
    val routing = config.optJSONObject("routing") ?: JSONObject().put("domainStrategy", "AsIs").also {
        config.put("routing", it)
    }
    val rules = routing.optJSONArray("rules") ?: JSONArray().also { routing.put("rules", it) }
    for ((key, apps) in grouped) {
        val tag = if (key.warm) TELEGRAM_WARM_TAG else "app-tcp-${index++}"
        val custom = key.serverId != null || key.fragment != null
        val variant = if (custom) {
            val target = apps.first().server ?: profile
            val options = core.copy(
                fragmentEnabled = key.fragment ?: core.fragmentEnabled,
                warmTelegramOnConnect = false,
                warmMedia = false,
            )
            buildOutbound(target, options, tag)
        } else {
            JSONObject(primary.toString()).put("tag", tag)
        }
        if (key.withoutMux) variant.optJSONObject("settings")?.optJSONObject("multiplex")?.put("maxInnerConns", 0)
        if (key.keepAlive) {
            val stream = variant.getJSONObject("streamSettings")
            val socket = stream.optJSONObject("sockopt") ?: JSONObject().also { stream.put("sockopt", it) }
            // An idle probe, not a retry timer. These values are experimental.
            socket.put("tcpKeepAliveIdle", 90).put("tcpKeepAliveInterval", 20)
        }
        outbounds.put(variant)
        rules.put(JSONObject()
            .put("type", "field")
            .put("inboundTag", JSONArray().put("android-tun"))
            .put("network", "tcp")
            .put("process", JSONArray(apps.map { it.uid.toString() }))
            .put("outboundTag", tag))
    }
}
