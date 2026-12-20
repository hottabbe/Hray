package dev.xrayvpn.profiles

import java.net.IDN
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CharsetDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

internal const val MAX_SUBSCRIPTION_BYTES = 2 * 1024 * 1024

object SubscriptionParser {
    private const val MAX_LINK_CHARS = 8192
    private const val MAX_PROFILES = 10_000
    private val uuidPattern = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")
    private val shortIdPattern = Regex("(?:[0-9a-fA-F]{2}){0,8}")
    private val publicKeyPattern = Regex("[A-Za-z0-9_-]{43}=?")
    private val mldsa65KeyPattern = Regex("[A-Za-z0-9_-]{2603}=?")
    private val spiderRangePattern = Regex("[0-9]{1,5}(?:-[0-9]{1,5})?")
    private val spiderLimits = mapOf("p" to 4096, "c" to 4, "t" to 8, "i" to 5000, "r" to 5000)
    internal val fingerprints = setOf(
        "chrome", "yandex", "firefox", "safari", "ios", "android", "edge", "360", "qq", "random", "randomized",
    )
    private val parameters = setOf(
        "type", "security", "encryption", "flow", "sni", "pbk", "sid", "fp", "spx", "pqv", "headerType",
        "alpn", "allowInsecure", "host", "path", "mode", "extra", "packetEncoding", "serviceName", "authority",
    )
    private val xhttpModes = setOf("auto", "packet-up", "stream-up", "stream-one")
    private val strictRelayModes = setOf("auto", "stream-one", XhttpSettings.CHIMERA_BREAKER_MODE)
    private fun isEmptyJsonObject(text: String): Boolean {
        val objectText = text.trim(' ', '\t')
        return objectText.length >= 2 && objectText.first() == '{' && objectText.last() == '}' &&
            objectText.substring(1, objectText.lastIndex).all { it == ' ' || it == '\t' }
    }

    /**
     * Parses a UTF-8 link list or a restricted Xray JSON config (one object or an array of configs),
     * plain or standard/URL-safe Base64. Invalid or unsupported entries are skipped. Callers should
     * not replace a saved subscription with an empty result.
     * @throws IllegalArgumentException if the subscription exceeds an import limit.
     */
    fun parse(body: String): List<VlessProfile> = parse(body, nodesOnly = false)

    internal fun parse(
        body: String,
        nodesOnly: Boolean = false,
        onJsonRejected: ((XrayJsonSubscription.Rejection) -> Unit)? = null,
    ): List<VlessProfile> {
        require(body.length <= MAX_SUBSCRIPTION_BYTES) { "Subscription is too large." }
        val payload = body.removePrefix("\uFEFF")
        val plaintext = if (isJson(payload) || payload.lineSequence().any { isVless(it.trim()) }) {
            payload
        } else {
            unwrapBase64(payload) ?: return emptyList()
        }.removePrefix("\uFEFF")
        // A literal link line cannot occur in valid JSON. Keep support for link lists with
        // arbitrary headings, including headings beginning with a brace or bracket.
        val candidates = if (isJson(plaintext) && plaintext.lineSequence().none { isVless(it.trim()) }) {
            XrayJsonSubscription.parse(plaintext, nodesOnly, onJsonRejected)
        } else {
            plaintext.lineSequence().mapNotNull { line ->
                if (line.length > MAX_LINK_CHARS) null else parseLink(line.trim())
            }
        }
        val profiles = LinkedHashMap<String, VlessProfile>()
        for (profile in candidates) {
            profiles.putIfAbsent(profile.id, profile)
            require(profiles.size <= MAX_PROFILES) { "Subscription contains too many profiles." }
        }
        return profiles.values.toList()
    }

    private fun isJson(text: String): Boolean =
        when (text.firstOrNull { it !in " \t\r\n" }) {
            '{', '[' -> true
            else -> false
        }

    private fun isVless(text: String): Boolean = text.startsWith("vless://", ignoreCase = true)

