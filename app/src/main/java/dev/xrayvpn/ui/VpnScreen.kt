package dev.xrayvpn.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import dev.xrayvpn.BuildConfig
import dev.xrayvpn.ExternalImport
import dev.xrayvpn.HomeModel
import dev.xrayvpn.ProfileGroup
import dev.xrayvpn.R
import dev.xrayvpn.profiles.ImportInput
import dev.xrayvpn.profiles.ImportInputs
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessSourceFormat
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.chimeraMode
import dev.xrayvpn.share.ProfileShare
import dev.xrayvpn.vpn.StatusNotification
import dev.xrayvpn.vpn.TraceLayer
import dev.xrayvpn.vpn.TraceLogger
import dev.xrayvpn.vpn.TraceMode
import dev.xrayvpn.vpn.TunnelStatus
import dev.xrayvpn.vpn.TunnelSession
import dev.xrayvpn.vpn.fragmentFor
import dev.xrayvpn.vpn.primaryHop
import kotlinx.coroutines.launch
import java.util.Locale

internal enum class Appearance(val label: String) {
    System("Как в системе"), Light("Светлая"), Dark("Тёмная")
}

private val dark = darkColorScheme(
    primary = Color(0xFF3B82F6), onPrimary = Color.White,
    primaryContainer = Color(0xFF1D2E4B), onPrimaryContainer = Color(0xFF3B82F6),
    secondaryContainer = Color(0xFF212838), onSecondaryContainer = Color(0xFF94A3B8),
    background = Color(0xFF0D1017), onBackground = Color(0xFFF3F6FC),
    surface = Color(0xFF161B26), onSurface = Color(0xFFF3F6FC), onSurfaceVariant = Color(0xFF94A3B8),
    surfaceContainerLowest = Color(0xFF0D1017), surfaceContainerLow = Color(0xFF161B26),
    surfaceContainer = Color(0xFF212838), surfaceContainerHigh = Color(0xFF212838),
    surfaceContainerHighest = Color(0xFF2C354A), surfaceVariant = Color(0xFF212838),
    outline = Color(0xFF64748B), outlineVariant = Color(0xFF2C354A), error = Color(0xFFEF4444),
)
private val light = lightColorScheme(
    primary = Color(0xFF2563EB), onPrimary = Color.White,
    primaryContainer = Color(0xFFE5ECFD), onPrimaryContainer = Color(0xFF2563EB),
    secondaryContainer = Color(0xFFE6EEF9), onSecondaryContainer = Color(0xFF5B677A),
    background = Color(0xFFEFF4FB), onBackground = Color(0xFF111827),
    surface = Color.White, onSurface = Color(0xFF111827), onSurfaceVariant = Color(0xFF5B677A),
    surfaceContainerLowest = Color(0xFFEFF4FB), surfaceContainerLow = Color.White,
    surfaceContainer = Color(0xFFE6EEF9), surfaceContainerHigh = Color(0xFFE6EEF9),
    surfaceContainerHighest = Color(0xFFD6E2F3), surfaceVariant = Color(0xFFE6EEF9),
    outline = Color(0xFF8C98AB), outlineVariant = Color(0xFFD6E2F3), error = Color(0xFFDC2626),
)
private val privateDialog = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn)

private const val ROUTE_CONNECTIONS = "connections"
private const val ROUTE_SETTINGS = "settings"
private const val ROUTE_TRAFFIC = "traffic_settings"
private const val ROUTE_APP_HUB = "app_hub"
private const val ROUTE_JOURNAL = "tunnel_journal"
private const val ROUTE_RULES = "routing_rules"
private const val ROUTE_SCHEDULE = "subscription_schedule"
private const val ROUTE_SERVER = "server_settings"
private const val ROUTE_SUBSCRIPTION = "subscription_settings"

/** Depth of a screen inside the single-activity stack. */
private fun routeDepth(route: String): Int = when (route) {
    ROUTE_CONNECTIONS -> 0
    ROUTE_SETTINGS -> 1
    ROUTE_SERVER, ROUTE_SUBSCRIPTION -> 3
    else -> 2
}

