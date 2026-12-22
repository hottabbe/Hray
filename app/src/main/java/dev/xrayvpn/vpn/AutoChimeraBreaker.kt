package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.ChimeraSettings
import libXray.LibXray
import org.json.JSONObject

internal class AutoChimeraBreaker(
    val profileId: String,
    val httpsTarget: AutoProbeTarget?,
    val enabled: Boolean,
)

/** Follow the selected proxy's dialer chain, never a balancer or a per-app outbound. */
private fun JSONObject.outerChimera(): JSONObject? {
    val outbounds = getJSONArray("outbounds")
    val byTag = (0 until outbounds.length()).map(outbounds::getJSONObject).associateBy { it.getString("tag") }
    var node = byTag["proxy"] ?: return null
    val visited = mutableSetOf<String>()
    while (visited.add(node.getString("tag"))) {
        val stream = node.optJSONObject("streamSettings") ?: return null
        val dialer = stream.optJSONObject("sockopt")?.optString("dialerProxy").orEmpty()
        if (dialer.isEmpty()) return node.takeIf { stream.optString("network") == "chimera" }
        node = byTag[dialer] ?: return null
    }
    return null
}

internal fun CoreConfig.withAutoChimeraBreaker(enabled: Boolean): CoreConfig? {
    val state = breaker ?: return null
    val config = JSONObject(json)
    val stream = config.outerChimera()?.getJSONObject("streamSettings") ?: return null
    stream.getJSONObject("chimeraSettings").put("mode", if (enabled) ChimeraSettings.BREAKER_MODE else "stream-one")
    return CoreConfig(config.toString(), AutoChimeraBreaker(state.profileId, state.httpsTarget, enabled))
}

internal suspend fun CoreConfig.chimeraDownloadStalls(): Boolean {
    val state = breaker ?: return false
    val node = JSONObject(json).outerChimera() ?: return false
    val stream = node.getJSONObject("streamSettings")
    if (stream.getJSONObject("chimeraSettings").has("route12")) {
        val endpoint = node.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
        return LibXray.probeHrayRoute12(endpoint.getString("address"), endpoint.getLong("port"), stream.toString())
    }
    val target = state.httpsTarget ?: return false
    return LatencyProbe.checkDownload(target.origin, target.healthPath, target.payloadPath, target.authorization)
        .status == DownloadProbeStatus.FROZEN_16KB
}
