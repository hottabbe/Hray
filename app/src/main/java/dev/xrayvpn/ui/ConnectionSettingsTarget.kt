package dev.xrayvpn.ui

import dev.xrayvpn.profiles.ChimeraMode
import dev.xrayvpn.profiles.ChimeraSettings
import dev.xrayvpn.profiles.ChimeraTrafficProfile
import dev.xrayvpn.profiles.SubscriptionFragment
import dev.xrayvpn.profiles.UserRouteRule
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessSourceFormat
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.chimeraBreakerConfigured
import dev.xrayvpn.profiles.chimeraMode
import dev.xrayvpn.profiles.chimeraOuterProfile
import dev.xrayvpn.storage.TrafficSettings
import dev.xrayvpn.vpn.CoreTrafficOptions
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.allowsChimeraTls13
import dev.xrayvpn.vpn.clientHello
import dev.xrayvpn.vpn.fragmentFor
import dev.xrayvpn.vpn.muxFor
import dev.xrayvpn.vpn.primaryHop
import dev.xrayvpn.vpn.requiredSniffing
import dev.xrayvpn.vpn.tcpTimeout

/**
 * A subscription edits shared defaults. Only a single server has editable transport
 * fields. In JSON+ the primary outbound and the physical TLS relay can be different.
 */
