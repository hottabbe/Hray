package dev.xrayvpn.ui

import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import dev.xrayvpn.R
import dev.xrayvpn.vpn.AppListTransfer
import dev.xrayvpn.vpn.AppRouting
import dev.xrayvpn.vpn.AppRoutingMode
import dev.xrayvpn.vpn.AppRoutingSettings
import dev.xrayvpn.vpn.ConnectionTuning
import dev.xrayvpn.vpn.RoutingApp
import dev.xrayvpn.vpn.applyWhitelistPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class AppHubEntry(
    val app: RoutingApp,
    val available: Boolean,
    val selected: Boolean,
    val hasFlags: Boolean,
)

private data class FlagsTarget(val app: RoutingApp, val available: Boolean)

/**
 * Единый центр приложений: маршрутизация и особые TCP-флаги в одном списке.
 *
 * Every change is persisted immediately through [onRoutingChange] / [onTuningChange].
 * Navigation and reconnection stay with the host: it already shows the global
 * "applied on reconnect" banner for sub-screens.
 */
/** A server the user can pin to one application. Never exposes the host address. */
internal data class AppServerChoice(
    val id: String,
    val label: String,
    val section: String? = null,
    val fragmentSummary: String? = null,
)

@Composable
internal fun UnifiedAppHubScreen(
    routing: AppRoutingSettings,
    tuning: ConnectionTuning,
    onRoutingChange: (AppRoutingSettings) -> Unit,
    onTuningChange: (ConnectionTuning) -> Unit,
    servers: List<AppServerChoice> = emptyList(),
    defaultServer: AppServerChoice? = null,
    onOpenTrafficSettings: (() -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val supported = Build.VERSION.SDK_INT >= 30
    var showAllApps by rememberSaveable { mutableStateOf(false) }
    val catalog by produceState<Pair<List<RoutingApp>, Set<String>>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            AppRouting.installedApps(context) to AppRouting.launchablePackages(context)
        }
    }
    var draftRouting by remember(routing) { mutableStateOf(routing) }
    var draftTuning by remember(tuning) { mutableStateOf(tuning) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedOnTop by rememberSaveable { mutableStateOf(false) }
    var flagsTarget by remember { mutableStateOf<FlagsTarget?>(null) }
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    var presetNotice by remember { mutableStateOf<String?>(null) }

    fun updateRouting(next: AppRoutingSettings) {
        if (next == draftRouting) return
        draftRouting = next
        onRoutingChange(next)
    }

    fun updateTuning(next: ConnectionTuning) {
        if (next == draftTuning) return
        draftTuning = next
        onTuningChange(next)
    }

    val importControl = rememberListImport(
        parse = { text ->
            AppListTransfer.parse(text).also { require((it.packages - context.packageName).isNotEmpty()) }
        },
        apply = { imported ->
            val (nextRouting, nextTuning) = imported.applyTo(draftRouting, draftTuning, context.packageName)
            updateRouting(nextRouting)
            updateTuning(nextTuning)
            "Импортировано пакетов: ${(imported.packages - context.packageName).size}."
        },
    )

    val rows = remember(catalog, showAllApps, draftRouting, draftTuning, query, selectedOnTop) {
        val loaded = catalog
        if (loaded == null) {
            null
        } else {
            val (installed, launchable) = loaded
            val known = installed.mapTo(HashSet()) { it.packageName }
            val managed = AppListTransfer.packagesForExport(draftRouting, draftTuning)
            val needle = query.trim()
            val visibleApps = if (showAllApps) installed else installed.filter {
                it.packageName in launchable || it.packageName in managed
            }
            val unavailable = (managed - known).sorted().map { RoutingApp(it, it) }
            val entries = (visibleApps + unavailable).mapNotNull { app ->
                val selected = app.packageName in draftRouting.packages
                val visible = needle.isEmpty() ||
                    app.label.contains(needle, ignoreCase = true) ||
                    app.packageName.contains(needle, ignoreCase = true)
                if (!visible) return@mapNotNull null
                AppHubEntry(
                    app = app,
                    available = app.packageName in known,
                    selected = selected,
                    hasFlags = app.packageName in draftTuning.withoutMux ||
                        app.packageName in draftTuning.keepAlive ||
                        app.packageName in draftTuning.servers ||
                        app.packageName in draftTuning.fragmentation,
                )
            }
            if (selectedOnTop) entries.sortedByDescending { it.selected } else entries
        }
    }

    val mode = draftRouting.mode
    val selectable = mode != AppRoutingMode.ALL
    val modeHint = when (mode) {
        AppRoutingMode.ALL -> "Весь трафик идёт через VPN. Выбор приложений не применяется."
        AppRoutingMode.INCLUDE -> "Через VPN идут только выбранные приложения. Остальные — напрямую."
        AppRoutingMode.EXCLUDE -> "Через VPN идут все приложения, кроме выбранных."
    }
    val selectedSummary = when (mode) {
        AppRoutingMode.ALL -> "Весь трафик"
        AppRoutingMode.INCLUDE -> "Выбрано: ${draftRouting.packages.size}"
        AppRoutingMode.EXCLUDE -> "Исключено: ${draftRouting.packages.size}"
    }

    LaunchedEffect(presetNotice) {
        if (presetNotice != null) {
            delay(5_000)
            presetNotice = null
        }
    }

    LazyColumn(
        Modifier.widthIn(max = 680.dp).fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("app-hub-mode") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AppModeSegmented(
                    mode = mode,
                    onModeChange = { updateRouting(draftRouting.copy(mode = it)) },
                )
                Text(
                    modeHint,
                    Modifier.padding(horizontal = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (mode == AppRoutingMode.INCLUDE) {
                    Text(
                        "Если ни одно выбранное приложение недоступно, через VPN будет работать только Hray.",
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (selectable) {
            item("app-hub-preset") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SheetButton(
                        label = "Авто-выбор российских приложений",
                        enabled = catalog != null,
                        accent = true,
                    ) {
                        catalog?.let { loaded ->
                            val installed = loaded.first.asSequence()
                                .map { it.packageName }
                                .filter { it in loaded.second }
                                .toList()
                            val result = applyWhitelistPreset(installed, draftRouting.packages)
                            if (result.packages != draftRouting.packages) {
                                updateRouting(draftRouting.copy(packages = result.packages))
                            }
                            presetNotice = result.message
                        }
                    }
                    Text(
                        "Госуслуги, банки, Яндекс, VK, MAX, маркетплейсы, продуктовые магазины, доставка и другие сервисы из белых списков Минцифры и операторов.",
                        Modifier.padding(horizontal = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    presetNotice?.let { notice ->
                        Text(
                            notice,
                            Modifier.padding(horizontal = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item("app-hub-search") {
            HubTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Поиск приложений…",
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        item("app-hub-all-apps") {
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Checkbox) { showAllApps = !showAllApps }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = showAllApps,
                    onCheckedChange = { showAllApps = it },
                    colors = CheckboxDefaults.colors(checkedColor = MaterialTheme.colorScheme.primary),
                )
                Column(Modifier.weight(1f)) {
                    Text(
                        "Показать все приложения",
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Text(
                        "Включая системные и приложения без значка на рабочем столе",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item("app-hub-filter") {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                HubChip(
                    label = "Выбранные сверху",
                    active = selectedOnTop,
                    onClick = { selectedOnTop = !selectedOnTop },
                )
                Spacer(Modifier.weight(1f))
                Text(
                    selectedSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item("app-hub-transfer") {
            ListTransferActions(importControl) { exportOpen = true }
        }
        val loadedRows = rows
        if (loadedRows == null) {
            item("app-hub-loading") {
                Text(
                    "Загрузка приложений…",
                    Modifier.padding(vertical = 24.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else if (loadedRows.isEmpty()) {
            item("app-hub-empty") {
                Text(
                    "Приложения не найдены.",
                    Modifier.padding(vertical = 24.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        } else {
            items(loadedRows, key = { it.app.packageName }) { entry ->
                AppHubRow(
                    entry = entry,
                    selectable = selectable && entry.available,
                    highlight = selectable && entry.available && entry.selected,
                    onSelectedChange = { selected ->
                        val packages = if (selected) {
                            draftRouting.packages + entry.app.packageName
                        } else {
                            draftRouting.packages - entry.app.packageName
                        }
                        updateRouting(draftRouting.copy(packages = packages))
                    },
                    onEditFlags = { flagsTarget = FlagsTarget(entry.app, entry.available) },
                )
            }
        }
        item("app-hub-footer") {
            AppHubFooter(
                supported = supported,
                onOpenTrafficSettings = onOpenTrafficSettings,
            )
        }
    }

    if (exportOpen) {
        AppListExportSheet(draftRouting, draftTuning) { exportOpen = false }
    }

    val target = flagsTarget
    if (target != null) {
        val packageName = target.app.packageName
        AppFlagsSheet(
            label = target.app.label,
            packageName = packageName,
            available = target.available,
            supported = supported,
            covered = draftRouting.appInVpn(packageName),
            withoutMux = packageName in draftTuning.withoutMux,
            keepAlive = packageName in draftTuning.keepAlive,
            servers = servers,
            defaultServer = defaultServer,
            serverId = draftTuning.servers[packageName],
            fragment = draftTuning.fragmentation[packageName],
            onServer = { id ->
                updateTuning(
                    draftTuning.copy(
                        servers = if (id == null) draftTuning.servers - packageName
                        else draftTuning.servers + (packageName to id),
                    ),
                )
            },
            onFragment = { forced ->
                updateTuning(
                    draftTuning.copy(
                        fragmentation = if (forced == null) draftTuning.fragmentation - packageName
                        else draftTuning.fragmentation + (packageName to forced),
                    ),
                )
            },
            onWithoutMux = { enabled ->
                updateTuning(
                    draftTuning.copy(
                        withoutMux = if (enabled) {
                            draftTuning.withoutMux + packageName
                        } else {
                            draftTuning.withoutMux - packageName
                        },
                    ),
                )
            },
            onKeepAlive = { enabled ->
                updateTuning(
                    draftTuning.copy(
                        keepAlive = if (enabled) {
                            draftTuning.keepAlive + packageName
                        } else {
                            draftTuning.keepAlive - packageName
                        },
                    ),
                )
            },
            onDismiss = { flagsTarget = null },
        )
    }
}

@Composable
private fun AppModeSegmented(mode: AppRoutingMode, onModeChange: (AppRoutingMode) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        AppRoutingMode.entries.forEach { item ->
            val active = mode == item
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(
                        if (active) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent,
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = true),
                        role = Role.RadioButton,
                    ) { onModeChange(item) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    when (item) {
                        AppRoutingMode.ALL -> "Все"
                        AppRoutingMode.INCLUDE -> "Только эти"
                        AppRoutingMode.EXCLUDE -> "Кроме этих"
                    },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (active) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun HubTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = modifier.fillMaxWidth(),
        decorationBox = { inner ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            ) {
                if (value.isEmpty()) {
                    Text(
                        placeholder,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                inner()
            }
        },
    )
}

@Composable
private fun HubChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(CircleShape)
            .background(
                if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                else MaterialTheme.colorScheme.surfaceContainerHigh,
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(bounded = true),
                role = Role.Checkbox,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

@Composable
private fun AppHubRow(
    entry: AppHubEntry,
    selectable: Boolean,
    highlight: Boolean,
    onSelectedChange: (Boolean) -> Unit,
    onEditFlags: () -> Unit,
) {
    val accent = MaterialTheme.colorScheme.primary
    Surface(
        color = if (highlight) accent.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .drawBehind {
                    if (highlight) {
                        val inset = 10.dp.toPx()
                        drawRoundRect(
                            color = accent,
                            topLeft = Offset(0f, inset),
                            size = Size(4.dp.toPx(), size.height - inset * 2),
                            cornerRadius = CornerRadius(4.dp.toPx()),
                        )
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(),
                    enabled = selectable,
                    role = Role.Checkbox,
                ) { onSelectedChange(!entry.selected) }
                .padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AppHubIcon(entry.app.packageName, entry.available)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    entry.app.label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = if (entry.available) MaterialTheme.colorScheme.onSurface
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val secondary = when {
                    !entry.available -> "Не установлено"
                    entry.hasFlags -> "Особые флаги TCP"
                    else -> entry.app.packageName
                }
                Text(
                    secondary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (entry.available) AppFlagsButton(hasFlags = entry.hasFlags, onClick = onEditFlags)
            GlassToggle(
                checked = entry.selected,
                onCheckedChange = onSelectedChange,
                enabled = selectable,
            )
        }
    }
}

@Composable
private fun AppFlagsButton(hasFlags: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.Settings,
            contentDescription = if (hasFlags) "Особые флаги TCP заданы" else "Особые флаги TCP",
            modifier = Modifier.size(17.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasFlags) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(top = 5.dp, end = 5.dp)
                    .size(7.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

@Composable
private fun AppHubFooter(supported: Boolean, onOpenTrafficSettings: (() -> Unit)?) {
    Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(18.dp),
            modifier = Modifier.fillMaxWidth().then(
                if (onOpenTrafficSettings != null) {
                    Modifier.routeLink(onOpenTrafficSettings)
                } else {
                    Modifier
                },
            ),
        ) {
            Row(
                Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    Icons.Default.Settings,
                    null,
                    Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Глобальные параметры TCP",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "Mux, XUDP, keepalive и MTU остаются в настройках трафика.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (onOpenTrafficSettings != null) {
                    Icon(
                        Icons.Default.KeyboardArrowRight,
                        null,
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (!supported) {
            Text(
                "Индивидуальные флаги TCP требуют Android 11 или новее.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            "В списке — приложения, которые можно открыть с главного экрана.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "Флаги действуют только на опознанные TCP-потоки выбранных приложений и только на узлах RAW/TCP. " +
                "UDP, DNS и приложения вне VPN не меняются. При подмене IP доменом в анализе пакетов флаги не действуют.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun AppHubIcon(packageName: String, available: Boolean) {
    val context = LocalContext.current.applicationContext
    val icon by produceState<ImageBitmap?>(null, context, packageName, available) {
        if (available) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    context.packageManager.getApplicationIcon(packageName).toBitmap(96, 96).asImageBitmap()
                }.getOrNull()
            }
        }
    }
    val image = icon
    if (image != null) {
        Image(
            image,
            contentDescription = null,
            modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Icon(
            painterResource(R.drawable.ic_hray_route),
            contentDescription = null,
            modifier = Modifier.size(30.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun AppRoutingSettings.appInVpn(packageName: String): Boolean = when (mode) {
    AppRoutingMode.ALL -> true
    AppRoutingMode.INCLUDE -> packageName in packages
    AppRoutingMode.EXCLUDE -> packageName !in packages
}
