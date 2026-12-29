package dev.xrayvpn.ui

import android.content.ContentResolver
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.xrayvpn.ProfileGroup
import dev.xrayvpn.looksLikeSubscriptionJson
import dev.xrayvpn.vpn.DEFAULT_TRACE_GAP_MILLIS
import dev.xrayvpn.vpn.NativeXrayJournal
import dev.xrayvpn.vpn.SwitchResult
import dev.xrayvpn.vpn.TraceLogger
import dev.xrayvpn.vpn.TraceMode
import dev.xrayvpn.vpn.TunnelJournal
import dev.xrayvpn.vpn.TunnelJournalEntry
import dev.xrayvpn.vpn.TunnelJournalEvent
import dev.xrayvpn.vpn.TunnelJournalState
import dev.xrayvpn.vpn.TunnelStartOutcome
import dev.xrayvpn.vpn.TunnelStatus
import dev.xrayvpn.vpn.TunnelSession
import dev.xrayvpn.vpn.exportLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class JournalTab(val label: String) {
    EVENTS("События"),
    TRACE("Трейс"),
    XRAY("Xray Log"),
}

private enum class JournalActionStyle { ACCENT, SOFT, DANGER }

@Composable
internal fun TunnelJournalScreen(groups: List<ProfileGroup>, rejectedJson: String?) {
    val state by TunnelJournal.state.collectAsStateWithLifecycle()
    val rawArmed by NativeXrayJournal.armed.collectAsStateWithLifecycle()
    val rawAvailable by NativeXrayJournal.available.collectAsStateWithLifecycle()
    val rawActive by NativeXrayJournal.active.collectAsStateWithLifecycle()
    val traceMode by TraceLogger.mode.collectAsStateWithLifecycle()
    val traceAvailable by TraceLogger.available.collectAsStateWithLifecycle()
    val gapMillis by TraceLogger.gapThresholdMillis.collectAsStateWithLifecycle()
    val status by TunnelSession.status.collectAsStateWithLifecycle()
    val disconnected = status == TunnelStatus.Idle || status == TunnelStatus.Failed
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var tabIndex by rememberSaveable { mutableStateOf(0) }
    val tab = JournalTab.entries.getOrElse(tabIndex) { JournalTab.EVENTS }
    var choosingLocation by rememberSaveable { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var exportMessage by remember { mutableStateOf<String?>(null) }
    var showSubscriptionChoices by remember { mutableStateOf(false) }
    // Keep a snapshot for the picker without putting a credential-bearing payload in saved state.
    var pendingSubscription by remember { mutableStateOf<String?>(null) }
    val subscriptions = remember(groups) {
        groups.filter { it.source.url.isNotEmpty() && looksLikeSubscriptionJson(it.source.body) }
    }

    val createBugReport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        choosingLocation = false
        if (uri != null) {
            val snapshot = TunnelJournal.state.value
            if (snapshot.entries.isEmpty()) {
                exportMessage = "Нет записей для сохранения."
            } else {
                writing = true
                scope.launch {
                    val saved = withContext(Dispatchers.IO) {
                        try {
                            if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                                false
                            } else {
                                resolver.openOutputStream(uri, "wt")?.buffered()?.use { output ->
                                    writeRedactedJournalReport(output, snapshot)
                                    true
                                } ?: false
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Provider errors may include a URI or filename. Never journal or display them.
                            false
                        }
                    }
                    writing = false
                    exportMessage = if (saved) "Баг-репорт сохранён." else "Не удалось сохранить баг-репорт."
                }
            }
        }
    }

    val createRawLog = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        choosingLocation = false
        if (uri != null) {
            writing = true
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    try {
                        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                            false
                        } else {
                            resolver.openOutputStream(uri, "wt")?.buffered()?.use { output ->
                                NativeXrayJournal.export(output)
                                true
                            } ?: false
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Provider errors may include a URI or filename. Never journal or display them.
                        false
                    }
                }
                writing = false
                exportMessage = if (saved) "Логи Xray сохранены." else "Не удалось сохранить логи Xray."
            }
        }
    }

    val createTrace = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        choosingLocation = false
        if (uri != null) {
            writing = true
            scope.launch {
                val saved = withContext(Dispatchers.IO) {
                    try {
                        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                            false
                        } else {
                            resolver.openOutputStream(uri, "wt")?.buffered()?.use { output ->
                                TraceLogger.export(output)
                            } ?: false
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Provider errors may include a URI or filename. Never journal or display them.
                        false
                    }
                }
                writing = false
                exportMessage = if (saved) "Трейс сохранён."
                else "Нет данных трейса или не удалось сохранить файл."
            }
        }
    }

    val createJson = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        choosingLocation = false
        val body = pendingSubscription
        pendingSubscription = null
        if (uri != null && body != null) {
            writing = true
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO) {
                        if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                            false
                        } else {
                            resolver.openOutputStream(uri, "wt")?.use {
                                it.write(body.toByteArray(Charsets.UTF_8))
                                true
                            } ?: false
                        }
                    }
                    exportMessage = if (saved) "JSON подписки сохранён." else "Не удалось сохранить JSON подписки."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    exportMessage = "Не удалось сохранить JSON подписки."
                } finally {
                    writing = false
                }
            }
        } else if (uri != null) {
            exportMessage = "Ответ больше не доступен. Выбери подписку заново."
        }
    }

    fun chooseBugReport() {
        exportMessage = null
        choosingLocation = true
        try {
            createBugReport.launch("hray-bug-report.txt")
        } catch (_: Exception) {
            choosingLocation = false
            exportMessage = "Не удалось открыть выбор места сохранения."
        }
    }

    fun chooseRawExport() {
        exportMessage = null
        choosingLocation = true
        try {
            createRawLog.launch("xray-raw-logs.txt")
        } catch (_: Exception) {
            choosingLocation = false
            exportMessage = "Не удалось открыть выбор места сохранения."
        }
    }

    fun chooseTraceExport() {
        exportMessage = null
        choosingLocation = true
        try {
            createTrace.launch("tunnel-trace.txt")
        } catch (_: Exception) {
            choosingLocation = false
            exportMessage = "Не удалось открыть выбор места сохранения."
        }
    }

    fun chooseSubscription(body: String) {
        showSubscriptionChoices = false
        exportMessage = null
        pendingSubscription = body
        choosingLocation = true
        try {
            createJson.launch("subscription.json")
        } catch (_: Exception) {
            pendingSubscription = null
            choosingLocation = false
            exportMessage = "Не удалось открыть выбор места сохранения."
        }
    }

    if (showSubscriptionChoices) {
        HrayAlertDialog(
            onDismissRequest = { showSubscriptionChoices = false },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = { Text("Экспорт JSON подписки") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        "Файл содержит исходный ответ сервера, в том числе возможные реквизиты доступа. " +
                            "Перед отправкой удали или замени секреты.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        "Приложение не отправляет файл автоматически: выбери место сохранения вручную.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    rejectedJson?.let { body ->
                        TextButton(onClick = { chooseSubscription(body) }) {
                            Text("Последний отклонённый JSON")
                        }
                    }
                    subscriptions.forEachIndexed { index, group ->
                        val source = group.source
                        TextButton(onClick = { chooseSubscription(source.body) }) {
                            Text("${index + 1}. ${source.metadata.title ?: "Подписка"}", maxLines = 2)
                        }
                    }
                    if (rejectedJson == null && subscriptions.isEmpty()) {
                        Text(
                            "Нет сохранённых ответов для экспорта.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSubscriptionChoices = false }) { Text("Отмена") }
            },
        )
    }

    Column(Modifier.widthIn(max = 680.dp).fillMaxSize()) {
        JournalTabs(
            selected = tab,
            onSelect = { selected ->
                tabIndex = selected.ordinal
                exportMessage = null
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 8.dp),
        )
        Crossfade(
            targetState = tab,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            animationSpec = tween(HrayMotion.Exit),
            label = "journal page",
        ) { displayedTab ->
        LazyColumn(
            state = rememberLazyListState(),
            modifier = Modifier.fillMaxSize().inactiveRoute(displayedTab != tab),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 0.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (displayedTab) {
                JournalTab.EVENTS -> {
                    item("events-capture") {
                        CaptureCard(
                            state = state,
                            onToggle = TunnelJournal::setCapturing,
                            onClear = TunnelJournal::clear,
                            onMark = { TunnelJournal.record(TunnelJournalEvent.UserMarkedDelay) },
                        )
                    }
                    if (state.entries.isEmpty()) {
                        item("events-empty") {
                            JournalCard(spacing = 6.dp) {
                                Text(
                                    if (state.capturing) "Пока нет событий." else "Запись отключена.",
                                    style = journalMono(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
                        item("events-heading") {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                JournalSectionLabel("Новые сверху")
                                Text(
                                    "${state.entries.size}",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        items(state.entries.asReversed(), key = { "entry-${it.id}" }) { entry ->
                            JournalEntryRow(entry = entry, onDelete = { TunnelJournal.remove(entry.id) })
                        }
                    }
                }

                JournalTab.TRACE -> {
                    item("trace-threshold") {
                        JournalCard {
                            JournalSectionLabel("Профилирование разрывов")
                            HapticScrubber(
                                label = "Порог разрыва",
                                value = gapMillis,
                                values = listOf(100, 300, 500, 1_000, 3_000),
                                defaultValue = DEFAULT_TRACE_GAP_MILLIS,
                                onValueChange = TraceLogger::setGapThresholdMillis,
                                modifier = Modifier.fillMaxWidth(),
                                formatValue = { if (it >= 1_000) "${it / 1_000} с" else "$it мс" },
                            )
                            Text(
                                "Паузы от порога отмечаются как разрыв. Двойной тап по шкале возвращает значение по умолчанию.",
                                style = journalBodySmall(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    item("trace-mode") {
                        JournalCard {
                            JournalSectionLabel("Режим сбора")
                            Text("Трейс соединений", style = journalRowTitle())
                            Text(
                                "Модель устройства, версия Android, слои, этапы, потоки, типы событий и коды. " +
                                    "Без адресов, доменов, имён приложений и содержимого трафика.",
                                style = journalBodySmall(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(
                                Modifier.selectableGroup(),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                TraceMode.entries.forEach { mode ->
                                    JournalChoiceRow(
                                        title = mode.title(),
                                        explanation = mode.explanation(),
                                        selected = traceMode == mode,
                                        onClick = { TraceLogger.setMode(mode) },
                                    )
                                }
                            }
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                            )
                            Text(
                                when {
                                    traceAvailable -> "Есть записи трейса для экспорта."
                                    traceMode == TraceMode.OFF -> "Сбор выключен, данных для экспорта нет."
                                    else -> "Данных пока нет: включи режим до подключения и воспроизведи проблему."
                                },
                                style = journalBodySmall(),
                                color = if (traceAvailable) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            JournalActionButton(
                                text = "Сохранить трейс",
                                onClick = { chooseTraceExport() },
                                enabled = traceAvailable && !choosingLocation && !writing,
                                style = JournalActionStyle.SOFT,
                            )
                            Text(
                                "Отдельный экспорт категориальных метаданных. Адреса, домены, имена приложений " +
                                    "и конфигурация в него не записываются.",
                                style = journalCaption(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                JournalTab.XRAY -> {
                    item("raw-control") {
                        RawXrayCard(
                            rawArmed = rawArmed,
                            rawActive = rawActive,
                            rawAvailable = rawAvailable,
                            disconnected = disconnected,
                            onArm = NativeXrayJournal::arm,
                            onClear = {
                                scope.launch {
                                    val cleared = withContext(Dispatchers.IO) { NativeXrayJournal.clear() }
                                    exportMessage = if (cleared) "Логи Xray удалены."
                                    else "Не удалось удалить логи Xray."
                                }
                            },
                            onExport = { chooseRawExport() },
                            exportEnabled = (rawAvailable || rawActive) && !choosingLocation && !writing,
                        )
                    }
                    item("subscription-json") {
                        SubscriptionJsonCard(
                            available = rejectedJson != null || subscriptions.isNotEmpty(),
                            savedCount = subscriptions.size,
                            rejectedPresent = rejectedJson != null,
                            busy = choosingLocation || writing,
                            onExport = { showSubscriptionChoices = true },
                        )
                    }
                }
            }
        }
        }
        ExportFooter(
            canExport = state.entries.isNotEmpty(),
            busy = choosingLocation || writing,
            writing = writing,
            message = exportMessage,
            onExport = { chooseBugReport() },
        )
    }
}

@Composable
private fun JournalTabs(
    selected: JournalTab,
    onSelect: (JournalTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            JournalTab.entries.forEach { tab ->
                val active = tab == selected
                val shape = RoundedCornerShape(11.dp)
                val background by animateColorAsState(
                    if (active) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
                    tween(HrayMotion.Feedback),
                    label = "journal tab",
                )
                val content by animateColorAsState(
                    if (active) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    tween(HrayMotion.Feedback),
                    label = "journal tab text",
                )
                Box(
                    Modifier
                        .weight(1f)
                        .height(38.dp)
                        .then(if (active) Modifier.shadow(2.dp, shape, clip = false) else Modifier)
                        .clip(shape)
                        .background(background)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(bounded = true),
                            role = Role.Tab,
                        ) { onSelect(tab) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        tab.label,
                        color = content,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun JournalCard(
    modifier: Modifier = Modifier,
    spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
    }
}

@Composable
private fun JournalSectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        modifier,
        style = MaterialTheme.typography.labelMedium.copy(
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

@Composable
private fun journalRowTitle() = MaterialTheme.typography.titleSmall.copy(
    fontSize = 15.sp,
    fontWeight = FontWeight.SemiBold,
)

@Composable
private fun journalBodySmall() = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp)

@Composable
private fun journalCaption() = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp)

@Composable
private fun journalMono(size: Int = 12) = MaterialTheme.typography.bodySmall.copy(
    fontFamily = FontFamily.Monospace,
    fontSize = size.sp,
)

@Composable
private fun CaptureCard(
    state: TunnelJournalState,
    onToggle: (Boolean) -> Unit,
    onClear: () -> Unit,
    onMark: () -> Unit,
) {
    JournalCard {
        JournalSectionLabel("Запись событий")
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Записывать события VPN", style = journalRowTitle())
                Text(
                    if (state.capturing) "Сбор включён" else "Сбор выключен",
                    style = journalBodySmall(),
                    color = if (state.capturing) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            GlassToggle(checked = state.capturing, onCheckedChange = onToggle)
        }
        Text(
            "Этапы запуска и смены узла, настройки и доступность сетей без адресов, " +
                "имён приложений или содержимого трафика. Последние 256 записей хранятся " +
                "на устройстве до очистки; выключение останавливает только сбор.",
            style = journalBodySmall(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JournalActionButton(
                text = "Отметить задержку",
                onClick = onMark,
                modifier = Modifier.weight(1f),
                enabled = state.capturing,
                style = JournalActionStyle.SOFT,
            )
            JournalActionButton(
                text = "Очистить",
                onClick = onClear,
                modifier = Modifier.weight(1f),
                enabled = state.entries.isNotEmpty(),
                style = JournalActionStyle.SOFT,
            )
        }
    }
}

@Composable
private fun JournalEntryRow(entry: TunnelJournalEntry, onDelete: () -> Unit) {
    val tint = eventTint(entry.event)
    val content = MaterialTheme.colorScheme
    val failing = tint == content.error
    Surface(
        color = content.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "+${entry.elapsedMillis} мс",
                style = journalMono(11).copy(fontWeight = FontWeight.SemiBold),
                color = tint,
                maxLines = 1,
            )
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text(
                    entry.event.title(),
                    style = journalMono(12),
                    color = if (failing) tint else content.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    entry.event.exportLine(),
                    style = journalMono(10),
                    color = content.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "Удалить запись",
                    modifier = Modifier.size(16.dp),
                    tint = content.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun JournalChoiceRow(
    title: String,
    explanation: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) colors.primary.copy(alpha = 0.12f) else Color.Transparent)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier
                .size(18.dp)
                .border(
                    2.dp,
                    if (selected) colors.primary else colors.onSurfaceVariant.copy(alpha = 0.55f),
                    CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Box(Modifier.size(8.dp).background(colors.primary, CircleShape))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = if (selected) colors.primary else colors.onSurface,
            )
            Text(
                explanation,
                style = journalBodySmall(),
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun RawXrayCard(
    rawArmed: Boolean,
    rawActive: Boolean,
    rawAvailable: Boolean,
    disconnected: Boolean,
    onArm: (Boolean) -> Unit,
    onClear: () -> Unit,
    onExport: () -> Unit,
    exportEnabled: Boolean,
) {
    JournalCard {
        JournalSectionLabel("Сырые логи Xray")
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Логи Xray", style = journalRowTitle())
                Text(
                    "Отдельный канал, в нём могут быть IP-адреса и домены.",
                    style = journalBodySmall(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            GlassToggle(
                checked = rawArmed || rawActive,
                onCheckedChange = onArm,
                enabled = disconnected && !rawActive,
            )
        }
        Text(
            when {
                rawActive -> "Xray записывает debug, соединения и DNS. Отключи VPN, когда воспроизведёшь проблему."
                rawArmed -> "Готово. Подключи VPN и воспроизведи проблему."
                !disconnected -> "Сначала отключи VPN, чтобы включить запись для следующего подключения."
                else -> "Debug, соединения и DNS без маскировки адресов. Приложение не отправляет логи автоматически."
            },
            style = journalBodySmall(),
            color = if (rawActive || rawArmed) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            if (rawAvailable) "Есть сохранённые логи для экспорта."
            else "Сохранённых логов пока нет.",
            style = journalBodySmall(),
            color = if (rawAvailable) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            JournalActionButton(
                text = "Сохранить логи Xray",
                onClick = onExport,
                modifier = Modifier.weight(1f),
                enabled = exportEnabled,
                style = JournalActionStyle.SOFT,
            )
            JournalActionButton(
                text = "Удалить логи",
                onClick = onClear,
                modifier = Modifier.weight(1f),
                enabled = rawAvailable && !rawActive,
                style = JournalActionStyle.DANGER,
            )
        }
        Text(
            "Отдельный экспорт сырых логов: файл может содержать IP-адреса и домены. " +
                "Приложение не отправляет его автоматически.",
            style = journalCaption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SubscriptionJsonCard(
    available: Boolean,
    savedCount: Int,
    rejectedPresent: Boolean,
    busy: Boolean,
    onExport: () -> Unit,
) {
    JournalCard {
        JournalSectionLabel("JSON подписки")
        Text("Исходный ответ подписки", style = journalRowTitle())
        Text(
            "Исходный ответ сохранённой подписки или последний отклонённый JSON. " +
                "Может содержать реквизиты доступа.",
            style = journalBodySmall(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            buildString {
                append("Сохранённых ответов: ")
                append(savedCount)
                if (rejectedPresent) append(" · отклонённый JSON: есть")
            },
            style = journalMono(11),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "Перед отправкой удали или замени секреты. Место сохранения выбирается вручную, " +
                "автоотправки нет.",
            style = journalBodySmall(),
            color = MaterialTheme.colorScheme.error,
        )
        JournalActionButton(
            text = "Сохранить JSON подписки",
            onClick = onExport,
            enabled = available && !busy,
            style = JournalActionStyle.SOFT,
        )
    }
}

@Composable
private fun JournalActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: JournalActionStyle = JournalActionStyle.SOFT,
    height: Dp = 46.dp,
) {
    val colors = MaterialTheme.colorScheme
    val background = when (style) {
        JournalActionStyle.ACCENT -> if (enabled) colors.primary else colors.primary.copy(alpha = 0.38f)
        JournalActionStyle.SOFT -> if (enabled) colors.surfaceContainerHigh
        else colors.surfaceContainerHigh.copy(alpha = 0.55f)
        JournalActionStyle.DANGER -> colors.error.copy(alpha = if (enabled) 0.14f else 0.07f)
    }
    val content = when (style) {
        JournalActionStyle.ACCENT -> colors.onPrimary.copy(alpha = if (enabled) 1f else 0.7f)
        JournalActionStyle.SOFT -> if (enabled) colors.onSurface
        else colors.onSurfaceVariant.copy(alpha = 0.5f)
        JournalActionStyle.DANGER -> colors.error.copy(alpha = if (enabled) 1f else 0.5f)
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = content,
            style = MaterialTheme.typography.labelLarge.copy(
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ExportFooter(
    canExport: Boolean,
    busy: Boolean,
    writing: Boolean,
    message: String?,
    onExport: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (message != null) {
            Text(
                message,
                Modifier.padding(bottom = 6.dp),
                style = journalBodySmall(),
                color = if (message.contains("Не удалось") || message.contains("Нет записей"))
                    MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
            )
        }
        JournalActionButton(
            text = if (writing) "Сохранение…" else "Экспорт баг-репорта в 1 тап",
            onClick = onExport,
            enabled = canExport && !busy,
            style = JournalActionStyle.ACCENT,
            height = 50.dp,
        )
        Text(
            "Баг-репорт: только структурированные события VPN. Без сырых логов, адресов, " +
                "доменов и конфигов. Файл создаётся по выбранному месту; автоотправки нет.",
            Modifier.padding(top = 6.dp),
            style = journalCaption(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun eventTint(event: TunnelJournalEvent): Color {
    val colors = MaterialTheme.colorScheme
    return when {
        event is TunnelJournalEvent.Failure -> colors.error
        event is TunnelJournalEvent.StartFinished && event.outcome == TunnelStartOutcome.Failed -> colors.error
        event is TunnelJournalEvent.SwitchFinished && event.outcome == SwitchResult.Blocked -> colors.error
        event is TunnelJournalEvent.StatusChanged && event.status == TunnelStatus.Failed -> colors.error
        event is TunnelJournalEvent.CaptureStarted -> colors.primary
        else -> colors.onSurfaceVariant
    }
}

private fun TunnelJournalEvent.title(): String = when (this) {
    is TunnelJournalEvent.CaptureStarted -> if (restored) "Запись возобновлена после запуска" else "Запись начата"
    TunnelJournalEvent.CaptureStopped -> "Запись остановлена"
    TunnelJournalEvent.RawLoggingUnavailable -> "Не удалось включить сырые логи Xray"
    is TunnelJournalEvent.PreviousProcess -> "Предыдущий запуск"
    is TunnelJournalEvent.Failure -> "Ошибка туннеля"
    is TunnelJournalEvent.FeatureSettings -> "Настройки экспериментов"
    is TunnelJournalEvent.StatusChanged -> when (status) {
        TunnelStatus.Idle -> "VPN отключён"
        TunnelStatus.Starting -> "VPN подключается"
        TunnelStatus.Active -> "VPN подключён"
        TunnelStatus.Switching -> "VPN переключается"
        TunnelStatus.Blocked -> "VPN заблокирован"
        TunnelStatus.Stopping -> "VPN отключается"
        TunnelStatus.Failed -> "Сбой VPN"
    }
    is TunnelJournalEvent.StartFinished -> when (outcome) {
        TunnelStartOutcome.Started -> "Ядро запущено"
        TunnelStartOutcome.Failed -> "Не удалось подключиться"
        TunnelStartOutcome.Cancelled -> "Подключение отменено"
    }
    is TunnelJournalEvent.SwitchFinished -> when (outcome) {
        SwitchResult.Committed -> "Переключение выполнено"
        SwitchResult.RolledBack -> "Восстановлено предыдущее подключение"
        SwitchResult.Blocked -> "Не удалось восстановить подключение"
        SwitchResult.Cancelled -> "Переключение отменено"
    }
    is TunnelJournalEvent.PhaseFinished -> "Этап туннеля · $durationMillis мс"
    is TunnelJournalEvent.InterfaceSettings -> "Настройки VPN-интерфейса"
    is TunnelJournalEvent.CoreSettings ->
        if (chimera == dev.xrayvpn.vpn.JournalChimera.Off) "Настройки ядра Xray"
        else "Настройки ядра Xray · Chimera ${chimera.label} · " +
            (if (chimeraBreaker) "16KB-Breaker" else chimeraTraffic.title) +
            (if (chimeraTls13Full) " · TLS 1.3 без ALPN" else "")
    is TunnelJournalEvent.Underlay -> "Доступные сети Android"
    TunnelJournalEvent.UnderlayUnavailable -> "Не удалось наблюдать сеть"
    TunnelJournalEvent.UserMarkedDelay -> "Задержка отмечена вручную"
    TunnelJournalEvent.TunedTcpOwnerRecognized -> "Опознан TCP-поток выбранного приложения"
}

private fun TraceMode.title(): String = when (this) {
    TraceMode.OFF -> "Выключен (OFF)"
    TraceMode.NORMAL -> "Обычный (NORMAL)"
    TraceMode.PROFILE_TRACE -> "Профилирование (PROFILE_TRACE)"
}

private fun TraceMode.explanation(): String = when (this) {
    TraceMode.OFF -> "Сбор не идёт."
    TraceMode.NORMAL -> "Этапы подключения и соединений без содержимого трафика."
    TraceMode.PROFILE_TRACE -> "Подробные этапы, системные события и разрывы по порогу. Для записи событий Xray переподключи VPN."
}
