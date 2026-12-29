package dev.xrayvpn.profiles

import dev.xrayvpn.profiles.StrictSubscriptionJson.Number
import dev.xrayvpn.profiles.StrictSubscriptionJson.Object
import dev.xrayvpn.vpn.CoreTrafficOptions
import java.security.MessageDigest
import java.util.Locale

/**
 * Extracts a bounded typed plan. Never returns native configuration.
 */
internal object XrayJsonSubscription {
    // Fixed labels only: a provider can put credentials in arbitrary keys as well as values.
    enum class Rejection(val code: String) {
        JSON("JSON"), ROOT("ROOT"), DNS("DNS"), INBOUND("INBOUND"), OUTBOUND("OUTBOUND"),
        VLESS_SETTINGS("VLESS_SETTINGS"), TRANSPORT("TRANSPORT"), SECURITY("SECURITY"),
        VLESS_PARAMS("VLESS_PARAMS"), CHAIN("CHAIN"), ROUTING("ROUTING"),
        SOCKET("SOCKET"), MASK("MASK"), OBSERVATORY("OBSERVATORY"),
    }

    fun parse(text: String, nodesOnly: Boolean, rejected: ((Rejection) -> Unit)? = null): Sequence<VlessProfile> {
        val configs = when (val root = StrictSubscriptionJson.read(text)) {
            is Object -> sequenceOf(root)
            is List<*> -> {
                if (root.isEmpty()) rejected?.invoke(Rejection.ROOT)
                root.asSequence().mapNotNull {
                    (it as? Object).also { row -> if (row == null) rejected?.invoke(Rejection.ROOT) }
                }
            }
            else -> {
                rejected?.invoke(Rejection.JSON)
                return emptySequence()
            }
        }.toList()
        val entries = configs.map { config ->
            try {
                Entry(config, config.toProfile(nodesOnly), null)
            } catch (failure: RejectedSection) {
                Entry(config, null, failure.reason)
            } catch (_: UnsupportedConfig) {
                Entry(config, null, Rejection.OUTBOUND)
            }
        }
        return sequence {
            var section: String? = null
            entries.forEachIndexed { index, entry ->
                val profile = entry.profile
                if (profile != null) {
                    yield(section?.let(profile::withSection) ?: profile)
                    return@forEachIndexed
                }
                // An incomplete VLESS record is a section description only when a real profile
                // follows it. A standalone broken record remains a normal visible rejection.
                val title = entry.config.remarks()
                if (entry.rejection == Rejection.VLESS_PARAMS && title != null &&
                    entries.drop(index + 1).any { it.profile != null }
                ) {
                    section = title
                } else {
                    rejected?.invoke(entry.rejection ?: Rejection.OUTBOUND)
                }
            }
        }
    }

    private data class Entry(val config: Object, val profile: VlessProfile?, val rejection: Rejection?)

    private fun Object.remarks(): String? = (fields["remarks"] as? String)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
        ?.take(200)

