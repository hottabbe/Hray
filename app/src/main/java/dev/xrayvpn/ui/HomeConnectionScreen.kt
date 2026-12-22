@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package dev.xrayvpn.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.xrayvpn.HomeModel
import dev.xrayvpn.ProfileGroup
import dev.xrayvpn.R
import dev.xrayvpn.profiles.NodeProbeResult
import dev.xrayvpn.profiles.ChimeraMode
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessSourceFormat
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.chimeraMode
import dev.xrayvpn.profiles.isA2RealityCandidate
import dev.xrayvpn.storage.HwidFormat
import dev.xrayvpn.storage.VpnFavoritesStore
import dev.xrayvpn.vpn.TunnelStatus
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.sqrt

private const val FavoriteCategory = "__favorites__"
private val PingGood = Color(0xFF16A34A)
private val PingMid = Color(0xFFD97706)
private val PingBad = Color(0xFFDC2626)
private val StickyOnline = Color(0xFF4ADE80)
private val StickyOffline = Color(0xFF94A3B8)

/**
 * Home / connection tab. The outer navigation lives in VpnScreen; this file owns the hero,
 * subscription dock, category filter and the clean node list.
 *
 * Visual tokens mirror the Hray prototype exactly: surface-1 cards, surface-2 controls,
 * 22 dp cards, 18 dp node rows, pill chips/buttons and Inter-like type scale.
 */
