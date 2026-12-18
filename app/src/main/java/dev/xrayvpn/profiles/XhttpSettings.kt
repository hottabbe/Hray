package dev.xrayvpn.profiles

import dev.xrayvpn.profiles.StrictSubscriptionJson.Number
import dev.xrayvpn.profiles.StrictSubscriptionJson.Object

/**
 * Client-side XHTTP settings of the pinned core. Empty or null fields inherit the core default.
 * Server-only limits and nested downloadSettings are deliberately not modelled.
 * `wireFields()` returns only explicitly set values so the generated config does not override
 * core defaults that the app does not expose.
 */
data class XhttpSettings(
    val mode: String = "",
    val xPaddingBytes: String = "",
    val xPaddingObfsMode: Boolean? = null,
    val xPaddingKey: String = "",
    val xPaddingHeader: String = "",
    val xPaddingPlacement: String = "",
    val xPaddingMethod: String = "",
    val uplinkHttpMethod: String = "",
    val sessionIdPlacement: String = "",
    val sessionIdKey: String = "",
    val seqPlacement: String = "",
    val seqKey: String = "",
    val uplinkDataPlacement: String = "",
    val uplinkDataKey: String = "",
    val uplinkChunkSize: String = "",
    val noGrpcHeader: Boolean? = null,
    val noSseHeader: Boolean? = null,
    val scMaxEachPostBytes: String = "",
    val scMinPostsIntervalMs: String = "",
    val scMaxBufferedPosts: Long? = null,
    val scStreamUpServerSecs: String = "",
    val xmux: XhttpXmux = XhttpXmux(),
    val relayBearerToken: String = "",
) {
    init {
        require(mode.isEmpty() || mode in MODES || mode == CHIMERA_BREAKER_MODE)
        require(relayBearerToken.isEmpty() || BEARER_TOKEN.matches(relayBearerToken))
        require(validRange(xPaddingBytes, 1, 1_048_576))
        require(validRange(uplinkChunkSize, 1, 1_048_576))
        require(validRange(scMaxEachPostBytes, 1, 1_048_576))
        require(validRange(scMinPostsIntervalMs, 1, 60_000))
        require(validRange(scStreamUpServerSecs, 1, 86_400))
        require(scMaxBufferedPosts == null || scMaxBufferedPosts in 1..1_000_000)
        require(xPaddingPlacement.isEmpty() || xPaddingPlacement in PADDING_PLACEMENTS)
        require(xPaddingMethod.isEmpty() || xPaddingMethod in setOf("repeat-x", "tokenish"))
        require(uplinkHttpMethod.isEmpty() || uplinkHttpMethod in setOf("POST", "GET"))
        require(sessionIdPlacement.isEmpty() || sessionIdPlacement in PLACEMENTS)
        require(seqPlacement.isEmpty() || seqPlacement in PLACEMENTS)
        require(uplinkDataPlacement.isEmpty() || uplinkDataPlacement in setOf("auto", "body", "cookie", "header"))
        require(validToken(xPaddingKey) && validToken(xPaddingHeader))
        require(validToken(sessionIdKey) && validToken(seqKey) && validToken(uplinkDataKey))
        // The core rejects these combinations before any connection is attempted.
        require(uplinkHttpMethod != "GET" || mode == "packet-up")
        require(uplinkDataPlacement !in setOf("cookie", "header") || mode == "packet-up")
    }

    // Mode lives in VlessProfile.xhttpMode and is shown separately; it does not make the
    // advanced settings non-default, so link sharing and cross-format identity stay stable.
    // Do not use copy(mode = "") here: the constructor validates GET/placement against mode.
    internal val isEmpty: Boolean
        get() = xPaddingBytes.isEmpty() && xPaddingObfsMode == null && xPaddingKey.isEmpty() &&
            xPaddingHeader.isEmpty() && xPaddingPlacement.isEmpty() && xPaddingMethod.isEmpty() &&
            uplinkHttpMethod.isEmpty() && sessionIdPlacement.isEmpty() && sessionIdKey.isEmpty() &&
            seqPlacement.isEmpty() && seqKey.isEmpty() && uplinkDataPlacement.isEmpty() &&
            uplinkDataKey.isEmpty() && uplinkChunkSize.isEmpty() && noGrpcHeader == null &&
            noSseHeader == null && scMaxEachPostBytes.isEmpty() && scMinPostsIntervalMs.isEmpty() &&
            scMaxBufferedPosts == null && scStreamUpServerSecs.isEmpty() && xmux.isEmpty && relayBearerToken.isEmpty()

    internal fun wireFields(): Map<String, Any> = buildMap {
        if (mode.isNotEmpty()) put("mode", mode)
        if (xPaddingBytes.isNotEmpty()) put("xPaddingBytes", xPaddingBytes)
        xPaddingObfsMode?.let { put("xPaddingObfsMode", it) }
        if (xPaddingKey.isNotEmpty()) put("xPaddingKey", xPaddingKey)
        if (xPaddingHeader.isNotEmpty()) put("xPaddingHeader", xPaddingHeader)
        if (xPaddingPlacement.isNotEmpty()) put("xPaddingPlacement", xPaddingPlacement)
        if (xPaddingMethod.isNotEmpty()) put("xPaddingMethod", xPaddingMethod)
        if (uplinkHttpMethod.isNotEmpty()) put("uplinkHTTPMethod", uplinkHttpMethod)
        if (sessionIdPlacement.isNotEmpty()) put("sessionIDPlacement", sessionIdPlacement)
        if (sessionIdKey.isNotEmpty()) put("sessionIDKey", sessionIdKey)
        if (seqPlacement.isNotEmpty()) put("seqPlacement", seqPlacement)
        if (seqKey.isNotEmpty()) put("seqKey", seqKey)
        if (uplinkDataPlacement.isNotEmpty()) put("uplinkDataPlacement", uplinkDataPlacement)
        if (uplinkDataKey.isNotEmpty()) put("uplinkDataKey", uplinkDataKey)
        if (uplinkChunkSize.isNotEmpty()) put("uplinkChunkSize", uplinkChunkSize)
        noGrpcHeader?.let { put("noGRPCHeader", it) }
        noSseHeader?.let { put("noSSEHeader", it) }
        if (scMaxEachPostBytes.isNotEmpty()) put("scMaxEachPostBytes", scMaxEachPostBytes)
        if (scMinPostsIntervalMs.isNotEmpty()) put("scMinPostsIntervalMs", scMinPostsIntervalMs)
        scMaxBufferedPosts?.let { put("scMaxBufferedPosts", it) }
        if (scStreamUpServerSecs.isNotEmpty()) put("scStreamUpServerSecs", scStreamUpServerSecs)
        if (!xmux.isEmpty) put("xmux", xmux.wireFields())
    }

    /**
     * App-level overrides: explicitly set values replace imported ones. Empty values inherit.
     * Range strings are copied whole because individual bounds are not independently meaningful.
     */
    fun overlay(override: XhttpSettings): XhttpSettings {
        val effectiveMode = override.mode.ifEmpty { mode }
        val effectiveDataPlacement = override.uplinkDataPlacement.ifEmpty { uplinkDataPlacement }
        val effectiveMethod = override.uplinkHttpMethod.ifEmpty { uplinkHttpMethod }
        // A GET or header placement that the user did not re-select becomes invalid when
        // the other side changes the mode. Fall back to core defaults instead of throwing.
        val mergedMethod = effectiveMethod.takeIf { it != "GET" || effectiveMode == "packet-up" }.orEmpty()
        val mergedDataPlacement = effectiveDataPlacement
            .takeIf { it !in setOf("cookie", "header") || effectiveMode == "packet-up" }.orEmpty()
        return XhttpSettings(
            mode = effectiveMode,
            xPaddingBytes = override.xPaddingBytes.ifEmpty { xPaddingBytes },
            xPaddingObfsMode = override.xPaddingObfsMode ?: xPaddingObfsMode,
            xPaddingKey = override.xPaddingKey.ifEmpty { xPaddingKey },
            xPaddingHeader = override.xPaddingHeader.ifEmpty { xPaddingHeader },
            xPaddingPlacement = override.xPaddingPlacement.ifEmpty { xPaddingPlacement },
            xPaddingMethod = override.xPaddingMethod.ifEmpty { xPaddingMethod },
            uplinkHttpMethod = mergedMethod,
            sessionIdPlacement = override.sessionIdPlacement.ifEmpty { sessionIdPlacement },
            sessionIdKey = override.sessionIdKey.ifEmpty { sessionIdKey },
            seqPlacement = override.seqPlacement.ifEmpty { seqPlacement },
            seqKey = override.seqKey.ifEmpty { seqKey },
            uplinkDataPlacement = mergedDataPlacement,
            uplinkDataKey = override.uplinkDataKey.ifEmpty { uplinkDataKey },
            uplinkChunkSize = override.uplinkChunkSize.ifEmpty { uplinkChunkSize },
            noGrpcHeader = override.noGrpcHeader ?: noGrpcHeader,
            noSseHeader = override.noSseHeader ?: noSseHeader,
            scMaxEachPostBytes = override.scMaxEachPostBytes.ifEmpty { scMaxEachPostBytes },
            scMinPostsIntervalMs = override.scMinPostsIntervalMs.ifEmpty { scMinPostsIntervalMs },
            scMaxBufferedPosts = override.scMaxBufferedPosts ?: scMaxBufferedPosts,
            scStreamUpServerSecs = override.scStreamUpServerSecs.ifEmpty { scStreamUpServerSecs },
            xmux = xmux.overlay(override.xmux),
            relayBearerToken = relayBearerToken,
        )
    }

    internal fun signature(): String = listOf(
        xPaddingBytes, xPaddingObfsMode, xPaddingKey, xPaddingHeader, xPaddingPlacement, xPaddingMethod,
        uplinkHttpMethod, sessionIdPlacement, sessionIdKey, seqPlacement, seqKey, uplinkDataPlacement,
        uplinkDataKey, uplinkChunkSize, noGrpcHeader, noSseHeader, scMaxEachPostBytes, scMinPostsIntervalMs,
        scMaxBufferedPosts, scStreamUpServerSecs, xmux.signature(),
    ).joinToString("\u0000") + if (relayBearerToken.isEmpty()) "" else "\u0000$relayBearerToken"

    override fun toString(): String = "XhttpSettings([redacted])"

    companion object {
        internal val MODES = setOf("auto", "packet-up", "stream-up", "stream-one")
        internal const val CHIMERA_BREAKER_MODE = "chimera-16kb"
        private val BEARER_TOKEN = Regex("[A-Za-z0-9._~+/-]{1,512}={0,2}")

        internal fun readRelayAuthorization(headers: Object?): String {
            val fields = headers?.fields.orEmpty()
            if (fields.isEmpty()) return ""
            val entry = fields.entries.singleOrNull() ?: throw UnsupportedXhttp
            val value = entry.value as? String ?: throw UnsupportedXhttp
            if (!entry.key.equals("Authorization", ignoreCase = true) ||
                !value.startsWith("Bearer ") || !BEARER_TOKEN.matches(value.removePrefix("Bearer "))
            ) throw UnsupportedXhttp
            return value.removePrefix("Bearer ")
        }
        internal val PLACEMENTS = setOf("path", "cookie", "header", "query")
        internal val PADDING_PLACEMENTS = setOf("cookie", "header", "query", "queryInHeader")

        internal fun validRange(value: String, min: Int, max: Int): Boolean {
            if (value.isEmpty()) return true
            val match = Regex("(-?[0-9]{1,7})(?:-(-?[0-9]{1,7}))?").matchEntire(value) ?: return false
            val left = match.groupValues[1].toIntOrNull() ?: return false
            val right = match.groups[2]?.value?.toIntOrNull() ?: left
            return left in min..max && right in min..max
        }

        private fun validToken(value: String) =
            value.length <= 128 && value.all { it in '!'..'~' && it !in "\"(),/:;<=>?@[\\]{}" }

        /**
         * Reads the advanced client fields. The Go config uses `extra` as a full replacement for
         * `xhttpSettings`; callers must pass whichever object is authoritative and keep host,
         * path and mode from the top level separately.
         * @throws UnsupportedXhttp when any field is unknown or fails validation.
         */
        internal fun read(value: Object?, mode: String = ""): XhttpSettings = value?.let { obj ->
            fun text(key: String) = when (val raw = obj.fields[key]) {
                null -> ""
                is String -> raw
                else -> throw UnsupportedXhttp
            }
            fun bool(key: String) = when (val raw = obj.fields[key]) {
                null -> null
                is Boolean -> raw
                else -> throw UnsupportedXhttp
            }
            fun range(key: String): String = when (val raw = obj.fields[key]) {
                null -> ""
                is String -> raw
                is Number -> raw.literal
                else -> throw UnsupportedXhttp
            }
            fun long(key: String): Long? = when (val raw = obj.fields[key]) {
                null -> null
                is Number -> raw.literal.toLongOrNull() ?: throw UnsupportedXhttp
                else -> throw UnsupportedXhttp
            }
            val allowed = setOf(
                "mode", "xPaddingBytes", "xPaddingObfsMode", "xPaddingKey", "xPaddingHeader",
                "xPaddingPlacement", "xPaddingMethod", "uplinkHTTPMethod", "sessionIDPlacement",
                "sessionIDKey", "seqPlacement", "seqKey", "uplinkDataPlacement", "uplinkDataKey",
                "uplinkChunkSize", "noGRPCHeader", "noSSEHeader", "scMaxEachPostBytes",
                "scMinPostsIntervalMs", "scMaxBufferedPosts", "scStreamUpServerSecs", "xmux",
            )
            if (!allowed.containsAll(obj.fields.keys)) throw UnsupportedXhttp
            val xmux = obj.fields["xmux"]?.let { raw ->
                (raw as? Object) ?: throw UnsupportedXhttp
            }
            val actualMode = mode.ifEmpty { text("mode") }.ifEmpty { "auto" }
            try {
                XhttpSettings(
                    mode = actualMode, xPaddingBytes = range("xPaddingBytes"),
                    xPaddingObfsMode = bool("xPaddingObfsMode"), xPaddingKey = text("xPaddingKey"),
                    xPaddingHeader = text("xPaddingHeader"), xPaddingPlacement = text("xPaddingPlacement"),
                    xPaddingMethod = text("xPaddingMethod"), uplinkHttpMethod = text("uplinkHTTPMethod"),
                    sessionIdPlacement = text("sessionIDPlacement"), sessionIdKey = text("sessionIDKey"),
                    seqPlacement = text("seqPlacement"), seqKey = text("seqKey"),
                    uplinkDataPlacement = text("uplinkDataPlacement"), uplinkDataKey = text("uplinkDataKey"),
                    uplinkChunkSize = range("uplinkChunkSize"), noGrpcHeader = bool("noGRPCHeader"),
                    noSseHeader = bool("noSSEHeader"), scMaxEachPostBytes = range("scMaxEachPostBytes"),
                    scMinPostsIntervalMs = range("scMinPostsIntervalMs"),
                    scMaxBufferedPosts = long("scMaxBufferedPosts"),
                    scStreamUpServerSecs = range("scStreamUpServerSecs"),
                    xmux = xmux?.let { XhttpXmux.read(it) } ?: XhttpXmux(),
                )
            } catch (_: IllegalArgumentException) {
                throw UnsupportedXhttp
            }
        } ?: XhttpSettings()

    }
}

