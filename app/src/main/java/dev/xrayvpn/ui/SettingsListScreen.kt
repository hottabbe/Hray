package dev.xrayvpn.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.xrayvpn.BuildConfig
import dev.xrayvpn.HomeModel
import dev.xrayvpn.update.InstallResult
import dev.xrayvpn.update.UpdateManager
import dev.xrayvpn.vpn.LatencyProbe
import dev.xrayvpn.vpn.LatencyReport
import dev.xrayvpn.vpn.TRACE_XRAY_CORE_VERSION
import dev.xrayvpn.vpn.TunnelSession
import dev.xrayvpn.vpn.TunnelStatus
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch

@Composable
internal fun SettingsListScreen(
    model: HomeModel,
    networkProfile: String,
    openTraffic: () -> Unit,
    openApps: () -> Unit,
    openJournal: () -> Unit,
    openSchedule: () -> Unit,
    openRules: () -> Unit,
    onReconnect: () -> Unit,
) {
    val notifications = model.notificationSettings
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var notificationOptions by rememberSaveable { mutableStateOf(false) }
    var autoUpdates by remember { mutableStateOf(UpdateManager.autoCheckEnabled(context)) }
    var checkingUpdates by remember { mutableStateOf(false) }
    var updateMessage by remember { mutableStateOf<String?>(null) }
    var updateTag by remember { mutableStateOf(UpdateManager.knownUpdateTag(context)) }
    var downloadedTag by remember { mutableStateOf(UpdateManager.downloadedUpdate(context)?.tag) }
    var downloading by remember { mutableStateOf(false) }
    var downloadProgress by remember { mutableStateOf(0) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    val tunnelStatus by TunnelSession.status.collectAsState()
    var latencyRunning by remember { mutableStateOf(false) }
    var latencyReport by remember { mutableStateOf<LatencyReport?>(null) }
    var latencyError by remember { mutableStateOf<String?>(null) }
    fun installDownloaded(tag: String) {
        val file = UpdateManager.downloadedUpdate(context)?.takeIf { it.tag == tag }?.file
        if (file == null) {
            downloadedTag = null
            downloadError = "Файл обновления не найден. Скачайте его заново."
            return
        }
        when (UpdateManager.installDownloaded(context, file)) {
            InstallResult.PERMISSION_REQUIRED ->
                downloadError = "Разрешите установку из Hray в системных настройках и нажмите «Обновить» ещё раз."
            InstallResult.FAILED -> downloadError = "Не удалось открыть системный установщик."
            InstallResult.STARTED -> downloadError = null
        }
    }
    fun startDownload(tag: String) {
        if (downloading) return
        downloading = true
        downloadProgress = 0
        downloadError = null
        scope.launch {
            try {
                UpdateManager.download(context, tag) { percent -> downloadProgress = percent }
                downloadedTag = tag
                updateMessage = "Версия $tag скачана"
            } catch (_: Exception) {
                downloadError = "Не удалось скачать APK. Проверьте сеть и повторите."
            } finally {
                downloading = false
            }
        }
    }
    val lastChecked = UpdateManager.lastCheckedAt(context)
    val lastCheckedText = if (lastChecked == 0L) {
        "Автоматическая проверка раз в 12 часов"
    } else {
        val formatted = SimpleDateFormat("d MMM, HH:mm", Locale("ru")).format(Date(lastChecked))
        "Последняя проверка: $formatted"
    }
    LazyColumn(
        Modifier.widthIn(max = 760.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("connection") {
            SettingsCard("Соединение") {
                SettingsLink(
                    "Настройки трафика",
                    "Профиль: $networkProfile · MTU ${model.trafficSettings.vpn.mtu}",
                    openTraffic,
                )
                SettingsLink(
                    "Центр приложений",
                    "Маршрутизация и TCP Mux · ${model.appRouting.packages.size} выбрано",
                    openApps,
                )
                SettingsLink(
                    "Правила IP и доменов",
                    "${model.userRules.size} ${rulesWord(model.userRules.size)}",
                    openRules,
                )
            }
        }
        item("byedpi") {
            ByeDpiSettingsCard(model, tunnelStatus, onReconnect)
        }
        item("notifications") {
            SettingsCard("Уведомление и пинг", onTitleClick = { notificationOptions = !notificationOptions }) {
                HapticScrubber(
                    "Интервал пинга", notifications.pingIntervalSeconds, listOf(5, 10, 15, 30, 60, 300), 15,
                    { model.saveNotificationSettings(notifications.copy(pingIntervalSeconds = it)) },
                    formatValue = { if (it == 300) "5м" else "${it}с" },
                )
                if (notificationOptions) {
                    SettingsToggle("Постоянное уведомление", "Статус VPN и текущий сервер", notifications.enabled) {
                        model.saveNotificationSettings(notifications.copy(enabled = it))
                    }
                    SettingsToggle("Пинг сервера", "Проверка при активном VPN", notifications.ping) {
                        model.saveNotificationSettings(notifications.copy(ping = it))
                    }
                    SettingsToggle("Скорость соединения", "Показывать в уведомлении", notifications.speed) {
                        model.saveNotificationSettings(notifications.copy(speed = it))
                    }
                    SettingsLink(
                        "Автообновление подписок",
                        if (model.subscriptionSchedule.enabled) "Включено" else "Выключено",
                        openSchedule,
                    )
                }
            }
        }
        item("appearance") {
            SettingsCard("Интерфейс и диагностика") {
                ThemeSegmented(model)
                SettingsToggle("Режим профи", "Раскрывать Mux, XUDP и фрагментацию", model.proMode) {
                    model.saveProMode(it)
                }
                SettingsLink("Журнал туннеля и трейсы", "События, порог разрыва и экспорт", openJournal)
            }
        }
        item("latency") {
            val connected = tunnelStatus == TunnelStatus.Active
            SettingsCard("Диагностика задержки") {
                SettingsRowText(
                    "Новые соединения через туннель",
                    "20 HTTPS-сеансов подряд: p50, p90, p99 и доля медленнее 1 с.",
                )
                SettingsLink(
                    when {
                        latencyRunning -> "Идёт замер…"
                        !connected -> "Включите туннель"
                        else -> "Замерить"
                    },
                    latencyError ?: latencySummary(latencyReport),
                    onClick = {
                        if (latencyRunning || !connected) return@SettingsLink
                        latencyRunning = true
                        latencyError = null
                        scope.launch {
                            val report = runCatching { LatencyProbe.run() }.getOrNull()
                            latencyRunning = false
                            if (report == null || report.count == 0) {
                                latencyError = "Не удалось измерить: сеть не ответила."
                            } else {
                                latencyReport = report
                            }
                        }
                    },
                )
                latencyReport?.let { report ->
                    Text(
                        if (report.degraded) {
                            "Много медленных или неудачных соединений. Сравните с другим узлом или сетью."
                        } else {
                            "В этой серии большинство новых соединений установилось быстро."
                        },
                        style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                        color = if (report.degraded) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item("updates") {
            SettingsCard("Обновления") {
                SettingsToggle(
                    "Проверять и скачивать автоматически",
                    "Раз в 12 часов; установка — по кнопке «Обновить»",
                    autoUpdates,
                ) { enabled ->
                    autoUpdates = enabled
                    UpdateManager.setAutoCheck(context, enabled)
                    if (enabled) UpdateManager.ensureScheduled(context)
                }
                SettingsLink(
                    if (checkingUpdates) "Проверяем…" else "Проверить сейчас",
                    updateMessage ?: lastCheckedText,
                    onClick = {
                        if (checkingUpdates) return@SettingsLink
                        checkingUpdates = true
                        downloadError = null
                        scope.launch {
                            val status = UpdateManager.check(context, notify = false)
                            checkingUpdates = false
                            when {
                                status.error != null -> updateMessage = status.error
                                status.updateAvailable && status.latestTag != null -> {
                                    val tag = status.latestTag
                                    updateTag = tag
                                    updateMessage = "Доступна версия $tag"
                                    if (UpdateManager.downloadedUpdate(context)?.tag == tag) {
                                        downloadedTag = tag
                                    } else {
                                        startDownload(tag)
                                    }
                                }
                                else -> {
                                    updateTag = null
                                    downloadedTag = null
                                    updateMessage = "Установлена последняя версия"
                                }
                            }
                        }
                    },
                )
                val tag = updateTag
                if (tag != null && downloadedTag == tag) {
                    SettingsLink(
                        "Обновить",
                        "Hray $tag · APK загружен, установка по нажатию",
                        onClick = { installDownloaded(tag) },
                    )
                } else if (tag != null) {
                    SettingsLink(
                        if (downloading) "Загрузка… $downloadProgress%" else "Скачать обновление",
                        "Hray $tag · прямая загрузка с GitHub",
                        onClick = { if (!downloading) startDownload(tag) },
                    )
                }
                downloadError?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "Hray проверяет GitHub раз в 12 часов и заранее скачивает APK. " +
                        "Установка начинается только после нажатия «Обновить»; Android один раз спросит " +
                        "разрешение на установку из этого источника.",
                    style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item("footer") {
            Text(
                "Xray-core v$TRACE_XRAY_CORE_VERSION",
                Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.outline,
                style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
            )
        }
    }
}

@Composable
internal fun SettingsCard(
    title: String,
    onTitleClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                title.uppercase(),
                modifier = if (onTitleClick == null) Modifier else Modifier.fillMaxWidth().clickable(
                    role = Role.Button, onClickLabel = "Настройки уведомлений и подписок", onClick = onTitleClick,
                ),
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            content()
        }
    }
}

@Composable
internal fun SettingsLink(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            // Small internal insets keep the first/last glyph out of the corner arcs of the
            // row's own ripple clip, so text is not shaved by the rounded card corners.
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 2.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsRowText(title, subtitle, Modifier.weight(1f))
        Text(
            "›",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.titleMedium,
        )
    }
}

@Composable
internal fun SettingsToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SettingsRowText(title, subtitle, Modifier.weight(1f))
        GlassToggle(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
internal fun SettingsRowText(title: String, subtitle: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            title,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.sp,
            ),
        )
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall.copy(letterSpacing = 0.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ThemeSegmented(model: HomeModel) {
    val order = listOf(Appearance.Light, Appearance.Dark, Appearance.System)
    Surface(
        Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            Modifier.selectableGroup().padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            order.forEach { appearance ->
                val selected = model.appearance == appearance
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = 34.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            if (selected) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
                        )
                        .selectable(
                            selected = selected,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(),
                            role = Role.RadioButton,
                            onClick = { model.setTheme(appearance) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when (appearance) {
                            Appearance.Light -> "☀️ Светлая"
                            Appearance.Dark -> "🌙 Тёмная"
                            Appearance.System -> "Авто"
                        },
                        textAlign = TextAlign.Center,
                        color = if (selected) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.sp,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private fun latencySummary(report: LatencyReport?): String {
    if (report == null || report.count == 0) return "Показывает зависания новых соединений"
    fun seconds(ms: Long) = String.format(Locale.ROOT, "%.2f", ms / 1000.0)
    val failed = if (report.failures > 0) " · ошибок: ${report.failures}" else ""
    return "p50 ${seconds(report.p50)} с · p90 ${seconds(report.p90)} с · p99 ${seconds(report.p99)} с · " +
        ">1 с: ${report.overSecond}/${report.count} (${report.overSecondPercent}%)$failed"
}

private fun rulesWord(count: Int): String {
    val tail = count % 100
    if (tail in 11..14) return "активных правил"
    return when (count % 10) {
        1 -> "активное правило"
        2, 3, 4 -> "активных правила"
        else -> "активных правил"
    }
}
