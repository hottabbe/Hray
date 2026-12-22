package dev.xrayvpn

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.xrayvpn.profiles.FetchFailure
import dev.xrayvpn.profiles.FetchProblem
import dev.xrayvpn.profiles.ImportInput
import dev.xrayvpn.profiles.ImportInputs
import dev.xrayvpn.profiles.MAX_SUBSCRIPTION_BYTES
import dev.xrayvpn.profiles.NodeProbe
import dev.xrayvpn.profiles.NodeProbeResult
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.chimeraBreakerConfigured
import dev.xrayvpn.profiles.isA2RealityCandidate
import dev.xrayvpn.profiles.withA2Reality
import dev.xrayvpn.profiles.XrayJsonSubscription
import dev.xrayvpn.profiles.XrayYamlImport
import dev.xrayvpn.storage.SavedSubscription
import dev.xrayvpn.storage.HwidFormat
import dev.xrayvpn.storage.MissingSubscriptionDeviceId
import dev.xrayvpn.storage.NotificationSettings
import dev.xrayvpn.storage.NotificationSettingsStore
import dev.xrayvpn.storage.A2RealityStore
import dev.xrayvpn.storage.ScopedSettings
import dev.xrayvpn.storage.ServerSettingsStore
import dev.xrayvpn.storage.SubscriptionRepository
import dev.xrayvpn.storage.SubscriptionSchedule
import dev.xrayvpn.storage.SubscriptionScheduleSettings
import dev.xrayvpn.storage.TrafficSettings
import dev.xrayvpn.storage.TrafficSettingsStore
import dev.xrayvpn.storage.UserRoutingStore
import dev.xrayvpn.storage.withGrpcDefaults
import dev.xrayvpn.profiles.UserRouteRule
import dev.xrayvpn.ui.Appearance
import dev.xrayvpn.ui.NetworkPreset
import dev.xrayvpn.ui.activeNetworkPreset
import dev.xrayvpn.ui.applyTo
import dev.xrayvpn.ui.displayName
import dev.xrayvpn.ui.VpnScreen
import dev.xrayvpn.vpn.AppRouting
import dev.xrayvpn.vpn.AppRoutingSettings
import dev.xrayvpn.vpn.ConnectionTuning
import dev.xrayvpn.vpn.AppTcpPolicy
import dev.xrayvpn.vpn.StatusNotification
import dev.xrayvpn.vpn.SwitchResult
import dev.xrayvpn.vpn.ChimeraProfileIncompatible
import dev.xrayvpn.vpn.TraceLayer
import dev.xrayvpn.vpn.TraceLevel
import dev.xrayvpn.vpn.TraceLogger
import dev.xrayvpn.vpn.TraceMode
import dev.xrayvpn.vpn.TunnelJournal
import dev.xrayvpn.vpn.TunnelJournalEvent
import dev.xrayvpn.vpn.TunnelService
import dev.xrayvpn.vpn.TunnelRequest
import dev.xrayvpn.vpn.TunnelSession
import dev.xrayvpn.vpn.TunnelStatus
import dev.xrayvpn.vpn.DownloadProbeStatus
import dev.xrayvpn.vpn.LatencyProbe
import dev.xrayvpn.vpn.autoProbeTarget
import dev.xrayvpn.vpn.CoreConfig
import dev.xrayvpn.vpn.CoreConfigInput
import dev.xrayvpn.vpn.XrayConfigTranslator
import dev.xrayvpn.vpn.measure
import dev.xrayvpn.vpn.primaryHop
import dev.xrayvpn.update.UpdateManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.UUID

