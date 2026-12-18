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
import androidx.compose.material3.AlertDialog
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
import dev.xrayvpn.profiles.MAX_WEB_SOCKET_HEARTBEAT_SECONDS
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.XhttpSettings
import dev.xrayvpn.profiles.MkcpSettings
import dev.xrayvpn.storage.TrafficSettings
import dev.xrayvpn.vpn.DnsQueryStrategy
import dev.xrayvpn.vpn.VpnInterfaceOptions
import dev.xrayvpn.vpn.XrayAdvancedOptions
import dev.xrayvpn.vpn.XrayConnectionPolicy

internal enum class TrafficSettingsMode { GLOBAL, SERVER }

@Composable
internal fun TrafficSettingsScreen(
    current: TrafficSettings,
    save: (TrafficSettings) -> Unit,
    mode: TrafficSettingsMode = TrafficSettingsMode.GLOBAL,
    // Host-owned preference (HomeModel.proMode). Default keeps the per-server page complete;
    // the global page hides Mux/XUDP/fragmentation/MTU/keepalive until the host passes true.
    proMode: Boolean = mode == TrafficSettingsMode.SERVER,
    header: (@Composable () -> Unit)? = null,
    networkPreset: NetworkPreset = activeNetworkPreset(current),
    onPresetSelected: (NetworkPreset) -> Unit = { save(it.applyTo(current)) },
    showChimeraOptions: Boolean = false,
) {
    var draft by remember(current) { mutableStateOf(current) }
    val showServer = mode == TrafficSettingsMode.SERVER
    val showGlobal = mode == TrafficSettingsMode.GLOBAL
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
    val grpc = advanced.grpc
    val mkcp = advanced.mkcp
    fun update(change: () -> TrafficSettings) {
        try {
            val next = change().also { it.core.validate() }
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
        if (showServer) {
            item("server-routing") {
                TrafficCard("Анализ и маршрутизация") {
                    TrafficToggle("Распознавать HTTP", SNIFF_HINT, advanced.sniffHttp, core.sniffing) {
                        update { draft.copy(advanced = advanced.copy(sniffHttp = it)) }
                    }
                    TrafficToggle("Распознавать TLS", SNIFF_HINT, advanced.sniffTls, core.sniffing) {
                        update { draft.copy(advanced = advanced.copy(sniffTls = it)) }
                    }
                    TrafficToggle("Распознавать QUIC", SNIFF_HINT, advanced.sniffQuic, core.sniffing) {
                        update { draft.copy(advanced = advanced.copy(sniffQuic = it)) }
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
            item("server-grpc") {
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
                        "Authority", grpc.authority, "Имя сервера или имя с портом. Пусто — автоматически.",
                        advanced.grpcOverride,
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
            item("server-mkcp") {
                TrafficCard(
                    "Транспорт mKCP",
                    "Пустые поля наследуют профиль. Настройки применяются к основному узлу mKCP.",
                ) {
                    TrafficOptionalNumber("MTU mKCP", mkcp.mtu, "Максимальный размер пакета в байтах.", MkcpSettings.MTU) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(mtu = it))) }
                    }
                    TrafficOptionalNumber("Интервал mKCP (TTI)", mkcp.tti, "Миллисекунды.", MkcpSettings.TTI) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(tti = it))) }
                    }
                    TrafficOptionalNumber("Лимит передачи mKCP", mkcp.uplinkCapacity, "МиБ/с.", MkcpSettings.CAPACITY) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(uplinkCapacity = it))) }
                    }
                    TrafficOptionalNumber("Лимит приёма mKCP", mkcp.downlinkCapacity, "МиБ/с.", MkcpSettings.CAPACITY) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(downlinkCapacity = it))) }
                    }
                    TrafficOptionalNumber("Множитель окна mKCP", mkcp.cwndMultiplier, "Целое число.", MkcpSettings.CWND) {
                        update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(cwndMultiplier = it))) }
                    }
                    TrafficOptionalNumber(
                        "Максимальное окно отправки mKCP", mkcp.maxSendingWindow,
                        "Байты; не меньше MTU.", MkcpSettings.WINDOW,
                    ) { update { draft.copy(advanced = advanced.copy(mkcp = mkcp.copy(maxSendingWindow = it))) } }
                }
            }
            item("server-xhttp") {
                TrafficCard(
                    "Транспорт XHTTP",
                    "Пустые значения наследуют настройки профиля. Переопределения применяются только к основному узлу.",
                ) {
                    TrafficChoice(
                        "Режим XHTTP", advanced.xhttp.mode,
                        mapOf("" to "Из профиля", "auto" to "auto", "packet-up" to "packet-up",
                            "stream-up" to "stream-up", "stream-one" to "stream-one"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(mode = it))) } }
                    XhttpValue(
                        "Паддинг: байты", advanced.xhttp.xPaddingBytes,
                        "Диапазон вида 100-1000 или число. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 1_048_576) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingBytes = it))) } }
                    XhttpTriState(
                        "Паддинг: обфускация", advanced.xhttp.xPaddingObfsMode,
                        "Маскировать размер паддинга.",
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingObfsMode = it))) } }
                    XhttpValue("Паддинг: ключ", advanced.xhttp.xPaddingKey, "Пусто — значение ядра.") {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingKey = it))) }
                    }
                    XhttpValue("Паддинг: заголовок", advanced.xhttp.xPaddingHeader, "Пусто — значение ядра.") {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingHeader = it))) }
                    }
                    TrafficChoice(
                        "Паддинг: размещение", advanced.xhttp.xPaddingPlacement,
                        mapOf("" to "Из профиля", "queryInHeader" to "queryInHeader", "query" to "query",
                            "header" to "header", "cookie" to "cookie"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingPlacement = it))) } }
                    TrafficChoice(
                        "Паддинг: метод", advanced.xhttp.xPaddingMethod,
                        mapOf("" to "Из профиля", "repeat-x" to "repeat-x", "tokenish" to "tokenish"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xPaddingMethod = it))) } }
                    TrafficChoice(
                        "Метод uplink-запроса", advanced.xhttp.uplinkHttpMethod,
                        mapOf("" to "Из профиля", "POST" to "POST", "GET" to "GET (только packet-up)"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(uplinkHttpMethod = it))) } }
                    TrafficChoice(
                        "Размещение Session ID", advanced.xhttp.sessionIdPlacement,
                        mapOf("" to "Из профиля", "path" to "path", "cookie" to "cookie",
                            "header" to "header", "query" to "query"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(sessionIdPlacement = it))) } }
                    XhttpValue("Ключ Session ID", advanced.xhttp.sessionIdKey, "Пусто — значение ядра.") {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(sessionIdKey = it))) }
                    }
                    TrafficChoice(
                        "Размещение Sequence", advanced.xhttp.seqPlacement,
                        mapOf("" to "Из профиля", "path" to "path", "cookie" to "cookie",
                            "header" to "header", "query" to "query"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(seqPlacement = it))) } }
                    XhttpValue("Ключ Sequence", advanced.xhttp.seqKey, "Пусто — значение ядра.") {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(seqKey = it))) }
                    }
                    TrafficChoice(
                        "Размещение uplink-данных", advanced.xhttp.uplinkDataPlacement,
                        mapOf("" to "Из профиля", "auto" to "auto", "body" to "body",
                            "cookie" to "cookie (packet-up)", "header" to "header (packet-up)"), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(uplinkDataPlacement = it))) } }
                    XhttpValue("Ключ uplink-данных", advanced.xhttp.uplinkDataKey, "Пусто — значение ядра.") {
                        update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(uplinkDataKey = it))) }
                    }
                    XhttpValue(
                        "Размер uplink-чанка", advanced.xhttp.uplinkChunkSize,
                        "Диапазон или число в байтах. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 1_048_576) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(uplinkChunkSize = it))) } }
                    XhttpTriState(
                        "Без gRPC-заголовка", advanced.xhttp.noGrpcHeader,
                        "Не отправлять gRPC-преамбулу в потоке.",
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(noGrpcHeader = it))) } }
                    XhttpTriState(
                        "Без SSE-заголовка", advanced.xhttp.noSseHeader,
                        "Не отправлять заголовок text/event-stream.",
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(noSseHeader = it))) } }
                    XhttpValue(
                        "Максимум в одном POST", advanced.xhttp.scMaxEachPostBytes,
                        "Диапазон или число в байтах. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 1_048_576) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scMaxEachPostBytes = it))) } }
                    XhttpValue(
                        "Интервал между POST", advanced.xhttp.scMinPostsIntervalMs,
                        "Диапазон или число в миллисекундах. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 60_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scMinPostsIntervalMs = it))) } }
                    XhttpValue(
                        "Буфер POST", advanced.xhttp.scMaxBufferedPosts?.toString().orEmpty(),
                        "Количество постов. Пусто — значение ядра.",
                        { it.isEmpty() || it.toLongOrNull()?.let { n -> n in 1..1_000_000 } == true },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scMaxBufferedPosts = it.toLongOrNull()))) } }
                    XhttpValue(
                        "Время stream-up", advanced.xhttp.scStreamUpServerSecs,
                        "Диапазон или число в секундах. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 86_400) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(scStreamUpServerSecs = it))) } }
                }
            }
            item("server-xmux") {
                TrafficCard("Мультиплексирование XHTTP (xmux)") {
                    XhttpValue(
                        "maxConcurrency", advanced.xhttp.xmux.maxConcurrency,
                        "Диапазон или число. Нельзя задавать вместе с maxConnections.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(maxConcurrency = it)))) } }
                    XhttpValue(
                        "maxConnections", advanced.xhttp.xmux.maxConnections,
                        "Диапазон или число. Нельзя задавать вместе с maxConcurrency.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(maxConnections = it)))) } }
                    XhttpValue(
                        "cMaxReuseTimes", advanced.xhttp.xmux.cMaxReuseTimes,
                        "Диапазон или число. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(cMaxReuseTimes = it)))) } }
                    XhttpValue(
                        "hMaxRequestTimes", advanced.xhttp.xmux.hMaxRequestTimes,
                        "Диапазон или число. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 1_000_000) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(hMaxRequestTimes = it)))) } }
                    XhttpValue(
                        "hMaxReusableSecs", advanced.xhttp.xmux.hMaxReusableSecs,
                        "Диапазон или число в секундах. Пусто — значение ядра.",
                        { XhttpSettings.validRange(it, 1, 86_400) },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(hMaxReusableSecs = it)))) } }
                    XhttpValue(
                        "hKeepAlivePeriod", advanced.xhttp.xmux.hKeepAlivePeriod?.toString().orEmpty(),
                        "Секунды. Пусто — значение ядра.",
                        { it.isEmpty() || it.toLongOrNull()?.let { n -> n in 0..86_400 } == true },
                    ) { update { draft.copy(advanced = advanced.copy(xhttp = advanced.xhttp.copy(xmux = advanced.xhttp.xmux.copy(hKeepAlivePeriod = it.toLongOrNull())))) } }
                }
            }
            item("server-websocket") {
                TrafficCard("Транспорт WebSocket") {
                    TrafficOptionalNumber(
                        "Интервал WebSocket Ping", advanced.webSocketHeartbeatOverride,
                        "Секунды. Пусто — из профиля; 0 — без Ping. Меняет только основной узел.",
                        0..MAX_WEB_SOCKET_HEARTBEAT_SECONDS,
                    ) { update { draft.copy(advanced = advanced.copy(webSocketHeartbeatOverride = it)) } }
                }
            }
            item("server-httpupgrade") {
                TrafficCard("Транспорт HTTPUpgrade") {
                    TrafficValue(
                        "Host HTTPUpgrade", advanced.httpUpgradeHost,
                        "Имя сервера или имя с портом. Пусто — из профиля. Только для основного узла.",
                        validate = XrayAdvancedOptions::validHttpUpgradeHost, maxLength = 260,
                    ) { update { draft.copy(advanced = advanced.copy(httpUpgradeHost = it)) } }
                    TrafficValue(
                        "Путь HTTPUpgrade", advanced.httpUpgradePath,
                        "Путь начинается с /. Пусто — из профиля. Только для основного узла.",
                        validate = XrayAdvancedOptions::validHttpUpgradePath, maxLength = 8192,
                    ) { update { draft.copy(advanced = advanced.copy(httpUpgradePath = it)) } }
                    TrafficValue(
                        "Early Data (WebSocket и HTTPUpgrade)", advanced.httpUpgradeEarlyData.toString(),
                        "Байты в параметре ed. 0 — выключено. Только для основного узла; сервер должен поддерживать Early Data.",
                        validate = { it.toIntOrNull()?.let { n -> n in 0..65_535 } == true },
                    ) { update { draft.copy(advanced = advanced.copy(httpUpgradeEarlyData = it.toIntOrNull() ?: 0)) } }
                }
            }
            item("server-tls") {
                TrafficCard("TLS и REALITY") {
                    TrafficChoice(
                        "Отпечаток TLS ClientHello (основной узел)", advanced.tlsFingerprint,
                        fingerprintChoices(reality = false), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(tlsFingerprint = it)) } }
                    TrafficChoice(
                        "Отпечаток REALITY ClientHello (основной узел)", advanced.realityFingerprint,
                        fingerprintChoices(reality = true), enabled = true,
                    ) { update { draft.copy(advanced = advanced.copy(realityFingerprint = it)) } }
                }
            }
            item("server-fragment-sub") {
                TrafficCard("Фрагментирование подписки") {
                    TrafficToggle(
                        "Использовать фрагментирование профиля",
                        "Разбивает TLS ClientHello из подписки. На медленном канале это добавляет задержку; выключи, чтобы использовать глобальные настройки.",
                        advanced.useSubscriptionFragment,
                    ) { update { draft.copy(advanced = advanced.copy(useSubscriptionFragment = it)) } }
                }
            }
        }
        if (showGlobal && showPro) {
            item("tls-version") {
                TrafficCard("Версия TLS") {
                    TrafficToggle(
                        "Только TLS 1.2",
                        "Для внешнего TLS к VPN-серверу. XHTTP через HTTP/2 сохраняет отпечаток Яндекс Браузера. " +
                            "TCP Vision и REALITY требуют отдельного TLS-ретранслятора. " +
                            "HTTP/3 несовместим. Применяется после переподключения.",
                        core.forceTls12,
                    ) { update { draft.copy(core = core.copy(forceTls12 = it)) } }
                    TrafficToggle(
                        "Chimera · TLS 1.2 + HTTP/2",
                        "Для совместимых профилей A1 и A2. Включает XHTTP stream-one. Применяется после переподключения.",
                        core.chimeraEnabled,
                    ) { update { draft.copy(core = core.copy(chimeraEnabled = it)) } }
                    if (showChimeraOptions || core.requireOuterTls12 || core.chimeraBreakerEnabled) {
                        TrafficToggle(
                            "Обход 16 КБ блокировок (16KB-Breaker)",
                            "Экспериментальный аварийный режим Chimera. Требует отдельной поддержки на ретрансляторе; " +
                                "повышает расход трафика и батареи. Применяется после переподключения.",
                            core.chimeraBreakerEnabled,
                        ) { update { draft.copy(core = core.copy(chimeraBreakerEnabled = it)) } }
                    }
                    if (showChimeraOptions) {
                        TrafficToggle(
                            "Chimera · разрешить TLS 1.3",
                            "Браузерный ClientHello согласует TLS 1.3 с сервером, который его поддерживает; " +
                                "TLS 1.2 остаётся минимальной версией и fallback. Для максимальной мимикрии " +
                                "включите TLS 1.3 и на сервере. Применяется после переподключения.",
                            core.chimeraTls13,
                        ) { update { draft.copy(core = core.copy(chimeraTls13 = it)) } }
                    }
                }
            }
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
            item("global-experiment") {
                TrafficCard("Эксперимент: старт соединений") {
                    TrafficToggle(
                        "ICMP для отклонённого UDP/443",
                        "При Vision и политике «Блокировать» пытается вернуть ICMP port unreachable для UDP/443 по IPv4. " +
                            "Это может ускорить переход с QUIC на TCP; реакция зависит от приложения.",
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
            item("global-fragment") {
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
            item("global-vpn") {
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
            item("global-keepalive") {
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
                        "0 — системное значение. Меньше 60 с быстрее замечает обрыв, но расходует батарею; «−1» выключает keepalive.",
                    )
                }
            }
            item("global-user-timeout") {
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
            item("global-uplink-pacing") {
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
        editError?.let { message ->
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
        if (showServer || showPro) item("settings-reset") {
            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = { reset = true }) { Text("По умолчанию") }
            }
        }
    }
    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("Восстановить настройки?") },
        text = { Text("При следующем подключении будут использованы параметры по умолчанию.") },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Отмена") } },
        confirmButton = {
            TextButton(onClick = { draft = TrafficSettings(); save(draft); editError = null; reset = false }) { Text("Сбросить") }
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
    value == 0 -> "системный"
    value % 1000 == 0 -> "${value / 1000} с"
    else -> "$value мс"
}

private const val SNIFF_HINT = "Для подписок с правилами по доменам Hray оставляет автоопределение включённым."

private fun fingerprintChoices(reality: Boolean): Map<String, String> = buildMap {
    put("", "Из профиля")
    SubscriptionParser.fingerprints.filter { SubscriptionParser.validFingerprint(it, reality) }.forEach {
        put(it, if (it == "yandex") "Яндекс Браузер" else it)
    }
}

@Composable
private fun TrafficOptionalNumber(title: String, value: Int?, hint: String, range: IntRange, change: (Int?) -> Unit) {
    TrafficValue(title, value?.toString().orEmpty(), hint,
        validate = { it.isEmpty() || it.toIntOrNull()?.let(range::contains) == true }) { change(it.toIntOrNull()) }
}

@Composable
private fun TrafficGrpcNumber(title: String, value: Int, hint: String, enabled: Boolean, change: (Int) -> Unit) {
    TrafficValue(title, value.toString(), hint, enabled = enabled,
        validate = { it.toIntOrNull()?.let { n -> n >= 0 } == true }) { change(it.toInt()) }
}


@Composable
private fun XhttpValue(
    title: String, value: String, explanation: String,
    validate: (String) -> Boolean = { it.isBlank() || it.all { char -> char in '!'..'~' } }, change: (String) -> Unit,
) {
    TrafficValue(title, value, explanation, validate = validate, maxLength = 128) { change(it) }
}

@Composable
private fun XhttpTriState(title: String, value: Boolean?, explanation: String, change: (Boolean?) -> Unit) {
    TrafficChoice(title, value?.toString().orEmpty(),
        mapOf("" to "Из профиля", "true" to "Включено", "false" to "Выключено"), enabled = true) {
        change(if (it.isEmpty()) null else it.toBooleanStrict())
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
    change: (String) -> Unit,
) {
    var opened by remember { mutableStateOf(false) }
    var text by remember(value, opened) { mutableStateOf(value) }
    TrafficConfigRow(
        title = title,
        value = value.ifEmpty { "По умолчанию" },
        enabled = enabled,
        onClick = { opened = true },
    )
    if (opened) AlertDialog(
        onDismissRequest = { opened = false },
        title = { Text(title) },
        text = {
            OutlinedTextField(
                text, { text = it.take(maxLength) }, singleLine = true,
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
    if (opened) AlertDialog(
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