    private fun Object.toProfile(nodesOnly: Boolean): VlessProfile? {
        val name = section(Rejection.ROOT) {
            if (!nodesOnly && "observatory" in fields) throw RejectedSection(Rejection.OBSERVATORY)
            if (nodesOnly) {
                only("remarks", "log", "inbounds", "routing", "outbounds", "meta", "dns", "policy", "stats",
                    "burstObservatory", "observatory")
            } else {
                only("remarks", "log", "inbounds", "routing", "outbounds", "meta", "dns", "burstObservatory")
            }
            obj("meta")?.apply {
                only("serverDescription")
                string("serverDescription") // Display metadata, not passed to the core.
            }
            obj("log") // Logging is controlled by the app, not by the provider.
            string("remarks")
        }
        val dns = if (nodesOnly) null else section(Rejection.DNS) {
            obj("dns")?.let { SubscriptionDns.parse(it) ?: throw UnsupportedConfig }
        }
        val sniffing = if (nodesOnly) emptyList() else section(Rejection.INBOUND) {
            val policies = array("inbounds").map { it.asObject().loopbackSniffing() }.distinct()
            checkSupported(policies.size <= 1)
            policies.singleOrNull().orEmpty()
        }
        val outbounds = array("outbounds").map { it.asObject() }
        checkSupported(outbounds.size in 1..48 && outbounds.first().string("protocol") == "vless")
        val tags = mutableSetOf<String>()
        val blockTags = mutableListOf<String>()
        val directTags = mutableListOf<String>()
        val legacyFragments = mutableMapOf<String, SubscriptionFragment>()
        val nodes = outbounds.mapIndexedNotNull { index, entry ->
            val tag = entry.string("tag")
            checkSupported((index == 0 && tag.isEmpty() || validTag.matches(tag)) && tags.add(tag))
            when (entry.string("protocol")) {
                "vless" -> section(Rejection.VLESS_SETTINGS) { entry.toNode(tag, if (index == 0) name else "") }
                "freedom", "direct" -> {
                    // An unused direct outbound is never emitted in this mode. Referenced
                    // dialers must still resolve to a validated VLESS hop or bounded fragment.
                    if (nodesOnly && entry.obj("settings")?.fields?.containsKey("fragment") != true)
                        return@mapIndexedNotNull null
                    entry.only("protocol", "settings", "tag")
                    entry.obj("settings")?.apply {
                        only("fragment", "domainStrategy", "targetStrategy")
                        checkSupported(string("domainStrategy") in setOf("", "AsIs") &&
                            string("targetStrategy") in setOf("", "AsIs"))
                        obj("fragment")?.let { legacyFragments[tag] = it.toFragment(legacy = true) }
                    }
                    if (tag !in legacyFragments) directTags += tag
                    null
                }
                "blackhole", "block" -> {
                    if (nodesOnly) return@mapIndexedNotNull null
                    entry.only("protocol", "settings", "tag")
                    checkSupported(entry.obj("settings")?.fields.orEmpty().isEmpty())
                    blockTags += tag
                    null
                }
                else -> throw UnsupportedConfig
            }
        }
        val byTag = nodes.associateBy { it.tag }
        val resolved = section(Rejection.CHAIN) { resolveNodes(nodes, byTag, legacyFragments) }
        val routing = if (nodesOnly) SubscriptionRouting(emptyList(), RoutingDomainStrategy.AsIs) else section(Rejection.ROUTING) {
            SubscriptionRoutes.parse(obj("routing"), byTag.keys + blockTags + directTags, byTag.keys)
                ?: throw UnsupportedConfig
        }
        val observatory = if (nodesOnly) null else section(Rejection.OBSERVATORY) {
            val loaded = obj("burstObservatory")?.let {
                SubscriptionObservatory.parse(it, byTag.keys) ?: throw UnsupportedConfig
            }
            checkSupported(routing.balancers.filter { it.strategy in setOf("leastload", "leastping") }
                .all { loaded != null && loaded.selectors.containsAll(it.selectors) })
            loaded
        }
        val routes = routing.rules
        val primary = resolved.first().profile
        if (resolved.size == 1 && resolved.first().fragment == null && routes.isEmpty() &&
            dns == null && sniffing.isEmpty() && routing.domainStrategy == RoutingDomainStrategy.AsIs &&
            resolved.first().socketStrategy == SocketDomainStrategy.AsIs && routing.balancers.isEmpty() && observatory == null
        ) return primary
        val plan = SubscriptionPlan(resolved.first().tag, resolved,
            blockTags.filter { tag -> routes.any { it.outboundTag == tag } }, routes, dns, sniffing, routing.domainStrategy,
            directTags.filter { tag -> routes.any { it.outboundTag == tag } }, routing.balancers, observatory)
        val signature = listOf(primary.id, resolved.map {
            val fields = listOf(it.tag, it.profile.id, it.dialerTag, it.fragment)
            if (it.socketStrategy == SocketDomainStrategy.AsIs) fields else fields + it.socketStrategy.wireName
        }, plan.blockTags, routes.map {
            val fields = listOf(it.outboundTag, it.domains, it.ips, it.port, it.network)
            fields.let { fields -> if (it.protocols.isEmpty()) fields else fields + listOf(it.protocols) }
                .let { fields -> if (it.balancerTag.isEmpty()) fields else fields + it.balancerTag }
        }).let { if (dns == null) it else it + dns }
            .let { if (sniffing.isEmpty()) it else it + listOf(sniffing) }
            .let { if (routing.domainStrategy == RoutingDomainStrategy.AsIs) it else it + routing.domainStrategy.wireName }
            .let { if (plan.directTags.isEmpty()) it else it + listOf(plan.directTags) }
            .let { if (plan.balancers.isEmpty()) it else it + listOf(plan.balancers) }
            .let { if (observatory == null) it else it + observatory }
            .toString()
        val id = MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") { "%02x".format(it) }
        return primary.withSubscriptionPlan(id, plan)
    }

