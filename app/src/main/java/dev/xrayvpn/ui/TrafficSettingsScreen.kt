package dev.xrayvpn.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.xrayvpn.profiles.ChimeraTrafficProfile
import dev.xrayvpn.profiles.GrpcSettings
import dev.xrayvpn.profiles.MAX_WEB_SOCKET_HEARTBEAT_SECONDS
import dev.xrayvpn.profiles.MkcpSettings
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.chimeraMode
import dev.xrayvpn.storage.TrafficSettings
import dev.xrayvpn.vpn.DnsQueryStrategy
import dev.xrayvpn.vpn.VpnInterfaceOptions
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.XrayConnectionPolicy

@Composable
internal fun TrafficSettingsScreen(
    current: TrafficSettings,
    save: (TrafficSettings) -> Unit,
    target: ConnectionSettingsTarget? = null,
    defaults: TrafficSettings = TrafficSettings(),
    proMode: Boolean = target != null,
    header: (@Composable () -> Unit)? = null,
    networkPreset: NetworkPreset = activeNetworkPreset(current),
    onPresetSelected: (NetworkPreset) -> Unit = { save(it.applyTo(current)) },
) {
    var draft by remember(current) { mutableStateOf(current) }
    val primary = target?.primary
    val showGlobal = target == null
    val subscription = target != null && primary == null
    var showPro by rememberSaveable(proMode) { mutableStateOf(proMode) }
    var editError by remember { mutableStateOf<String?>(null) }
    var reset by remember { mutableStateOf(false) }
    val activePreset = networkPreset
    val defaultMtu = remember { VpnInterfaceOptions().mtu }
    val vpn = draft.vpn
    val core = draft.core
    val dns = draft.dns
    val advanced = draft.advanced
    val policy = advanced.policy
    fun update(change: () -> TrafficSettings) {
        try {
            val next = change().also { it.core.validate() }
            if (target?.transport == VlessTransport.MKCP) primary?.mkcp?.overlay(next.advanced.mkcp)
            draft = next
            editError = null
            // Persist every confirmed toggle/choice immediately; the screen has
            // no separate save step, so leaving it must not discard changes.
            save(next)
        } catch (_: IllegalArgumentException) {
            editError = "Недопустимое значение или сочетание параметров"
        }
    }
    LazyColumn(
        Modifier.widthIn(max = 760.dp).fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (header != null) item("settings-header") { header() }
        if (showGlobal) {
            item("traffic-presets") {
                TrafficCard("Профиль сети в 1 тап") {
                    NetworkPresetCards(active = activePreset, onSelect = onPresetSelected)
                    if (showPro || activePreset == NetworkPreset.CUSTOM) Text(
                        "${activePreset.label} · ${activePreset.description}",
                        style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item("global-base") {
                TrafficCard("Базовые параметры") {
                    TrafficToggle(
                        "Анализ пакетов (Sniffing)",
                        "Определять домен по TLS и QUIC",
                        core.sniffing,
                    ) { update { draft.copy(core = core.copy(sniffing = it)) } }
                    TrafficToggle(
                        "Доступ к LAN напрямую",
                        if (Build.VERSION.SDK_INT >= 33) "Локальные IP вне туннеля"
                        else "Доступно начиная с Android 13.",
                        vpn.bypassLan,
                        Build.VERSION.SDK_INT >= 33,
                    ) { update { draft.copy(vpn = vpn.copy(bypassLan = it)) } }
                    TrafficToggle(
                        "Прогрев Telegram", "Ускоряет первый запуск мессенджера", core.warmTelegramOnConnect,
                    ) { update { draft.copy(core = core.copy(warmTelegramOnConnect = it)) } }
                }
            }
            item("global-advanced") {
                Surface(
                    onClick = { showPro = !showPro },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Row(
                        Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "ПРОДВИНУТЫЕ (ФРАГМЕНТАЦИЯ, MUX, MTU)", Modifier.weight(1f),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.5.sp),
                        )
                        Text(if (showPro) "▴" else "▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (target != null) {
            if (target.hasChimera) item("server-chimera") {
                TrafficCard(target.profile?.chimeraMode?.displayName ?: "Chimera") {
                    val selected = advanced.chimeraTrafficProfile
                    val imported = target.importedTraffic
                    val inherited = defaults.advanced.chimeraTrafficProfile
                    TrafficChoice(
                        "Профиль трафика", selected?.wireName.orEmpty(),
                        buildMap {
                            put("", if (imported == null) "Из профиля каждого сервера" else "Из профиля · ${imported.title}")
                            for (preset in ChimeraTrafficProfile.entries) {
                                val suffix = if (!subscription && inherited == preset) " · подписка" else ""
                                put(preset.wireName, preset.title + suffix)
                            }
                        }, enabled = true,
                    ) {
                        update {
                            draft.copy(advanced = advanced.copy(chimeraTrafficProfile = ChimeraTrafficProfile.fromWire(it)))
                        }
                    }
                    TrafficCaption(when (selected ?: imported) {
                        null -> "Применяется только к серверам Chimera."
                        ChimeraTrafficProfile.STANDARD -> "Обычное соединение Chimera без периодических проверок."
                        ChimeraTrafficProfile.MAX_CHAT -> "Одно соединение для данных. Проверка каждые 29 секунд идёт по отдельному TLS-соединению."
                        ChimeraTrafficProfile.MAX_FEED -> "До четырёх соединений для данных. Дополнительные закрываются после 5 секунд простоя. Для проверки каждые 29 секунд используется отдельное TLS-соединение."
                    })
                    if (target.breakerActive) TrafficCaption(
                        "Пока работает 16KB-Breaker, он сам управляет соединениями. Выбранный профиль сохранён.",
                    )
                    target.chimeraDetails(advanced).forEach { (name, value) -> ProfileValue(name, value) }
                }
            }
            if (primary != null) {
                item("server-connection") {
                    TrafficCard("Соединение") {
                        target.details(draft).forEach { (name, value) -> ProfileValue(name, value) }
                    }
                }
            }
            if (target.tlsFingerprint || target.realityFingerprint) item("server-tls") {
                TrafficCard(if (subscription) "Отпечатки ClientHello" else "Отпечаток ClientHello") {
                    if (target.tlsFingerprint) TrafficChoice(
                        "TLS", advanced.tlsFingerprint,
                        fingerprintChoices(reality = false, imported = primary?.fingerprint), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(tlsFingerprint = it)) } }
                    if (target.realityFingerprint) TrafficChoice(
                        "REALITY", advanced.realityFingerprint,
                        fingerprintChoices(reality = true, imported = primary?.fingerprint), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(realityFingerprint = it)) } }
                }
            }
            if (target.providerFragment) item("server-fragment-sub") {
                TrafficCard("Фрагментирование профиля") {
                    TrafficToggle(
                        "Использовать параметры профиля",
                        if (subscription) "Если профиль задаёт фрагментирование, оно имеет приоритет над общими параметрами."
                        else target.fragmentSummary(draft),
                        advanced.useSubscriptionFragment,
                    ) { update { draft.copy(advanced = advanced.copy(useSubscriptionFragment = it)) } }
                }
            }
            item("server-routing") {
                TrafficCard("Анализ и маршрутизация") {
                    if (subscription) TrafficToggle(
                        "Анализ пакетов (Sniffing)", "Правила по доменам могут требовать анализ пакетов.", core.sniffing,
                    ) { update { draft.copy(core = core.copy(sniffing = it)) } }
                    val required = target.requiredSniffing
                    if (required != null) {
                        ProfileValue("Только для маршрутизации", required.joinToString(", ").uppercase())
                        TrafficCaption("Набор протоколов определён профилем или правилами маршрутизации.")
                    } else if (core.sniffing) {
                        TrafficToggle("Распознавать HTTP", "Определять домен по заголовку Host", advanced.sniffHttp) {
                            update { draft.copy(advanced = advanced.copy(sniffHttp = it)) }
                        }
                        TrafficToggle("Распознавать TLS", "Определять домен по SNI", advanced.sniffTls) {
                            update { draft.copy(advanced = advanced.copy(sniffTls = it)) }
                        }
                        TrafficToggle("Распознавать QUIC", "Определять домен в QUIC", advanced.sniffQuic) {
                            update { draft.copy(advanced = advanced.copy(sniffQuic = it)) }
                        }
                    } else if (!subscription) {
                        TrafficCaption("Анализ пакетов выключен. Включить его можно в настройках подписки.")
                    }
                }
            }
            item("server-policy") {
                TrafficCard("Политика соединений Xray") {
                    TrafficOptionalNumber(
                        "Время рукопожатия", policy.handshake, "Секунды. Пусто — значение ядра.",
                        1..XrayConnectionPolicy.MAX_SECONDS,
                    ) { update { draft.copy(advanced = advanced.copy(policy = policy.copy(handshake = it))) } }
                    TrafficValue(
                        "Время простоя", policy.connectionIdle.toString(), "Секунды до закрытия неактивного соединения.",
                        validate = { it.toIntOrNull()?.let { n -> n in 1..XrayConnectionPolicy.MAX_SECONDS } == true },
                    ) { update { draft.copy(advanced = advanced.copy(policy = policy.copy(connectionIdle = it.toInt()))) } }
                    TrafficOptionalNumber(
                        "Тайм-аут только передачи", policy.uplinkOnly, "После закрытия направления приёма. Секунды.",
                        1..XrayConnectionPolicy.MAX_SECONDS,
                    ) { update { draft.copy(advanced = advanced.copy(policy = policy.copy(uplinkOnly = it))) } }
                    TrafficOptionalNumber(
                        "Тайм-аут только приёма", policy.downlinkOnly, "После закрытия направления передачи. Секунды.",
                        1..XrayConnectionPolicy.MAX_SECONDS,
                    ) { update { draft.copy(advanced = advanced.copy(policy = policy.copy(downlinkOnly = it))) } }
                    TrafficOptionalNumber(
                        "Буфер соединения", policy.bufferKib, "КиБ. Пусто — значение ядра; 0 отключает буфер.",
                        0..XrayConnectionPolicy.MAX_BUFFER_KIB,
                    ) { update { draft.copy(advanced = advanced.copy(policy = policy.copy(bufferKib = it))) } }
                }
            }
            if (target.transport == VlessTransport.GRPC && primary != null) item("server-grpc") {
                val imported = primary.grpc ?: GrpcSettings()
                val grpc = advanced.grpcFor(imported, primary = true)
                TrafficCard("Транспорт gRPC") {
                    TrafficToggle(
                        "Переопределить настройки gRPC",
                        "Заменяет параметры основного gRPC-узла. Если параметры не совпадут с сервером, подключение может не работать.",
                        advanced.grpcOverride,
                    ) { update { draft.copy(advanced = advanced.copy(grpcOverride = it)) } }
                    TrafficValue(
                        "Имя сервиса", grpc.serviceName, "Имя должно совпадать с настройкой сервера.",
                        advanced.grpcOverride, validate = XrayAdvancedOptions::validService, maxLength = 256,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(serviceName = it))) } }
                    TrafficValue(
                        "Authority", primary.editableName(grpc.authority), "Имя сервера или имя с портом. Пусто — автоматически.",
                        advanced.grpcOverride,
                        fallback = "Автоматически",
                        display = primary.visibleName(grpc.authority),
                        validate = { it.isEmpty() || SubscriptionParser.normalizeHttpAuthority(it) != null },
                        maxLength = 256,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(authority = it))) } }
                    TrafficChoice(
                        "Режим gRPC", if (grpc.multiMode) "multi" else "gun",
                        mapOf("gun" to "gun", "multi" to "multi"), advanced.grpcOverride,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(multiMode = it == "multi"))) } }
                    TrafficGrpcNumber(
                        "Интервал keepalive", grpc.idleTimeout, "Секунды. 0 — значение ядра.", advanced.grpcOverride,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(idleTimeout = it))) } }
                    TrafficGrpcNumber(
                        "Тайм-аут keepalive", grpc.healthCheckTimeout, "Секунды ожидания ответа. 0 — значение ядра.",
                        advanced.grpcOverride,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(healthCheckTimeout = it))) } }
                    TrafficToggle(
                        "Keepalive без активных потоков", "Разрешить проверку соединения, когда нет активных потоков.",
                        grpc.permitWithoutStream, advanced.grpcOverride,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(permitWithoutStream = it))) } }
                    TrafficGrpcNumber(
                        "Начальное окно HTTP/2", grpc.initialWindowSize, "Байты. 0 — значение ядра.",
                        advanced.grpcOverride,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(initialWindowSize = it))) } }
                    TrafficValue(
                        "User-Agent gRPC", grpc.userAgent, "Пусто — значение ядра.", advanced.grpcOverride,
                        validate = XrayAdvancedOptions::validUserAgent, maxLength = 256,
                    ) { update { draft.copy(advanced = advanced.copy(grpc = grpc.copy(userAgent = it))) } }
                }
            }
            if (target.transport == VlessTransport.MKCP) item("server-mkcp") {
                val mkcp = advanced.mkcp
                val imported = primary?.mkcp ?: MkcpSettings()
                TrafficCard(
                    "Транспорт mKCP",
                    "Пустые поля наследуют профиль. Настройки применяются к основному узлу mKCP.",
                ) {
                    TrafficOptionalNumber("MTU mKCP", mkcp.mtu, "Максимальный размер пакета в байтах.", MkcpSettings.MTU, imported.mtu) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(mtu = it))) }
                    }
                    TrafficOptionalNumber("Интервал mKCP (TTI)", mkcp.tti, "Миллисекунды.", MkcpSettings.TTI, imported.tti) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(tti = it))) }
                    }
                    TrafficOptionalNumber("Лимит передачи mKCP", mkcp.uplinkCapacity, "МиБ/с.", MkcpSettings.CAPACITY, imported.uplinkCapacity) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(uplinkCapacity = it))) }
                    }
                    TrafficOptionalNumber("Лимит приёма mKCP", mkcp.downlinkCapacity, "МиБ/с.", MkcpSettings.CAPACITY, imported.downlinkCapacity) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(downlinkCapacity = it))) }
                    }
                    TrafficOptionalNumber("Множитель окна mKCP", mkcp.cwndMultiplier, "Целое число.", MkcpSettings.CWND, imported.cwndMultiplier) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(cwndMultiplier = it))) }
                    }
                    TrafficOptionalNumber(
                        "Максимальное окно отправки mKCP", mkcp.maxSendingWindow,
                        "Байты; не меньше MTU.", MkcpSettings.WINDOW, imported.maxSendingWindow,
                    ) { update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(maxSendingWindow = it))) } }
                }
            }
            if (target.transport == VlessTransport.XHTTP) item("server-xhttp") {
                val source = remember(target) { target.xhttp(XrayAdvancedOptions()) }
                val imported = source.forMode(advanced.xhttp.mode.ifEmpty { source.mode })
                val packetUp = imported.mode == "packet-up"
                TrafficCard(
                    "Транспорт XHTTP",
                    "Очистите поле, чтобы вернуть значение профиля. Переопределения действуют только на основном узле.",
                ) {
                    TrafficChoice(
                        "Режим XHTTP", advanced.xhttp.mode,
                        mapOf("" to inheritedLabel(source.mode),
                            "auto" to "auto", "packet-up" to "packet-up",
                            "stream-up" to "stream-up", "stream-one" to "stream-one"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.forMode(it))) } }
                    XhttpValue(
                        "Паддинг: байты", advanced.xhttp.xPaddingBytes, imported.xPaddingBytes,
                        "Диапазон вида 100-1000 или число.",
                        { XhttpSettings.validRange(it, 1, 1_048_576) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingBytes = it))) } }
                    XhttpTriState(
                        "Паддинг: обфускация", advanced.xhttp.xPaddingObfsMode, imported.xPaddingObfsMode,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingObfsMode = it))) } }
                    XhttpValue("Паддинг: ключ", advanced.xhttp.xPaddingKey, imported.xPaddingKey) {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingKey = it))) }
                    }
                    XhttpValue("Паддинг: заголовок", advanced.xhttp.xPaddingHeader, imported.xPaddingHeader) {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingHeader = it))) }
                    }
                    TrafficChoice(
                        "Паддинг: размещение", advanced.xhttp.xPaddingPlacement,
                        mapOf("" to inheritedLabel(imported.xPaddingPlacement), "queryInHeader" to "queryInHeader", "query" to "query",
                            "header" to "header", "cookie" to "cookie"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingPlacement = it))) } }
                    TrafficChoice(
                        "Паддинг: метод", advanced.xhttp.xPaddingMethod,
                        mapOf("" to inheritedLabel(imported.xPaddingMethod), "repeat-x" to "repeat-x", "tokenish" to "tokenish"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingMethod = it))) } }
                    TrafficChoice(
                        "Метод uplink-запроса", advanced.xhttp.uplinkHttpMethod,
                        buildMap {
                            put("", inheritedLabel(imported.uplinkHttpMethod))
                            put("POST", "POST")
                            if (packetUp) put("GET", "GET")
                        }, enabled = true,
                    ) { method ->
                        update {
                            val mode = if (method == "GET") "packet-up" else advanced.xhttp.mode
                            draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(mode = mode, uplinkHttpMethod = method)))
                        }
                    }
                    TrafficChoice(
                        "Размещение Session ID", advanced.xhttp.sessionIdPlacement,
                        mapOf("" to inheritedLabel(imported.sessionIdPlacement), "path" to "path", "cookie" to "cookie",
                            "header" to "header", "query" to "query"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(sessionIdPlacement = it))) } }
                    XhttpValue("Ключ Session ID", advanced.xhttp.sessionIdKey, imported.sessionIdKey) {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(sessionIdKey = it))) }
                    }
                    TrafficChoice(
                        "Размещение Sequence", advanced.xhttp.seqPlacement,
                        mapOf("" to inheritedLabel(imported.seqPlacement), "path" to "path", "cookie" to "cookie",
                            "header" to "header", "query" to "query"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(seqPlacement = it))) } }
                    XhttpValue("Ключ Sequence", advanced.xhttp.seqKey, imported.seqKey) {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(seqKey = it))) }
                    }
                    TrafficChoice(
                        "Размещение uplink-данных", advanced.xhttp.uplinkDataPlacement,
                        buildMap {
                            put("", inheritedLabel(imported.uplinkDataPlacement))
                            put("auto", "auto")
                            put("body", "body")
                            if (packetUp) {
                                put("cookie", "cookie")
                                put("header", "header")
                            }
                        }, enabled = true,
                    ) { placement ->
                        update {
                            val mode = if (placement == "header" || placement == "cookie") "packet-up" else advanced.xhttp.mode
                            draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(mode = mode, uplinkDataPlacement = placement)))
                        }
                    }
                    XhttpValue("Ключ uplink-данных", advanced.xhttp.uplinkDataKey, imported.uplinkDataKey) {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(uplinkDataKey = it))) }
                    }
                    XhttpValue(
                        "Размер uplink-чанка", advanced.xhttp.uplinkChunkSize, imported.uplinkChunkSize,
                        "Диапазон или число в байтах.",
                        { XhttpSettings.validRange(it, 1, 1_048_576) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(uplinkChunkSize = it))) } }
                    XhttpTriState(
                        "Без gRPC-заголовка", advanced.xhttp.noGrpcHeader, imported.noGrpcHeader,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(noGrpcHeader = it))) } }
                    XhttpTriState(
                        "Без SSE-заголовка", advanced.xhttp.noSseHeader, imported.noSseHeader,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(noSseHeader = it))) } }
                    XhttpValue(
                        "Максимум в одном POST", advanced.xhttp.scMaxEachPostBytes, imported.scMaxEachPostBytes,
                        "Диапазон или число в байтах.",
                        { XhttpSettings.validRange(it, 1, 1_048_576) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scMaxEachPostBytes = it))) } }
                    XhttpValue(
                        "Интервал между POST", advanced.xhttp.scMinPostsIntervalMs, imported.scMinPostsIntervalMs,
                        "Диапазон или число в миллисекундах.",
                        { XhttpSettings.validRange(it, 1, 60_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scMinPostsIntervalMs = it))) } }
                    XhttpValue(
                        "Буфер POST", advanced.xhttp.scMaxBufferedPosts?.toString().orEmpty(), imported.scMaxBufferedPosts,
                        "Количество постов.",
                        { it.isEmpty() || it.toLongOrNull()?.let { n -> n in 1..1_000_000 } == true },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scMaxBufferedPosts = it.toLongOrNull()))) } }
                    XhttpValue(
                        "Время stream-up", advanced.xhttp.scStreamUpServerSecs, imported.scStreamUpServerSecs,
                        "Диапазон или число в секундах.",
                        { XhttpSettings.validRange(it, 1, 86_400) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scStreamUpServerSecs = it))) } }
                }
            }
            if (target.transport == VlessTransport.XHTTP) item("server-xmux") {
                val xmux = remember(target) { target.xhttp(XrayAdvancedOptions()).xmux }
                val custom = advanced.xhttp.xmux
                TrafficCard("Мультиплексирование XHTTP (xmux)") {
                    XhttpValue(
                        "maxConcurrency", custom.maxConcurrency, xmux.maxConcurrency.takeIf { custom.maxConnections.isEmpty() },
                        "Диапазон или число. Нельзя задавать вместе с maxConnections.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(
                        xmux = custom.copy(maxConcurrency = it, maxConnections = if (it.isEmpty()) custom.maxConnections else ""),
                    ))) } }
                    XhttpValue(
                        "maxConnections", custom.maxConnections, xmux.maxConnections.takeIf { custom.maxConcurrency.isEmpty() },
                        "Диапазон или число. Нельзя задавать вместе с maxConcurrency.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(
                        xmux = custom.copy(maxConnections = it, maxConcurrency = if (it.isEmpty()) custom.maxConcurrency else ""),
                    ))) } }
                    XhttpValue(
                        "cMaxReuseTimes", advanced.xhttp.xmux.cMaxReuseTimes, xmux.cMaxReuseTimes,
                        "Диапазон или число.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(cMaxReuseTimes = it)))) } }
                    XhttpValue(
                        "hMaxRequestTimes", advanced.xhttp.xmux.hMaxRequestTimes, xmux.hMaxRequestTimes,
                        "Диапазон или число.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(hMaxRequestTimes = it)))) } }
                    XhttpValue(
                        "hMaxReusableSecs", advanced.xhttp.xmux.hMaxReusableSecs, xmux.hMaxReusableSecs,
                        "Диапазон или число в секундах.",
                        { XhttpSettings.validRange(it, 1, 86_400) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(hMaxReusableSecs = it)))) } }
                    XhttpValue(
                        "hKeepAlivePeriod", advanced.xhttp.xmux.hKeepAlivePeriod?.toString().orEmpty(), xmux.hKeepAlivePeriod,
                        "Секунды; 0 — без периодических проверок.",
                        { it.isEmpty() || it.toLongOrNull()?.let { n -> n in 0..86_400 } == true },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(hKeepAlivePeriod = it.toLongOrNull())))) } }
                }
            }
            if (target.transport == VlessTransport.WEBSOCKET) item("server-websocket") {
                TrafficCard("Транспорт WebSocket") {
                    TrafficOptionalNumber(
                        "Интервал WebSocket Ping", advanced.webSocketHeartbeatOverride,
                        "Секунды. 0 — без Ping. Очистите поле для сброса.",
                        0..MAX_WEB_SOCKET_HEARTBEAT_SECONDS, primary?.webSocketHeartbeatSeconds,
                    ) { update { draft.copy(advanced = advanced.copy(webSocketHeartbeatOverride = it)) } }
                }
            }
            if (target.transport == VlessTransport.HTTP_UPGRADE && primary != null) item("server-httpupgrade") {
                TrafficCard("Транспорт HTTPUpgrade") {
                    TrafficValue(
                        "Host HTTPUpgrade", primary.editableName(advanced.httpUpgradeHost),
                        "Имя сервера или имя с портом. Очистите поле для сброса.",
                        fallback = inheritedLabel(primary.visibleName(primary.transportHost.ifEmpty { primary.serverName })),
                        display = advanced.httpUpgradeHost.takeIf { it.isNotEmpty() }?.let(primary::visibleName),
                        validate = XrayAdvancedOptions::validHttpUpgradeHost, maxLength = 260,
                    ) { update { draft.copy(advanced = advanced.copy(httpUpgradeHost = it)) } }
                    TrafficValue(
                        "Путь HTTPUpgrade", advanced.httpUpgradePath,
                        "Путь начинается с /. Очистите поле для сброса.",
                        fallback = inheritedLabel(visiblePath(primary.transportPath)),
                        display = advanced.httpUpgradePath.takeIf { it.isNotEmpty() }?.let(::visiblePath),
                        validate = XrayAdvancedOptions::validHttpUpgradePath, maxLength = 8192,
                    ) { update { draft.copy(advanced = advanced.copy(httpUpgradePath = it)) } }
                }
            }
            if (target.transport == VlessTransport.WEBSOCKET || target.transport == VlessTransport.HTTP_UPGRADE) item("server-early-data") {
                val path = advanced.httpUpgradePath.takeIf { target.transport == VlessTransport.HTTP_UPGRADE && it.isNotEmpty() }
                    ?: primary?.transportPath.orEmpty()
                val fixed = earlyDataIn(path)
                TrafficCard("Early Data") {
                    if (fixed != null) ProfileValue("Параметр ed в пути", fixed)
                    else TrafficValue(
                        "Размер данных", advanced.httpUpgradeEarlyData.toString(),
                        "Байты в параметре ed. 0 — выключено. Сервер должен поддерживать Early Data.",
                        validate = { it.toIntOrNull()?.let { n -> n in 0..65_535 } == true },
                    ) { update { draft.copy(advanced = advanced.copy(httpUpgradeEarlyData = it.toInt())) } }
                }
            }
        }
        if ((showGlobal && showPro) || subscription) {
            item("global-mux") {
                TrafficCard("Мультиплексирование") {
                    TrafficToggle(
                        "Использовать Mux / XUDP",
                        "Объединяет соединения. На нестабильной сети может ухудшить работу; TCP Mux несовместим с Vision.",
                        core.muxEnabled,
                    ) { update { draft.copy(core = core.copy(muxEnabled = it)) } }
                    TrafficChoice(
                        "TCP Mux", if (core.muxTcp < 0) "-1" else "128",
                        mapOf("-1" to "Выключен", "128" to "128 потоков (значение текущего ядра)"), core.muxEnabled,
                    ) { update { draft.copy(core = core.copy(muxTcp = it.toInt())) } }
                    TrafficValue(
                        "XUDP-соединения", core.muxXudp.toString(),
                        "От −1 до 1024; −1 и 0 отключают XUDP.", core.muxEnabled,
                        validate = { it.toIntOrNull()?.let { n -> n in -1..1024 } == true },
                    ) { update { draft.copy(core = core.copy(muxXudp = it.toInt())) } }
                    TrafficToggle(
                        "UDP через XUDP",
                        "Один мультиплексированный канал для DNS и UDP вместо отдельного TCP+REALITY на каждый запрос. " +
                            "Сервер должен поддерживать XUDP; при проблемах с DNS выключи. Несовместимо с включённым Mux выше.",
                        core.udpMux,
                        enabled = !core.muxEnabled,
                    ) { update { draft.copy(core = core.copy(udpMux = it)) } }
                    TrafficChoice(
                        "UDP/443 (в том числе QUIC)", core.udp443,
                        mapOf("reject" to "Блокировать", "allow" to "Через Mux", "skip" to "Через VLESS без Mux"),
                        core.muxEnabled,
                    ) { update { draft.copy(core = core.copy(udp443 = it)) } }
                }
            }
            if (showGlobal) item("global-experiment") {
                TrafficCard("Эксперимент: старт соединений") {
                    TrafficToggle(
                        "ICMP для отклонённого UDP/443",
                        "При Vision и политике «Блокировать» возвращает ICMP port unreachable для UDP/443 по IPv4. " +
                            "Приложение быстрее переходит с QUIC на TCP и не ждёт несколько секунд; реакция зависит от приложения.",
                        core.icmpUdp443,
                        enabled = core.udp443 == "reject",
                    ) { update { draft.copy(core = core.copy(icmpUdp443 = it)) } }
                    TrafficToggle(
                        "Быстрый бюджет диала",
                        "Для VLESS: 3 попытки вместо 5. Стандартное TCP-подключение — до 6 с вместо 16 с. " +
                            "Для RAW/TCP эти 6 с включают рукопожатие TLS или REALITY.",
                        core.fastDialBudget,
                    ) { update { draft.copy(core = core.copy(fastDialBudget = it)) } }
                    TrafficToggle(
                        "Подпитывать пул прогрева",
                        "В первые 60 секунд пополняет пул по запросу, даже если прогрев не удался. " +
                            "Если готовых сокетов нет, приложение подключается обычным способом.",
                        core.warmRefill,
                        enabled = core.warmTelegramOnConnect,
                    ) { update { draft.copy(core = core.copy(warmRefill = it)) } }
                    TrafficToggle(
                        "Прогреть медиа-приложения",
                        "Добавляет YouTube, Chrome, Firefox, Brave и Samsung Internet в те же тёплые сокеты. " +
                            "Первый TCP после отказа QUIC не платит полное рукопожатие.",
                        core.warmMedia,
                        enabled = core.warmTelegramOnConnect,
                    ) { update { draft.copy(core = core.copy(warmMedia = it)) } }
                    TrafficToggle(
                        "Быстрое открытие TCP (Fast Open)",
                        "Может сэкономить один сетевой обмен при наличии сохранённого cookie и поддержки сервером. " +
                            "Только прямой TCP к узлу, без фрагментирования. Для сравнения сохрани и переподключись.",
                        core.fastTcpHandshake,
                    ) { update { draft.copy(core = core.copy(fastTcpHandshake = it)) } }
                    TrafficCaption(
                        "С Vision/REALITY выигрыша нет: при включённой опции успешных TFO в /proc/net/netstat " +
                            "не появляется, а соединение всё равно платит полный SYN-обмен. Hray применяет опцию " +
                            "только к узлам без Vision.",
                    )
                }
            }
            if (showGlobal || target.directTcp) item("global-fragment") {
                TrafficCard("Фрагментирование") {
                    TrafficToggle(
                        "Фрагментировать исходящий TCP", "Разбивает запись к VPN-серверу на части. Дополнительные задержки могут замедлить подключение.",
                        core.fragmentEnabled,
                    ) { update { draft.copy(core = core.copy(fragmentEnabled = it)) } }
                    TrafficValue("Фрагментируемые записи", core.fragmentPackets, "Например tlshello или 1-3.", core.fragmentEnabled) {
                        update { draft.copy(core = core.copy(fragmentPackets = it)) }
                    }
                    TrafficValue("Длина фрагмента", core.fragmentLength, "В байтах. Например 10-30.", core.fragmentEnabled) {
                        update { draft.copy(core = core.copy(fragmentLength = it)) }
                    }
                    TrafficValue(
                        "Интервал между фрагментами", core.fragmentInterval, "В миллисекундах. Например 0-0.", core.fragmentEnabled,
                    ) { update { draft.copy(core = core.copy(fragmentInterval = it)) } }
                    TrafficValue(
                        "Лимит фрагментов", core.fragmentMaxSplit,
                        "Число или диапазон от 1 до 128. Профиль JSON+ может задавать собственные параметры.", core.fragmentEnabled,
                    ) { update { draft.copy(core = core.copy(fragmentMaxSplit = it)) } }
                }
            }
            if (showGlobal) item("global-vpn") {
                TrafficCard("VPN-интерфейс") {
                    TrafficCaption(
                        "Размер пакета внутри туннеля в байтах. Меньше — устойчивее на плохой сети, больше — меньше накладных расходов.",
                    )
                    HapticScrubber(
                        label = "MTU",
                        value = vpn.mtu,
                        values = MTU_TICKS,
                        defaultValue = defaultMtu,
                        onValueChange = { mtu -> update { draft.copy(vpn = vpn.copy(mtu = mtu)) } },
                        manualRange = 1280..9000,
                    )
                    TrafficCaption(
                        "По умолчанию $defaultMtu. При подключении значение ограничивается MTU underlay минус 100 байт: " +
                            "пакеты больше пути всё равно фрагментируются, а крупные датаграммы ломают UDP/QUIC.",
                    )
                    TrafficValue("IPv4-адрес VPN-интерфейса", vpn.address, "Локальный адрес виртуального интерфейса.") {
                        update { draft.copy(vpn = vpn.copy(address = it)) }
                    }
                }
            }
            if (showGlobal || target.directTcp) item("global-keepalive") {
                TrafficCard("TCP keepalive", "Свайп по линейке, двойной тап возвращает значение по умолчанию. «−1» выключает keepalive.") {
                    HapticScrubber(
                        label = "Пауза до первого keepalive",
                        value = core.tcpKeepAliveIdle,
                        values = KEEPALIVE_TICKS,
                        defaultValue = 0,
                        onValueChange = { idle ->
                            update {
                                draft.copy(core = core.copy(
                                    tcpKeepAliveIdle = idle,
                                    tcpKeepAliveInterval = pairedKeepAlive(idle, core.tcpKeepAliveInterval),
                                ))
                            }
                        },
                        formatValue = ::keepAliveLabel,
                        manualRange = KEEPALIVE_RANGE,
                    )
                    HapticScrubber(
                        label = "Интервал keepalive",
                        value = core.tcpKeepAliveInterval,
                        values = KEEPALIVE_TICKS,
                        defaultValue = 0,
                        onValueChange = { interval ->
                            update {
                                draft.copy(core = core.copy(
                                    tcpKeepAliveInterval = interval,
                                    tcpKeepAliveIdle = pairedKeepAlive(interval, core.tcpKeepAliveIdle),
                                ))
                            }
                        },
                        formatValue = ::keepAliveLabel,
                        manualRange = KEEPALIVE_RANGE,
                    )
                    TrafficCaption(
                        "0 — тихий режим Hray: первая проверка через 120 с, затем раз в 60 с (реже Chrome-профиля Xray). Меньше 60 с быстрее замечает обрыв, но расходует батарею; «−1» выключает keepalive.",
                    )
                }
            }
            if (showGlobal || target.tcp) item("global-user-timeout") {
                TrafficCard(
                    "TCP-таймаут соединения",
                    "Через сколько ядро закроет соединение, если отправленные данные не подтверждаются. Двойной тап возвращает значение по умолчанию.",
                ) {
                    HapticScrubber(
                        label = "Ожидание подтверждения TCP",
                        value = core.tcpUserTimeoutMs,
                        values = USER_TIMEOUT_TICKS,
                        defaultValue = 0,
                        onValueChange = { ms -> update { draft.copy(core = core.copy(tcpUserTimeoutMs = ms)) } },
                        formatValue = ::userTimeoutLabel,
                        manualRange = 0..600_000,
                    )
                    TrafficCaption(
                        "0 — автоматически: 8 с для Chimera и системное значение для остальных соединений. " +
                            "8–10 с быстрее освобождают зависшее соединение, " +
                            "но могут прервать очень медленную передачу.",
                    )
                }
            }
            if (showGlobal) item("global-uplink-pacing") {
                TrafficCard("Ограничение отдачи · эксперимент") {
                    TrafficValue(
                        "Суммарная отдача TCP", core.tcpUplinkKibPerSecond.toString(),
                        "КиБ/с для всего TCP через VPN, включая прямые маршруты внутри туннеля. " +
                            "Запас полосы может снизить задержку при загрузке файлов. " +
                            "0 — выключено; иначе 32–32768. Действует после переподключения.",
                        validate = { it.toIntOrNull()?.let { n -> n == 0 || n in 32..32_768 } == true },
                    ) { update { draft.copy(core = core.copy(tcpUplinkKibPerSecond = it.toInt())) } }
                }
            }
        }
        if (showGlobal) editError?.let { message ->
            item("settings-error") { Text(message, color = MaterialTheme.colorScheme.error) }
        }
        if (showGlobal && showPro) {
            item("global-dns") {
                TrafficCard("DNS") {
                    TrafficToggle(
                        "Домен только для маршрутизации", "Не заменять исходный IP назначения найденным доменом.",
                        core.routeOnly, core.sniffing,
                    ) { update { draft.copy(core = core.copy(routeOnly = it)) } }
                    TrafficDnsPicker(
                        "VPN DNS", vpn.dns, "IPv4-адрес системного DNS внутри туннеля.",
                    ) { update { draft.copy(vpn = vpn.copy(dns = it)) } }
                    TrafficToggle(
                        "Встроенный DNS Xray",
                        "Перехватывает A/AAAA к адресу VPN DNS и резолвит их по TCP через VLESS. Другие типы записей и Private DNS приложений не перехватываются.",
                        dns.enabled,
                    ) { update { draft.copy(dns = dns.copy(enabled = it)) } }
                    TrafficDnsPicker(
                        "Удалённый DNS", dns.upstream, "IPv4-адрес резолвера. Запросы идут по TCP через VLESS.",
                        dns.enabled,
                    ) { update { draft.copy(dns = dns.copy(upstream = it)) } }
                    TrafficValue(
                        "Порт удалённого DNS", dns.port.toString(), "Порт резолвера для TCP; приложения по-прежнему используют порт 53.",
                        dns.enabled,
                        validate = { it.toIntOrNull()?.let { n -> n in 1..65535 } == true },
                    ) { update { draft.copy(dns = dns.copy(port = it.toInt())) } }
                    TrafficChoice(
                        "Тип DNS-запросов", dns.queryStrategy.wireName,
                        DnsQueryStrategy.entries.associate { it.wireName to it.label }, dns.enabled,
                    ) { name ->
                        update { draft.copy(dns = dns.copy(queryStrategy = DnsQueryStrategy.entries.first { it.wireName == name })) }
                    }
                    TrafficToggle("DNS-кэш", "Хранить ответы встроенного резолвера Xray.", dns.cache, dns.enabled) {
                        update { draft.copy(dns = dns.copy(cache = it)) }
                    }
                    TrafficToggle(
                        "Разрешить просроченные записи", "Использовать просроченный кэш, пока Xray обновляет ответ.",
                        dns.serveStale, dns.enabled && dns.cache,
                    ) { update { draft.copy(dns = dns.copy(serveStale = it)) } }
                    HapticScrubber(
                        label = "Срок хранения просроченных записей (с)",
                        value = dns.staleTtl,
                        values = STALE_TTL_TICKS,
                        defaultValue = 0,
                        onValueChange = { ttl -> update { draft.copy(dns = dns.copy(staleTtl = ttl)) } },
                        enabled = dns.enabled && dns.cache && dns.serveStale,
                        formatValue = ::staleTtlLabel,
                        manualRange = 0..86_400,
                    )
                }
            }
        }
        if (target != null || showPro) item("settings-reset") {
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = { reset = true }) { Text("По умолчанию") }
            }
        }
    }
    if (!showGlobal && editError != null) HrayAlertDialog(
        onDismissRequest = { editError = null },
        title = { Text("Не удалось применить") },
        text = { Text(editError.orEmpty()) },
        confirmButton = { TextButton(onClick = { editError = null }) { Text("Закрыть") } },
    )
    if (reset) HrayAlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("Восстановить настройки?") },
        text = {
            Text(when {
                subscription -> "Сбросить настройки этой подписки до общих настроек приложения? Настройки отдельных серверов сохранятся."
                primary != null -> "Сбросить настройки этого сервера до значений подписки и профиля?"
                else -> "При следующем подключении будут использованы параметры по умолчанию."
            })
        },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Отмена") } },
        confirmButton = {
            TextButton(onClick = { draft = defaults; save(defaults); editError = null; reset = false }) { Text("Сбросить") }
        },
    )
}