class MainActivity : ComponentActivity() {
    private val model: HomeModel by viewModels()
    private var openUpdates by mutableStateOf(false)
    private val consent = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        TraceLogger.event(TraceLayer.APP, "vpn_consent_result", "granted=${result.resultCode == RESULT_OK}")
        val pending = model.pendingRequest
        model.pendingRequest = null
        if (result.resultCode == RESULT_OK && pending != null) startTunnel(pending.request, pending.traffic)
        else model.error = "Разрешение VPN не получено"
    }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (intent?.getBooleanExtra(StatusNotification.EXTRA_CONNECT, false) == true) {
            if (savedInstanceState == null) model.connectRequest = true
            setIntent(Intent())
        }
        if (intent?.getBooleanExtra(UpdateManager.EXTRA_INSTALL_UPDATE, false) == true) {
            if (savedInstanceState == null) installDownloadedUpdate()
            setIntent(Intent())
        }
        if (intent?.getBooleanExtra(UpdateManager.EXTRA_OPEN_UPDATES, false) == true) {
            if (savedInstanceState == null) openUpdates = true
            setIntent(Intent())
        }
        if (intent?.action == Intent.ACTION_VIEW) {
            if (savedInstanceState == null) receiveImport(intent)
            setIntent(Intent())
        }
        SubscriptionSchedule.reconcile(applicationContext)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val home = model
        setContent {
            val status by TunnelSession.status.collectAsStateWithLifecycle()
            VpnScreen(
                model = home,
                status = status,
                connect = ::requestTunnel,
                choose = ::chooseNode,
                disconnect = { TunnelService.stop(this) },
                reconnect = {
                    if (TunnelSession.status.value in listOf(TunnelStatus.Active, TunnelStatus.Blocked)) {
                        model.reconnectRequest = true
                        TunnelService.stop(this)
                    }
                },
                openUpdates = openUpdates,
                onOpenUpdatesHandled = { openUpdates = false },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when {
            intent.getBooleanExtra(UpdateManager.EXTRA_INSTALL_UPDATE, false) -> installDownloadedUpdate()
            intent.getBooleanExtra(UpdateManager.EXTRA_OPEN_UPDATES, false) -> openUpdates = true
            intent.getBooleanExtra(StatusNotification.EXTRA_CONNECT, false) -> model.connectRequest = true
            else -> receiveImport(intent)
        }
    }

    private fun installDownloadedUpdate() {
        val file = UpdateManager.downloadedUpdate(this)?.file ?: return
        UpdateManager.installDownloaded(this, file)
    }

    override fun onStart() {
        super.onStart()
        val settings = NotificationSettingsStore(this).read()
        if (settings.enabled && TunnelSession.status.value in listOf(TunnelStatus.Idle, TunnelStatus.Failed)) {
            StatusNotification.post(this, false, model.selectedName())
        } else {
            StatusNotification.cancel(this)
        }
    }

    private fun receiveImport(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) {
            intent.dataString?.let { model.externalImport = ExternalImport(ImportInputs.parse(it, external = true)) }
        }
    }

    private fun requestTunnel(profile: VlessProfile) {
        if (model.pendingRequest != null || model.probing) return
        val groupId = model.selected?.takeIf { it.second == profile.id }?.first ?: return
        if (TraceLogger.mode.value != TraceMode.OFF) {
            TraceLogger.beginSession("VLESS", profile.transport.name, traceNetworkType())
        }
        TraceLogger.event(TraceLayer.APP, "connect_requested")
        model.error = null
        val traffic = model.connectionSettings(groupId, profile).current
        try {
            TraceLogger.measure(TraceLayer.ADAPTER, "profile_options_validate") { traffic.core.validateFor(profile) }
        } catch (error: ChimeraProfileIncompatible) {
            model.error = error.message
            return
        } catch (_: IllegalArgumentException) {
            TraceLogger.event(TraceLayer.APP, "profile_options_rejected", level = TraceLevel.WARN)
            model.error = "Настройки трафика несовместимы с этим узлом. Проверь фрагментирование и TCP keepalive или сбрось настройки."
            return
        }
        try {
            val routing = model.appRouting
            val appServers = model.groups.flatMap { it.profiles }.associateBy { it.id }
            val setup = ConnectionSetup(model.trafficSettings, routing,
                model.connectionTuning.resolve(
                    this, routing, traffic.core.warmTelegramOnConnect, traffic.core.warmMedia, appServers,
                ))
            val launch = TunnelRequest(
                buildConfig(profile, setup, traffic),
                traffic.vpn.copy(appRouting = setup.routing),
                setup.policies,
            )
            TunnelSession.serverName = profile.displayName
            TunnelSession.serverHost = profile.host
            TunnelSession.serverPort = profile.port
            val request = TraceLogger.measure(TraceLayer.IPC_JNI, "vpn_prepare") { VpnService.prepare(this) }
            if (request == null) {
                startTunnel(launch, setup)
            } else {
                model.pendingRequest = PendingStart(launch, setup)
                consent.launch(request)
            }
        } catch (error: ChimeraProfileIncompatible) {
            model.pendingRequest = null
            model.error = error.message
        } catch (_: Exception) {
            TraceLogger.event(TraceLayer.APP, "connect_preparation_failed", level = TraceLevel.WARN)
            model.pendingRequest = null
            model.error = "Не удалось подготовить VPN"
        }
    }

    private fun traceNetworkType(): String = runCatching {
        val manager = getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork)
        when {
            capabilities == null -> "none"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            else -> "other"
        }
    }.getOrDefault("unknown")

    private fun buildConfig(profile: VlessProfile, setup: ConnectionSetup, traffic: TrafficSettings): CoreConfig =
        TraceLogger.measure(TraceLayer.TRANS, "core_config") {
            XrayConfigTranslator.translate(
                CoreConfigInput(
                    profile, traffic.core, traffic.vpn.mtu, traffic.dns, traffic.vpn.dns,
                    setup.policies, traffic.advanced, model.userRules,
                    chimeraAutoBreaker = model.autoBreakerFor(profile.id),
                ),
            )
        }

    private fun chooseNode(group: ProfileGroup, profile: VlessProfile) {
        if (model.busy || model.probing || model.pendingRequest != null) return
        when (TunnelSession.status.value) {
            TunnelStatus.Idle, TunnelStatus.Failed -> model.select(group, profile)
            TunnelStatus.Active, TunnelStatus.Blocked -> {
                if (TunnelSession.status.value == TunnelStatus.Active && model.selected == (group.source.id to profile.id)) return
                val setup = HomeModel.connectedTraffic ?: return
                TraceLogger.event(TraceLayer.APP, "switch_requested", "transport=${profile.transport.name}")
                val config = try {
                    // Selection changes only after the switch commits. Apply the target
                    // group's overrides to the global settings of the established TUN.
                    buildConfig(profile, setup, model.connectionSettings(group.source.id, profile, setup.traffic).current)
                } catch (error: ChimeraProfileIncompatible) {
                    model.error = error.message
                    return
                } catch (_: Exception) {
                    TraceLogger.event(TraceLayer.APP, "switch_preparation_failed", level = TraceLevel.WARN)
                    model.error = "Настройки работающего туннеля несовместимы с этим узлом"
                    return
                }
                val home = model
                home.error = null
                if (!TunnelService.switch(this, config) { result ->
                        when (result) {
                            SwitchResult.Committed -> {
                                TunnelSession.serverName = profile.displayName
                                TunnelSession.serverHost = profile.host
                                TunnelSession.serverPort = profile.port
                                home.select(group, profile)
                            }
                            SwitchResult.RolledBack -> home.error = "Не удалось сменить узел. Предыдущий узел восстановлен"
                            SwitchResult.Blocked -> home.error = "Ядро не запустилось. Трафик заблокирован; выбери другой узел или отключи VPN"
                            SwitchResult.Cancelled -> Unit
                        }
                    }) home.error = "Не удалось начать смену узла"
            }
            TunnelStatus.Starting, TunnelStatus.Switching, TunnelStatus.Stopping -> Unit
        }
    }

    private fun startTunnel(request: TunnelRequest, traffic: ConnectionSetup) {
        if (TunnelService.start(this, request)) {
            HomeModel.connectedTraffic = traffic
            model.markTunnelSettingsApplied()
        } else {
            TraceLogger.event(TraceLayer.APP, "service_start_rejected", level = TraceLevel.WARN)
            model.error = "Не удалось запустить VPN"
        }
    }
}

