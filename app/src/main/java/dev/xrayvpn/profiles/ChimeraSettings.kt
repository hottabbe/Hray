package dev.xrayvpn.profiles

import dev.xrayvpn.profiles.StrictSubscriptionJson.Number
import dev.xrayvpn.profiles.StrictSubscriptionJson.Object
import java.util.Base64

internal object UnsupportedChimera : RuntimeException(null, null, false, false)

enum class ChimeraTrafficProfile(val wireName: String) {
    STANDARD("standard"),
    MAX_CHAT("max-chat"),
    MAX_FEED("max-feed");

    companion object {
        fun fromWire(value: String?): ChimeraTrafficProfile? = entries.firstOrNull { it.wireName == value }
    }
}

/**
 * Client-side SID-MAC route selection for Chimera.
 * The route key and pins are subscription secrets and are never displayed.
 */
data class Route12Settings(
    val version: Int = 1,
    val sni: String,
    val key: String,
    val spkiSha256: List<String> = emptyList(),
    val direct: String = "full-or-resume",
    val offer: String = if (direct == "tls13-full") "" else "browser",
    val bootstrapPort: Int = 0,
    val ticketMaxUses: Int = 0,
    val ticketMaxAgeSeconds: Int = 0,
    val requireSameName: Boolean = false,
) {
    internal val resumeOnly: Boolean get() = direct == "resume-only"
    internal val tls13Full: Boolean get() = direct == "tls13-full"
    internal val bindsName: Boolean get() = requireSameName || resumeOnly || tls13Full

    init {
        require(version == 1)
        require(validSni(sni))
        require(decode32(key))
        require(spkiSha256.size <= 16 && spkiSha256.all { decode32(it) })
        if (resumeOnly) {
            require(bootstrapPort in 1..65535)
            require(ticketMaxUses in 0..1_000_000 && ticketMaxAgeSeconds in 0..604800)
        } else {
            require(direct.isEmpty() || direct == "full-or-resume" || tls13Full)
            require(bootstrapPort == 0 && ticketMaxUses == 0 && ticketMaxAgeSeconds == 0)
        }
        require(offer.isEmpty() || (!tls13Full && offer in OFFERS))
    }

    internal fun signature(): String {
        val base = listOf(
            version.toString(), sni, key, direct, offer, spkiSha256.joinToString(","),
        ).joinToString("\u0000")
        if (!requireSameName && !resumeOnly) return base
        return "$base\u0000$requireSameName:$bootstrapPort:$ticketMaxUses:$ticketMaxAgeSeconds"
    }

    internal fun acceptsEndpoint(port: Int, verifiedName: String, authority: String): Boolean {
        if (!bindsName) return true
        if (port == bootstrapPort || !verifiedName.equals(sni, ignoreCase = true)) return false
        if (authority.isEmpty()) return true
        val normalized = SubscriptionParser.normalizeHttpAuthority(authority) ?: return false
        return normalized.substringBefore(':').equals(sni, ignoreCase = true)
    }

    fun toJsonFields(): Map<String, Any> = buildMap {
        put("version", version)
        put("sni", sni)
        put("key", key)
        if (spkiSha256.isNotEmpty()) put("spkiSha256", spkiSha256)
        if (direct.isNotEmpty()) put("direct", direct)
        if (offer.isNotEmpty()) put("offer", offer)
        if (bootstrapPort != 0) put("bootstrapPort", bootstrapPort)
        if (ticketMaxUses != 0) put("ticketMaxUses", ticketMaxUses)
        if (ticketMaxAgeSeconds != 0) put("ticketMaxAgeSeconds", ticketMaxAgeSeconds)
        if (requireSameName) put("requireSameName", true)
    }

    override fun toString(): String = "Route12Settings([redacted])"

    companion object {
        internal val OFFERS = setOf("browser", "no-1.3-offer")
        private val LABEL = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
        private val B64_URL = Regex("[A-Za-z0-9_-]{43}=?")
        private val B64_STD = Regex("[A-Za-z0-9+/]{43}=?")
        private val HEX = Regex("[0-9a-fA-F]{64}")

        private fun decode32(value: String): Boolean {
            if (HEX.matches(value)) return true
            if (!B64_URL.matches(value) && !B64_STD.matches(value)) return false
            val decoder = if ('-' in value || '_' in value) Base64.getUrlDecoder() else Base64.getDecoder()
            return try {
                decoder.decode(value).size == 32
            } catch (_: IllegalArgumentException) {
                false
            }
        }

        private fun validSni(value: String): Boolean {
            if (value.isEmpty() || value.length > 253 || value.endsWith(".")) return false
            if (value.split('.').any { !LABEL.matches(it) }) return false
            return value.any { it !in '0'..'9' && it != '.' }
        }

        internal fun read(value: Object?): Route12Settings? = value?.let { obj ->
            val allowed = setOf(
                "version", "sni", "key", "spkiSha256", "direct", "offer",
                "bootstrapPort", "ticketMaxUses", "ticketMaxAgeSeconds", "requireSameName",
            )
            if (!allowed.containsAll(obj.fields.keys)) throw UnsupportedChimera
            fun text(key: String): String = when (val raw = obj.fields[key]) {
                null -> ""
                is String -> raw
                else -> throw UnsupportedChimera
            }
            fun limit(key: String): Int {
                if (key !in obj.fields) return 0
                return (obj.fields[key] as? Number)?.literal?.toIntOrNull() ?: throw UnsupportedChimera
            }
            val version = when (val raw = obj.fields["version"]) {
                null -> 1
                is Number -> raw.literal.toIntOrNull() ?: throw UnsupportedChimera
                is String -> raw.toIntOrNull() ?: throw UnsupportedChimera
                else -> throw UnsupportedChimera
            }
            val pins = when (val raw = obj.fields["spkiSha256"]) {
                null -> emptyList()
                is List<*> -> raw.map { it as? String ?: throw UnsupportedChimera }
                else -> throw UnsupportedChimera
            }
            val direct = text("direct").ifEmpty { "full-or-resume" }
            try {
                Route12Settings(
                    version = version,
                    sni = text("sni"),
                    key = text("key"),
                    spkiSha256 = pins,
                    direct = direct,
                    offer = text("offer").ifEmpty { if (direct == "tls13-full") "" else "browser" },
                    bootstrapPort = limit("bootstrapPort"),
                    ticketMaxUses = limit("ticketMaxUses"),
                    ticketMaxAgeSeconds = limit("ticketMaxAgeSeconds"),
                    requireSameName = if ("requireSameName" in obj.fields) {
                        obj.fields["requireSameName"] as? Boolean ?: throw UnsupportedChimera
                    } else false,
                )
            } catch (_: IllegalArgumentException) {
                throw UnsupportedChimera
            }
        }
    }
}

