package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.ChimeraSettings
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.SubscriptionFragment
import dev.xrayvpn.profiles.RoutingDomainStrategy
import dev.xrayvpn.profiles.SocketDomainStrategy
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.MkcpSettings
import dev.xrayvpn.profiles.UserRouteAction
import dev.xrayvpn.profiles.UserRouteKind
import dev.xrayvpn.profiles.UserRouteRule
import org.json.JSONArray
import org.json.JSONObject

internal object XrayConfig {
    fun create(
        profile: VlessProfile,
        options: CoreTrafficOptions = CoreTrafficOptions(),
        mtu: Int = TunnelService.TUN_MTU,
        dns: CoreDnsOptions = CoreDnsOptions(),
        vpnDns: String = "1.1.1.1",
        appPolicies: List<AppTcpPolicy> = emptyList(),
        advanced: XrayAdvancedOptions = XrayAdvancedOptions(),
        userRules: List<UserRouteRule> = emptyList(),
    ): String {
        options.validateFor(profile)
        require(mtu in 1280..9000) { "TUN MTU must be between 1280 and 9000 bytes" }
        val plan = profile.subscriptionPlan
        val nodesByTag = plan?.nodes.orEmpty().associateBy { it.tag }
        val tags = mutableMapOf<String, String>()
        plan?.nodes?.forEachIndexed { i, node ->
            tags[node.tag] = if (node.tag == plan.defaultTag) "proxy"
                else if (plan.balancers.isNotEmpty() || plan.observatory != null) "subscription-node-$i-end"
                else "subscription-node-$i"
        }
        plan?.blockTags?.forEachIndexed { i, tag -> tags[tag] = "subscription-block-$i" }
        plan?.directTags?.forEachIndexed { i, tag -> tags[tag] = "subscription-direct-$i" }
        val balancingTags = plan?.balancers.orEmpty().mapIndexed { i, item -> item.tag to "subscription-balancer-$i" }.toMap()
        val needsDirect = userRules.any { it.action == UserRouteAction.DIRECT }
        val needsBlock = userRules.any { it.action == UserRouteAction.BLOCK }
        val outbounds = if (plan == null) JSONArray().apply {
            put(outbound(profile, options, "proxy", advanced = advanced, forceTls12 = options.requireOuterTls12))
            if (needsDirect) put(json("tag" to "direct", "protocol" to "freedom"))
            if (needsBlock) put(json("tag" to "block", "protocol" to "blackhole"))
        } else JSONArray().apply {
            plan.nodes.forEach { node ->
                val dialer = node.dialerTag?.let(tags::getValue)
                val relay = nodesByTag[node.dialerTag]
                val overTls12Relay = relay != null && relay.dialerTag == null &&
                    (relay.profile.transport == VlessTransport.TCP ||
                        relay.profile.transport == VlessTransport.CHIMERA || relay.profile.isHttp2Tls) &&
                    relay.profile.security == "tls" && relay.profile.flow.isEmpty()
                val local = when {
                    node.tag == plan.defaultTag -> options
                    (options.requireOuterTls12 || node.profile.transport == VlessTransport.CHIMERA) &&
                        dialer == null && node.profile.isHttp2Tls ->
                        CoreTrafficOptions(
                            tcpUserTimeoutMs = options.tcpUserTimeoutMs,
                            chimeraEnabled = options.chimeraEnabled,
                            chimeraBreakerEnabled = options.chimeraBreakerEnabled,
                        )
                    else -> CoreTrafficOptions()
                }
                val fragment = if (advanced.useSubscriptionFragment) node.fragment else null
                put(outbound(
                    node.profile, local, tags.getValue(node.tag), dialer, fragment, advanced, node.socketStrategy,
                    forceTls12 = options.requireOuterTls12,
                    overTls12Relay = overTls12Relay,
                ))
            }
            plan.blockTags.forEach { put(json("tag" to tags.getValue(it), "protocol" to "blackhole")) }
            plan.directTags.forEach { put(json("tag" to tags.getValue(it), "protocol" to "freedom")) }
            if (needsDirect) put(json("tag" to "direct", "protocol" to "freedom"))
            if (needsBlock) put(json("tag" to "block", "protocol" to "blackhole"))
        }
        val bootstrapHosts = plan?.nodes.orEmpty().filter { it.socketStrategy != SocketDomainStrategy.AsIs }
            .map { it.profile.host }.filter { ':' !in it && it.any { char -> !char.isDigit() && char != '.' } }.distinct()
        // TUN receives IP packets, so domain/geosite rules need sniffing to see the hostname.
        // routeOnly stays true below, so the destination IP is not replaced.
        val needsUserSniffing = userRules.any { it.kind != UserRouteKind.IP }
        val needsSniffing = needsUserSniffing ||
            plan?.routes?.any { it.domains.isNotEmpty() || it.protocols.isNotEmpty() } == true
        val icmpReject = options.icmpUdp443 && profile.flow == "xtls-rprx-vision" && options.udp443 == "reject"
        val featureLine = "warm=${options.warmTelegramOnConnect} refill=${options.warmRefill} " +
            "media=${options.warmMedia} icmp443=$icmpReject udpmux=${options.udpMux} " +
            "fastdial=${options.fastDialBudget}"
        val inbound = json(
            "tag" to "android-tun",
            "protocol" to "tun",
            "settings" to json("name" to "android-vpn", "mtu" to mtu),
        )
        val providerSniffing = plan?.routeOnlySniffing.orEmpty()
        val sniffProtocols = when {
            providerSniffing.isNotEmpty() -> providerSniffing
            needsSniffing -> listOf("http", "tls", "quic")
            else -> advanced.sniffProtocols()
        }
        val routeOnly = providerSniffing.isNotEmpty() || needsSniffing || options.routeOnly
        val sniffingEnabled = (providerSniffing.isNotEmpty() || options.sniffing || needsSniffing) && sniffProtocols.isNotEmpty()
        if (sniffingEnabled) {
            inbound.put(
                "sniffing",
                json(
                    "enabled" to true,
                    "destOverride" to JSONArray(sniffProtocols),
                    "routeOnly" to routeOnly,
                ),
            )
        }
        return json(
            "log" to json("access" to "none", "error" to "none", "loglevel" to "none"),
            "env" to json(
                "hray.warm.refill" to options.warmRefill.toString(),
                "hray.dial.fast" to options.fastDialBudget.toString(),
                "hray.icmp.reject443" to icmpReject.toString(),
                "hray.uplink.kibps" to options.tcpUplinkKibPerSecond.toString(),
                "hray.settings" to featureLine,
            ),
            "policy" to json("levels" to json("0" to advanced.policy.toNative())),
            "inbounds" to array(inbound),
            "outbounds" to outbounds,
        ).also { config ->
            dns.applyTo(config, vpnDns, plan?.dns?.takeIf { !dns.enabled }, bootstrapHosts)
            val userNeedsIp = userRules.any { it.kind == UserRouteKind.IP }
            if (userRules.isNotEmpty() || plan != null && (plan.routes.isNotEmpty() || plan.balancers.isNotEmpty() ||
                    plan.domainStrategy != RoutingDomainStrategy.AsIs)) {
                val routing = config.optJSONObject("routing") ?: json("domainStrategy" to "AsIs").also {
                    config.put("routing", it)
                }
                val rules = routing.optJSONArray("rules") ?: JSONArray().also { routing.put("rules", it) }
                routing.put("domainStrategy", plan?.domainStrategy?.wireName
                    ?: if (userNeedsIp) RoutingDomainStrategy.IpIfNonMatch.wireName else RoutingDomainStrategy.AsIs.wireName)
                userRules.forEach { rule ->
                    rules.put(json("type" to "field", "inboundTag" to array("android-tun")).apply {
                        when (rule.kind) {
                            UserRouteKind.DOMAIN, UserRouteKind.GEOSITE -> put("domain", array(rule.selector()))
                            UserRouteKind.IP -> put("ip", array(rule.selector()))
                        }
                        put("outboundTag", when (rule.action) {
                            UserRouteAction.PROXY -> "proxy"
                            UserRouteAction.DIRECT -> "direct"
                            UserRouteAction.BLOCK -> "block"
                        })
                    })
                }
                plan?.balancers?.takeIf { it.isNotEmpty() }?.let { balancers ->
                    routing.put("balancers", JSONArray().apply {
                        balancers.forEach { balancer ->
                            val strategy = json("type" to balancer.strategy)
                            balancer.leastLoad?.let { load ->
                                strategy.put("settings", JSONObject().apply {
                                    if (load.baselines.isNotEmpty()) put("baselines", JSONArray(load.baselines))
                                    load.expected?.let { put("expected", it) }
                                    load.maxRtt?.let { put("maxRTT", it) }
                                    load.tolerance?.let { put("tolerance", it) }
                                })
                            }
                            put(json("tag" to balancingTags.getValue(balancer.tag),
                                "selector" to JSONArray(balancer.selectors.map(tags::getValue)),
                                "strategy" to strategy).apply {
                                balancer.fallback?.let { put("fallbackTag", tags.getValue(it)) }
                            })
                        }
                    })
                }
                plan?.routes?.forEach { route ->
                    rules.put(json("type" to "field", "inboundTag" to array("android-tun")).apply {
                        if (route.balancerTag.isNotEmpty()) put("balancerTag", balancingTags.getValue(route.balancerTag))
                        else put("outboundTag", tags.getValue(route.outboundTag))
                        if (route.domains.isNotEmpty()) put("domain", JSONArray(route.domains))
                        if (route.ips.isNotEmpty()) put("ip", JSONArray(route.ips))
                        if (route.port.isNotEmpty()) put("port", route.port)
                        if (route.network.isNotEmpty()) put("network", route.network)
                        if (route.protocols.isNotEmpty()) put("protocol", JSONArray(route.protocols))
                    })
                }
            }
            plan?.observatory?.let { obs ->
                config.put("burstObservatory", json(
                    "subjectSelector" to JSONArray(obs.selectors.map(tags::getValue)),
                    "pingConfig" to json("destination" to obs.destination, "interval" to obs.interval,
                        "timeout" to obs.timeout, "sampling" to obs.sampling, "httpMethod" to obs.method),
                ))
            }
            appPolicies.applyTo(config, profile, options.copy(
                sniffing = sniffingEnabled,
                routeOnly = routeOnly,
            )) { target, targetOptions, tag ->
                outbound(target.endpointProfile(), targetOptions, tag, advanced = advanced, forceTls12 = options.forceTls12)
            }
        }.toString()
    }