internal class ConnectionSetup(val traffic: TrafficSettings, val routing: AppRoutingSettings, val policies: List<AppTcpPolicy>)
internal class PendingStart(val request: TunnelRequest, val traffic: ConnectionSetup)
internal class ExternalImport(val input: ImportInput)

internal class HomeModel(application: Application) : AndroidViewModel(application) {
    companion object {
        // The service and activity share a process; remember settings actually applied to its TUN.
        var connectedTraffic: ConnectionSetup? = null
        private var changesPending by mutableStateOf(false)
    }
    private val subscriptions = SubscriptionRepository(application)
    var subscriptionSchedule by mutableStateOf(SubscriptionSchedule.read(application))
        private set

    fun saveSubscriptionSchedule(settings: SubscriptionScheduleSettings) {
        SubscriptionSchedule.write(getApplication<Application>(), settings)
        subscriptionSchedule = settings
    }
    private val trafficStore = TrafficSettingsStore(application)
    private val serverSettingsStore = ServerSettingsStore(application)
    private val a2RealityStore = A2RealityStore(application)
    var a2RealityOverrides by mutableStateOf(a2RealityStore.read())
        private set
    private val userRoutingStore = UserRoutingStore(application)
    private val notificationStore = NotificationSettingsStore(application)
    var notificationSettings by mutableStateOf(notificationStore.read())
        private set
    var userRules by mutableStateOf(userRoutingStore.load())
        private set
    var appRouting by mutableStateOf(AppRouting.load(application))
        private set
    var connectionTuning by mutableStateOf(ConnectionTuning.load(application))
        private set

    fun saveConnectionTuning(value: ConnectionTuning) {
        if (value == connectionTuning) return
        ConnectionTuning.save(getApplication<Application>(), value)
        connectionTuning = value
        markTunnelSettingsChanged()
    }
    var trafficSettings by mutableStateOf(trafficStore.read())
        private set
    private val preferences = application.getSharedPreferences("presentation", Application.MODE_PRIVATE)
    var proMode by mutableStateOf(preferences.getBoolean("pro_mode", false))
        private set
    private var customNetworkProfile by mutableStateOf(preferences.getBoolean("custom_network_profile", false))
    val networkPreset: NetworkPreset
        get() = if (customNetworkProfile) NetworkPreset.CUSTOM else activeNetworkPreset(trafficSettings)
    val tunnelSettingsPending: Boolean get() = changesPending
    var reconnectRequest by mutableStateOf(false)

    fun saveProMode(enabled: Boolean) {
        preferences.edit().putBoolean("pro_mode", enabled).apply()
        proMode = enabled
    }

    fun markTunnelSettingsApplied() {
        changesPending = false
    }