    private fun resolveNodes(
        nodes: List<SubscriptionNode>,
        byTag: Map<String, SubscriptionNode>,
        legacyFragments: Map<String, SubscriptionFragment>,
    ): List<SubscriptionNode> {
        val resolved = nodes.map { node ->
            val dialer = node.dialerTag ?: return@map node
            val fragment = legacyFragments[dialer] ?: return@map node.also {
                checkSupported(dialer in byTag && node.profile.transport == VlessTransport.TCP)
            }
            checkSupported(node.fragment == null && node.profile.transport == VlessTransport.TCP)
            node.copy(dialerTag = null, fragment = fragment)
        }
        checkSupported(legacyFragments.keys.all { tag -> nodes.any { it.dialerTag == tag } })
        val resolvedByTag = resolved.associateBy { it.tag }
        for (node in resolved) {
            node.fragment?.let {
                checkSupported(node.profile.flow.isEmpty() || it.packets == "tlshello")
            }
            // TCP masking is applied to the physical hop, not a virtual dialer stream.
            checkSupported(node.fragment == null || node.dialerTag == null)
            var next = node.dialerTag
            val seen = mutableSetOf(node.tag)
            while (next != null) {
                checkSupported(seen.add(next) && seen.size <= 3)
                next = (resolvedByTag[next] ?: throw UnsupportedConfig).dialerTag
            }
        }
        return resolved
    }

    private fun Object.toNode(tag: String, name: String): SubscriptionNode {
        only("tag", "protocol", "settings", "streamSettings", "mux", "targetStrategy", "proxySettings")
        checkSupported(string("targetStrategy").lowercase(Locale.ROOT) in setOf("", "asis"))
        val settings = obj("settings") ?: throw UnsupportedConfig
        val endpoint: Object
        val account: Object
        if ("vnext" in settings.fields) {
            settings.only("vnext")
            endpoint = settings.array("vnext").singleObject()
            endpoint.only("address", "port", "users")
            account = endpoint.array("users").singleObject()
            account.only("id", "encryption", "flow", "level", "email")
        } else {
            // The pinned Xray core also supports these fields directly under settings.
            settings.only("address", "port", "id", "encryption", "flow", "level", "email", "multiplex")
            endpoint = settings
            account = settings
        }
        checkSupported(account.int("level") == 0 && account.string("encryption") == "none")
        account.string("email") // Per-user statistics metadata, not an endpoint setting.
        val flow = account.string("flow")

        val address = ipLiteral(endpoint.string("address"))
        val stream = obj("streamSettings") ?: throw UnsupportedConfig
        val (socketDialer, socketStrategy) = section(Rejection.SOCKET) {
            val socket = stream.obj("sockopt")?.apply { only("dialerProxy", "domainStrategy") }
            socket?.string("dialerProxy").orEmpty() to
                (SocketDomainStrategy.parse(socket?.string("domainStrategy").orEmpty()) ?: throw UnsupportedConfig)
        }
        val legacyDialer = obj("proxySettings")?.let {
            it.only("tag", "transportLayer")
            checkSupported(it.bool("transportLayer") && it.string("tag").isNotEmpty())
            it.string("tag")
        }.orEmpty()
        checkSupported(socketDialer.isEmpty() || legacyDialer.isEmpty())
        val fragment = section(Rejection.MASK) {
            stream.obj("finalmask")?.let {
                it.only("tcp")
                val mask = it.array("tcp").singleObject()
                mask.only("type", "settings")
                checkSupported(mask.string("type") == "fragment")
                (mask.obj("settings") ?: throw UnsupportedConfig).toFragment(legacy = false)
            }
        }
        var grpcOverrides: GrpcSettings? = null
        var xhttpOverrides: XhttpSettings? = null
        var mkcp: MkcpSettings? = null
        var chimeraOverrides: ChimeraSettings? = null
        val query = section(Rejection.TRANSPORT) {
            Object(stream.fields - setOf("sockopt", "finalmask")).connectionOptions(
                { grpcOverrides = it }, { xhttpOverrides = it }, { mkcp = it }, { chimeraOverrides = it },
            )
        }
        query["flow"] = flow
        if (query["type"] in setOf("ws", "websocket", "xhttp", "splithttp", "httpupgrade", "chimera") &&
            query["host"].isNullOrEmpty()
        ) {
            // The app writes an explicit normalized SNI even when the source omitted it.
            // Keep brackets on an inherited IPv6 HTTP authority, and keep a trailing dot.
            val inheritedHost = query["sni"].orEmpty().ifEmpty { address }
            if (inheritedHost.startsWith('[') || inheritedHost.endsWith('.')) query["host"] = inheritedHost
        }
        val mux = obj("mux")
        val multiplex = settings.obj("multiplex")
        checkSupported(mux == null || multiplex == null)
        if (mux?.usesAppXudp(flow) == true || multiplex?.usesAppXudpMultiplex(flow) == true) {
            query["packetEncoding"] = "xudp"
        }
        val profile = section(Rejection.VLESS_PARAMS) {
            SubscriptionParser.validatedProfile(
                address, endpoint.int("port"), account.string("id"), query, name, VlessSourceFormat.XRAY_JSON, grpcOverrides,
                stream.obj("wsSettings")?.int("heartbeatPeriod") ?: 0, xhttpOverrides, mkcp,
                chimeraSettings = chimeraOverrides,
            ) ?: throw UnsupportedConfig
        }
        return SubscriptionNode(tag, profile, socketDialer.ifEmpty { legacyDialer }.ifEmpty { null }, fragment, socketStrategy)
    }

