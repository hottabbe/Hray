package dev.xrayvpn.profiles

import dev.xrayvpn.profiles.StrictSubscriptionJson.Number
import dev.xrayvpn.profiles.StrictSubscriptionJson.Object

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
) {
    init {
        require(host.length <= 512 && host.none { it.isISOControl() || it == ' ' })
        require(path.length <= 2048 && path.startsWith("/") && !path.startsWith("//") &&
            path.none { it.isISOControl() })
        require(bearerToken.isEmpty() || BEARER_TOKEN.matches(bearerToken))
        require(maxHeaderBytes in 0..1_048_576)
        require(mode.isEmpty() || mode in MODES)
    }

    internal val isEmpty: Boolean
        get() = host.isEmpty() && path == "/" && bearerToken.isEmpty() && maxHeaderBytes == 0

    internal fun wireFields(): Map<String, Any> = buildMap {
        if (host.isNotEmpty()) put("host", host)
        if (path.isNotEmpty()) put("path", path)
        if (bearerToken.isNotEmpty()) put("token", bearerToken)
        if (maxHeaderBytes > 0) put("maxHeaderBytes", maxHeaderBytes)
    }

    internal fun signature(): String = listOf(host, path, bearerToken, maxHeaderBytes).joinToString("\u0000") +
        if (mode.isEmpty()) "" else "\u0000$mode" +
        if (!allowTls13) "" else "\u0000tls13"

    override fun toString(): String = "ChimeraSettings([redacted])"

    companion object {
        private val BEARER_TOKEN = Regex("[A-Za-z0-9._~+/-]{1,512}={0,2}")
        internal val MODES = setOf("stream-one", "chimera-16kb")

        internal fun read(value: Object?): ChimeraSettings? = value?.let { obj ->
            val allowed = setOf("host", "path", "token", "headers", "maxHeaderBytes", "mode", "tls13")
            if (!allowed.containsAll(obj.fields.keys)) throw UnsupportedXhttp
            fun text(key: String): String = when (val raw = obj.fields[key]) {
                null -> ""
                is String -> raw
                else -> throw UnsupportedXhttp
            }
            val headers = obj.fields["headers"]?.let { raw ->
                (raw as? Object) ?: throw UnsupportedXhttp
            }
            val headerToken = readAuthorization(headers)
            val directToken = text("token")
            if (headerToken.isNotEmpty() && directToken.isNotEmpty()) throw UnsupportedXhttp
            val maxHeaderBytes = when (val raw = obj.fields["maxHeaderBytes"]) {
                null -> 0
                is Number -> raw.literal.toIntOrNull() ?: throw UnsupportedXhttp
                is String -> raw.toIntOrNull() ?: throw UnsupportedXhttp
                else -> throw UnsupportedXhttp
            }
            val allowTls13 = when (val raw = obj.fields["tls13"]) {
                null -> false
                is Boolean -> raw
                else -> throw UnsupportedXhttp
            }
            val path = text("path").ifEmpty { "/" }
            if (path.length > 2048 || !path.startsWith("/") || path.startsWith("//") || path.any { it.isISOControl() }) {
                throw UnsupportedXhttp
            }
            try {
                ChimeraSettings(host = text("host"), path = path,
                    bearerToken = directToken.ifEmpty { headerToken }, maxHeaderBytes = maxHeaderBytes,
                    mode = text("mode"), allowTls13 = allowTls13)
            } catch (_: IllegalArgumentException) {
                throw UnsupportedXhttp
            }
        } ?: ChimeraSettings()

        internal fun readAuthorization(headers: Object?): String {
            val fields = headers?.fields.orEmpty()
            if (fields.isEmpty()) return ""
            val entry = fields.entries.singleOrNull() ?: throw UnsupportedXhttp
            val value = entry.value as? String ?: throw UnsupportedXhttp
            if (!entry.key.equals("Authorization", ignoreCase = true) ||
                !value.startsWith("Bearer ") || !BEARER_TOKEN.matches(value.removePrefix("Bearer "))
            ) throw UnsupportedXhttp
            return value.removePrefix("Bearer ")
        }
    }
}