/** Internal, credential-free signal that an XHTTP settings object is unsupported. */
internal object UnsupportedXhttp : RuntimeException(null, null, false, false)

data class XhttpXmux(
    val maxConcurrency: String = "",
    val maxConnections: String = "",
    val cMaxReuseTimes: String = "",
    val hMaxRequestTimes: String = "",
    val hMaxReusableSecs: String = "",
    val hKeepAlivePeriod: Long? = null,
) {
    init {
        require(XhttpSettings.validRange(maxConcurrency, 1, 1_000_000))
        require(XhttpSettings.validRange(maxConnections, 1, 1_000_000))
        require(XhttpSettings.validRange(cMaxReuseTimes, 1, 1_000_000))
        require(XhttpSettings.validRange(hMaxRequestTimes, 1, 1_000_000))
        require(XhttpSettings.validRange(hMaxReusableSecs, 1, 86_400))
        require(hKeepAlivePeriod == null || hKeepAlivePeriod in 0..86_400)
        // The core rejects both limits together.
        require(maxConcurrency.isEmpty() || maxConnections.isEmpty())
    }

    internal fun wireFields(): Map<String, Any> = buildMap {
        if (maxConcurrency.isNotEmpty()) put("maxConcurrency", maxConcurrency)
        if (maxConnections.isNotEmpty()) put("maxConnections", maxConnections)
        if (cMaxReuseTimes.isNotEmpty()) put("cMaxReuseTimes", cMaxReuseTimes)
        if (hMaxRequestTimes.isNotEmpty()) put("hMaxRequestTimes", hMaxRequestTimes)
        if (hMaxReusableSecs.isNotEmpty()) put("hMaxReusableSecs", hMaxReusableSecs)
        hKeepAlivePeriod?.let { put("hKeepAlivePeriod", it) }
    }

    fun overlay(override: XhttpXmux): XhttpXmux {
        // An explicit UI limit wins and clears the other imported limit, as the core allows only one.
        val explicitOne = override.maxConcurrency.isNotEmpty()
        val explicitMany = override.maxConnections.isNotEmpty()
        val concurrency = when {
            explicitOne -> override.maxConcurrency
            explicitMany -> ""
            else -> maxConcurrency
        }
        val connections = when {
            explicitMany -> override.maxConnections
            explicitOne -> ""
            else -> maxConnections
        }
        return XhttpXmux(
            maxConcurrency = concurrency,
            maxConnections = connections,
            cMaxReuseTimes = override.cMaxReuseTimes.ifEmpty { cMaxReuseTimes },
            hMaxRequestTimes = override.hMaxRequestTimes.ifEmpty { hMaxRequestTimes },
            hMaxReusableSecs = override.hMaxReusableSecs.ifEmpty { hMaxReusableSecs },
            hKeepAlivePeriod = override.hKeepAlivePeriod ?: hKeepAlivePeriod,
        )
    }

    internal val isEmpty: Boolean
        get() = maxConcurrency.isEmpty() && maxConnections.isEmpty() && cMaxReuseTimes.isEmpty() &&
            hMaxRequestTimes.isEmpty() && hMaxReusableSecs.isEmpty() && hKeepAlivePeriod == null

    internal fun signature(): String = listOf(
        maxConcurrency, maxConnections, cMaxReuseTimes, hMaxRequestTimes, hMaxReusableSecs, hKeepAlivePeriod,
    ).joinToString("\u0000")

    internal companion object {
        fun read(value: Object): XhttpXmux {
            val allowed = setOf("maxConcurrency", "maxConnections", "cMaxReuseTimes", "hMaxRequestTimes",
                "hMaxReusableSecs", "hKeepAlivePeriod")
            if (!allowed.containsAll(value.fields.keys)) throw UnsupportedXhttp
            fun range(key: String): String = when (val raw = value.fields[key]) {
                null -> ""
                is String -> raw
                is Number -> raw.literal
                else -> throw UnsupportedXhttp
            }
            fun long(key: String): Long? = when (val raw = value.fields[key]) {
                null -> null
                is Number -> raw.literal.toLongOrNull() ?: throw UnsupportedXhttp
                else -> throw UnsupportedXhttp
            }
            return try {
                XhttpXmux(range("maxConcurrency"), range("maxConnections"), range("cMaxReuseTimes"),
                    range("hMaxRequestTimes"), range("hMaxReusableSecs"), long("hKeepAlivePeriod"))
            } catch (_: IllegalArgumentException) {
                throw UnsupportedXhttp
            }
        }
    }
}