/**
 * Deeper level = forward, shallower = back. Motion then chooses a tab slide or a page origin.
 * The only same-depth hop is app hub -> traffic settings, which is a forward push.
 */
private fun routeGoesForward(from: String, to: String): Boolean {
    val fromDepth = routeDepth(from)
    val toDepth = routeDepth(to)
    return if (fromDepth != toDepth) toDepth > fromDepth else to != ROUTE_APP_HUB
}

@Composable
internal fun VpnScreen(
    model: HomeModel,
    status: TunnelStatus,
    connect: (VlessProfile) -> Unit,
    choose: (ProfileGroup, VlessProfile) -> Unit,
    disconnect: () -> Unit,
    reconnect: () -> Unit,
    openUpdates: Boolean = false,
    onOpenUpdatesHandled: () -> Unit = {},
) {
    val pager = rememberPagerState { 2 }
    val tabs = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val settings = pager.currentPage == 1
    fun openTab(page: Int) {
        if (page in 0 until pager.pageCount) scope.launch { pager.animateScrollToPage(page) }
    }
    var traffic by rememberSaveable { mutableStateOf(false) }
    var trafficFromAppHub by rememberSaveable { mutableStateOf(false) }
    var appHub by rememberSaveable { mutableStateOf(false) }
    var journal by rememberSaveable { mutableStateOf(false) }
    var schedule by rememberSaveable { mutableStateOf(false) }
    var rulesPage by rememberSaveable { mutableStateOf(false) }
    var scopedSettings by rememberSaveable { mutableStateOf(false) }
    // Keep only identifiers, including during the exit animation. A refresh can replace
    // profiles while this screen is open; never fall back to another group or server.
    var settingsGroupId by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    val subpage = traffic || appHub || journal || schedule || rulesPage || scopedSettings
    val route = when {
        traffic -> ROUTE_TRAFFIC
        appHub -> ROUTE_APP_HUB
        journal -> ROUTE_JOURNAL
        rulesPage -> ROUTE_RULES
        schedule -> ROUTE_SCHEDULE
        scopedSettings -> if (settingsProfileId == null) ROUTE_SUBSCRIPTION else ROUTE_SERVER
        settings -> ROUTE_SETTINGS
        else -> ROUTE_CONNECTIONS
    }
    // Same for pro mode: closing traffic-from-app-hub resets the flag, but the
    // exiting screen must not change its layout during the transition.
    val lastTrafficProMode = remember { booleanArrayOf(model.proMode || trafficFromAppHub) }
    if (traffic) lastTrafficProMode[0] = model.proMode || trafficFromAppHub
    val traceMode by TraceLogger.mode.collectAsStateWithLifecycle()
    if (traceMode != TraceMode.OFF) {
        LaunchedEffect(route) { TraceLogger.event(TraceLayer.APP, "screen_shown", route) }
    }
    val closeSubpage = {
        appHub = traffic && trafficFromAppHub
        traffic = false; trafficFromAppHub = false; journal = false; schedule = false
        rulesPage = false; scopedSettings = false
    }
    BackHandler(subpage, closeSubpage)
    LaunchedEffect(openUpdates) {
        if (openUpdates) {
            traffic = false
            trafficFromAppHub = false
            appHub = false
            journal = false
            schedule = false
            rulesPage = false
            scopedSettings = false
            pager.scrollToPage(1)
            onOpenUpdatesHandled()
        }
    }
    var add by rememberSaveable { mutableStateOf(false) }
    var detail by remember { mutableStateOf<VlessProfile?>(null) }
    var qr by remember { mutableStateOf<VlessProfile?>(null) }
    var deletion by remember { mutableStateOf<ProfileGroup?>(null) }
    val external = model.externalImport
    LaunchedEffect(external) {
        if (external != null) {
            add = false
            detail = null
            qr = null
            deletion = null
            trafficFromAppHub = false
            closeSubpage()
        }
    }
    val scheme = when (model.appearance) {
        Appearance.System -> if (isSystemInDarkTheme()) dark else light
        Appearance.Light -> light
        Appearance.Dark -> dark
    }
    val idle = status == TunnelStatus.Idle || status == TunnelStatus.Failed
    val canProbe = idle && !model.busy && model.pendingRequest == null && model.groups.any { it.profiles.isNotEmpty() }
    val selected = model.selected
    val selectedProfile = model.groups.firstOrNull { it.source.id == selected?.first }
        ?.profiles?.firstOrNull { it.id == selected?.second }
    LaunchedEffect(model.reconnectRequest, model.connectRequest, selectedProfile, status) {
        if (idle && model.reconnectRequest) {
            model.reconnectRequest = false
            model.connectRequest = false
            selectedProfile?.let(connect)
        } else if (model.connectRequest && selectedProfile != null) {
            model.connectRequest = false
            if (idle) connect(selectedProfile)
        }
    }
    val context = LocalContext.current
    val window = (context as? android.app.Activity)?.window
    LaunchedEffect(window, scheme) {
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = scheme === light
            controller.isAppearanceLightNavigationBars = scheme === light
        }
    }
    LaunchedEffect(selectedProfile?.id, status, model.notificationSettings.enabled) {
        if (!model.notificationSettings.enabled) {
            StatusNotification.cancel(context)
        } else if (idle && selectedProfile != null) {
            StatusNotification.post(context, false, selectedProfile.displayName)
        }
    }

    val origins = remember { RouteOrigins() }
    val pageState = rememberSaveableStateHolder()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    MaterialTheme(
        colorScheme = scheme,
        typography = HrayTypography,
        shapes = androidx.compose.material3.Shapes(
            small = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
            medium = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
            large = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
            extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
        ),
    ) {
        HrayRoot(routeOrigins = origins) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                ),
            ) {
                AnimatedContent(
                    targetState = route,
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    transitionSpec = { fadeIn(HrayMotion.enter()) togetherWith fadeOut(HrayMotion.exit()) },
                    label = "screen header",
                ) { headerRoute ->
                    val isTab = headerRoute == ROUTE_CONNECTIONS || headerRoute == ROUTE_SETTINGS
                    Row(
                        Modifier.fillMaxSize().inactiveRoute(headerRoute != route).padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (!isTab) GlassIconButton(
                            onClick = closeSubpage, icon = Icons.AutoMirrored.Filled.ArrowBack,
                            description = "Назад", enabled = headerRoute == route,
                        )
                        if (headerRoute == ROUTE_CONNECTIONS) {
                            Image(
                                painter = painterResource(R.drawable.hray_logo),
                                contentDescription = null,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                        Text(
                            when (headerRoute) {
                                ROUTE_TRAFFIC -> "Настройки трафика"
                                ROUTE_APP_HUB -> "Центр приложений"
                                ROUTE_JOURNAL -> "Журнал туннеля"
                                ROUTE_SCHEDULE -> "Обновление подписок"
                                ROUTE_RULES -> "IP и домены"
                                ROUTE_SERVER -> "Настройки сервера"
                                ROUTE_SUBSCRIPTION -> "Настройки подписки"
                                ROUTE_SETTINGS -> "Настройки"
                                else -> stringResource(R.string.app_name)
                            },
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleLarge,
                            fontSize = if (isTab) 21.sp else 18.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (headerRoute == ROUTE_SETTINGS) {
                            Text(
                                "Hray v${BuildConfig.VERSION_NAME}",
                                Modifier.background(scheme.surfaceContainer, RoundedCornerShape(5.dp))
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                color = scheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (headerRoute == ROUTE_CONNECTIONS) {
                            GlassIconButton(
                                onClick = { add = true }, icon = Icons.Default.Add, description = "Добавить",
                                enabled = model.canImport && headerRoute == route,
                            )
                            Box(
                                Modifier.size(38.dp).clip(CircleShape).background(scheme.surface)
                                    .semantics { contentDescription = "Сменить тему" }
                                    .clickable(enabled = headerRoute == route, role = Role.Button) {
                                        model.setTheme(if (scheme === light) Appearance.Dark else Appearance.Light)
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(if (scheme === light) "☀️" else "🌙", fontSize = 15.sp)
                            }
                        }
                    }
                }
                val breakerNotice by TunnelSession.breakerNotice.collectAsStateWithLifecycle()
                breakerNotice?.let { notice ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(
                                "16 КБ",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                notice,
                                Modifier.weight(1f),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            TextButton(onClick = { TunnelSession.breakerNotice.value = null }) { Text("Закрыть") }
                        }
                    }
                }
                if ((settings || subpage) && model.tunnelSettingsPending &&
                    (status == TunnelStatus.Active || status == TunnelStatus.Blocked)
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        SettingsRow(
                            "Применится при переподключении",
                            trailing = { TextButton(onClick = reconnect) { Text("Применить") } },
                        )
                    }
                }
                if ((settings || subpage) && model.error != null) {
                    Text(
                        model.error.orEmpty(), color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                Box(
                    Modifier.weight(1f).fillMaxWidth().clipToBounds()
                        .onGloballyPositioned { origins.viewport = it },
                ) {
                    AnimatedContent(
                        // The pager owns both top-level tabs, including the drag animation.
                        targetState = if (subpage) route else ROUTE_CONNECTIONS,
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.TopCenter,
                        transitionSpec = {
                            val forward = routeGoesForward(initialState, targetState)
                            routeMotion(false, forward, origins[if (forward) targetState else initialState], rtl)
                        },
                        contentKey = { it },
                        label = "vpn-screen",
                    ) { screen ->
                        val activeRoute = if (subpage) route else ROUTE_CONNECTIONS
                        val isTabs = screen == ROUTE_CONNECTIONS
                        Box(
                            Modifier.fillMaxSize().inactiveRoute(screen != activeRoute)
                                .navigationBarsPadding().padding(bottom = if (isTabs) 66.dp else 0.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            when (screen) {
                                ROUTE_TRAFFIC -> TrafficSettingsScreen(
                                    model.trafficSettings, model::saveTraffic,
                                    proMode = lastTrafficProMode[0],
                                    networkPreset = model.networkPreset, onPresetSelected = model::applyNetworkPreset,
                                )
                                ROUTE_APP_HUB -> pageState.SaveableStateProvider(ROUTE_APP_HUB) {
                                    AppHub(model, selectedProfile) {
                                        origins.open(ROUTE_TRAFFIC)
                                        appHub = false
                                        trafficFromAppHub = true
                                        traffic = true
                                    }
                                }
                                ROUTE_JOURNAL -> TunnelJournalScreen(model.groups, model.rejectedSubscriptionJson)
                                ROUTE_RULES -> UserRulesScreen(model)
                                ROUTE_SCHEDULE -> SubscriptionScheduleScreen(
                                    model.subscriptionSchedule, model::saveSubscriptionSchedule,
                                )
                                ROUTE_SUBSCRIPTION, ROUTE_SERVER -> ServerSettingsScreen(
                                    model, settingsGroupId, settingsProfileId, onClose = closeSubpage,
                                )
                                else -> tabs.SaveableStateProvider("tabs") {
                                    HorizontalPager(
                                        state = pager,
                                        modifier = Modifier.fillMaxSize(),
                                        verticalAlignment = Alignment.Top,
                                        userScrollEnabled = !subpage,
                                    ) { page ->
                                        if (page == 1) SettingsListScreen(
                                            model, model.networkPreset.label,
                                            { origins.open(ROUTE_TRAFFIC); traffic = true },
                                            { origins.open(ROUTE_APP_HUB); appHub = true },
                                            { origins.open(ROUTE_JOURNAL); journal = true },
                                            { origins.open(ROUTE_SCHEDULE); schedule = true },
                                            { origins.open(ROUTE_RULES); rulesPage = true },
                                        ) else ConnectionList(
                                            model = model,
                                            status = status,
                                            idle = idle,
                                            connect = { if (idle) selectedProfile?.let(connect) else disconnect() },
                                            canConnect = if (idle) selectedProfile != null && !model.busy && !model.probing else status != TunnelStatus.Stopping,
                                            selectedProfile = selectedProfile,
                                            onDelete = { deletion = it },
                                            onInfo = { detail = it },
                                            onQr = { qr = it },
                                            choose = choose,
                                            canProbe = canProbe,
                                            onAdd = { add = true },
                                            onSettings = { group, profile ->
                                                origins.open(
                                                    if (profile == null) ROUTE_SUBSCRIPTION else ROUTE_SERVER,
                                                    Offset(0.35f, 0.88f),
                                                )
                                                settingsGroupId = group.source.id
                                                settingsProfileId = profile?.id
                                                scopedSettings = true
                                            },
                                            screenVisible = !subpage && pager.currentPage == 0,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = !subpage,
                modifier = Modifier.align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
                enter = slideInVertically(HrayMotion.enter()) { it },
                exit = slideOutVertically(HrayMotion.exit()) { it },
            ) {
                Box(Modifier.onPageSwipe(pager.currentPage, enabled = !subpage) { openTab(pager.currentPage + it) }) {
                    GlassBottomBar(
                        selectedConnection = !settings,
                        onConnection = { openTab(0) },
                        onSettings = { openTab(1) },
                    )
                }
            }
            if (add || external != null) key(external) {
                ImportDialog(model, external, onClose = {
                    add = false
                    if (model.externalImport === external) model.externalImport = null
                }, onImported = { openTab(0) })
            }
        detail?.takeIf { external == null }?.let { profile -> ProfileDetails(profile, { detail = null }, { detail = null; qr = profile }) }
        qr?.takeIf { external == null }?.let { ProfileQr(it) { qr = null } }
        model.hwidRecoveryGroup?.takeIf { external == null }?.let { group ->
            var originalId by remember(group.source.id) { mutableStateOf("") }
            val id = originalId.trim()
            HrayAlertDialog(
                onDismissRequest = model::dismissHwidRecovery,
                title = { Text("Восстановить HWID") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Введите полный прежний HWID этого устройства из кабинета провайдера. Hray отправит его при обновлении и сохранит только после успешной загрузки подписки.")
                        TextField(
                            value = originalId,
                            onValueChange = { originalId = it },
                            label = { Text("Прежний HWID") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            visualTransformation = PasswordVisualTransformation(),
                        )
                    }
                },
                dismissButton = { TextButton(onClick = model::dismissHwidRecovery) { Text("Отмена") } },
                confirmButton = {
                    TextButton(
                        onClick = { model.refresh(group, originalDeviceId = id) },
                        enabled = !model.busy && group.source.hwidFormat.accepts(id),
                    ) { Text("Обновить подписку") }
                },
            )
        }
        deletion?.takeIf { external == null }?.let { group ->
            HrayAlertDialog(
                onDismissRequest = { deletion = null },
                title = { Text("Удалить?") },
                text = { Text("Эта группа и её узлы будут удалены только из приложения.") },
                dismissButton = { TextButton(onClick = { deletion = null }) { Text("Отмена") } },
                confirmButton = {
                    TextButton(onClick = { model.delete(group); deletion = null }, enabled = idle && !model.busy) {
                        Text("Удалить")
                    }
                },
            )
        }
    }
    }
}

@Composable
private fun AppHub(model: HomeModel, selectedProfile: VlessProfile?, openTraffic: () -> Unit) {
    val settings = remember(model.groups, model.selected, model.trafficSettings) {
        val group = model.selected?.first
        if (group == null || selectedProfile == null) null else model.connectionSettings(group, selectedProfile).current
    }
    val defaultServer = remember(model.groups, selectedProfile, settings) {
        if (selectedProfile == null || settings == null) null else AppServerChoice(
            selectedProfile.id, selectedProfile.displayName,
            fragmentSummary = ConnectionSettingsTarget(listOf(selectedProfile), selectedProfile).fragmentSummary(settings),
        )
    }
    // Per-app overrides are direct outbounds; they do not carry the plan's fragment.
    val servers = remember(model.groups, settings) {
        model.groups.flatMap { it.profiles }.associateBy { it.id }.values.map { profile ->
            AppServerChoice(
                profile.id, profile.displayName, profile.section?.let(::sectionDisplayLabel),
                fragmentSummary = settings?.core?.let {
                    it.fragmentFor(profile.primaryHop, direct = true)?.description() ?: "Выключено"
                },
            )
        }
    }
    UnifiedAppHubScreen(
        routing = model.appRouting,
        tuning = model.connectionTuning,
        onRoutingChange = model::saveAppRouting,
        onTuningChange = model::saveConnectionTuning,
        servers = servers,
        defaultServer = defaultServer,
        onOpenTrafficSettings = openTraffic,
    )
}

@Composable
private fun ConnectionList(
    model: HomeModel,
    status: TunnelStatus,
    idle: Boolean,
    connect: () -> Unit,
    canConnect: Boolean,
    selectedProfile: VlessProfile?,
    onDelete: (ProfileGroup) -> Unit,
    onInfo: (VlessProfile) -> Unit,
    onQr: (VlessProfile) -> Unit,
    choose: (ProfileGroup, VlessProfile) -> Unit,
    canProbe: Boolean,
    onAdd: () -> Unit,
    onSettings: (ProfileGroup, VlessProfile?) -> Unit,
    screenVisible: Boolean,
) {
    HomeConnectionScreen(
        model = model,
        status = status,
        idle = idle,
        connect = connect,
        canConnect = canConnect,
        selectedProfile = selectedProfile,
        onDelete = onDelete,
        onInfo = onInfo,
        onQr = onQr,
        choose = choose,
        canProbe = canProbe,
        onAdd = onAdd,
        onSettings = onSettings,
        screenVisible = screenVisible,
    )
}

internal fun VlessProfile.summary(): String {
    val transportName = chimeraMode?.displayName ?: when (transport) {
        VlessTransport.TCP -> "TCP"
        VlessTransport.WEBSOCKET -> "WebSocket"
        VlessTransport.XHTTP -> "XHTTP"
        VlessTransport.GRPC -> "gRPC"
        VlessTransport.HTTP_UPGRADE -> "HTTPUpgrade"
        VlessTransport.MKCP -> "mKCP"
        VlessTransport.CHIMERA -> "Chimera A1"
    }
    val format = when {
        subscriptionPlan != null -> "JSON+"
        sourceFormat == VlessSourceFormat.XRAY_JSON -> "JSON"
        else -> "Ссылка"
    }
    return "$format · VLESS · $transportName · ${primaryHop.security.uppercase(Locale.ROOT)}"
}

@Composable
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
private fun ImportDialog(model: HomeModel, external: ExternalImport?, onClose: () -> Unit, onImported: () -> Unit) {
    var body by remember {
        mutableStateOf(when (val input = external?.input) {
            is ImportInput.Subscription -> input.url
            is ImportInput.Local -> input.body
            else -> ""
        })
    }
    val input = remember(body) { ImportInputs.parse(body) }
    val host = (input as? ImportInput.Subscription)?.host
    var bind by remember(host) { mutableStateOf(false) }
    var nodesOnly by remember(body) { mutableStateOf(false) }
    var submittedAt by remember { mutableIntStateOf(-1) }
    var inputError by remember { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun acceptText(text: String) {
        if (text.length <= ImportInputs.MAX_CHARS) {
            body = text
            submittedAt = -1
            inputError = null
        } else {
            inputError = "Ссылка или конфигурация слишком длинная"
        }
    }
    var decoding by remember { mutableStateOf(false) }
    val takeQr = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { photo ->
        if (photo != null) {
            decoding = true
            scope.launch {
                try {
                    val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { decodeImportQr(photo) }
                    if (text != null) acceptText(text) else inputError = "QR-код не распознан. Выбери чёткое изображение."
                } finally {
                    decoding = false
                }
            }
        }
    }
    val openQr = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            decoding = true
            scope.launch {
                try {
                    val text = readImportQr(context, uri)
                    if (text != null) acceptText(text) else inputError = "На изображении не найден QR-код"
                } finally {
                    decoding = false
                }
            }
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && model.canImport) {
            inputError = null
            submittedAt = model.importRevision
            model.importLocal(uri)
        }
    }
    val sheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val exit = rememberSheetExit(sheetState)
    LaunchedEffect(model.importRevision, submittedAt) {
        if (submittedAt >= 0 && model.importRevision != submittedAt) {
            exit.then {
                onImported()
                onClose()
            }
        }
    }
    val importInProgress = model.busy && submittedAt >= 0
    val importing = importInProgress || exit.pending
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = { if (!importing) onClose() },
        sheetState = sheetState,
        sheetGesturesEnabled = !importing,
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        scrimColor = if (MaterialTheme.colorScheme.background == dark.background) Color(0xAD000000) else Color(0x6B0F172A),
        properties = androidx.compose.material3.ModalBottomSheetProperties(
            securePolicy = SecureFlagPolicy.SecureOn, shouldDismissOnBackPress = !importing,
            shouldDismissOnClickOutside = !importing,
        ),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 18.dp, end = 18.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
                Text(if (external == null) "Добавить подписку или узел" else "Открыть ссылку в Hray", style = MaterialTheme.typography.titleMedium)
                if (external == null) {
                    var qrOptions by rememberSaveable { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImportTile("🔗", "По ссылке", !importing && !decoding, Modifier.weight(1f), active = !qrOptions) {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                            if (!text.isNullOrBlank()) acceptText(text)
                            qrOptions = false
                        }
                        ImportTile("📄", "Из файла", model.canImport && !decoding, Modifier.weight(1f)) {
                            openFile.launch(arrayOf("application/json", "text/*", "application/yaml", "application/x-yaml", "application/octet-stream"))
                        }
                        ImportTile("📷", "QR / Вручную", !importing && !decoding, Modifier.weight(1f), active = qrOptions) {
                            qrOptions = !qrOptions
                        }
                    }
                    AnimatedVisibility(
                        visible = qrOptions,
                        enter = expandVertically(HrayMotion.enter()) + fadeIn(HrayMotion.enter()),
                        exit = shrinkVertically(HrayMotion.exit()) + fadeOut(HrayMotion.exit()),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                            TextButton(enabled = !decoding && !importing, onClick = {
                                try {
                                    takeQr.launch(null)
                                } catch (_: android.content.ActivityNotFoundException) {
                                    inputError = "Камера недоступна. Выбери изображение с QR-кодом."
                                }
                            }) { Text("Камера") }
                            TextButton(enabled = !decoding && !importing, onClick = { openQr.launch("image/*") }) { Text("Фото с QR") }
                        }
                    }
                }
                if (external != null) Text(
                    "Ссылка передана другим приложением. Hray обработает её только после нажатия «Импортировать».",
                    style = MaterialTheme.typography.bodyMedium,
                )
                TextField(
                    value = body,
                    onValueChange = ::acceptText,
                    modifier = Modifier.fillMaxWidth(), enabled = !importing && !decoding, maxLines = 3,
                    placeholder = { Text("vless://… или https://sub.example.com") },
                    textStyle = MaterialTheme.typography.bodyMedium,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                        errorIndicatorColor = Color.Transparent,
                    ),
                )
                AnimatedVisibility(
                    visible = host != null,
                    enter = fadeIn(HrayMotion.enter()) + expandVertically(HrayMotion.enter()),
                    exit = fadeOut(HrayMotion.exit()) + shrinkVertically(HrayMotion.exit()),
                ) {
                    Column {
                        Text("Сервер подписки: ${host.orEmpty()}", style = MaterialTheme.typography.bodySmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = bind, onCheckedChange = { bind = it }, enabled = model.canImport && host != null)
                            Column {
                                Text("Привязать устройство (HWID)")
                                Text("Провайдер получит HWID, версию Android и модель. Может занять слот устройства.",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                AnimatedVisibility(importInProgress, enter = fadeIn(HrayMotion.enter()), exit = fadeOut(HrayMotion.exit())) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Импортируем…", style = MaterialTheme.typography.bodySmall)
                        val motion = LocalMotionPolicy.current
                        if (motion.animatorsEnabled && !motion.powerSave && motion.resumed) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
                val error = inputError ?: if (submittedAt >= 0) model.error
                    else if (body.isEmpty()) (external?.input as? ImportInput.Rejected)?.message else null
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (host != null && submittedAt >= 0 && (nodesOnly || model.canRetryNodesOnly)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = nodesOnly, onCheckedChange = { nodesOnly = it }, enabled = model.canImport)
                        Column {
                            Text("Импортировать только узлы")
                            Text("DNS, локальные входы и правила провайдера не применятся. Трафик пойдёт по правилам Hray.",
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = model.canImport && body.isNotBlank() && inputError == null && !decoding && !importing,
                    onClick = {
                        keyboard?.hide()
                        submittedAt = model.importRevision
                        model.import(input, bind, nodesOnly)
                    },
                ) { Text(if (nodesOnly) "Импортировать узлы" else "Импортировать") }
        }
    }
}

@Composable
internal fun ProfileDetails(profile: VlessProfile, close: () -> Unit, qr: () -> Unit) {
    HrayAlertDialog(
        onDismissRequest = close,
        properties = privateDialog,
        title = { Text(profile.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(profile.summary(), style = MaterialTheme.typography.titleSmall)
                Text("Сервер: ${profile.host}")
                Text("Порт: ${profile.port}")
                Text("TLS SNI: ${profile.serverName}")
                if (profile.flow.isNotBlank()) Text("Flow: ${profile.flow}")
                if (profile.security == "none") Text("У транспорта нет TLS или REALITY.")
                if (profile.webSocketHeartbeatSeconds != 0) Text("WebSocket Ping: ${profile.webSocketHeartbeatSeconds} с")
                if (profile.fingerprint.isNotBlank()) Text("Отпечаток TLS: ${profile.fingerprint}")
                profile.grpc?.let { Text(if (it.multiMode) "Режим gRPC: multi" else "Режим gRPC: gun") }
                profile.subscriptionPlan?.let { plan ->
                    Text("Узлов в профиле: ${plan.nodes.size} · Правил: ${plan.routes.size}")
                    if (plan.nodes.any { it.dialerTag != null }) Text("Используется цепочка серверов")
                    if (plan.nodes.any { it.fragment != null }) Text("Используется фрагментирование из подписки")
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Закрыть") } },
        confirmButton = {
            if (profile.canShareLink) TextButton(onClick = qr) { Text("QR и ссылка") }
        },
    )
}

@Composable
internal fun ProfileQr(profile: VlessProfile, close: () -> Unit) {
    val context = LocalContext.current
    val link = remember(profile.id, profile.name) { runCatching { ProfileShare.toUri(profile) }.getOrNull() }
    val matrix = remember(link) { link?.let { runCatching { ProfileShare.qrCode(it) }.getOrNull() } }
    HrayAlertDialog(
        onDismissRequest = close,
        properties = privateDialog,
        title = { Text("Поделиться узлом") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("QR и ссылка содержат реквизиты доступа. Передавай их только тем, кому доверяешь.")
                if (matrix == null) {
                    Text("QR-код не помещается или недоступен.")
                } else {
                    Canvas(Modifier.size(220.dp).background(Color.White)) {
                        val step = (size.width / matrix.width).toInt().coerceAtLeast(1).toFloat()
                        val left = ((size.width - step * matrix.width) / 2).toInt()
                        val top = ((size.height - step * matrix.height) / 2).toInt()
                        for (y in 0 until matrix.height) for (x in 0 until matrix.width) {
                            if (matrix[x, y]) drawRect(Color.Black, Offset(left + x * step, top + y * step), Size(step, step))
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("Закрыть") } },
        confirmButton = {
            TextButton(onClick = {
                val clip = ClipData.newPlainText("Узел VPN", link.orEmpty())
                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                close()
            }, enabled = link != null) { Text("Копировать ссылку") }
        },
    )
}