    private fun unwrapBase64(text: String): String? {
        val compact = buildString(text.length) {
            for (char in text) if (char !in " \t\r\n") append(char)
        }
        if (compact.isEmpty()) return null
        return try {
            val decoder = if ('-' in compact || '_' in compact) Base64.getUrlDecoder() else Base64.getDecoder()
            decodeSubscriptionUtf8(decoder.decode(compact))
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: CharacterCodingException) {
            null
        }
    }

    private fun parseLink(line: String): VlessProfile? {
        if (!isVless(line)) return null
        val uri = try {
            URI(line)
        } catch (_: URISyntaxException) {
            return null
        }
        if (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/") return null
        val authority = uri.rawAuthority ?: return null
        val at = authority.indexOf('@')
        if (at < 1 || at != authority.lastIndexOf('@')) return null
        val rawUuid = authority.substring(0, at)
        val endpoint = authority.substring(at + 1)
        val colon = endpoint.lastIndexOf(':')
        if (colon < 1) return null
        val rawPort = endpoint.substring(colon + 1)
        if (rawPort.length !in 1..5 || rawPort.any { it !in '0'..'9' }) return null

        val query = parseQuery(uri.rawQuery ?: return null) ?: return null
        val name = uri.rawFragment?.let { decodeComponent(it) ?: return null }.orEmpty()
        return validatedProfile(endpoint.substring(0, colon), rawPort.toInt(), rawUuid, query, name)
    }

    internal fun validatedProfile(
        rawHost: String,
        port: Int,
        rawUuid: String,
        query: Map<String, String>,
        rawName: String,
        sourceFormat: VlessSourceFormat = VlessSourceFormat.LINK,
        grpcOverrides: GrpcSettings? = null,
        webSocketHeartbeatSeconds: Int = 0,
        xhttpSettings: XhttpSettings? = null,
        mkcp: MkcpSettings? = null,
        chimeraSettings: ChimeraSettings? = null,
    ): VlessProfile? {
        if (!uuidPattern.matches(rawUuid) || port !in 1..65535) return null
        if (query.values.any { it.length > MAX_LINK_CHARS || hasUnsafeCharacters(it) }) return null
        if (hasUnsafeCharacters(rawName) || hasUnsafeCharacters(rawHost)) return null
        val uuid = rawUuid.lowercase(Locale.ROOT)
        val host = normalizeHost(rawHost) ?: return null
        val transport = when (query["type"] ?: "tcp") {
            "tcp", "raw" -> VlessTransport.TCP
            "ws", "websocket" -> VlessTransport.WEBSOCKET
            "xhttp", "splithttp" -> VlessTransport.XHTTP
            "grpc" -> VlessTransport.GRPC
            "httpupgrade" -> VlessTransport.HTTP_UPGRADE
            "kcp", "mkcp" -> VlessTransport.MKCP
            "chimera" -> VlessTransport.CHIMERA
            else -> return null
        }
        if ((query["headerType"] ?: "none") != "none") return null
        if ((query["encryption"] ?: "none") != "none") return null
        if (query["allowInsecure"]?.lowercase(Locale.ROOT) !in setOf(null, "", "0", "false")) return null
        val xudp = when (query["packetEncoding"].orEmpty()) {
            "" -> false
            "xudp" -> true
            else -> return null
        }
        val flow = query["flow"].orEmpty()
        val security = query["security"] ?: return null
        if (security !in setOf("none", "tls", "reality")) return null
        if (transport == VlessTransport.CHIMERA && (security != "tls" || flow.isNotEmpty())) return null
        if (transport == VlessTransport.MKCP && (security == "reality" || !query["fp"].isNullOrEmpty())) return null
        if (flow.isNotEmpty() && (flow != "xtls-rprx-vision" || transport != VlessTransport.TCP || security == "none")) {
            return null
        }
        val usesHttp1Upgrade = transport == VlessTransport.WEBSOCKET || transport == VlessTransport.HTTP_UPGRADE
        if (usesHttp1Upgrade && security != "tls") return null
        val transportHost: String
        val transportPath: String
        val xhttpMode: String
        val grpc: GrpcSettings?
        if (transport != VlessTransport.GRPC && listOf("serviceName", "authority").any { it in query }) return null
        if (transport == VlessTransport.GRPC) {
            if (listOf("host", "path", "extra").any { !query[it].isNullOrEmpty() }) return null
            val service = query["serviceName"].orEmpty()
            if (service.length > 256 || service.startsWith("//") || service.any { it !in ' '..'~' }) return null
            val authority = query["authority"].orEmpty().let {
                if (it.isEmpty()) "" else normalizeHttpAuthority(it) ?: return null
            }
            val multi = when (query["mode"].orEmpty()) {
                "", "gun" -> false
                "multi" -> true
                else -> return null
            }
            grpc = (grpcOverrides ?: GrpcSettings()).copy(serviceName = service, authority = authority, multiMode = multi)
            transportHost = ""
            transportPath = ""
            xhttpMode = ""
        } else if (transport == VlessTransport.TCP || transport == VlessTransport.MKCP) {
            grpc = null
            if (listOf("host", "path", "mode", "extra").any { !query[it].isNullOrEmpty() }) return null
            transportHost = ""
            transportPath = ""
            xhttpMode = ""
        } else {
            grpc = null
            transportHost = query["host"].orEmpty().let {
                if (it.isEmpty()) "" else normalizeHttpAuthority(it) ?: return null
            }
            transportPath = query["path"].orEmpty().ifEmpty { "/" }
            if (!isTransportPath(transportPath, transport)) return null
            if (transport == VlessTransport.XHTTP) {
                xhttpMode = query["mode"].orEmpty().ifEmpty { "auto" }
                if (xhttpMode !in xhttpModes && xhttpMode != XhttpSettings.CHIMERA_BREAKER_MODE) return null
                val relayToken = xhttpSettings?.relayBearerToken.orEmpty()
                if (xhttpMode == XhttpSettings.CHIMERA_BREAKER_MODE && relayToken.isEmpty()) return null
                if (relayToken.isNotEmpty() && xhttpMode !in strictRelayModes) return null
                // Arbitrary extras can override wire settings and enter unchecked native code.
                if (query["extra"]?.let { it.isNotEmpty() && !isEmptyJsonObject(it) } == true) return null
            } else {
                if (!query["mode"].isNullOrEmpty() || !query["extra"].isNullOrEmpty()) return null
                xhttpMode = ""
            }
        }
        val serverName = query["sni"]?.takeIf { it.isNotEmpty() }?.let {
            normalizeHost(it) ?: return null
        } ?: if (security == "tls" || security == "none") host else return null
        val fingerprint = query["fp"].orEmpty().ifEmpty {
            if (security == "reality") "chrome" else if (transport == VlessTransport.CHIMERA) "yandex" else ""
        }
        if (!validFingerprint(fingerprint, reality = security == "reality")) return null
        if (transport == VlessTransport.CHIMERA && fingerprint != "yandex") return null

        val publicKey: String
        val shortId: String
        val spiderPath = query["spx"].orEmpty()
        val mldsa65Verify = query["pqv"].orEmpty()
        if (security != "reality" && (spiderPath.isNotEmpty() || mldsa65Verify.isNotEmpty())) return null
        val alpn: List<String>
        when (security) {
            "reality" -> {
                if (':' in serverName || serverName.all { it in '0'..'9' || it == '.' }) return null
                if (!query["alpn"].isNullOrEmpty()) return null
                publicKey = canonicalPublicKey(query["pbk"] ?: return null) ?: return null
                val rawShortId = query["sid"].orEmpty()
                if (!shortIdPattern.matches(rawShortId)) return null
                shortId = rawShortId.lowercase(Locale.ROOT)
                if (!validSpiderPath(spiderPath)) return null
                alpn = emptyList()
            }
            "tls" -> {
                if (listOf("pbk", "sid").any { !query[it].isNullOrEmpty() }) return null
                publicKey = ""
                shortId = ""
                alpn = query["alpn"].orEmpty().takeIf { it.isNotEmpty() }?.split(',').orEmpty()
                if (alpn.size != alpn.toSet().size || alpn.any { it != "h2" && it != "http/1.1" }) return null
                if (usesHttp1Upgrade && "h2" in alpn) return null
                if (transport == VlessTransport.GRPC && alpn.isNotEmpty() && alpn != listOf("h2")) return null
                if (transport == VlessTransport.CHIMERA && alpn.isNotEmpty() && alpn != listOf("h2")) return null
            }
            "none" -> {
                if (listOf("sni", "pbk", "sid", "fp", "alpn").any { !query[it].isNullOrEmpty() }) {
                    return null
                }
                publicKey = ""
                shortId = ""
                alpn = emptyList()
            }
            else -> return null
        }
        if (transport == VlessTransport.XHTTP && xhttpSettings?.relayBearerToken?.isNotEmpty() == true) {
            if (security != "tls" || flow.isNotEmpty() || (alpn.isNotEmpty() && alpn != listOf("h2")) ||
                xhttpMode !in strictRelayModes
            ) return null
        }
        val name = rawName.trim()
        if (name.length > 256) return null
        val identity = arrayOf(
            uuid, host, port.toString(), security, serverName, publicKey, shortId, fingerprint, flow,
            alpn.joinToString(","),
        )
        // Preserve IDs for previously saved TCP/RAW links.
        if (webSocketHeartbeatSeconds !in 0..MAX_WEB_SOCKET_HEARTBEAT_SECONDS ||
            (webSocketHeartbeatSeconds != 0 && transport != VlessTransport.WEBSOCKET)
        ) return null
        val effectiveChimera = if (transport == VlessTransport.CHIMERA) {
            if (chimeraSettings?.route12?.acceptsEndpoint(port, serverName, transportHost) == false) return null
            ChimeraSettings(
                host = transportHost,
                path = transportPath,
                bearerToken = chimeraSettings?.bearerToken.orEmpty(),
                maxHeaderBytes = chimeraSettings?.maxHeaderBytes ?: 0,
                mode = chimeraSettings?.mode.orEmpty(),
                allowTls13 = chimeraSettings?.allowTls13 == true,
                route12 = chimeraSettings?.route12,
                enableSessionResumption = chimeraSettings?.enableSessionResumption ?: true,
            )
        } else null
        val advanced = mutableListOf<String>()
        val verificationKey = if (mldsa65Verify.isEmpty()) "" else {
            if (!mldsa65KeyPattern.matches(mldsa65Verify)) return null
            canonicalEncodedKey(mldsa65Verify, 1952) ?: return null
        }
        when {
            grpc != null -> advanced += listOf(transport.name, grpc.serviceName, grpc.authority,
                grpc.multiMode.toString(), grpc.idleTimeout.toString(), grpc.healthCheckTimeout.toString(),
                grpc.permitWithoutStream.toString(), grpc.initialWindowSize.toString(), grpc.userAgent, xudp.toString())
            transport == VlessTransport.TCP && !xudp -> Unit
            transport == VlessTransport.XHTTP && xhttpSettings?.isEmpty == false -> advanced += listOf(
                transport.name, transportHost, transportPath, xhttpMode, xudp.toString(), xhttpSettings.signature(),
            )
            transport == VlessTransport.CHIMERA -> advanced += listOf(
                transport.name, transportHost, transportPath, xudp.toString(),
                requireNotNull(effectiveChimera).signature(),
            )
            webSocketHeartbeatSeconds != 0 -> advanced += listOf(transport.name, transportHost, transportPath,
                xhttpMode, xudp.toString(), webSocketHeartbeatSeconds.toString())
            else -> advanced += listOf(transport.name, transportHost, transportPath, xhttpMode, xudp.toString())
        }
        if (transport == VlessTransport.MKCP) mkcp?.wireFields()?.forEach { (key, value) ->
            advanced += "$key=$value"
        }
        // Keep existing node IDs when only the fallback URL changes.
        if (verificationKey.isNotEmpty()) advanced += "pqv=$verificationKey"
        val id = stableId(*identity, *advanced.toTypedArray())
        return VlessProfile(
            id, name.ifEmpty { host }, host, port, uuid, security, serverName, publicKey, shortId,
            fingerprint, flow, alpn, transport, transportHost, transportPath, xhttpMode, xudp, sourceFormat, grpc,
            webSocketHeartbeatSeconds, if (transport == VlessTransport.XHTTP) xhttpSettings ?: XhttpSettings() else null,
            if (transport == VlessTransport.MKCP) mkcp ?: MkcpSettings() else null,
            realitySpiderPath = spiderPath.takeUnless { it == "/" }.orEmpty(),
            realityMldsa65Verify = verificationKey,
            chimeraSettings = effectiveChimera,
        )
    }

    internal fun validFingerprint(value: String, reality: Boolean): Boolean =
        value.isEmpty() || (value in fingerprints && (!reality || value !in setOf("android", "360")))

    internal fun normalizeHttpAuthority(raw: String): String? {
        val hostEnd = if (raw.startsWith('[')) raw.indexOf(']').let {
            if (it < 0) return null else it + 1
        } else raw.indexOf(':').let { if (it < 0) raw.length else it }
        val rawHost = raw.substring(0, hostEnd)
        val host = normalizeHost(rawHost) ?: return null
        val portSuffix = raw.substring(hostEnd)
        if (portSuffix.isNotEmpty()) {
            val port = portSuffix.removePrefix(":")
            if (port == portSuffix || port.length !in 1..5 || port.any { it !in '0'..'9' }) return null
            if (port.toInt() !in 1..65535) return null
        }
        return when {
            rawHost.startsWith('[') -> "[$host]$portSuffix"
            rawHost.endsWith('.') -> "$host.$portSuffix"
            else -> "$host$portSuffix"
        }
    }

    internal fun isTransportPath(path: String, transport: VlessTransport): Boolean {
        if (path.length > MAX_LINK_CHARS || hasUnsafeCharacters(path) || !path.startsWith('/') || path.startsWith("//")) return false
        val uri = try {
            URI(path)
        } catch (_: URISyntaxException) {
            return false
        }
        if (uri.rawFragment != null) return false
        if (transport != VlessTransport.WEBSOCKET && transport != VlessTransport.HTTP_UPGRADE) return true
        // The pinned core parses ?ed= as a signed integer and casts it to uint32.
        val query = uri.rawQuery ?: return true
        var seenEarlyData = false
        for (parameter in query.split('&')) {
            if (decodeComponent(parameter.substringBefore('=')) != "ed") continue
            val value = decodeComponent(parameter.substringAfter('=', "")) ?: return false
            if (seenEarlyData || ';' in query || value.length !in 1..5 || value.any { it !in '0'..'9' }) return false
            if (value.toInt() !in 0..65535) return false
            seenEarlyData = true
        }
        return true
    }

    private fun parseQuery(raw: String): Map<String, String>? {
        val values = HashMap<String, String>()
        for (parameter in raw.split('&')) {
            val equals = parameter.indexOf('=')
            if (equals <= 0) return null
            val name = decodeComponent(parameter.substring(0, equals)) ?: return null
            if (name !in parameters || name in values) return null
            values[name] = decodeComponent(parameter.substring(equals + 1)) ?: return null
        }
        return values
    }

    private fun decodeComponent(raw: String): String? {
        // URI percent encoding is not HTML form encoding: '+' is a literal plus.
        val result = StringBuilder(raw.length)
        var buffer: ByteArray? = null
        var decoder: CharsetDecoder? = null
        var i = 0
        while (i < raw.length) {
            if (raw[i] != '%') {
                result.append(raw[i++])
                continue
            }
            val bytes = buffer ?: ByteArray((raw.length - i) / 3).also { buffer = it }
            val utf8 = decoder ?: Charsets.UTF_8.newDecoder().also { decoder = it }
            var count = 0
            while (i < raw.length && raw[i] == '%') {
                if (i + 2 >= raw.length) return null
                val hi = raw[i + 1].digitToIntOrNull(16) ?: return null
                val lo = raw[i + 2].digitToIntOrNull(16) ?: return null
                bytes[count++] = ((hi shl 4) or lo).toByte()
                i += 3
            }
            try {
                result.append(utf8.decode(ByteBuffer.wrap(bytes, 0, count)))
            } catch (_: CharacterCodingException) {
                return null
            }
        }
        return result.toString().takeUnless(::hasUnsafeCharacters)
    }

    private fun hasUnsafeCharacters(text: String): Boolean =
        text.any { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() }

    private fun normalizeHost(raw: String): String? {
        if (raw.startsWith('[') && raw.endsWith(']')) {
            val literal = raw.substring(1, raw.lastIndex)
            if (':' !in literal || literal.any { it !in "0123456789abcdefABCDEF:." }) return null
            // The colon and restricted alphabet ensure this can only attempt to parse a literal.
            val address = try {
                InetAddress.getByName(literal) as? Inet6Address ?: return null
            } catch (_: UnknownHostException) {
                return null
            }
            return address.address.asList().chunked(2).joinToString(":") {
                (((it[0].toInt() and 255) shl 8) or (it[1].toInt() and 255)).toString(16)
            }
        }
        val host = try {
            IDN.toASCII(raw.removeSuffix("."), IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (host.isEmpty() || host.length > 253 || host.endsWith('.')) return null
        if (host.all { it in '0'..'9' || it == '.' }) {
            val octets = host.split('.')
            if (octets.size != 4 || octets.any {
                    it.isEmpty() || it.length > 3 || (it.length > 1 && it.startsWith('0')) || it.toInt() > 255
                }
            ) return null
        }
        return host
    }

    private fun canonicalPublicKey(value: String): String? {
        if (!publicKeyPattern.matches(value)) return null
        return canonicalEncodedKey(value, 32)
    }

    private fun canonicalEncodedKey(value: String, size: Int): String? {
        val bytes = Base64.getUrlDecoder().decode(value)
        if (bytes.size != size || bytes.all { it == 0.toByte() }) return null
        val canonical = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        return canonical.takeIf { it == value.removeSuffix("=") }
    }

    private fun validSpiderPath(value: String): Boolean {
        if (value.isEmpty()) return true
        if (value.length > 2048 || !value.startsWith('/') || value.startsWith("//")) return false
        val uri = try {
            URI(value)
        } catch (_: URISyntaxException) {
            return false
        }
        if (uri.rawFragment != null || decodeComponent(uri.rawPath) == null) return false
        val rawQuery = uri.rawQuery ?: return true
        if (';' in rawQuery) return false
        val seen = mutableSetOf<String>()
        for (parameter in rawQuery.split('&')) {
            val name = decodeComponent(parameter.substringBefore('=')) ?: return false
            val argument = decodeComponent(parameter.substringAfter('=', "")) ?: return false
            val limit = spiderLimits[name] ?: continue
            if (!seen.add(name) || !spiderRangePattern.matches(argument)) return false
            val start = argument.substringBefore('-').toInt()
            val end = argument.substringAfter('-').toInt()
            if (start > end || end > limit) return false
        }
        return true
    }

    private fun stableId(vararg fields: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(fields.joinToString("\u0000").toByteArray(Charsets.UTF_8))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    }
}

internal fun decodeSubscriptionUtf8(bytes: ByteArray): String =
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