    private fun markTunnelSettingsChanged() {
        if (TunnelSession.status.value !in listOf(TunnelStatus.Idle, TunnelStatus.Failed)) changesPending = true
    }
    var groups by mutableStateOf(emptyList<ProfileGroup>())
        private set
    var selected by mutableStateOf<Pair<String, String>?>(null)
        private set
    var appearance by mutableStateOf(Appearance.entries.find { it.name == preferences.getString("appearance", null) } ?: Appearance.System)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
    var hwidRecoveryGroup by mutableStateOf<ProfileGroup?>(null)
        private set
    var canRetryNodesOnly by mutableStateOf(false)
        private set
    // Keep just the latest rejected foreground response in memory, not in logs or preferences.
    var rejectedSubscriptionJson by mutableStateOf<String?>(null)
        private set
    var externalImport by mutableStateOf<ExternalImport?>(null)
    var connectRequest by mutableStateOf(false)
    var importRevision by mutableStateOf(0)
        private set
    var pendingRequest by mutableStateOf<PendingStart?>(null)
    private var probeJob: Job? = null
    var probing by mutableStateOf(false)
        private set
    var probeResults by mutableStateOf(emptyMap<String, NodeProbeResult>())
        private set
    var probeBatchIds by mutableStateOf(emptySet<String>())
        private set
    var probeGroupId by mutableStateOf<String?>(null)
        private set

    fun connectionSettings(groupId: String, profile: VlessProfile?, base: TrafficSettings = trafficSettings): ScopedSettings {
        val shared = ScopedSettings(base, serverSettingsStore.read(groupId, null))
        if (profile == null) return shared
        val parent = shared.current.withGrpcDefaults(profile.primaryHop.grpc)
        return ScopedSettings(parent, serverSettingsStore.read(groupId, profile.id))
    }

    fun saveConnectionSettings(groupId: String, profileId: String?, parent: TrafficSettings, value: TrafficSettings) {
        val active = selected?.takeIf { it.first == groupId && (profileId == null || it.second == profileId) }
        val changed = if (active == null) false else {
            val previous = serverSettingsStore.read(groupId, profileId).applyTo(parent)
            if (profileId != null) previous != value else {
                val node = serverSettingsStore.read(groupId, active.second)
                node.applyTo(previous) != node.applyTo(value)
            }
        }
        serverSettingsStore.write(groupId, profileId, parent, value)
        if (changed) markTunnelSettingsChanged()
    }

    fun saveA2Reality(profileId: String, realityProfileId: String?) {
        if (a2RealityOverrides[profileId] == realityProfileId) return
        a2RealityStore.write(profileId, realityProfileId)
        a2RealityOverrides = a2RealityOverrides.toMutableMap().apply {
            if (realityProfileId.isNullOrBlank()) remove(profileId) else put(profileId, realityProfileId)
        }
        runOperation("Не удалось применить REALITY-сервер для A2") {
            reloadGroups()
            if (selected?.second == profileId) markTunnelSettingsChanged()
        }
    }

    fun saveUserRules(value: List<UserRouteRule>) {
        if (value == userRules) return
        userRoutingStore.save(value)
        userRules = value
        markTunnelSettingsChanged()
    }

    fun saveNotificationSettings(value: NotificationSettings) {
        val serverNameVisibilityChanged = notificationSettings.showServerName != value.showServerName
        notificationStore.write(value)
        notificationSettings = value
        TunnelService.refreshNotification(value)
        val tunnelStatus = TunnelSession.status.value
        if (serverNameVisibilityChanged && value.enabled &&
            (tunnelStatus == TunnelStatus.Idle || tunnelStatus == TunnelStatus.Failed)
        ) {
            StatusNotification.post(getApplication<Application>(), false, selectedName())
        }
    }

    fun selectedName(): String? = selected?.let { (groupId, profileId) ->
        groups.firstOrNull { it.source.id == groupId }?.profiles?.firstOrNull { it.id == profileId }?.displayName
    }

    fun saveTraffic(value: TrafficSettings) {
        if (value == trafficSettings) return
        saveCustomNetworkProfile(value != TrafficSettings())
        writeTraffic(value)
    }

    fun applyNetworkPreset(preset: NetworkPreset) {
        writeTraffic(preset.applyTo(trafficSettings))
        saveCustomNetworkProfile(false)
    }

    private fun saveCustomNetworkProfile(custom: Boolean) {
        if (customNetworkProfile == custom) return
        customNetworkProfile = custom
        preferences.edit().putBoolean("custom_network_profile", custom).apply()
    }

    private fun writeTraffic(value: TrafficSettings) {
        if (value == trafficSettings) return
        trafficStore.write(value)
        trafficSettings = value
        markTunnelSettingsChanged()
        TunnelJournal.record(
            TunnelJournalEvent.FeatureSettings(
                warm = value.core.warmTelegramOnConnect,
                warmRefill = value.core.warmRefill,
                warmMedia = value.core.warmMedia,
                icmpUdp443 = value.core.icmpUdp443,
                udpMux = value.core.udpMux,
                fastDial = value.core.fastDialBudget,
            ),
        )
    }