    private val validTag = Regex("[A-Za-z0-9_.:-]{1,64}")

    private fun Object.toFragment(legacy: Boolean): SubscriptionFragment {
        if (legacy) only("packets", "length", "interval", "maxSplit")
        else only("packets", "length", "interval", "delay", "maxSplit")
        // Some imported FinalMask configs use Freedom's old interval name.
        // Treat it as a compatibility spelling, never as a second independent delay.
        checkSupported(!("interval" in fields && "delay" in fields))
        val delayKey = if (legacy || "interval" in fields) "interval" else "delay"
        fun range(key: String, default: String = ""): String = when (val value = fields[key]) {
            null -> default
            is String -> value
            is Number -> value.literal
            else -> throw UnsupportedConfig
        }
        val fragment = SubscriptionFragment(string("packets").trim().lowercase(Locale.ROOT), range("length").trim(),
            range(delayKey, "0").trim(), range("maxSplit", "128").trim())
        try {
            CoreTrafficOptions(fragmentEnabled = true, fragmentPackets = fragment.packets,
                fragmentLength = fragment.length, fragmentInterval = fragment.delay, fragmentMaxSplit = fragment.maxSplit).validate()
        } catch (_: IllegalArgumentException) {
            throw UnsupportedConfig
        }
        return fragment
    }

    private fun Object.loopbackSniffing(): List<String> {
        only("protocol", "listen", "port", "tag", "settings", "sniffing")
        val protocol = string("protocol")
        checkSupported(protocol in setOf("socks", "mixed", "http"))
        checkSupported(string("listen") in setOf("127.0.0.1", "::1", "[::1]", "localhost"))
        checkSupported(int("port") in 1..65535)
        string("tag")
        obj("settings")?.apply {
            if (protocol == "http") {
                only("allowTransparent")
                checkSupported(!bool("allowTransparent"))
            } else {
                only("auth", "udp", "userLevel")
                checkSupported(string("auth") in setOf("", "noauth") && int("userLevel") == 0)
                bool("udp")
            }
        }
        return obj("sniffing")?.let {
            it.only("enabled", "routeOnly", "destOverride")
            val protocols = it.array("destOverride").map { value ->
                (value as? String)?.takeIf { name -> name in portableSniffProtocols } ?: throw UnsupportedConfig
            }
            checkSupported(protocols.size == protocols.toSet().size)
            if (!it.bool("enabled")) emptyList() else {
                checkSupported(it.bool("routeOnly") && protocols.isNotEmpty())
                portableSniffProtocols.filter { name -> name in protocols }
            }
        }.orEmpty()
    }