private val MTU_TICKS = listOf(1280, 1360, 1400, 1450, 1500, 1600, 1700, 1800, 1900, 2000, 2100)
private val KEEPALIVE_RANGE = -1..32767
private val KEEPALIVE_TICKS = listOf(-1, 0, 30, 60, 90, 120)
private val USER_TIMEOUT_TICKS = listOf(0, 3_000, 5_000, 8_000, 10_000, 15_000, 20_000, 30_000, 60_000)
private val STALE_TTL_TICKS = listOf(0, 30, 60, 120, 300, 600, 1800, 3600, 21_600, 43_200, 86_400)

/**
 * Xray rejects "disabled" for one direction and a custom value for the other.
 * Keep the pair consistent while still accepting the exact edited number.
 */
private fun pairedKeepAlive(value: Int, peer: Int): Int = when {
    value == -1 -> -1
    peer == -1 -> 0
    else -> peer
}

private fun staleTtlLabel(value: Int): String = when {
    value == 0 -> "Авто"
    value < 60 -> "$value с"
    value % 3600 == 0 -> "${value / 3600} ч"
    value % 60 == 0 -> "${value / 60} мин"
    else -> "$value с"
}

private fun keepAliveLabel(value: Int): String = when (value) {
    -1 -> "выключено"
    0 -> "по умолчанию"
    else -> "$value с"
}