    private fun XrayConnectionPolicy.toNative(): JSONObject = json("connIdle" to connectionIdle).apply {
        handshake?.let { put("handshake", it) }
        uplinkOnly?.let { put("uplinkOnly", it) }
        downlinkOnly?.let { put("downlinkOnly", it) }
        bufferKib?.let { put("bufferSize", it) }
    }

    /** A per-app server resolves to the plan's default hop, not to a whole balancer. */
    private fun VlessProfile.endpointProfile(): VlessProfile {
        val plan = subscriptionPlan ?: return this
        return plan.nodes.firstOrNull { it.tag == plan.defaultTag }?.profile
            ?: plan.nodes.firstOrNull()?.profile
            ?: this
    }

    private fun outbound(
        profile: VlessProfile,
        options: CoreTrafficOptions,
        tag: String,
        dialer: String? = null,
        importedFragment: SubscriptionFragment? = null,
        advanced: XrayAdvancedOptions,
        socketStrategy: SocketDomainStrategy = SocketDomainStrategy.AsIs,
        forceTls12: Boolean,
        overTls12Relay: Boolean = false,
    ): JSONObject {
        val needsTls13 = profile.security == "reality" || profile.flow.isNotEmpty()
        val retainInnerTls13 = overTls12Relay && needsTls13 && profile.transport == VlessTransport.TCP
        val strictTls = forceTls12 || profile.transport == VlessTransport.CHIMERA
        if (strictTls) {
            when {
                profile.transport == VlessTransport.CHIMERA &&
                    (profile.security != "tls" || profile.flow.isNotEmpty()) ->
                    throw Tls12IncompatibleProfile("Chimera работает только как XHTTP-подобный TLS 1.2 + HTTP/2", "Chimera")
                needsTls13 && !retainInnerTls13 -> throw Tls12IncompatibleProfile(
                    "${if (profile.security == "reality") "REALITY" else "Vision"} требует TLS 1.3; " +
                        "для внешнего TLS 1.2 нужен TLS-ретранслятор (TCP или XHTTP через HTTP/2).",
                )
                profile.transport == VlessTransport.XHTTP && profile.alpn == listOf("h3") ->
                    throw Tls12IncompatibleProfile("XHTTP через HTTP/3 требует TLS 1.3")
            }
        }
        val stream = json("security" to profile.security)
        when (profile.transport) {
            VlessTransport.TCP -> stream.put("network", "tcp")
            VlessTransport.MKCP -> {
                val imported = profile.mkcp ?: MkcpSettings()
                val effective = if (tag == "proxy") imported.overlay(advanced.mkcp) else imported
                stream.put("network", "mkcp")
                stream.put("kcpSettings", JSONObject(effective.wireFields()))
            }
            VlessTransport.WEBSOCKET -> {
                stream.put("network", "ws")
                val heartbeat = advanced.webSocketHeartbeat(profile.webSocketHeartbeatSeconds, primary = tag == "proxy")
                val path = advanced.withEarlyData(profile.transportPath, enabled = tag == "proxy")
                stream.put("wsSettings", json("host" to profile.transportHost, "path" to path).apply {
                    if (heartbeat > 0) put("heartbeatPeriod", heartbeat)
                })
            }
            VlessTransport.HTTP_UPGRADE -> {
                val host = advanced.httpUpgradeHost.takeIf { tag == "proxy" && it.isNotEmpty() }
                    ?.let { SubscriptionParser.normalizeHttpAuthority(it) } ?: profile.transportHost
                val path = advanced.withEarlyData(
                    advanced.httpUpgradePath.takeIf { tag == "proxy" && it.isNotEmpty() } ?: profile.transportPath,
                    enabled = tag == "proxy",
                )
                stream.put("network", "httpupgrade")
                stream.put("httpupgradeSettings", json("host" to host, "path" to path))
            }
            VlessTransport.XHTTP -> {
                stream.put("network", "xhttp")
                val imported = profile.xhttpSettings ?: XhttpSettings()
                val effective = advanced.xhttpFor(imported, primary = tag == "proxy")
                val path = profile.transportPath
                stream.put("xhttpSettings", JSONObject().apply {
                    put("host", profile.transportHost)
                    put("path", path)
                    put("mode", effective.mode.ifEmpty { profile.xhttpMode })
                    effective.wireFields().forEach { (key, value) -> put(key, value) }
                })
            }
            VlessTransport.CHIMERA -> {
                stream.put("network", "chimera")
            }
            VlessTransport.GRPC -> {
                val grpc = advanced.grpcFor(requireNotNull(profile.grpc), primary = tag == "proxy")
                stream.put("network", "grpc")
                stream.put("grpcSettings", json(
                    "serviceName" to grpc.serviceName, "authority" to grpc.authority, "multiMode" to grpc.multiMode,
                    "idle_timeout" to grpc.idleTimeout, "health_check_timeout" to grpc.healthCheckTimeout,
                    "permit_without_stream" to grpc.permitWithoutStream, "initial_windows_size" to grpc.initialWindowSize,
                    "user_agent" to grpc.userAgent,
                ))
            }
        }
        val settings = json("serverName" to profile.serverName)
        val clampTls = strictTls && !retainInnerTls13
        val browserTls12 = clampTls && profile.isHttp2Tls
        val allowTls13 = browserTls12 && profile.transport == VlessTransport.CHIMERA &&
            (options.chimeraTls13 || profile.chimeraSettings?.allowTls13 == true) && !options.forceTls12
        val relayToken = profile.xhttpSettings?.relayBearerToken.orEmpty()
        val chimeraRelay = browserTls12 && dialer == null && profile.supportsChimera
        if (relayToken.isNotEmpty() && !chimeraRelay) {
            throw Tls12IncompatibleProfile("токен ретранслятора требует XHTTP поверх TLS 1.2 и HTTP/2", "Chimera")
        }
        if (browserTls12 && profile.transport == VlessTransport.CHIMERA) {
            val chimera = profile.chimeraSettings ?: ChimeraSettings()
            val host = chimera.host.ifEmpty { profile.transportHost.ifEmpty { profile.serverName } }
            val path = chimera.path.ifEmpty { profile.transportPath.ifEmpty { "/" } }
            stream.put("chimeraSettings", JSONObject().apply {
                put("host", host)
                put("path", path)
                if (chimera.bearerToken.isNotEmpty()) put("token", chimera.bearerToken)
                if (chimera.maxHeaderBytes > 0) put("maxHeaderBytes", chimera.maxHeaderBytes)
                if (options.chimeraBreakerEnabled || chimera.mode == XhttpSettings.CHIMERA_BREAKER_MODE) {
                    put("mode", XhttpSettings.CHIMERA_BREAKER_MODE)
                }
            })
        } else if (browserTls12) {
            val xhttp = stream.getJSONObject("xhttpSettings")
            val xmux = xhttp.optJSONObject("xmux") ?: JSONObject().also { xhttp.put("xmux", it) }
            xmux.put("hKeepAlivePeriod", -1)
            if (chimeraRelay && (options.chimeraEnabled || relayToken.isNotEmpty())) {
                xhttp.put("mode", "stream-one")
                if (!xmux.has("maxConcurrency") && !xmux.has("maxConnections")) {
                    xmux.put("maxConcurrency", "8-16")
                }
                if (!xmux.has("hMaxRequestTimes")) xmux.put("hMaxRequestTimes", "100-300")
                if (!xmux.has("hMaxReusableSecs")) xmux.put("hMaxReusableSecs", "300-600")
            }
            if (relayToken.isNotEmpty()) {
                xhttp.put("headers", json("Authorization" to "Bearer $relayToken"))
            }
            if (options.chimeraBreakerEnabled && chimeraRelay) {
                val path = xhttp.getString("path")
                val queryIndex = path.indexOf('?')
                val query = if (queryIndex >= 0) path.substring(queryIndex) else ""
                xhttp.put("path", path.substringBefore('?').trimEnd('/') + "/16kb/" + query)
                xhttp.put("mode", XhttpSettings.CHIMERA_BREAKER_MODE)
            }
        }
        val fingerprint = if (clampTls && profile.security == "tls") {
            if (browserTls12) "yandex" else "unsafe"
        } else {
            advanced.fingerprintFor(profile.fingerprint, profile.security, primary = tag == "proxy")
        }
        if (fingerprint.isNotEmpty() && profile.transport != VlessTransport.MKCP) settings.put("fingerprint", fingerprint)
        when (profile.security) {
            "reality" -> {
                settings.put("password", profile.publicKey)
                settings.put("shortId", profile.shortId)
                if (profile.realitySpiderPath.isNotEmpty()) settings.put("spiderX", profile.realitySpiderPath)
                if (profile.realityMldsa65Verify.isNotEmpty()) settings.put("mldsa65Verify", profile.realityMldsa65Verify)
                stream.put("realitySettings", settings)
            }
            "tls" -> {
                if (browserTls12) {
                    settings.put("alpn", JSONArray(listOf("h2")))
                } else if (profile.alpn.isNotEmpty()) {
                    settings.put("alpn", JSONArray(profile.alpn))
                }
                if (clampTls) {
                    settings.put("minVersion", "1.2")
                    settings.put("maxVersion", if (allowTls13) "1.3" else "1.2")
                }
                if (profile.transport == VlessTransport.CHIMERA) settings.put("enableSessionResumption", true)
                stream.put("tlsSettings", settings)
            }
            "none" -> Unit
            else -> error("Unsupported security mode")
        }
        val sockopt = JSONObject()
        if (dialer != null) sockopt.put("dialerProxy", dialer)
        if (socketStrategy != SocketDomainStrategy.AsIs) sockopt.put("domainStrategy", socketStrategy.wireName)
        if (profile.transport != VlessTransport.MKCP) {
            if (options.tcpKeepAliveIdle != 0) sockopt.put("tcpKeepAliveIdle", options.tcpKeepAliveIdle)
            if (options.tcpKeepAliveInterval != 0) sockopt.put("tcpKeepAliveInterval", options.tcpKeepAliveInterval)
        }
        // Kernel aborts an outer TCP socket whose transmitted data stays
        // unacknowledged for this long. Milliseconds, physical sockets only.
        if (dialer == null && profile.transport != VlessTransport.MKCP) {
            val tcpUserTimeout = options.tcpUserTimeoutMs.takeIf { it > 0 }
                ?: if (browserTls12) 8_000 else 0
            if (tcpUserTimeout > 0) sockopt.put("tcpUserTimeout", tcpUserTimeout)
        }
        // Apply only on the physical RAW socket and never combine with fragmentation.
        // Vision cannot use TFO: the measured counter TCPFastOpenActive stays 0 while
        // the option is on, so the outer socket still pays the full SYN exchange.
        if (options.fastTcpHandshake && profile.transport == VlessTransport.TCP &&
            profile.flow.isEmpty() &&
            dialer == null && importedFragment == null && !options.fragmentEnabled
        ) {
            sockopt.put("tcpFastOpen", true)
        }
        if (sockopt.length() > 0) stream.put("sockopt", sockopt)
        val chosenFragment = importedFragment ?: if (options.fragmentEnabled && dialer == null &&
            profile.transport != VlessTransport.MKCP
        ) {
            SubscriptionFragment(options.fragmentPackets.trim(), options.fragmentLength.trim(),
                options.fragmentInterval.trim(), options.fragmentMaxSplit.trim())
        } else null
        if (chosenFragment != null) {
            // TCP FinalMask wraps the protected server socket below TLS/REALITY; no direct outbound.
            val fragment = json(
                "packets" to chosenFragment.packets,
                "length" to chosenFragment.length,
                "delay" to chosenFragment.delay,
                "maxSplit" to (chosenFragment.maxSplit.toIntOrNull() ?: chosenFragment.maxSplit),
            )
            stream.put("finalmask", json("tcp" to array(json("type" to "fragment", "settings" to fragment))))
        }
        val user = json("id" to profile.uuid, "encryption" to "none")
        if (profile.flow.isNotEmpty()) user.put("flow", profile.flow)
        val node = json("address" to profile.host, "port" to profile.port, "users" to array(user))
        val outbound = json(
            "tag" to tag,
            "protocol" to "vless",
            "settings" to json("vnext" to array(node)),
            "streamSettings" to stream,
        )
        if (options.muxEnabled) {
            outbound.put(
                "mux",
                json(
                    "enabled" to true,
                    // The pinned core treats 0..128 as 128; Vision rejects multiplexed TCP.
                    "concurrency" to if (profile.flow.isEmpty()) options.muxTcp else -1,
                    "xudpConcurrency" to options.muxXudp,
                    "xudpProxyUDP443" to options.udp443,
                ),
            )
        } else if (options.udpMux || profile.xudp) {
            // The core has no VLESS packetEncoding field. Its UDP-only mux emits XUDP frames.
            val udp443 = when {
                profile.flow.isNotEmpty() -> "reject"
                profile.xudp -> "allow"
                else -> options.udp443
            }
            outbound.put(
                "mux",
                json(
                    "enabled" to true,
                    "concurrency" to -1,
                    "xudpConcurrency" to 1,
                    "xudpProxyUDP443" to udp443,
                ),
            )
        }
        return outbound
    }

    private fun json(vararg pairs: Pair<String, Any>) =
        JSONObject().apply { pairs.forEach { (key, value) -> put(key, value) } }

    private fun array(vararg values: Any) = JSONArray().apply { values.forEach { put(it) } }
}