    private val portableSniffProtocols = listOf("http", "tls", "quic")

    private fun Object.connectionOptions(
        readGrpcOverrides: (GrpcSettings) -> Unit,
        readXhttpSettings: (XhttpSettings) -> Unit,
        readMkcpSettings: (MkcpSettings) -> Unit,
        readChimeraSettings: (ChimeraSettings) -> Unit,
    ): MutableMap<String, String> {
        val network = oneString("network", "method").lowercase(Locale.ROOT).ifEmpty { "tcp" }
        val security = string("security").lowercase(Locale.ROOT)
        val securityField = when (security) {
            "tls" -> "tlsSettings"
            "reality" -> "realitySettings"
            "", "none" -> ""
            else -> throw RejectedSection(Rejection.SECURITY)
        }
        val options = mutableMapOf("type" to network, "security" to
            if (network in setOf("kcp", "mkcp")) security.ifEmpty { "none" } else security)
        var tls13Tunnel = false
        when (network) {
            "kcp", "mkcp" -> {
                checkSupported(security != "reality")
                only("network", "method", "security", securityField, "kcpSettings")
                obj("kcpSettings")?.apply {
                    only("mtu", "tti", "uplinkCapacity", "downlinkCapacity", "cwndMultiplier", "maxSendingWindow")
                    fun number(key: String): Int? = if (key in fields) int(key) else null
                    try {
                        readMkcpSettings(MkcpSettings(number("mtu"), number("tti"), number("uplinkCapacity"),
                            number("downlinkCapacity"), number("cwndMultiplier"), number("maxSendingWindow")))
                    } catch (_: IllegalArgumentException) {
                        throw UnsupportedConfig
                    }
                }
            }
            "tcp", "raw" -> {
                only("network", "method", "security", securityField, "tcpSettings", "rawSettings")
                oneObject("tcpSettings", "rawSettings")?.apply {
                    only("header", "acceptProxyProtocol")
                    checkSupported(!bool("acceptProxyProtocol"))
                    obj("header")?.apply {
                        only("type")
                        checkSupported(string("type") == "none")
                    }
                }
            }
            "ws", "websocket" -> {
                only("network", "method", "security", securityField, "wsSettings")
                obj("wsSettings")?.apply {
                    only("host", "path", "headers", "acceptProxyProtocol", "heartbeatPeriod")
                    checkSupported(!bool("acceptProxyProtocol") && int("heartbeatPeriod") in 0..MAX_WEB_SOCKET_HEARTBEAT_SECONDS)
                    val legacyHeaders = obj("headers")?.fields.orEmpty()
                    checkSupported(legacyHeaders.size <= 1 && legacyHeaders.keys.all { it.equals("Host", true) })
                    val legacyHost = legacyHeaders.entries.singleOrNull()?.let {
                        (it.value as? String) ?: throw UnsupportedConfig
                    }.orEmpty()
                    val host = string("host")
                    checkSupported(host.isEmpty() || legacyHost.isEmpty())
                    options["host"] = host.ifEmpty { legacyHost }
                    options["path"] = string("path")
                }
            }
            "httpupgrade" -> {
                only("network", "method", "security", securityField, "httpupgradeSettings")
                obj("httpupgradeSettings")?.apply {
                    only("host", "path", "headers", "acceptProxyProtocol")
                    checkSupported(!bool("acceptProxyProtocol") && obj("headers")?.fields.orEmpty().isEmpty())
                    options["host"] = string("host")
                    options["path"] = string("path")
                }
            }
            "xhttp", "splithttp" -> {
                val advancedKeys = setOf(
                    "xPaddingBytes", "xPaddingObfsMode", "xPaddingKey", "xPaddingHeader", "xPaddingPlacement",
                    "xPaddingMethod", "uplinkHTTPMethod", "sessionIDPlacement", "sessionIDKey", "seqPlacement",
                    "seqKey", "uplinkDataPlacement", "uplinkDataKey", "uplinkChunkSize", "noGRPCHeader",
                    "noSSEHeader", "scMaxEachPostBytes", "scMinPostsIntervalMs", "scMaxBufferedPosts",
                    "scStreamUpServerSecs", "xmux",
                )
                only("network", "method", "security", securityField, "xhttpSettings", "splithttpSettings")
                oneObject("xhttpSettings", "splithttpSettings")?.apply {
                    only("host", "path", "mode", "extra", "headers", *advancedKeys.toTypedArray())
                    checkSupported(obj("headers")?.fields.orEmpty().isEmpty())
                    options["host"] = string("host")
                    options["path"] = string("path")
                    options["mode"] = string("mode")
                    val extra = obj("extra")
                    // `extra` replaces the whole settings object in the core; host, path and mode
                    // are still taken from the top level. Unknown keys are rejected, never dropped.
                    val source = if (extra == null) {
                        fields.filterKeys { it in advancedKeys }
                    } else {
                        checkSupported(extra.fields.keys.all { it in advancedKeys || it in setOf("host", "path", "mode") })
                        checkSupported(extra.string("mode").ifEmpty { "auto" } in XhttpSettings.MODES)
                        extra.fields.filterKeys { it in advancedKeys }
                    }
                    try {
                        readXhttpSettings(XhttpSettings.read(Object(source), string("mode").ifEmpty { "auto" }))
                    } catch (_: UnsupportedXhttp) {
                        throw UnsupportedConfig
                    }
                }
            }
            "chimera" -> {
                only("network", "method", "security", securityField, "chimeraSettings")
                val settings = try {
                    ChimeraSettings.read(obj("chimeraSettings"))
                } catch (_: UnsupportedChimera) {
                    throw UnsupportedConfig
                } ?: ChimeraSettings()
                options["host"] = settings.host
                options["path"] = settings.path
                tls13Tunnel = settings.tls13Tunnel
                val tls = obj("tlsSettings")
                val resume = if (tls != null && "enableSessionResumption" in tls.fields) {
                    tls.bool("enableSessionResumption")
                } else settings.enableSessionResumption
                checkSupported(settings.route12?.resumeOnly != true || resume)
                checkSupported(!settings.tls13Tunnel || !resume)
                readChimeraSettings(settings.copy(enableSessionResumption = resume))
            }
            "grpc" -> {
                only("network", "method", "security", securityField, "grpcSettings")
                obj("grpcSettings")?.apply {
                    only("serviceName", "authority", "multiMode", "idle_timeout", "health_check_timeout",
                        "permit_without_stream", "initial_windows_size", "user_agent")
                    options["serviceName"] = string("serviceName")
                    options["authority"] = string("authority")
                    options["mode"] = if (bool("multiMode")) "multi" else "gun"
                    val agent = string("user_agent")
                    checkSupported(agent.length <= 256 && agent.all { it in ' '..'~' })
                    readGrpcOverrides(GrpcSettings(
                        idleTimeout = int("idle_timeout").coerceAtLeast(0),
                        healthCheckTimeout = int("health_check_timeout").coerceAtLeast(0),
                        permitWithoutStream = bool("permit_without_stream"),
                        initialWindowSize = int("initial_windows_size").coerceAtLeast(0),
                        userAgent = agent,
                    ))
                }
            }
            else -> throw UnsupportedConfig
        }
        val params = if (securityField.isEmpty()) {
            checkSupported(obj("tlsSettings") == null && obj("realitySettings") == null)
            null
        } else {
            obj(securityField)
        }
        if (security == "tls") {
            params?.apply {
                only("serverName", "fingerprint", "alpn", "allowInsecure", "enableSessionResumption", "minVersion", "maxVersion")
                for (name in listOf("minVersion", "maxVersion")) {
                    if (name in fields) checkSupported(tls13Tunnel && string(name) == "1.3")
                }
                checkSupported(network == "chimera" || "enableSessionResumption" !in fields)
                if (bool("allowInsecure")) throw RejectedSection(Rejection.SECURITY)
                options["sni"] = ipLiteral(string("serverName"))
                options["fp"] = string("fingerprint").lowercase(Locale.ROOT)
                options["alpn"] = alpn()
            }
        } else if (security == "reality") {
            (params ?: throw UnsupportedConfig).apply {
                only("serverName", "fingerprint", "publicKey", "password", "shortId", "spiderX", "mldsa65Verify", "show")
                checkSupported(!bool("show"))
                options["sni"] = string("serverName") // Required: the profile cannot infer a REALITY name.
                options["fp"] = string("fingerprint").lowercase(Locale.ROOT)
                options["pbk"] = oneString("password", "publicKey")
                options["sid"] = string("shortId")
                options["spx"] = string("spiderX")
                options["pqv"] = string("mldsa65Verify")
            }
        }
        return options
    }