private fun userTimeoutLabel(value: Int): String = when {
    value == 0 -> "авто"
    value % 1000 == 0 -> "${value / 1000} с"
    else -> "$value мс"
}

private fun fingerprintChoices(reality: Boolean, imported: String?): Map<String, String> = buildMap {
    put("", if (imported == null) "Отдельно для каждого профиля" else inheritedLabel(imported))
    SubscriptionParser.fingerprints.filter { SubscriptionParser.validFingerprint(it, reality) }.forEach {
        put(it, if (it == "yandex") "Яндекс Браузер" else it)
    }
}

@Composable
private fun TrafficOptionalNumber(
    title: String, value: Int?, hint: String, range: IntRange, inherited: Int? = null, change: (Int?) -> Unit,
) {
    TrafficValue(title, value?.toString().orEmpty(), hint,
        fallback = inheritedLabel(inherited),
        validate = { it.isEmpty() || it.toIntOrNull()?.let(range::contains) == true }) { change(it.toIntOrNull()) }
}

@Composable
private fun TrafficGrpcNumber(title: String, value: Int, hint: String, enabled: Boolean, change: (Int) -> Unit) {
    TrafficValue(title, value.toString(), hint, enabled = enabled,
        display = if (value == 0) CORE_DEFAULT else null,
        validate = { it.toIntOrNull()?.let { n -> n >= 0 } == true }) { change(it.toInt()) }
}