    fun resetConnectionSettings() {
        saveTraffic(TrafficSettings())
        saveAppRouting(AppRoutingSettings())
        saveConnectionTuning(ConnectionTuning())
    }

    fun saveAppRouting(settings: AppRoutingSettings) {
        if (settings == appRouting) return
        AppRouting.save(getApplication<Application>(), settings)
        appRouting = settings
        markTunnelSettingsChanged()
    }

    fun cancelProbes() {
        probeJob?.cancel()
    }

    fun probeAll(groupId: String? = null) {
        if (probing || busy || pendingRequest != null) return
        val status = TunnelSession.status.value
        if (status != TunnelStatus.Idle && status != TunnelStatus.Failed && status != TunnelStatus.Active) return
        val profiles = groups.filter { groupId == null || it.source.id == groupId }
            .flatMap { it.profiles }.distinctBy { it.id }
        if (profiles.isEmpty()) return
        // With an active tunnel, probe sockets must leave through the underlying network: otherwise
        // the TCP connect would run inside the VPN and describe the tunnel's route, not reachability.
        val underlay = if (status == TunnelStatus.Active) underlayNetwork(getApplication<Application>()) else null
        if (status == TunnelStatus.Active && underlay == null) {
            TraceLogger.event(TraceLayer.APP, "probe_underlay_unavailable", level = TraceLevel.WARN)
            error = "Не удалось направить проверку узлов в обход туннеля"
            return
        }
        val probe = if (underlay != null) {
            NodeProbe(
                resolve = { host -> withContext(Dispatchers.IO) { underlay.getAllByName(host).toList() } },
                connect = { address, port, timeout -> connectProbeVia(underlay, address, port, timeout) },
            )
        } else {
            NodeProbe()
        }
        probing = true
        error = null
        probeGroupId = groupId
        probeBatchIds = profiles.mapTo(mutableSetOf()) { it.id }
        probeResults = probeResults - probeBatchIds
        probeJob = viewModelScope.launch {
            try {
                probe.measure(profiles) { id, result -> probeResults = probeResults + (id to result) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "Не удалось завершить проверку узлов"
            } finally {
                probing = false
            }
        }
    }
    private var loaded by mutableStateOf(false)
    val canImport: Boolean get() = loaded && !busy && !probing
    private var loadedRevision = -1L
    private var autoBreakerJob: Job? = null
    private var breakerReconnectPending = false
    private var breakerReconnectProfileId: String? = null
    // Runtime-only per-profile fallback; never persisted into global traffic settings.
    private val autoBreakerProfiles = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    var breakerNotice by mutableStateOf<String?>(null)
        private set

    fun dismissBreakerNotice() {
        breakerNotice = null
    }

    fun autoBreakerFor(profileId: String): Boolean = profileId in autoBreakerProfiles

    init {
        viewModelScope.launch {
            TunnelSession.status.collect { status ->
                // Probes are now allowed while the tunnel is Active, so only transitional or
                // blocked states cancel them; Active keeps running on the protected sockets.
                if (status == TunnelStatus.Starting || status == TunnelStatus.Switching ||
                    status == TunnelStatus.Stopping || status == TunnelStatus.Blocked
                ) cancelProbes()
                if (status == TunnelStatus.Active) {
                    if (breakerReconnectPending) {
                        breakerReconnectPending = false
                        val profileId = breakerReconnectProfileId
                        breakerReconnectProfileId = null
                        if (profileId != null && profileId in autoBreakerProfiles) {
                            breakerNotice = "Обнаружено ограничение 16 КБ. 16KB-Breaker включён автоматически для этого профиля, туннель переподключён."
                        }
                    }
                    scheduleAutoBreakerCheck()
                } else {
                    if (status == TunnelStatus.Failed && breakerReconnectPending) {
                        breakerReconnectPending = false
                        breakerReconnectProfileId = null
                        breakerNotice = "Не удалось переподключить туннель с 16KB-Breaker. Проверьте профиль или сеть."
                    }
                    if (status != TunnelStatus.Idle && status != TunnelStatus.Failed) autoBreakerJob?.cancel()
                }
            }
        }
        runOperation("Не удалось открыть сохранённые подписки") {
            reloadGroups()
            val savedGroup = preferences.getString("selectedGroup", null)
            val savedProfile = preferences.getString("selectedProfile", null)
            selected = groups.firstOrNull { it.source.id == savedGroup }
                ?.let { group -> group.profiles.firstOrNull { it.id == savedProfile }?.let { group.source.id to it.id } }
            loaded = true
        }
        viewModelScope.launch {
            combine(
                SubscriptionRepository.changes,
                TunnelSession.status,
                snapshotFlow { loaded && !busy && !probing && pendingRequest == null },
            ) { version, status, ready ->
                version.takeIf { ready && (status == TunnelStatus.Idle || status == TunnelStatus.Failed) }
            }.collectLatest { version ->
                if (version == null || version <= loadedRevision) return@collectLatest
                try {
                    reloadGroups()
                    validateSelection()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = "Не удалось прочитать обновлённые подписки"
                }
            }
        }
    }

    private fun scheduleAutoBreakerCheck() {
        val selectedPair = selected ?: return
        val profile = groups.firstOrNull { it.source.id == selectedPair.first }
            ?.profiles?.firstOrNull { it.id == selectedPair.second } ?: return
        if (profile.chimeraBreakerConfigured || profile.id in autoBreakerProfiles) return
        val target = autoProbeTarget(profile) ?: return
        if (autoBreakerJob?.isActive == true) return
        val profileId = profile.id
        autoBreakerJob = viewModelScope.launch {
            delay(1200)
            if (TunnelSession.status.value != TunnelStatus.Active) return@launch
            val report = withContext(Dispatchers.IO) {
                runCatching {
                    LatencyProbe.checkDownload(
                        target.origin, target.healthPath, target.payloadPath, target.authorization,
                    )
                }.getOrNull()
            } ?: return@launch
            if (TunnelSession.status.value != TunnelStatus.Active || selected != selectedPair) return@launch
            if (report.status != DownloadProbeStatus.FROZEN_16KB) return@launch
            if (profileId in autoBreakerProfiles) return@launch
            TraceLogger.event(TraceLayer.APP, "auto_16kb_breaker_enabled", level = TraceLevel.WARN)
            autoBreakerProfiles += profileId
            breakerReconnectPending = true
            breakerReconnectProfileId = profileId
            breakerNotice = "Обнаружено ограничение 16 КБ. Включаю автоматический обход 16KB-Breaker для этого профиля и переподключаю туннель…"
            reconnectRequest = true
            TunnelService.stop(getApplication())
        }
    }

    fun import(input: ImportInput, bindDevice: Boolean, nodesOnly: Boolean = false) {
        when (input) {
            is ImportInput.Subscription -> importSubscription(input.url, bindDevice, nodesOnly)
            is ImportInput.Local -> importLocalContent { XrayYamlImport.normalize(input.body) }
            is ImportInput.Rejected -> error = input.message
        }
    }

    private fun importSubscription(url: String, bindDevice: Boolean, nodesOnly: Boolean) =
        runOperation("Не удалось сохранить подписку на устройстве") {
            if (!loaded) return@runOperation
            if (groups.any { it.source.url == url }) {
                error = "Эта подписка уже добавлена"
                return@runOperation
            }
            if (groups.count { it.source.url.isNotEmpty() } >= 10) {
                error = "В тестовой версии можно сохранить до 10 подписок"
                return@runOperation
            }
            val source = withContext(Dispatchers.IO) {
                importStage("загрузка подписки") {
                    subscriptions.downloadNew(UUID.randomUUID().toString(), url, bindDevice, HwidFormat.COMPACT_UUID,
                        nodesOnly, ::parseDownloadedProfiles)
                }
            }
            subscriptions.add(source)
            reloadGroups()
            if (selected == null) groups.firstOrNull { it.source.id == source.id }?.let { select(it, it.profiles.first()) }
            importRevision++
        }

    fun dismissHwidRecovery() {
        hwidRecoveryGroup = null
    }

    fun refresh(group: ProfileGroup, originalDeviceId: String? = null) {
        // A refresh may run while the tunnel is Active, but never during a tunnel transition.
        if (TunnelSession.status.value !in listOf(TunnelStatus.Idle, TunnelStatus.Failed, TunnelStatus.Active)) return
        runOperation("Не удалось обновить подписку. Предыдущие узлы сохранены") {
            if (group.source.url.isEmpty()) return@runOperation
            hwidRecoveryGroup = null
            try {
                subscriptions.refresh(
                    group.source.id, originalDeviceId = originalDeviceId, parse = ::parseDownloadedProfiles,
                )
            } catch (_: MissingSubscriptionDeviceId) {
                hwidRecoveryGroup = group
                return@runOperation
            }
            reloadGroups()
            validateSelection()
        }
    }

    private fun validateSelection() {
        val current = selected
        if (current != null && groups.none { it.source.id == current.first && it.profiles.any { profile -> profile.id == current.second } }) {
            setSelection(null)
            error = "Выбранный узел исчез из подписки. Выберите узел заново"
        }
    }

    fun delete(group: ProfileGroup) = runOperation("Не удалось удалить подписку") {
        subscriptions.delete(group.source.id)
        withContext(Dispatchers.IO) { serverSettingsStore.delete(group.source.id, group.profiles.map { it.id }) }
        reloadGroups()
        if (selected?.first == group.source.id) setSelection(null)
    }

    fun select(group: ProfileGroup, profile: VlessProfile) {
        setSelection(group.source.id to profile.id)
    }

    private fun setSelection(value: Pair<String, String>?) {
        selected = value
        preferences.edit().putString("selectedGroup", value?.first).putString("selectedProfile", value?.second).apply()
    }

    fun setTheme(value: Appearance) {
        appearance = value
        preferences.edit().putString("appearance", value.name).apply()
    }

    fun importLocal(uri: Uri) = importLocalContent {
        require(uri.scheme == "content")
        val resolver = getApplication<Application>().contentResolver
        val displayName = runCatching {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && cursor.moveToFirst()) cursor.getString(column) else null
                }
        }.getOrNull().orEmpty()
        val input = resolver.openInputStream(uri)
            ?: throw ImportFailure("Не удалось открыть файл")
        val text = input.use {
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            while (true) {
                val count = it.read(buffer)
                if (count < 0) break
                if (bytes.size() + count > MAX_SUBSCRIPTION_BYTES) throw ImportFailure("Файл конфигурации слишком большой")
                bytes.write(buffer, 0, count)
            }
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        }
        val yaml = displayName.substringAfterLast('.', "").equals("yaml", true) ||
            displayName.substringAfterLast('.', "").equals("yml", true) ||
            runCatching { resolver.getType(uri) }.getOrNull() in
            setOf("application/yaml", "application/x-yaml", "text/yaml", "text/x-yaml")
        if (yaml) {
            try {
                XrayYamlImport.toJson(text)
            } catch (_: IllegalArgumentException) {
                throw ImportFailure("В YAML-файле ожидается конфигурация Xray")
            }
        } else XrayYamlImport.normalize(text)
    }

    private fun importLocalContent(read: () -> String) = runOperation("Не удалось прочитать или сохранить конфигурацию") {
        if (!loaded) return@runOperation
        val local = groups.filter { it.source.url.isEmpty() }
        if (local.size >= 30) throw ImportFailure("Можно сохранить до 30 локальных конфигураций")
        val used = local.sumOf { it.source.body.length }
        val group = withContext(Dispatchers.IO) {
            val body = read().trim()
            if (body.length > MAX_SUBSCRIPTION_BYTES || used + body.length > 2 * MAX_SUBSCRIPTION_BYTES) {
                throw ImportFailure("Список локальных конфигураций слишком большой")
            }
            // Store each original record (including JSON or Base64) separately, not as a mixed feed.
            val profiles = parseProfiles(body)
            ProfileGroup(SavedSubscription(UUID.randomUUID().toString(), "", body), profiles)
        }
        if (local.flatMap { it.profiles }.map { it.id }.toSet()
                .containsAll(group.profiles.map { it.id })) throw ImportFailure("Эти узлы уже добавлены")
        subscriptions.add(group.source)
        reloadGroups()
        if (selected == null) select(group, group.profiles.first())
        importRevision++
    }

    private fun parseDownloadedProfiles(body: String, nodesOnly: Boolean) {
        try {
            parseProfiles(body, nodesOnly)
        } catch (failure: ImportFailure) {
            throw ImportFailure(failure.message.orEmpty(), failure.canRetryNodesOnly, body.takeIf(::looksLikeSubscriptionJson))
        }
    }

    private fun parseProfiles(body: String, nodesOnly: Boolean = false): List<VlessProfile> {
        val rejected = linkedSetOf<XrayJsonSubscription.Rejection>()
        val profiles = try {
            importStage("разбор") { SubscriptionParser.parse(body, nodesOnly) { rejected.add(it) } }
        } catch (_: IllegalArgumentException) {
            throw ImportFailure("Подписка превышает лимит размера или количества узлов")
        }
        if (profiles.isEmpty()) {
            val content = body.trimStart { it.isWhitespace() || it == '\uFEFF' }
            val message = when {
                content.isEmpty() -> "Сервер вернул пустую подписку"
                content.startsWith('<') -> "Сервер вернул веб-страницу вместо списка узлов"
                rejected.isNotEmpty() -> "Не удалось импортировать ни одного профиля из JSON. Код: " +
                    rejected.take(4).joinToString(", ") { it.code }
                content.startsWith('{') || content.startsWith('[') -> "В этом JSON нет совместимой конфигурации VLESS"
                else -> "Подписка скачана, но в ней нет поддерживаемых VLESS-узлов"
            }
            throw ImportFailure(message, !nodesOnly && rejected.any {
                it == XrayJsonSubscription.Rejection.DNS || it == XrayJsonSubscription.Rejection.INBOUND ||
                    it == XrayJsonSubscription.Rejection.ROUTING
            })
        }
        return profiles
    }

    private suspend fun reloadGroups() {
        val revision = SubscriptionRepository.changes.value
        val sources = subscriptions.read()
        val next = withContext(Dispatchers.Default) {
            importStage("чтение") {
                sources.map { source ->
                    val rejected = mutableMapOf<XrayJsonSubscription.Rejection, Int>()
                    val profiles = SubscriptionParser.parse(source.body, source.nodesOnly) { reason ->
                        rejected[reason] = (rejected[reason] ?: 0) + 1
                    }
                    ProfileGroup(source, profiles, rejected)
                }
            }
        }
        if (revision < loadedRevision) return
        loadedRevision = revision
        val realityCandidates = next.flatMap { it.profiles }
            .filter { it.isA2RealityCandidate }
            .associateBy { it.id }
        val overrides = a2RealityOverrides
        groups = next.map { group ->
            ProfileGroup(group.source, group.profiles.map { profile ->
                val selectedReality = overrides[profile.id]?.let(realityCandidates::get)
                if (selectedReality == null) profile else profile.withA2Reality(selectedReality) ?: profile
            }, group.rejectedJson)
        }
        val ids = next.flatMap { it.profiles }.mapTo(hashSetOf()) { it.id }
        probeResults = probeResults.filterKeys { it in ids }
    }

    private fun runOperation(message: String, work: suspend () -> Unit) {
        if (busy || probing) return
        busy = true
        error = null
        canRetryNodesOnly = false
        viewModelScope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: FetchFailure) {
                error = failure.userMessage()
            } catch (failure: ImportFailure) {
                error = failure.message
                canRetryNodesOnly = failure.canRetryNodesOnly
                failure.rejectedJson?.let { rejectedSubscriptionJson = it }
            } catch (failure: LinkageError) {
                error = importRuntimeError("импорт", failure)
            } catch (_: Exception) {
                error = message
            } finally {
                busy = false
            }
        }
    }
}