    private fun Object.alpn(): String {
        if ("alpn" !in fields) return ""
        val protocols = when (val raw = fields["alpn"]) {
            is String -> raw.split(',')
            is List<*> -> raw
            else -> throw UnsupportedConfig
        }
        checkSupported(protocols.all { it is String && it in SubscriptionParser.supportedAlpn })
        return protocols.joinToString(",")
    }

    private fun Object.usesAppXudp(flow: String): Boolean {
        only("enabled", "concurrency", "xudpConcurrency", "xudpProxyUDP443")
        val tcp = int("concurrency")
        val udp = int("xudpConcurrency")
        val udp443 = string("xudpProxyUDP443").ifEmpty { "reject" }
        checkSupported(tcp in Short.MIN_VALUE..Short.MAX_VALUE && udp in Short.MIN_VALUE..Short.MAX_VALUE)
        checkSupported(udp443 in setOf("reject", "allow", "skip"))
        if (!bool("enabled")) return false
        checkSupported(tcp == -1 && udp == 1 && udp443 == if (flow.isEmpty()) "allow" else "reject")
        return true
    }

    private fun Object.usesAppXudpMultiplex(flow: String): Boolean {
        only("maxInnerConns", "xudpMaxInnerConns", "xudpProxyUDP443", "maxReuseTimes", "xudpMaxReuseTimes")
        val tcp = int("maxInnerConns")
        val udp = int("xudpMaxInnerConns")
        val udp443 = string("xudpProxyUDP443").ifEmpty { "reject" }
        checkSupported(int("maxReuseTimes") in setOf(0, 1024) && int("xudpMaxReuseTimes") in setOf(0, 1024))
        checkSupported(udp443 in setOf("reject", "allow", "skip") && tcp == 0)
        if (udp == 0) return false
        checkSupported(udp == 1 && udp443 == if (flow.isEmpty()) "allow" else "reject")
        return true
    }