@Composable
private fun XhttpValue(
    title: String, value: String, inherited: Any?, explanation: String = "",
    validate: (String) -> Boolean = { it.isBlank() || it.all { char -> char in '!'..'~' } }, change: (String) -> Unit,
) {
    TrafficValue(title, value, "$explanation Очистите поле для сброса.".trim(), validate = validate, maxLength = 128,
        fallback = inheritedLabel(inherited), change = change)
}

@Composable
private fun XhttpTriState(title: String, value: Boolean?, inherited: Boolean?, change: (Boolean?) -> Unit) {
    TrafficChoice(title, value?.toString().orEmpty(),
        mapOf("" to inheritedLabel(inherited), "true" to "Включено", "false" to "Выключено"), enabled = true) {
        change(if (it.isEmpty()) null else it.toBooleanStrict())
    }
}

@Composable
private fun ProfileValue(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(
            value, Modifier.weight(1f), textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrafficCaption(text: String) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    )
}

@Composable
private fun TrafficCard(
    title: String,
    subtitle: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title.uppercase(),
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (subtitle != null) Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                )
            }
            content()
        }
    }
}

@Composable
private fun NetworkPresetCards(active: NetworkPreset, onSelect: (NetworkPreset) -> Unit) {
    val haptics = LocalHapticFeedback.current
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NetworkPreset.entries.filter { it.selectable }.forEach { preset ->
            val selected = preset == active
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(16.dp))
                    .background(if (selected) colors.primary.copy(alpha = 0.12f) else colors.surfaceContainerHigh)
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(),
                    ) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect(preset)
                    }
                    .padding(horizontal = 8.dp, vertical = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(preset.displayIcon, fontSize = 20.sp, lineHeight = 24.sp)
                Text(
                    preset.shortLabel,
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.Bold,
                        lineHeight = 14.sp,
                        letterSpacing = 0.sp,
                    ),
                    color = if (selected) colors.primary else colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val NetworkPreset.shortLabel: String
    get() = when (this) {
        NetworkPreset.BALANCED -> "Баланс"
        NetworkPreset.ANTI_TSPU -> "Анти-ТСПУ"
        NetworkPreset.MAX_SPEED -> "Скорость"
        NetworkPreset.CUSTOM -> label
    }

private val NetworkPreset.displayIcon: String
    get() = if (this == NetworkPreset.ANTI_TSPU) "🛡️" else icon

@Composable
private fun TrafficToggle(
    title: String,
    explanation: String,
    checked: Boolean,
    enabled: Boolean = true,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.sp,
                ),
            )
            Text(
                explanation,
                style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        GlassToggle(checked = checked, onCheckedChange = change, enabled = enabled)
    }
}