internal class ConnectionSettingsTarget(
    profiles: List<VlessProfile>,
    val profile: VlessProfile? = null,
    userRules: List<UserRouteRule> = emptyList(),
    private val autoBreaker: Boolean = false,
) {
    val primary = profile?.primaryHop
    private val plan = profile?.subscriptionPlan
    private val defaultNode = plan?.nodes?.firstOrNull { it.tag == plan.defaultTag }
    private val direct = defaultNode?.dialerTag == null
    private val relay = profile?.takeIf { it.chimeraMode != null }?.chimeraOuterProfile
    val transport = primary?.transport
    val requiredSniffing = profile?.requiredSniffing(userRules)
    private val targets = if (profile == null) profiles else listOf(profile)
    val hasChimera = targets.any { it.chimeraMode != null }
    val importedTraffic = relay?.let { it.chimeraSettings?.trafficProfile ?: ChimeraTrafficProfile.STANDARD }
    val breakerActive = relay != null && (autoBreaker || relay.chimeraBreakerConfigured)
    val tlsFingerprint = targets.any { it.primaryHop.supportsFingerprint("tls") }
    val realityFingerprint = targets.any { it.primaryHop.supportsFingerprint("reality") }
    val providerFragment = targets.any { it.subscriptionPlan?.nodes?.any { node -> node.fragment != null } == true }
    val tcp = targets.any { it.chimeraOuterProfile.usesTcp }
    val directTcp = targets.any { target ->
        val route = target.subscriptionPlan
        target.primaryHop.usesTcp && route?.nodes?.firstOrNull { it.tag == route.defaultTag }?.dialerTag == null
    }

    fun xhttp(advanced: XrayAdvancedOptions): XhttpSettings =
        advanced.xhttpFor(requireNotNull(primary), primary = true)

    fun fragmentSummary(traffic: TrafficSettings): String {
        val fragments = plan?.nodes.orEmpty().mapNotNull { it.fragment }.distinct()
        val lines = mutableListOf<String>()
        if (traffic.advanced.useSubscriptionFragment) {
            fragments.forEach { lines += "Профиль: ${it.description()}" }
        }
        if (direct && primary?.usesTcp == true && (defaultNode?.fragment == null || !traffic.advanced.useSubscriptionFragment)) {
            val fallback = traffic.core.fragmentFor(primary, direct = true)
            if (fallback != null) lines += "Общие настройки: ${fallback.description()}"
        }
        return lines.joinToString("\n").ifEmpty { "Выключено" }
    }

    /** Read-only profile facts, never UUIDs, addresses of JSON nodes, bearer values, keys or pins. */
    fun details(traffic: TrafficSettings): List<Pair<String, String>> = buildList {
        val node = primary ?: return@buildList
        val core = traffic.core
        if (node.transport != VlessTransport.CHIMERA) {
            add((if (relay == null) "Порт" else "Внутренний порт") to node.port.toString())
            if (node.security != "none") add("SNI" to node.visibleName(node.serverName))
            if (node.security == "tls") add("ALPN" to node.alpn.joinToString(", ").ifEmpty { CORE_DEFAULT })
            if (node.security == "reality") {
                add("SpiderX" to visiblePath(node.realitySpiderPath.ifEmpty { "/" }))
                if (node.realityMldsa65Verify.isNotEmpty()) add("ML-DSA-65" to "Проверка включена")
            }
            if (node.transport == VlessTransport.TCP) add("Flow" to node.flow.ifEmpty { "Без Flow" })
            if (node.transport == VlessTransport.XHTTP || node.transport == VlessTransport.WEBSOCKET) {
                add("Host" to node.visibleName(node.transportHost.ifEmpty { node.serverName }))
                add("Путь" to visiblePath(node.transportPath))
            }
        }
        core.muxFor(node)?.let { mux ->
            // The pinned core treats all TCP concurrency values from 0 to 128 as 128.
            if (node.flow.isEmpty()) add("TCP Mux" to if (mux.tcp < 0) "Выключено" else "128 потоков")
            add("XUDP" to if (mux.xudp > 0) mux.xudp.toString() else "Выключено")
            add("UDP/443" to when (mux.udp443) {
                "reject" -> "Блокировать"
                "allow" -> "Через Mux"
                else -> "Через VLESS без Mux"
            })
        }
        if (direct && node.usesTcp) {
            add("TCP keepalive" to keepAlive(core))
            if (node.transport == VlessTransport.TCP && node.flow.isEmpty()) {
                val fragment = traffic.advanced.useSubscriptionFragment && defaultNode?.fragment != null
                add("TCP Fast Open" to flag(core.fastTcpHandshake && !fragment && !core.fragmentEnabled))
            }
        }
        if (tcp && (direct || relay != null)) {
            val timeout = (relay ?: node).tcpTimeout(core)
            add("Тайм-аут TCP" to if (timeout == 0) "Системный" else "$timeout мс")
        }
        if (!providerFragment && direct && node.usesTcp) add("Фрагментирование" to fragmentSummary(traffic))
    }

    fun chimeraDetails(advanced: XrayAdvancedOptions): List<Pair<String, String>> = buildList {
        val outer = relay ?: return@buildList
        val chimera = outer.chimeraSettings ?: ChimeraSettings()
        val mode = if (autoBreaker) ChimeraSettings.BREAKER_MODE else chimera.mode.ifEmpty { "stream-one" }
        add("Режим" to mode)
        add("Обход 16 КБ" to if (autoBreaker) "Включено автоматически" else flag(breakerActive))
        add((if (profile?.chimeraMode == ChimeraMode.A2) "Внешний порт" else "Порт") to outer.port.toString())
        add("Версии TLS" to when {
            chimera.tls13Tunnel -> "Только 1.3"
            outer.allowsChimeraTls13 -> "1.2–1.3"
            else -> "Только 1.2"
        })
        add("SNI" to outer.visibleName(outer.serverName))
        add("ALPN" to if (chimera.tls13Tunnel) "Не передаётся" else "h2")
        add("Отпечаток TLS" to outer.clientHello(advanced, primary = direct).ifEmpty { "Chimera TLS 1.3" })
        add("Host" to outer.visibleName(chimera.host.ifEmpty { outer.transportHost.ifEmpty { outer.serverName } }))
        add("Токен доступа" to if (chimera.bearerToken.isNotEmpty()) "Задан" else "Не задан")
        add("Возобновление TLS" to flag(chimera.enableSessionResumption))
        val headerLimit = chimera.maxHeaderBytes.takeIf { it > 0 } ?: 262_144
        add("Лимит заголовков" to "$headerLimit Б")
        if (breakerActive) {
            add("Конвейер 16 КБ" to flag(chimera.breakerPipeline))
        } else {
            if (chimera.openTimeoutMs > 0) add("Открытие соединения" to "${chimera.openTimeoutMs} мс")
            if (chimera.reuseTimeoutMs > 0) add("Повторное использование" to "${chimera.reuseTimeoutMs} мс")
            if (chimera.tcpNotSentLowat > 0) add("TCP_NOTSENT_LOWAT" to "${chimera.tcpNotSentLowat} Б")
        }
        val route = chimera.route12
        add("route12" to if (route == null) "Выключено" else "v${route.version} · ${route.direct.ifEmpty { "full-or-resume" }}")
        if (route != null) {
            add("SNI route12" to outer.visibleName(route.sni))
            if (!route.tls13Full) add("Предложение TLS" to route.offer.ifEmpty { "browser" })
            add("Совпадение имён" to flag(route.bindsName))
            if (route.resumeOnly) {
                add("Порт bootstrap" to route.bootstrapPort.toString())
                if (route.ticketMaxUses > 0) add("Использований билета" to route.ticketMaxUses.toString())
                if (route.ticketMaxAgeSeconds > 0) add("Срок билета" to "${route.ticketMaxAgeSeconds} с")
            }
        }
    }
}