    private fun ipLiteral(address: String): String =
        if (':' in address && !address.startsWith('[')) "[$address]" else address

    private fun Object.only(vararg keys: String) = checkSupported(fields.keys.all { it in keys })
    private fun Object.string(key: String): String =
        if (key !in fields) "" else (fields[key] as? String) ?: throw UnsupportedConfig

    private fun Object.obj(key: String): Object? =
        if (key !in fields) null else fields[key].asObject()

    private fun Object.int(key: String): Int =
        if (key !in fields) 0 else (fields[key] as? Number)?.literal?.toIntOrNull() ?: throw UnsupportedConfig

    private fun Object.bool(key: String): Boolean =
        if (key !in fields) false else (fields[key] as? Boolean) ?: throw UnsupportedConfig

    private fun Object.array(key: String): List<*> =
        if (key !in fields) emptyList<Any?>() else (fields[key] as? List<*>) ?: throw UnsupportedConfig

    private fun Any?.asObject(): Object = (this as? Object) ?: throw UnsupportedConfig

    private fun List<*>.singleObject(): Object = singleOrNull().asObject()

    private fun Object.oneString(key: String, alias: String): String {
        checkSupported(!(key in fields && alias in fields))
        return if (key in fields) string(key) else string(alias)
    }

    private fun Object.oneObject(key: String, alias: String): Object? {
        checkSupported(!(key in fields && alias in fields))
        return obj(key) ?: obj(alias)
    }

    private fun checkSupported(condition: Boolean) {
        if (!condition) throw UnsupportedConfig
    }

    private inline fun <T> section(reason: Rejection, read: () -> T): T = try {
        read()
    } catch (_: UnsupportedConfig) {
        throw RejectedSection(reason)
    }

    private class RejectedSection(val reason: Rejection) : RuntimeException(null, null, false, false)
    private object UnsupportedConfig : RuntimeException(null, null, false, false)
}