@Composable
private fun TrafficValue(
    title: String, value: String, explanation: String, enabled: Boolean = true, validate: (String) -> Boolean = { it.isNotBlank() },
    maxLength: Int = 120,
    fallback: String = CORE_DEFAULT,
    display: String? = null,
    change: (String) -> Unit,
) {
    var opened by remember { mutableStateOf(false) }
    var text by remember(value, opened) { mutableStateOf(value) }
    TrafficConfigRow(
        title = title,
        value = display ?: value.ifEmpty { fallback },
        enabled = enabled,
        onClick = { opened = true },
    )
    if (opened) HrayAlertDialog(
        onDismissRequest = { opened = false },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it.take(maxLength) }, singleLine = true,
                placeholder = { if (validate("")) Text(fallback) },
                supportingText = { Text(explanation) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
            )
        },
        dismissButton = { TextButton(onClick = { opened = false }) { Text("Отмена") } },
        confirmButton = {
            TextButton(enabled = validate(text.trim()), onClick = { change(text.trim()); opened = false }) { Text("Готово") }
        },
    )
}

private data class DnsProvider(val name: String, val address: String)

private val DNS_PROVIDERS = listOf(
    DnsProvider("Cloudflare", "1.1.1.1"),
    DnsProvider("Google", "8.8.8.8"),
    DnsProvider("Quad9", "9.9.9.9"),
    DnsProvider("AdGuard", "94.140.14.14"),
    DnsProvider("OpenDNS", "208.67.222.222"),
)