private class ImportFailure(
    message: String,
    val canRetryNodesOnly: Boolean = false,
    val rejectedJson: String? = null,
) : Exception(message)

internal fun looksLikeSubscriptionJson(body: String): Boolean =
    body.firstOrNull { !it.isWhitespace() && it != '\uFEFF' } in setOf('{', '[')

private inline fun <T> importStage(stage: String, block: () -> T): T = try {
    block()
} catch (failure: LinkageError) {
    throw ImportFailure(importRuntimeError(stage, failure))
}

private fun importRuntimeError(stage: String, failure: LinkageError): String {
    // Do not display the exception message or the request: neither is needed to identify the call.
    val frames = failure.stackTrace
    val callSites = listOfNotNull(frames.firstOrNull(), frames.firstOrNull { it.className.startsWith("dev.xrayvpn.") })
        .distinct().joinToString(" → ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
    return "Ошибка импорта ($stage): ${failure.javaClass.simpleName}" +
        if (callSites.isEmpty()) "" else "\n$callSites"
}

private fun FetchFailure.userMessage(): String = when (problem) {
    FetchProblem.Url -> "Нужна полная ссылка подписки, начинающаяся с https://"
    FetchProblem.Destination -> "Не удалось подтвердить публичный адрес сервера подписки"
    FetchProblem.Redirect -> "Ссылка ведёт через неподдерживаемое перенаправление. Попробуйте конечную HTTPS-ссылку"
    FetchProblem.Dns -> "Не удалось найти сервер подписки (DNS)"
    FetchProblem.Tls -> "Не удалось установить защищённое соединение с сервером (TLS)"
    FetchProblem.Timeout -> "Сервер подписки не ответил вовремя"
    FetchProblem.Http -> httpStatus?.let { "Сервер подписки вернул HTTP $it" } ?: "Сервер подписки не ответил по HTTP"
    FetchProblem.Size -> "Подписка слишком большая"
    FetchProblem.Body -> "Сервер вернул подписку в неподдерживаемой кодировке"
    FetchProblem.Network -> "Не удалось скачать подписку. Проверьте интернет и попробуйте снова"
    FetchProblem.DeviceIdRequired -> "Сервер требует HWID. Если флажок уже включён, провайдер не принял привязку"
    FetchProblem.DeviceLimit -> "Сервер сообщил, что лимит устройств исчерпан. Освободите слот у провайдера"
}

internal class ProfileGroup(
    val source: SavedSubscription,
    val profiles: List<VlessProfile>,
    val rejectedJson: Map<XrayJsonSubscription.Rejection, Int> = emptyMap(),
)

/**
 * Underlying (non-VPN) network used for probe traffic. Mirrors TunnelService's socket binding:
 * the active network is preferred when it is not a VPN, otherwise the first internet-capable
 * non-VPN network. Returns null when no protected path exists.
 */
private fun underlayNetwork(context: Context): Network? {
    val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val active = manager.activeNetwork
    if (manager.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true) {
        return active
    }
    return manager.allNetworks.firstOrNull { network ->
        manager.getNetworkCapabilities(network)?.let { caps ->
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        } == true
    }
}

/** Binds the probe socket to the underlay network so it bypasses the active tunnel. */
private suspend fun connectProbeVia(
    network: Network,
    address: InetAddress,
    port: Int,
    timeoutMillis: Int,
): Long = runInterruptible(Dispatchers.IO) {
    Socket().use { socket ->
        network.bindSocket(socket)
        val target = InetSocketAddress(address, port)
        val started = SystemClock.elapsedRealtime()
        socket.connect(target, timeoutMillis)
        SystemClock.elapsedRealtime() - started
    }
}
