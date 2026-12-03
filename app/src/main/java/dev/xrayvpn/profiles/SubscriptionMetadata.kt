package dev.xrayvpn.profiles

import java.net.URI
import java.net.URISyntaxException
import java.nio.charset.CharacterCodingException
import java.util.Base64
import java.util.Locale

/**
 * Optional provider-supplied display data. Byte counters are nonnegative, expiration is a Unix
 * timestamp in seconds (some providers send zero for no expiry), and the interval is in hours.
 * Text and links are untrusted and may contain private account information.
 */
data class SubscriptionMetadata(
    val title: String? = null,
    val announcement: String? = null,
    val uploadBytes: Long? = null,
    val downloadBytes: Long? = null,
    val totalBytes: Long? = null,
    val expiresAtEpochSeconds: Long? = null,
    val webPageUrl: String? = null,
    val updateIntervalHours: Long? = null,
) {
    override fun toString(): String = "SubscriptionMetadata(redacted)"
}

internal object SubscriptionMetadataParser {
    private const val MAX_TITLE_CHARS = 256
    private const val MAX_ANNOUNCEMENT_CHARS = 4096
    private const val MAX_ENCODED_TEXT_CHARS = 24_576
    private const val MAX_USER_INFO_CHARS = 4096
    private const val MAX_WEB_PAGE_CHARS = 2048
    private const val BASE64_PREFIX = "base64:"
    private const val MAX_EXPIRY_EPOCH_SECONDS = 253_402_300_799L // End of year 9999 UTC.
    private const val MAX_INTERVAL_HOURS = Long.MAX_VALUE / 3_600_000L // Safe conversion to milliseconds.

    fun parse(header: (String) -> String?): SubscriptionMetadata {
        val counters = userInfo(header("subscription-userinfo"))
        return SubscriptionMetadata(
            title = decodeText(header("profile-title"), ::title),
            announcement = decodeText(header("announce"), ::announcement),
            uploadBytes = counters["upload"],
            downloadBytes = counters["download"],
            totalBytes = counters["total"],
            expiresAtEpochSeconds = expiry(counters["expire"]),
            webPageUrl = webPageUrl(header("profile-web-page-url")),
            updateIntervalHours = header("profile-update-interval")
                ?.takeIf { it.length <= 64 }
                ?.trim()
                ?.let(::number)
                .let(::interval),
        )
    }

    fun title(value: String?): String? = text(value, MAX_TITLE_CHARS, multiline = false)

    fun announcement(value: String?): String? = text(value, MAX_ANNOUNCEMENT_CHARS, multiline = true)

    fun webPageUrl(value: String?): String? {
        val url = text(value, MAX_WEB_PAGE_CHARS, multiline = false) ?: return null
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!"https".equals(uri.scheme, ignoreCase = true) && !"http".equals(uri.scheme, ignoreCase = true)) {
            return null
        }
        if (uri.host.isNullOrEmpty() || uri.rawUserInfo != null || '%' in uri.host ||
            uri.rawAuthority.endsWith(':') || (uri.port != -1 && uri.port !in 1..65535)
        ) return null
        return url
    }

    fun expiry(value: Long?): Long? = value?.takeIf { it in 0..MAX_EXPIRY_EPOCH_SECONDS }

    fun interval(value: Long?): Long? = value?.takeIf { it in 0..MAX_INTERVAL_HOURS }

    private fun number(value: String): Long? =
        value.takeIf { it.length in 1..19 && it.all { digit -> digit in '0'..'9' } }?.toLongOrNull()

    private fun userInfo(value: String?): Map<String, Long?> {
        if (value == null || value.length > MAX_USER_INFO_CHARS) return emptyMap()
        val fields = mutableMapOf<String, Long?>()
        for (part in value.split(';')) {
            val delimiter = part.indexOf('=')
            if (delimiter < 0) continue
            val key = part.substring(0, delimiter).trim().lowercase(Locale.ROOT)
            if (key != "upload" && key != "download" && key != "total" && key != "expire") continue
            // Repeated values are ambiguous; invalidate only the repeated field.
            fields[key] = if (key in fields) null else number(part.substring(delimiter + 1).trim())
        }
        return fields
    }

    private fun decodeText(value: String?, validate: (String?) -> String?): String? {
        if (value == null || value.length > MAX_ENCODED_TEXT_CHARS) return null
        // Plain strings can themselves look like Base64. Decode only an explicit base64: marker.
        val trimmed = value.trim(' ', '\t')
        if (!trimmed.startsWith(BASE64_PREFIX, ignoreCase = true)) return validate(trimmed)
        val encoded = trimmed.substring(BASE64_PREFIX.length).trim(' ', '\t')
        val bytes = try {
            val decoder = if ('-' in encoded || '_' in encoded) Base64.getUrlDecoder() else Base64.getDecoder()
            decoder.decode(encoded)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return try {
            validate(decodeSubscriptionUtf8(bytes))
        } catch (_: CharacterCodingException) {
            return null
        }
    }

    private fun text(value: String?, maxChars: Int, multiline: Boolean): String? {
        if (value == null || value.length > maxChars) return null
        val normalized = if (multiline) value.replace("\r\n", "\n") else value
        if (normalized.any {
                it != '\n' && (Character.isISOControl(it) || it == '\u061c' || it in '\u200e'..'\u200f' ||
                    it in '\u2028'..'\u202e' || it in '\u2066'..'\u2069')
            } || !multiline && '\n' in normalized
        ) return null
        return normalized.trim().takeIf { it.isNotEmpty() }
    }
}
