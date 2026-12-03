package dev.xrayvpn.profiles

import java.net.URI
import java.net.URLDecoder

internal sealed interface ImportInput {
    // Regular classes: their default toString does not expose credentials.
    class Subscription(val url: String, val host: String) : ImportInput
    class Local(val body: String) : ImportInput
    class Rejected(val message: String) : ImportInput
}

internal object ImportInputs {
    const val MAX_CHARS = 64_000
    private val pathActions = listOf("happ://add/", "v2raytun://import/", "hiddify://import/", "streisand://import/")
    private val queryActions = setOf(
        "v2rayng://install-config", "v2rayng://install-sub", "hiddify://install-config",
        "sing-box://import-remote-profile", "exclave://subscription",
    )
    private val urlScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

    fun parse(value: String, external: Boolean = false): ImportInput {
        if (value.length > MAX_CHARS) return ImportInput.Rejected("Ссылка или конфигурация слишком длинная")
        val text = value.trim()
        if (text.isEmpty()) return ImportInput.Rejected("Вставь ссылку или конфигурацию")
        if (!external && ('\n' in text || '\r' in text) &&
            text.lineSequence().any { it.trimStart().startsWith("vless://", true) }
        ) return ImportInput.Local(text)
        val prefix = pathActions.firstOrNull { text.startsWith(it, ignoreCase = true) }
        if (prefix != null) {
            val raw = text.substring(prefix.length)
            // In Hiddify's plain URL form the fragment is a profile name, not part of the URL.
            val payload = if (prefix == "hiddify://import/" && !raw.startsWith("vless://", true))
                raw.substringBefore('#') else raw
            return unwrap(payload, allowJson = prefix == "v2raytun://import/")
        }
        val action = text.substringBefore('?').lowercase()
        if (action in queryActions) {
            val query = runCatching { URI(text).rawQuery }.getOrNull() ?: return invalidWrapper()
            val fields = query.split('&').map { it.substringBefore('=') to it.substringAfter('=', "") }
            val urls = fields.filter { it.first == "url" }
            if (urls.size != 1 || fields.any { it.first != "url" && it.first != "name" }) return invalidWrapper()
            return unwrap(urls.single().second)
        }
        if (text.startsWith("vless://", true)) {
            return if (!external || text.none { it.isWhitespace() }) ImportInput.Local(text) else invalidWrapper()
        }
        if (text.startsWith("https://", true) && !external) return subscription(text)
        if (text.startsWith("http://", true)) return ImportInput.Rejected("Для подписки нужна HTTPS-ссылка")
        if (text.startsWith("happ://crypt", true) || text.startsWith("v2raytun://crypt", true)) {
            return ImportInput.Rejected("Зашифрованная ссылка не поддерживается. Запроси у провайдера обычную HTTPS-ссылку.")
        }
        if (external || urlScheme.containsMatchIn(text)) return invalidWrapper()
        // JSON and plaintext/Base64 node lists still go through the existing content parser.
        return ImportInput.Local(text)
    }

    private fun unwrap(raw: String, allowJson: Boolean = false): ImportInput {
        // Do not decode a literal inner URL: its escaped path and signed query must survive as-is.
        val value = if (urlScheme.containsMatchIn(raw)) raw else
            runCatching { URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrNull() ?: return invalidWrapper()
        return when {
            value.startsWith("https://", true) -> subscription(value)
            value.startsWith("http://", true) -> ImportInput.Rejected("Для подписки нужна HTTPS-ссылка")
            value.startsWith("vless://", true) && value.none { it.isWhitespace() } -> ImportInput.Local(value)
            allowJson && value.trimStart().firstOrNull() in listOf('{', '[') -> ImportInput.Local(value)
            else -> invalidWrapper()
        }
    }

    private fun subscription(url: String): ImportInput = try {
        ImportInput.Subscription(url, SubscriptionFetcher.httpsTarget(url).host)
    } catch (_: FetchFailure) {
        ImportInput.Rejected("Проверь HTTPS-ссылку подписки")
    }

    private fun invalidWrapper() = ImportInput.Rejected("Ссылка не поддерживается. Вставь обычную HTTPS-ссылку или ссылку VLESS.")
}