/** Same rules as TunnelService.parseUnicastIpv4: four octets, no leading zeros, unicast only. */
private fun validDnsIpv4(value: String): Boolean {
    val parts = value.trim().split('.')
    if (parts.size != 4) return false
    val octets = parts.map { part ->
        if (part.length !in 1..3 || (part.length > 1 && part.first() == '0')) return false
        if (!part.all { char -> char in '0'..'9' }) return false
        part.toInt().also { octet -> if (octet > 255) return false }
    }
    val first = octets[0]
    return first in 1..223 && first != 127 && !(first == 169 && octets[1] == 254)
}

private fun dnsProviderName(address: String): String? =
    DNS_PROVIDERS.firstOrNull { it.address == address }?.name

private fun dnsRowValue(value: String): String {
    val address = value.trim()
    if (address.isEmpty()) return "Не задан"
    return "${dnsProviderName(address) ?: "Свой адрес"} · $address"
}

/**
 * Provider picker for a DNS address. «Ввести вручную» reveals an IPv4 field;
 * the value is saved through [change] exactly like any other setting.
 */
@Composable
private fun TrafficDnsPicker(
    title: String,
    value: String,
    explanation: String,
    enabled: Boolean = true,
    change: (String) -> Unit,
) {
    var opened by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(false) }
    var text by remember(value, opened) { mutableStateOf(value) }
    val current = value.trim()
    val manualValid = validDnsIpv4(text)
    TrafficConfigRow(
        title = title,
        value = dnsRowValue(value),
        enabled = enabled,
        onClick = {
            manual = false
            opened = true
        },
    )
    if (opened) HrayAlertDialog(
        onDismissRequest = { opened = false },
        title = { Text(if (manual) "$title: свой адрес" else title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    explanation,
                    style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (manual) {
                    TextField(
                        value = text,
                        onValueChange = { text = it.take(15) },
                        singleLine = true,
                        isError = text.isNotEmpty() && !manualValid,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(letterSpacing = 0.sp),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        shape = RoundedCornerShape(14.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                            disabledIndicatorColor = Color.Transparent,
                            errorIndicatorColor = Color.Transparent,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        if (text.isNotEmpty() && !manualValid) "Нужен IPv4-адрес, например 77.88.8.8"
                        else "Например 77.88.8.8",
                        style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                        color = if (text.isNotEmpty() && !manualValid) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    DNS_PROVIDERS.forEach { provider ->
                        DnsProviderRow(
                            name = provider.name,
                            address = provider.address,
                            selected = provider.address == current,
                        ) {
                            opened = false
                            change(provider.address)
                        }
                    }
                    DnsProviderRow(
                        name = "Ввести вручную",
                        address = null,
                        selected = current.isNotEmpty() && dnsProviderName(current) == null,
                    ) {
                        text = value
                        manual = true
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { if (manual) manual = false else opened = false }) {
                Text(if (manual) "Назад" else "Отмена")
            }
        },
        confirmButton = {
            if (manual) TextButton(enabled = manualValid, onClick = {
                opened = false
                change(text.trim())
            }) { Text("Готово") }
        },
    )
}

@Composable
private fun DnsProviderRow(
    name: String,
    address: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.primary.copy(alpha = 0.12f) else colors.surfaceContainerHigh)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(),
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            name,
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp,
            ),
            color = if (selected) colors.primary else colors.onSurface,
        )
        if (address != null) Text(
            address,
            style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
            color = if (selected) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun TrafficChoice(
    title: String, value: String, choices: Map<String, String>, enabled: Boolean, change: (String) -> Unit,
) {
    var opened by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        TrafficConfigRow(
            title = title,
            value = choices[value].orEmpty(),
            enabled = enabled,
            onClick = { opened = true },
        )
        DropdownMenu(opened, { opened = false }) {
            choices.forEach { (key, label) ->
                DropdownMenuItem(text = { Text(label) }, onClick = { opened = false; change(key) })
            }
        }
    }
}

@Composable
private fun TrafficConfigRow(
    title: String,
    value: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            // The row is clipped for its ripple: keep the glyphs away from the corner arcs,
            // otherwise the first/last characters are shaved by the rounded card corners.
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(),
                role = Role.Button,
                onClick = onClick,
            )
            .alpha(if (enabled) 1f else 0.45f)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.sp,
                ),
            )
            Text(
                value,
                style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            "›",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}