internal val ChimeraTrafficProfile.title: String
    get() = when (this) {
        ChimeraTrafficProfile.STANDARD -> "Стандартный"
        ChimeraTrafficProfile.MAX_CHAT -> "MAX · Чат"
        ChimeraTrafficProfile.MAX_FEED -> "MAX · Лента"
    }

private val VlessProfile.usesTcp: Boolean
    get() = transport != VlessTransport.MKCP && !(transport == VlessTransport.XHTTP && alpn == listOf("h3"))

private fun VlessProfile.supportsFingerprint(type: String) =
    security == type && transport != VlessTransport.MKCP && transport != VlessTransport.CHIMERA

internal fun SubscriptionFragment.description() = "$packets · $length Б · $delay мс · до $maxSplit фрагм."

private fun keepAlive(core: CoreTrafficOptions): String {
    fun time(value: Int) = if (value == 0) "авто" else "$value с"
    return when {
        core.tcpKeepAliveIdle < 0 || core.tcpKeepAliveInterval < 0 -> "Выключено"
        core.tcpKeepAliveIdle == 0 && core.tcpKeepAliveInterval == 0 -> "По умолчанию (120 / 60 с)"
        else -> "${time(core.tcpKeepAliveIdle)} / ${time(core.tcpKeepAliveInterval)}"
    }
}

internal const val CORE_DEFAULT = "По умолчанию в ядре"

internal fun inheritedLabel(value: Any?): String = when {
    value == null || value == "" -> CORE_DEFAULT
    value is Boolean -> "${flag(value)} · профиль"
    else -> "$value · профиль"
}

private fun flag(value: Boolean) = if (value) "Включено" else "Выключено"

/** The parser uses the endpoint as the name when JSON has no remarks. */
internal val VlessProfile.displayName: String
    get() = if (isJsonAddress(name)) "Сервер без названия" else name

private fun VlessProfile.isJsonAddress(value: String): Boolean {
    if (sourceFormat != VlessSourceFormat.XRAY_JSON || value.isBlank()) return false
    val domain = when {
        value.startsWith('[') -> value.substringAfter('[').substringBefore(']')
        value.count { it == ':' } == 1 -> value.substringBefore(':')
        else -> value
    }
    return domain.trimEnd('.').equals(host.trim('[', ']').trimEnd('.'), ignoreCase = true)
}

internal fun VlessProfile.editableName(value: String): String = value.takeUnless(::isJsonAddress).orEmpty()

internal fun VlessProfile.visibleName(value: String): String = when {
    value.isBlank() -> "Автоматически"
    isJsonAddress(value) -> "Как адрес узла · скрыт"
    else -> value
}

internal fun visiblePath(path: String): String =
    path.substringBefore('?').ifEmpty { "/" } + if ('?' in path) "?…" else ""

internal fun earlyDataIn(path: String): String? =
    path.substringAfter('?', "").split('&').firstOrNull { it.startsWith("ed=") }?.substringAfter('=')
        ?.let { it.toIntOrNull()?.takeIf { size -> size >= 0 }?.let { size -> "$size Б" } ?: "Задано в пути" }

/** Match XhttpSettings.overlay's mode restrictions when editing the overrides themselves. */
internal fun XhttpSettings.forMode(newMode: String): XhttpSettings = copy(
    mode = newMode,
    uplinkHttpMethod = uplinkHttpMethod.takeUnless { newMode != "packet-up" && it == "GET" }.orEmpty(),
    uplinkDataPlacement = uplinkDataPlacement.takeUnless { newMode != "packet-up" && it in setOf("cookie", "header") }.orEmpty(),
)