@Composable
internal fun HomeConnectionScreen(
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
    onServerSettings: (VlessProfile) -> Unit,
    screenVisible: Boolean = true,
) {
    val context = LocalContext.current
    val favoritesStore = remember(context) { VpnFavoritesStore(context) }
    var favorites by remember(favoritesStore) { mutableStateOf(favoritesStore.load()) }
    var sortByProbe by rememberSaveable { mutableStateOf(false) }
    var expandedNode by remember { mutableStateOf<Pair<ProfileGroup, VlessProfile>?>(null) }
    var a2RealityProfile by remember { mutableStateOf<VlessProfile?>(null) }
    var infoGroup by remember { mutableStateOf<ProfileGroup?>(null) }
    var switchSubscriptions by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val animatorsEnabled = LocalMotionPolicy.current.animatorsEnabled

    val subscriptions = remember(model.groups) { model.groups.filter { it.source.url.isNotEmpty() } }
    val selectedGroup = remember(model.groups, model.selected) {
        model.selected?.first?.let { id -> model.groups.firstOrNull { it.source.id == id } }
    }
    val activeGroup = selectedGroup ?: subscriptions.firstOrNull() ?: model.groups.firstOrNull()
    var category by rememberSaveable(activeGroup?.source?.id) { mutableStateOf<String?>(null) }
    val hasTun = status == TunnelStatus.Active || status == TunnelStatus.Switching || status == TunnelStatus.Blocked
    val selectedKey = selectedGroup?.source?.id?.let { groupId -> selectedProfile?.id?.let { "$groupId/$it" } }
    val selectedProbe = selectedProfile?.let { model.probeResults[it.id] }
    val fallbackPingMillis = probeLatency(selectedProbe)
    val profiles = activeGroup?.profiles.orEmpty()
    val sections = remember(profiles) {
        profiles.mapNotNull { it.section?.trim()?.takeIf(String::isNotEmpty) }.distinct()
    }
    val favoritePrefix = activeGroup?.source?.id?.let { "$it/" }
    val favoriteCount = favoritePrefix?.let { prefix -> favorites.count { it.startsWith(prefix) } } ?: 0
    val editable = idle && !model.busy && !model.probing
    // Refresh and mass ping are also allowed while the tunnel runs (not during transitions).
    val refreshAllowed = (idle || status == TunnelStatus.Active) && !model.busy && !model.probing &&
        model.pendingRequest == null
    val probeAllowed = canProbe || (status == TunnelStatus.Active && !model.busy && !model.probing &&
        model.pendingRequest == null && model.groups.any { it.profiles.isNotEmpty() })
    val selectable = (idle || status == TunnelStatus.Active || status == TunnelStatus.Blocked) &&
        !model.busy && !model.probing

    val sortResults = if (sortByProbe && !model.probing) model.probeResults else null
    val visibleProfiles = remember(activeGroup?.source?.id, profiles, category, favorites, sortResults) {
        val filtered = when (category) {
            null -> profiles
            FavoriteCategory -> profiles.filter { profile ->
                activeGroup?.source?.id?.let { "$it/${profile.id}" in favorites } == true
            }
            else -> profiles.filter { it.section == category }
        }
        if (sortResults != null) filtered.sortedWithinSections(sortResults) else filtered
    }

    val density = LocalDensity.current
    val collapseThreshold = with(density) { 130.dp.roundToPx() }
    val collapsed by remember(collapseThreshold) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > collapseThreshold
        }
    }
    val heroVisible by remember(listState) {
        derivedStateOf { listState.layoutInfo.visibleItemsInfo.any { it.key == "hero" } }
    }

    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp),
        ) {
            item("hero") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    ConnectionHero(
                        status = status,
                        selectedProfile = selectedProfile,
                        fallbackPingMillis = fallbackPingMillis,
                        visible = screenVisible && heroVisible,
                        active = hasTun,
                        canConnect = canConnect,
                        action = connect,
                    )
                }
            }
            if (model.busy) item("busy") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    HomeBusyProgress()
                }
            }
            model.error?.let { issue ->
                item("issue") {
                    Box(Modifier.padding(bottom = 12.dp)) {
                        Surface(
                            Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                            contentColor = MaterialTheme.colorScheme.error,
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Text(
                                issue,
                                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                            )
                        }
                    }
                }
            }
            if (model.groups.isEmpty() && model.canImport) item("empty") {
                Box(Modifier.padding(bottom = 12.dp)) {
                    Surface(
                        Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(22.dp),
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "Добавь первое подключение",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                "Вставь ссылку подписки или узла — Hray определит формат.",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            TextButton(onClick = onAdd, contentPadding = PaddingValues(0.dp)) {
                                Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                                Text("Добавить ссылку", Modifier.padding(start = 6.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
            activeGroup?.let { group ->
                item("subscription") {
                    Box(Modifier.padding(bottom = 12.dp)) {
                        SubscriptionDock(
                            group = group,
                            index = subscriptions.indexOf(group).takeIf { it >= 0 }?.plus(1),
                            busy = model.busy,
                            canRefresh = refreshAllowed && group.source.url.isNotEmpty(),
                            onOpen = { switchSubscriptions = true },
                            onRefresh = { model.refresh(group) },
                            onInfo = { infoGroup = group },
                        )
                    }
                }
                item("categories") {
                    Box(Modifier.padding(bottom = 12.dp)) {
                        CategoryRow(
                            sections = sections,
                            selected = category,
                            favoriteCount = favoriteCount,
                            probing = model.probing,
                            pingEnabled = model.probing || probeAllowed,
                            onSelect = { category = it },
                            onPing = {
                                if (model.probing) {
                                    model.cancelProbes()
                                } else {
                                    sortByProbe = true
                                    model.probeAll()
                                }
                            },
                        )
                    }
                }
                if (model.probing || model.probeResults.isNotEmpty()) item("probe-summary") {
                    Box(Modifier.padding(bottom = 12.dp)) {
                        HomeProbeSummary(model, sortByProbe) { sortByProbe = !sortByProbe }
                    }
                }
                if (visibleProfiles.isEmpty()) item("nodes-empty") {
                    Box(Modifier.padding(bottom = 8.dp)) {
                        Surface(
                            Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(22.dp),
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(
                                    if (category == FavoriteCategory) "В избранном пока нет узлов"
                                    else "В этой категории нет узлов",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                TextButton(onClick = { category = null }, contentPadding = PaddingValues(0.dp)) {
                                    Text("Показать все узлы", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
                items(visibleProfiles, key = { "${group.source.id}:${it.id}" }) { profile ->
                    val key = "${group.source.id}/${profile.id}"
                    Box(Modifier.padding(bottom = 8.dp)) {
                        CleanNodeRow(
                            profile = profile,
                            selected = key == selectedKey,
                            enabled = selectable,
                            probe = model.probeResults[profile.id],
                            probing = model.probing && profile.id in model.probeBatchIds,
                            favorite = key in favorites,
                            onSelect = { choose(group, profile) },
                            onMore = { expandedNode = group to profile },
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = collapsed,
            modifier = Modifier.widthIn(max = 680.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
            enter = fadeIn(HrayMotion.enter()) +
                slideInVertically(HrayMotion.enter()) { -it / 3 } +
                scaleIn(HrayMotion.enter(), initialScale = 0.95f),
            exit = fadeOut(HrayMotion.exit()) +
                slideOutVertically(HrayMotion.exit()) { -it / 3 } +
                scaleOut(HrayMotion.exit(), targetScale = 0.95f),
        ) {
            val livePingMillis = if (hasTun) rememberTunnelPing(screenVisible && collapsed) else null
            StickyPowerPill(
                status = status,
                profile = selectedProfile,
                pingMillis = livePingMillis ?: fallbackPingMillis,
                enabled = canConnect,
                onExpand = {
                    scope.launch {
                        if (animatorsEnabled) listState.animateScrollToItem(0) else listState.scrollToItem(0)
                    }
                },
                onPower = connect,
            )
        }
    }

    expandedNode?.let { (group, profile) ->
        val key = "${group.source.id}/${profile.id}"
        NodeActionsSheet(
            profile = profile,
            probe = model.probeResults[profile.id],
            favorite = key in favorites,
            canShare = profile.canShareLink,
            onToggleFavorite = { favorites = favoritesStore.toggle(key) },
            onQr = onQr,
            onDetails = onInfo,
            onSettings = onServerSettings,
            onChooseA2Reality = { a2RealityProfile = it },
            onDismiss = { expandedNode = null },
        )
    }
    a2RealityProfile?.let { profile ->
        val candidates = remember(model.groups, profile.id) {
            model.groups.flatMap { it.profiles }
                .filter { it.id != profile.id && it.isA2RealityCandidate }
                .distinctBy { it.id }
        }
        A2RealitySheet(
            profile = profile,
            candidates = candidates,
            selectedRealityId = model.a2RealityOverrides[profile.id],
            onReset = {
                a2RealityProfile = null
                model.saveA2Reality(profile.id, null)
            },
            onSelect = { reality ->
                a2RealityProfile = null
                model.saveA2Reality(profile.id, reality.id)
            },
            onDismiss = { a2RealityProfile = null },
        )
    }
    infoGroup?.let { group ->
        SubscriptionInfoSheet(
            group = group,
            index = subscriptions.indexOf(group).takeIf { it >= 0 }?.plus(1),
            canDelete = editable,
            onDelete = {
                infoGroup = null
                onDelete(group)
            },
            onDismiss = { infoGroup = null },
        )
    }
    if (switchSubscriptions) {
        SubscriptionSwitchSheet(
            groups = model.groups,
            activeGroupId = activeGroup?.source?.id,
            selectable = selectable,
            onSelect = { group ->
                switchSubscriptions = false
                if (group.source.id != activeGroup?.source?.id) {
                    group.profiles.firstOrNull()?.let { choose(group, it) }
                }
            },
            onAdd = {
                switchSubscriptions = false
                onAdd()
            },
            onDismiss = { switchSubscriptions = false },
        )
    }
}

@Composable
private fun ConnectionHero(
    status: TunnelStatus,
    selectedProfile: VlessProfile?,
    fallbackPingMillis: Int?,
    visible: Boolean,
    active: Boolean,
    canConnect: Boolean,
    action: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val motion = LocalMotionPolicy.current
    val seconds = rememberTunnelSessionSeconds(active, visible)
    val telemetry = if (active) rememberTunnelTelemetry(visible) else HomeTunnelTelemetry()
    val livePingMillis = telemetry.pingMillis ?: fallbackPingMillis
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val dark = colors.surface.luminance() < 0.5f
    val heroStart = if (dark) Color(0xFF1D4ED8) else Color(0xFF2563EB)
    val heroEnd = if (dark) Color(0xFF4338CA) else Color(0xFF4F46E5)
    val shape = RoundedCornerShape(26.dp)
    val label = when (status) {
        TunnelStatus.Idle -> "Не подключено"
        TunnelStatus.Starting -> "Запуск туннеля…"
        TunnelStatus.Active -> "Туннель запущен"
        TunnelStatus.Switching -> "Смена узла…"
        TunnelStatus.Blocked -> "Трафик заблокирован"
        TunnelStatus.Stopping -> "Остановка туннеля…"
        TunnelStatus.Failed -> "Не удалось подключиться"
    }
    val nodeLine = remember(selectedProfile?.name) {
        selectedProfile?.let { "${nodeLeadingLabel(it)} ${nodeDisplayName(it)}" } ?: "Узел не выбран"
    }
    val speedLine = telemetry.speedLabel ?: "↓ 0.0 МБ/с · ↑ 0.0 МБ/с"
    // The connected gradient grows from the power button instead of replacing the card at once.
    val reveal = remember { Animatable(if (active) 1f else 0f) }
    val geometry = remember { HeroRevealGeometry() }
    LaunchedEffect(active, motion.resumed, motion.animatorsEnabled) {
        val target = if (active) 1f else 0f
        if (!motion.resumed || !motion.animatorsEnabled) {
            reveal.snapTo(target)
            return@LaunchedEffect
        }
        reveal.animateTo(
            targetValue = target,
            animationSpec = tween(
                durationMillis = if (active) HrayMotion.Reveal else HrayMotion.Conceal,
                easing = FastOutSlowInEasing,
            ),
        )
    }
    val fraction = reveal.value
    // Text/controls warm up slightly after the circle has passed underneath them.
    val tint = ((fraction - 0.2f) / 0.45f).coerceIn(0f, 1f)
    val textColor = lerp(colors.onSurface, Color.White, tint)
    val powerColor = lerp(colors.primary, Color.White.copy(alpha = 0.22f), tint)
    val panelColor = lerp(colors.surfaceContainer, Color.White.copy(alpha = 0.14f), tint)
    val pingTint = lerp(pingColor(livePingMillis), Color.White, tint)

    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(colors.surface)
            .onGloballyPositioned { geometry.hero = it },
    ) {
        Box(
            Modifier
                .matchParentSize()
                .drawWithCache {
                    val gradient = Brush.linearGradient(listOf(heroStart, heroEnd))
                    val path = Path()
                    onDrawWithContent {
                        val progress = reveal.value
                        if (progress >= 1f) {
                            drawRect(gradient)
                        } else if (progress > 0f) {
                            val hero = geometry.hero
                            val power = geometry.power
                            val center = if (hero != null && power != null && hero.isAttached && power.isAttached) {
                                hero.localPositionOf(power, Offset(power.size.width / 2f, power.size.height / 2f))
                            } else {
                                Offset(size.width - 46.dp.toPx(), 47.dp.toPx())
                            }
                            val radius = maxRevealRadius(center, size.width, size.height) * progress
                            path.reset()
                            path.addOval(Rect(center = center, radius = radius))
                            clipPath(path) { drawRect(gradient) }
                        }
                    }
                },
        )
        ConnectionAmbient(status, visible, Modifier.matchParentSize())
        Column(
            Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        label,
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textColor.copy(alpha = 0.82f),
                    )
                    Text(
                        formatSessionDuration(seconds),
                        style = TextStyle(
                            fontFamily = HrayInter,
                            fontSize = 24.sp,
                            lineHeight = 29.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.02).em,
                            fontFeatureSettings = "tnum",
                            color = textColor,
                        ),
                    )
                    Text(
                        nodeLine,
                        Modifier.padding(top = 2.dp),
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = textColor.copy(alpha = 0.95f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier
                        .size(56.dp)
                        .onGloballyPositioned { geometry.power = it }
                        .pressScale(interaction, 0.91f)
                        .then(
                            if (active) Modifier
                            else Modifier.shadow(
                                elevation = 8.dp,
                                shape = CircleShape,
                                ambientColor = colors.primary,
                                spotColor = colors.primary,
                            ),
                        )
                        .clip(CircleShape)
                        .background(powerColor)
                        .clickable(interaction, ripple(), enabled = canConnect, role = Role.Button) {
                            view.toggleTick(!active)
                            action()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_hray_power),
                        contentDescription = if (active) "Отключить VPN" else "Подключить VPN",
                        modifier = Modifier.size(24.dp),
                        tint = Color.White,
                    )
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(panelColor)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    speedLine,
                    Modifier.weight(1f),
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = textColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    livePingMillis?.let { "$it ms" } ?: "—",
                    style = TextStyle(
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                        color = pingTint,
                    ),
                )
            }
        }
    }
}

private class HeroRevealGeometry {
    var hero: LayoutCoordinates? = null
    var power: LayoutCoordinates? = null
}

/** Farthest corner from [center], so the expanding circle always covers the whole card. */
private fun maxRevealRadius(center: Offset, width: Float, height: Float): Float {
    val dx = maxOf(center.x, width - center.x)
    val dy = maxOf(center.y, height - center.y)
    return sqrt(dx * dx + dy * dy)
}

@Composable
private fun StickyPowerPill(
    status: TunnelStatus,
    profile: VlessProfile?,
    pingMillis: Int?,
    enabled: Boolean,
    onExpand: () -> Unit,
    onPower: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val view = LocalView.current
    val interaction = remember { MutableInteractionSource() }
    val active = status == TunnelStatus.Active || status == TunnelStatus.Switching || status == TunnelStatus.Blocked
    val textColor = if (active) Color.White else colors.onSurface
    Surface(
        Modifier.fillMaxWidth().shadow(10.dp, CircleShape),
        shape = CircleShape,
        color = if (active) colors.primary else colors.surface,
        contentColor = textColor,
    ) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).fillMaxHeight().clickable(onClick = onExpand).padding(start = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(8.dp).background(
                        if (active) StickyOnline else StickyOffline,
                        CircleShape,
                    ),
                )
                Text(
                    profile?.let { "${nodeLeadingLabel(it)} ${nodeDisplayName(it)} · ${pingMillis?.let { ms -> "$ms ms" } ?: "—"}" }
                        ?: "Узел не выбран",
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier
                    .padding(end = 10.dp)
                    .size(32.dp)
                    .pressScale(interaction, 0.91f)
                    .clip(CircleShape)
                    .background(if (active) Color.White.copy(alpha = 0.22f) else colors.primary)
                    .clickable(interaction, ripple(), enabled = enabled, role = Role.Button) {
                        view.toggleTick(!active)
                        onPower()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_hray_power),
                    contentDescription = if (active) "Отключить VPN" else "Подключить VPN",
                    modifier = Modifier.size(18.dp),
                    tint = Color.White,
                )
            }
        }
    }
}

@Composable
private fun SubscriptionDock(
    group: ProfileGroup,
    index: Int?,
    busy: Boolean,
    canRefresh: Boolean,
    onOpen: () -> Unit,
    onRefresh: () -> Unit,
    onInfo: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val metadata = group.source.metadata
    val used = usedBytes(metadata.uploadBytes, metadata.downloadBytes)
    val limit = metadata.totalBytes?.takeIf { it > 0L }
    val fraction = if (used != null && limit != null) (used.toDouble() / limit).coerceIn(0.0, 1.0) else null
    val expiry = expiryDate(metadata.expiresAtEpochSeconds)
    val title = metadata.title
        ?: if (group.source.url.isEmpty()) "Локальная конфигурация"
        else index?.let { "Подписка $it" } ?: "Подписка"
    Surface(
        Modifier.fillMaxWidth(),
        color = colors.surface,
        shape = RoundedCornerShape(22.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f).clickable(role = Role.Button, onClick = onOpen),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            title,
                            fontSize = 15.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "▾",
                            fontSize = 12.sp,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Text(
                        dockSummary(group, used, limit, expiry),
                        Modifier.padding(top = 2.dp),
                        fontSize = 12.sp,
                        lineHeight = 15.sp,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CompactIconButton(onClick = onRefresh, enabled = canRefresh) {
                        RefreshGlyph(busy)
                    }
                    CompactIconButton(onClick = onInfo, enabled = true) {
                        Text("ⓘ", fontSize = 17.sp, lineHeight = 17.sp)
                    }
                }
            }
            if (fraction != null) {
                Box(
                    Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(colors.surfaceContainer),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction.toFloat().coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .background(colors.primary),
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryRow(
    sections: List<String>,
    selected: String?,
    favoriteCount: Int,
    probing: Boolean,
    pingEnabled: Boolean,
    onSelect: (String?) -> Unit,
    onPing: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LazyRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item("all") {
                HomeChip("Все", selected = selected == null) { onSelect(null) }
            }
            if (favoriteCount > 0) item("favorites") {
                HomeChip("★ Избранное", selected = selected == FavoriteCategory) { onSelect(FavoriteCategory) }
            }
            items(sections, key = { it }) { section ->
                HomeChip(
                    sectionChipLabel(section),
                    selected = selected == section,
                    maxLines = 1,
                ) { onSelect(section) }
            }
        }
        HomeChip(
            if (probing) "Отмена" else "⚡ Пинг",
            selected = false,
            accentSoft = true,
            enabled = pingEnabled,
            onClick = onPing,
        )
    }
}

@Composable
private fun HomeChip(
    label: String,
    selected: Boolean,
    accentSoft: Boolean = false,
    enabled: Boolean = true,
    maxLines: Int = 1,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val background by animateColorAsState(when {
        accentSoft -> colors.primaryContainer
        selected -> colors.primary
        else -> colors.surface
    }, tween(HrayMotion.Feedback), label = "chip background")
    val foreground by animateColorAsState(when {
        accentSoft -> colors.primary
        selected -> colors.onPrimary
        else -> colors.onSurfaceVariant
    }, tween(HrayMotion.Feedback), label = "chip label")
    Box(
        Modifier
            .heightIn(min = 32.dp)
            .clip(CircleShape)
            .background(background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) foreground else foreground.copy(alpha = 0.45f),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeProbeSummary(model: HomeModel, sorted: Boolean, toggleSort: () -> Unit) {
    val results = if (model.probing) model.probeResults.filterKeys { it in model.probeBatchIds } else model.probeResults
    val finished = results.size
    val reachable = results.values.count { it is NodeProbeResult.Reachable }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (model.probing) "Проверено $finished из ${model.probeBatchIds.size} · доступно $reachable"
                else "Порты TCP: $reachable из $finished",
                Modifier.weight(1f),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (finished > 0 && !model.probing) {
                HomeChip("По задержке", selected = sorted, onClick = toggleSort)
            }
        }
        if (model.probing) {
            LinearProgressIndicator(
                progress = { finished.toFloat() / model.probeBatchIds.size.coerceAtLeast(1) },
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainer,
            )
        }
    }
}

@Composable
private fun HomeBusyProgress() {
    val colors = MaterialTheme.colorScheme
    val bar = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
    if (LocalMotionPolicy.current.decorativeMotion) {
        LinearProgressIndicator(bar, color = colors.primary, trackColor = colors.surfaceContainer)
    } else {
        Box(bar.background(colors.primary.copy(alpha = 0.6f))
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate })
    }
}

@Composable
private fun CleanNodeRow(
    profile: VlessProfile,
    selected: Boolean,
    enabled: Boolean,
    probe: NodeProbeResult?,
    probing: Boolean,
    favorite: Boolean,
    onSelect: () -> Unit,
    onMore: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val rowColor by animateColorAsState(
        if (selected) colors.primaryContainer else colors.surface, tween(HrayMotion.Feedback),
        label = "node selection",
    )
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val threshold = with(density) { 52.dp.toPx() }
    val maxDrag = with(density) { 132.dp.toPx() }
    var dragging by remember(profile.id) { mutableStateOf(false) }
    var drag by remember(profile.id) { mutableFloatStateOf(0f) }
    val offset by animateFloatAsState(
        targetValue = if (dragging) drag else 0f,
        animationSpec = spring(stiffness = 520f, dampingRatio = 0.78f),
        label = "node swipe",
    )
    val shape = RoundedCornerShape(18.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { translationX = offset }
            .pointerInput(profile.id) {
                detectHorizontalDragGestures(
                    onDragStart = {
                        dragging = true
                        drag = 0f
                    },
                    onDragCancel = {
                        dragging = false
                        drag = 0f
                    },
                    onDragEnd = {
                        val open = drag <= -threshold
                        dragging = false
                        drag = 0f
                        if (open) {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onMore()
                        }
                    },
                    onHorizontalDrag = { change, amount ->
                        change.consume()
                        drag = (drag + amount).coerceIn(-maxDrag, 0f)
                    },
                )
            }
            .combinedClickable(
                role = Role.RadioButton,
                onClick = {
                    if (enabled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelect()
                    }
                },
                onLongClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMore()
                },
            )
            .semantics {
                this.selected = selected
                role = Role.RadioButton
            },
        color = rowColor,
        contentColor = colors.onSurface,
        shape = shape,
    ) {
        Box {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    nodeLeadingLabel(profile),
                    Modifier.widthIn(min = 22.dp),
                    fontSize = 20.sp,
                    lineHeight = 24.sp,
                    textAlign = TextAlign.Center,
                    color = colors.onSurface,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Text(
                            nodeDisplayName(profile),
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                            lineHeight = 17.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (favorite) {
                            Icon(
                                Icons.Default.Favorite,
                                contentDescription = "В избранном",
                                modifier = Modifier.size(12.dp),
                                tint = colors.primary,
                            )
                        }
                    }
                    Box(
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .background(colors.surfaceContainer)
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    ) {
                        Text(
                            protocolTag(profile),
                            fontSize = 10.sp,
                            lineHeight = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = colors.outline,
                            maxLines = 1,
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PingBadge(probe, probing)
                    Box(
                        Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onMore),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "⋮",
                            fontSize = 16.sp,
                            lineHeight = 18.sp,
                            color = colors.outline,
                        )
                    }
                }
            }
            if (selected) {
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .fillMaxHeight()
                        .padding(vertical = 10.dp)
                        .width(4.dp)
                        .background(
                            colors.primary,
                            RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp),
                        ),
                )
            }
        }
    }
}

@Composable
private fun PingBadge(probe: NodeProbeResult?, probing: Boolean) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < 0.5f
    val good = if (dark) Color(0xFF22C55E) else PingGood
    val mid = if (dark) Color(0xFFF59E0B) else PingMid
    val bad = if (dark) Color(0xFFEF4444) else PingBad
    val latency = (probe as? NodeProbeResult.Reachable)?.latencyMillis?.coerceAtLeast(1L)
    val text = when {
        probing && probe == null -> "…"
        latency != null -> "$latency ms"
        else -> "—"
    }
    val foreground = when {
        latency == null -> colors.outline
        latency < 80L -> good
        latency < 160L -> mid
        else -> bad
    }
    val background = when {
        latency == null -> colors.surfaceContainer
        latency < 80L -> good.copy(alpha = 0.14f)
        latency < 160L -> mid.copy(alpha = 0.14f)
        else -> bad.copy(alpha = 0.14f)
    }
    Surface(shape = RoundedCornerShape(10.dp), color = background, contentColor = foreground) {
        Text(
            text,
            Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            style = TextStyle(
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum",
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun CompactIconButton(
    onClick: () -> Unit,
    enabled: Boolean,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(34.dp)
            .pressScale(interaction, 0.9f)
            .clip(CircleShape)
            .background(colors.surfaceContainer)
            .clickable(interaction, ripple(), enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides
                if (enabled) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.45f),
        ) {
            content()
        }
    }
}

@Composable
private fun RefreshGlyph(spinning: Boolean) {
    if (!spinning || !LocalMotionPolicy.current.decorativeMotion) {
        Text("↻", fontSize = 17.sp, lineHeight = 17.sp)
        return
    }
    val angle = remember { Animatable(0f) }
    LaunchedEffect(Unit) { angle.animateTo(360f, HrayMotion.enter()) }
    Text(
        "↻",
        Modifier.graphicsLayer { rotationZ = angle.value },
        fontSize = 17.sp,
        lineHeight = 17.sp,
    )
}

@Composable
private fun NodeActionsSheet(
    profile: VlessProfile,
    probe: NodeProbeResult?,
    favorite: Boolean,
    canShare: Boolean,
    onToggleFavorite: () -> Unit,
    onQr: (VlessProfile) -> Unit,
    onDetails: (VlessProfile) -> Unit,
    onSettings: (VlessProfile) -> Unit,
    onChooseA2Reality: (VlessProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var isFavorite by remember(profile.id) { mutableStateOf(favorite) }
    // JSON subscriptions must never expose the server address in the details screen.
    val detailsHidden = profile.sourceFormat == VlessSourceFormat.XRAY_JSON
    ActionSheet(onDismiss) { exit ->
        Column(
            Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHandle()
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "${nodeLeadingLabel(profile)} ${nodeDisplayName(profile)}",
                    Modifier.weight(1f),
                    fontSize = 17.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                PingBadge(probe, probing = false)
            }
            Surface(
                Modifier.fillMaxWidth(),
                color = colors.surfaceContainer,
                shape = RoundedCornerShape(22.dp),
            ) {
                Text(
                    nodeTechnicalLine(profile),
                    Modifier.padding(16.dp),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurface,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetAction(
                    Modifier.weight(1f),
                    label = "QR-код",
                    enabled = canShare && !exit.pending,
                    accent = true,
                    onClick = { exit.then {
                        onDismiss()
                        onQr(profile)
                    } },
                )
                SheetAction(
                    Modifier.weight(1f),
                    label = if (isFavorite) "В избранном" else "В избранное",
                    enabled = !exit.pending,
                    onClick = {
                        isFavorite = !isFavorite
                        onToggleFavorite()
                    },
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SheetAction(
                    Modifier.weight(1f),
                    label = "Настройки",
                    enabled = !exit.pending,
                    onClick = { exit.then {
                        onDismiss()
                        onSettings(profile)
                    } },
                )
                SheetAction(
                    Modifier.weight(1f),
                    label = "Детали",
                    enabled = !detailsHidden && !exit.pending,
                    onClick = { exit.then {
                        onDismiss()
                        onDetails(profile)
                    } },
                )
            }
            if (profile.chimeraMode != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SheetAction(
                        Modifier.weight(1f),
                        label = "REALITY-сервер для A2",
                        enabled = !exit.pending,
                        onClick = { exit.then {
                            onDismiss()
                            onChooseA2Reality(profile)
                        } },
                    )
                }
            }
            if (detailsHidden) {
                Text(
                    "Скрыто для JSON-подписки",
                    Modifier.fillMaxWidth(),
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    textAlign = TextAlign.End,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun A2RealitySheet(
    profile: VlessProfile,
    candidates: List<VlessProfile>,
    selectedRealityId: String?,
    onReset: () -> Unit,
    onSelect: (VlessProfile) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val mode = profile.chimeraMode ?: return
    ActionSheet(onDismiss) { exit ->
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SheetHandle()
            Text(
                "REALITY-сервер для A2",
                fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold,
            )
            Text(
                if (mode == ChimeraMode.A1) {
                    "Сейчас профиль работает как Chimera A1 напрямую. Выберите один из добавленных REALITY-серверов (TCP + REALITY без Vision), и Hray соберёт цепочку A2: Chimera-ретранслятор → выбранный REALITY."
                } else {
                    "Сейчас профиль работает как Chimera A2. Вместо встроенного REALITY-узла можно выбрать другой добавленный REALITY-сервер (TCP + REALITY без Vision)."
                },
                fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
            )
            Surface(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                    .clickable(enabled = !exit.pending, role = Role.RadioButton) { exit.then(onReset) },
                color = if (selectedRealityId == null) colors.primaryContainer else colors.surfaceContainer,
                shape = RoundedCornerShape(14.dp),
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (selectedRealityId == null) "✓" else "○", fontWeight = FontWeight.Bold)
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (mode == ChimeraMode.A1) "A1 · напрямую без REALITY-цепочки" else "Встроенный REALITY из профиля",
                            fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Text("По умолчанию", fontSize = 11.sp, lineHeight = 14.sp, color = colors.onSurfaceVariant)
                    }
                }
            }
            if (candidates.isEmpty()) {
                Text(
                    "В списке пока нет подходящих REALITY-серверов. Добавьте отдельный REALITY-профиль (TCP + REALITY без Vision), чтобы выбрать его здесь.",
                    fontSize = 12.sp, lineHeight = 17.sp, color = colors.onSurfaceVariant,
                )
            } else {
                candidates.forEach { candidate ->
                    val selected = candidate.id == selectedRealityId
                    Surface(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                            .clickable(enabled = !exit.pending, role = Role.RadioButton) {
                                exit.then { onSelect(candidate) }
                            },
                        color = if (selected) colors.primaryContainer else colors.surfaceContainer,
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(if (selected) "✓" else "○", fontWeight = FontWeight.Bold)
                            Column(Modifier.weight(1f)) {
                                Text(
                                    nodeDisplayName(candidate),
                                    fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                                Text("REALITY · TCP", fontSize = 11.sp, lineHeight = 14.sp, color = colors.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubscriptionInfoSheet(
    group: ProfileGroup,
    index: Int?,
    canDelete: Boolean,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val metadata = group.source.metadata
    val used = usedBytes(metadata.uploadBytes, metadata.downloadBytes)
    val limit = metadata.totalBytes?.takeIf { it > 0L }
    val expiry = expiryDate(metadata.expiresAtEpochSeconds)
    val title = metadata.title
        ?: if (group.source.url.isEmpty()) "Локальная конфигурация"
        else index?.let { "Подписка $it" } ?: "Подписка"
    ActionSheet(onDismiss) { exit ->
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHandle()
            Text(title, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
            Surface(
                Modifier.fillMaxWidth(),
                color = colors.surfaceContainer,
                shape = RoundedCornerShape(22.dp),
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (used != null || limit != null) {
                        DetailLine(
                            "Трафик:",
                            when {
                                used != null && limit != null -> "${gigabytes(used)} / ${gigabytes(limit)} ГБ"
                                used != null -> "Использовано ${formatBytes(used)}"
                                else -> "Лимит ${formatBytes(limit!!)}"
                            },
                        )
                        if (used != null && limit != null) {
                            val fraction = (used.toDouble() / limit).coerceIn(0.0, 1.0).toFloat()
                            Box(
                                Modifier.fillMaxWidth().height(6.dp).clip(CircleShape).background(colors.surface),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth(fraction)
                                        .fillMaxHeight()
                                        .background(colors.primary),
                                )
                            }
                        }
                    }
                    if (expiry != null) DetailLine("Активна до:", expiry)
                    if (group.source.bindDevice) {
                        DetailLine(
                            "HWID:",
                            when (group.source.hwidFormat) {
                                HwidFormat.LEGACY_HEX -> "64 · старый формат"
                                HwidFormat.COMPACT_UUID -> "36 · UUID"
                            },
                        )
                    }
                    if (group.source.refreshedAtMillis > 0L) {
                        val date = remember(group.source.refreshedAtMillis) {
                            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                .format(Date(group.source.refreshedAtMillis))
                        }
                        DetailLine("Обновлено:", date)
                    }
                    if (group.source.nodesOnly) {
                        DetailLine("Режим:", "Только узлы · DNS и маршруты Hray")
                    }
                    metadata.announcement?.let { announcement ->
                        Text(
                            announcement,
                            Modifier.padding(top = 4.dp),
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (group.rejectedJson.isNotEmpty()) {
                        val counts = group.rejectedJson.entries.joinToString(", ") { "${it.key.code}: ${it.value}" }
                        Text(
                            "Не импортировано из JSON: ${group.rejectedJson.values.sum()} ($counts)",
                            color = colors.error,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        )
                    }
                }
            }
            SheetButton(
                label = if (group.source.url.isEmpty()) "Удалить конфигурацию" else "Удалить подписку",
                enabled = canDelete && !exit.pending,
                destructive = true,
                onClick = { exit.then(onDelete) },
            )
        }
    }
}

@Composable
private fun SubscriptionSwitchSheet(
    groups: List<ProfileGroup>,
    activeGroupId: String?,
    selectable: Boolean,
    onSelect: (ProfileGroup) -> Unit,
    onAdd: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ActionSheet(onDismiss) { exit ->
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SheetHandle()
            Text("Подписки", fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
            groups.forEachIndexed { groupIndex, group ->
                val metadata = group.source.metadata
                val used = usedBytes(metadata.uploadBytes, metadata.downloadBytes)
                val limit = metadata.totalBytes?.takeIf { it > 0L }
                val expiry = expiryDate(metadata.expiresAtEpochSeconds)
                val title = metadata.title
                    ?: if (group.source.url.isEmpty()) "Локальная конфигурация ${groupIndex + 1}"
                    else "Подписка ${groupIndex + 1}"
                val selected = group.source.id == activeGroupId
                Surface(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(18.dp))
                        .clickable(enabled = !exit.pending && selectable && group.profiles.isNotEmpty(), role = Role.Button) {
                            exit.then { onSelect(group) }
                        },
                    color = if (selected) colors.primaryContainer else colors.surfaceContainer,
                    contentColor = colors.onSurface,
                    shape = RoundedCornerShape(18.dp),
                ) {
                    Box {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    title,
                                    fontSize = 15.sp,
                                    lineHeight = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    subscriptionSummary(group, used, limit, expiry, group.profiles.size),
                                    fontSize = 12.sp,
                                    lineHeight = 16.sp,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (selected) {
                                Text("✓", fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, color = colors.primary)
                            }
                        }
                        if (selected) {
                            Box(
                                Modifier
                                    .align(Alignment.CenterStart)
                                    .fillMaxHeight()
                                    .padding(vertical = 10.dp)
                                    .width(4.dp)
                                    .background(
                                        colors.primary,
                                        RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp),
                                    ),
                            )
                        }
                    }
                }
            }
            SheetButton(
                label = "+ Добавить подписку",
                enabled = !exit.pending,
                accent = true,
                onClick = { exit.then(onAdd) },
            )
        }
    }
}

@Composable
private fun SheetAction(
    modifier: Modifier,
    label: String,
    enabled: Boolean,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Surface(
        modifier = modifier
            .height(36.dp)
            .pressScale(interaction)
            .clip(CircleShape)
            .clickable(interaction, ripple(), enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { if (!enabled) disabled() },
        shape = CircleShape,
        color = if (accent) colors.primary else colors.surfaceContainer,
        contentColor = if (accent) colors.onPrimary else colors.onSurface,
    ) {
        Box(Modifier.fillMaxSize().padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (!enabled) colors.onSurfaceVariant.copy(alpha = 0.45f)
                else if (accent) colors.onPrimary else colors.onSurface,
            )
        }
    }
}

@Composable
internal fun SheetButton(
    label: String,
    enabled: Boolean,
    accent: Boolean = false,
    destructive: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val background = when {
        destructive -> colors.error.copy(alpha = 0.14f)
        accent -> colors.primary
        else -> colors.surfaceContainer
    }
    val foreground = when {
        destructive -> colors.error
        accent -> colors.onPrimary
        else -> colors.onSurface
    }
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxWidth()
            .height(40.dp)
            .pressScale(interaction)
            .clip(CircleShape)
            .background(background)
            .clickable(interaction, ripple(), enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) foreground else foreground.copy(alpha = 0.45f),
            maxLines = 1,
        )
    }
}

@Composable
internal fun sheetScrim(): Color =
    if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Color(0xAD000000)
    else Color(0x6B0F172A)

@Composable
internal fun SheetHandle() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .padding(bottom = 2.dp)
                .width(38.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            label,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            value,
            Modifier.weight(1f),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun List<VlessProfile>.sortedWithinSections(results: Map<String, NodeProbeResult>): List<VlessProfile> {
    val sections = LinkedHashMap<String?, MutableList<VlessProfile>>()
    for (profile in this) sections.getOrPut(profile.section) { mutableListOf() }.add(profile)
    return sections.values.flatMap { group ->
        group.sortedBy { (results[it.id] as? NodeProbeResult.Reachable)?.latencyMillis ?: Long.MAX_VALUE }
    }
}

private fun dockSummary(
    group: ProfileGroup,
    used: Long?,
    limit: Long?,
    expiry: String?,
): String {
    val parts = mutableListOf<String>()
    if (used != null && limit != null) {
        parts += "${gigabytes(used)} / ${gigabytes(limit)} ГБ"
    } else if (used != null) {
        parts += "Использовано ${formatBytes(used)}"
    } else if (limit != null) {
        parts += "Лимит ${formatBytes(limit)}"
    }
    expiry?.let { parts += "до $it" }
    return parts.joinToString(" · ").ifEmpty { "${group.profiles.size} узлов" }
}

private fun gigabytes(bytes: Long): String =
    String.format(Locale.getDefault(), "%.1f", bytes.coerceAtLeast(0L) / 1_073_741_824.0)

private fun subscriptionSummary(
    group: ProfileGroup,
    used: Long?,
    limit: Long?,
    expiry: String?,
    nodeCount: Int,
): String {
    val parts = mutableListOf<String>()
    if (used != null && limit != null) parts += "${formatBytes(used)} / ${formatBytes(limit)}"
    else if (used != null) parts += "Использовано ${formatBytes(used)}"
    else if (limit != null) parts += "Лимит ${formatBytes(limit)}"
    expiry?.let { parts += "до $it" }
    parts += "$nodeCount узлов"
    return parts.joinToString(" · ")
}

private fun usedBytes(uploaded: Long?, downloaded: Long?): Long? {
    if (uploaded == null && downloaded == null) return null
    val up = uploaded ?: 0L
    val down = downloaded ?: 0L
    return if (Long.MAX_VALUE - up < down) Long.MAX_VALUE else up + down
}

private fun expiryDate(epochSeconds: Long?): String? {
    val value = epochSeconds?.takeIf { it in 1L..253_402_300_799L } ?: return null
    return DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(value * 1_000L))
}

private fun formatBytes(bytes: Long): String {
    val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
    var amount = bytes.coerceAtLeast(0L).toDouble()
    var index = 0
    while (amount >= 1024.0 && index < units.lastIndex) {
        amount /= 1024.0
        index++
    }
    return String.format(Locale.getDefault(), if (index == 0) "%.0f %s" else "%.1f %s", amount, units[index])
}

private fun nodeDisplayName(profile: VlessProfile): String {
    val flag = leadingFlag(profile.name)
    val withoutFlag = if (flag != null) profile.name.replace(flag, "") else profile.name
    return withoutFlag.trim(' ', '·', '-', '—').ifEmpty { profile.name }
}

private fun nodeInitial(name: String): String {
    val cleaned = name.removePrefix(nodeFlagForCleanup(name)).trim()
    return cleaned.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"
}

private fun nodeFlagForCleanup(name: String): String = leadingFlag(name).orEmpty()

private fun nodeLeadingLabel(profile: VlessProfile): String =
    leadingFlag(profile.name) ?: nodeInitial(profile.name)

/** Section titles carry decorative emoji from the provider; chips show plain names. */
private fun sectionChipLabel(section: String): String = sectionDisplayLabel(section)

private fun leadingFlag(text: String): String? {
    val points = text.codePoints().toArray()
    for (index in 0 until points.size - 1) {
        if (points[index] in 0x1F1E6..0x1F1FF && points[index + 1] in 0x1F1E6..0x1F1FF) {
            return String(Character.toChars(points[index])) + String(Character.toChars(points[index + 1]))
        }
    }
    return null
}

private fun protocolTag(profile: VlessProfile): String {
    val security = profile.security.trim().uppercase(Locale.ROOT).takeIf { it.isNotEmpty() && it != "NONE" }
    val transport = profile.chimeraMode?.displayName ?: when (profile.transport) {
        VlessTransport.TCP -> null
        VlessTransport.WEBSOCKET -> "WS"
        VlessTransport.XHTTP -> "XHTTP"
        VlessTransport.GRPC -> "gRPC"
        VlessTransport.HTTP_UPGRADE -> "HTTPUpgrade"
        VlessTransport.MKCP -> "mKCP"
        VlessTransport.CHIMERA -> "Chimera A1"
    }
    return listOfNotNull(security, transport).joinToString(" · ").ifEmpty { "VLESS" }
}

private fun nodeTechnicalLine(profile: VlessProfile): String {
    val security = profile.security.trim().uppercase(Locale.ROOT).ifEmpty { "NONE" }
    val transport = profile.chimeraMode?.displayName ?: when (profile.transport) {
        VlessTransport.TCP -> "TCP"
        VlessTransport.WEBSOCKET -> "WS"
        VlessTransport.XHTTP -> "XHTTP"
        VlessTransport.GRPC -> "gRPC"
        VlessTransport.HTTP_UPGRADE -> "HTTPUpgrade"
        VlessTransport.MKCP -> "mKCP"
        VlessTransport.CHIMERA -> "Chimera A1"
    }
    return "VLESS · $transport · $security · JSON+"
}

private fun probeLatency(probe: NodeProbeResult?): Int? {
    val milliseconds = (probe as? NodeProbeResult.Reachable)?.latencyMillis ?: return null
    return milliseconds.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

@Composable
private fun pingColor(millis: Int?): Color {
    if (millis == null) return MaterialTheme.colorScheme.onSurfaceVariant
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    return when {
        millis < 80 -> if (dark) Color(0xFF22C55E) else PingGood
        millis < 160 -> if (dark) Color(0xFFF59E0B) else PingMid
        else -> if (dark) Color(0xFFEF4444) else PingBad
    }
}