/**
 * Client-side settings of the standalone Chimera HTTPS transport.
 * The bearer token is kept out of user-visible text and exported links.
 */
data class ChimeraSettings(
    val host: String = "",
    val path: String = "/",
    val bearerToken: String = "",
    val maxHeaderBytes: Int = 0,
    val mode: String = "",
    val allowTls13: Boolean = false,
    val route12: Route12Settings? = null,
    val enableSessionResumption: Boolean = route12?.tls13Full != true,
    val openTimeoutMs: Int = 0,
    val reuseTimeoutMs: Int = 0,
    val tcpNotSentLowat: Int = 0,
    val breakerPipeline: Boolean = false,
    val trafficProfile: ChimeraTrafficProfile = ChimeraTrafficProfile.STANDARD,
) {
    internal val tls13Tunnel: Boolean get() = route12?.tls13Full == true

    init {
        require(host.length <= 512 && host.none { it.isISOControl() || it == ' ' })
        require(path.length <= 2048 && path.startsWith("/") && !path.startsWith("//") &&
            path.none { it.isISOControl() })
        require(bearerToken.isEmpty() || BEARER_TOKEN.matches(bearerToken))
        require(maxHeaderBytes in 0..1_048_576)
        require(mode.isEmpty() || mode in MODES)
        require(route12 == null || tls13Tunnel == allowTls13)
        require(!tls13Tunnel || (!enableSessionResumption && bearerToken.isNotEmpty()))
        require(route12?.resumeOnly != true || enableSessionResumption)
        require(openTimeoutMs == 0 || openTimeoutMs in 1_000..120_000)
        require(reuseTimeoutMs == 0 || reuseTimeoutMs in 500..60_000)
        require(openTimeoutMs == 0 || reuseTimeoutMs < openTimeoutMs)
        require(tcpNotSentLowat == 0 || tcpNotSentLowat in 4096..262144)
    }

    private val hasTuning: Boolean
        get() = openTimeoutMs != 0 || reuseTimeoutMs != 0 || tcpNotSentLowat != 0 || breakerPipeline

    internal val isEmpty: Boolean
        get() = host.isEmpty() && path == "/" && bearerToken.isEmpty() && maxHeaderBytes == 0 &&
            mode.isEmpty() && !allowTls13 && route12 == null && enableSessionResumption && !hasTuning &&
            trafficProfile == ChimeraTrafficProfile.STANDARD

    internal fun wireFields(trafficOverride: ChimeraTrafficProfile? = null): Map<String, Any> = buildMap {
        if (host.isNotEmpty()) put("host", host)
        if (path.isNotEmpty()) put("path", path)
        if (bearerToken.isNotEmpty()) put("token", bearerToken)
        if (maxHeaderBytes > 0) put("maxHeaderBytes", maxHeaderBytes)
        if (mode.isNotEmpty()) put("mode", mode)
        route12?.let { put("route12", it.toJsonFields()) }
        if (openTimeoutMs != 0) put("openTimeoutMs", openTimeoutMs)
        if (reuseTimeoutMs != 0) put("reuseTimeoutMs", reuseTimeoutMs)
        if (tcpNotSentLowat != 0) put("tcpNotSentLowat", tcpNotSentLowat)
        if (breakerPipeline) put("breakerPipeline", true)
        val effective = trafficOverride ?: trafficProfile
        if (effective != ChimeraTrafficProfile.STANDARD) put("trafficProfile", effective.wireName)
    }

    internal fun signature(): String {
        val base = listOf(
            host, path, bearerToken, maxHeaderBytes.toString(), mode, allowTls13.toString(),
            route12?.signature().orEmpty(),
        ).joinToString("\u0000")
        // Keep both old signatures, including profiles that disabled tickets.
        val original = if (enableSessionResumption) base else "$base\u0000no-resumption"
        val tuned = if (!hasTuning) original else
            "$original\u0000tuning:$openTimeoutMs:$reuseTimeoutMs:$tcpNotSentLowat:$breakerPipeline"
        return if (trafficProfile == ChimeraTrafficProfile.STANDARD) tuned else "$tuned\u0000traffic:${trafficProfile.wireName}"
    }

    override fun toString(): String = "ChimeraSettings([redacted])"

    companion object {
        private val BEARER_TOKEN = Regex("[A-Za-z0-9._~+/-]{1,512}={0,2}")
        internal const val BREAKER_MODE = "chimera-16kb"
        private val MODES = setOf("stream-one", BREAKER_MODE)

        internal fun read(value: Object?): ChimeraSettings? = value?.let { obj ->
            val allowed = setOf(
                "host", "path", "token", "headers", "maxHeaderBytes", "mode", "tls13", "route12",
                "openTimeoutMs", "reuseTimeoutMs", "tcpNotSentLowat", "breakerPipeline", "trafficProfile",
            )
            if (!allowed.containsAll(obj.fields.keys)) throw UnsupportedChimera
            fun text(key: String): String = when (val raw = obj.fields[key]) {
                null -> ""
                is String -> raw
                else -> throw UnsupportedChimera
            }
            val headers = obj.fields["headers"]?.let { raw ->
                (raw as? Object) ?: throw UnsupportedChimera
            }
            val headerToken = readAuthorization(headers)
            val directToken = text("token")
            if (headerToken.isNotEmpty() && directToken.isNotEmpty()) throw UnsupportedChimera
            val maxHeaderBytes = when (val raw = obj.fields["maxHeaderBytes"]) {
                null -> 0
                is Number -> raw.literal.toIntOrNull() ?: throw UnsupportedChimera
                is String -> raw.toIntOrNull() ?: throw UnsupportedChimera
                else -> throw UnsupportedChimera
            }
            fun limit(key: String): Int {
                if (key !in obj.fields) return 0
                return (obj.fields[key] as? Number)?.literal?.toIntOrNull() ?: throw UnsupportedChimera
            }
            val pipeline = if ("breakerPipeline" in obj.fields) {
                obj.fields["breakerPipeline"] as? Boolean ?: throw UnsupportedChimera
            } else false
            val route12 = obj.fields["route12"]?.let { raw ->
                (raw as? Object) ?: throw UnsupportedChimera
            }?.let { Route12Settings.read(it) }
            val allowTls13 = if ("tls13" in obj.fields) {
                obj.fields["tls13"] as? Boolean ?: throw UnsupportedChimera
            } else route12?.tls13Full == true
            val traffic = if ("trafficProfile" in obj.fields) {
                ChimeraTrafficProfile.fromWire(text("trafficProfile")) ?: throw UnsupportedChimera
            } else ChimeraTrafficProfile.STANDARD
            val path = text("path").ifEmpty { "/" }
            if (path.length > 2048 || !path.startsWith("/") || path.startsWith("//") || path.any { it.isISOControl() }) {
                throw UnsupportedChimera
            }
            try {
                ChimeraSettings(host = text("host"), path = path,
                    bearerToken = directToken.ifEmpty { headerToken }, maxHeaderBytes = maxHeaderBytes,
                    mode = text("mode"), allowTls13 = allowTls13, route12 = route12, trafficProfile = traffic,
                    openTimeoutMs = limit("openTimeoutMs"), reuseTimeoutMs = limit("reuseTimeoutMs"),
                    tcpNotSentLowat = limit("tcpNotSentLowat"), breakerPipeline = pipeline)
            } catch (_: IllegalArgumentException) {
                throw UnsupportedChimera
            }
        } ?: ChimeraSettings()

        private fun readAuthorization(headers: Object?): String {
            val fields = headers?.fields.orEmpty()
            if (fields.isEmpty()) return ""
            val entry = fields.entries.singleOrNull() ?: throw UnsupportedChimera
            val value = entry.value as? String ?: throw UnsupportedChimera
            if (!entry.key.equals("Authorization", ignoreCase = true) ||
                !value.startsWith("Bearer ") || !BEARER_TOKEN.matches(value.removePrefix("Bearer "))
            ) throw UnsupportedChimera
            return value.removePrefix("Bearer ")
        }
    }
}
