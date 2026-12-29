package dev.xrayvpn.vpn

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import dev.xrayvpn.BuildConfig
import dev.xrayvpn.profiles.ChimeraTrafficProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque
import java.util.Collections

internal enum class TunnelStartOutcome { Started, Failed, Cancelled }
internal enum class JournalPhase {
    StartQueue, InterfaceSetup, CoreStartup, StartResultDispatch,
    SwitchQueue, PreviousCoreStop, CandidateCoreStart, CandidateCleanup,
    RollbackCoreStart, RollbackCleanup, SwitchResultDispatch,
    CoreSocketCallbacks, CoreBootstrapResolver, CoreRunApi, CoreStopApi, CoreResetResolver,
}
internal enum class JournalFailureStage { ServiceLaunch, Foreground, RequestMissing, Consent, Interface, NativeStartup, NativeShutdown }
internal enum class JournalFailureKind { Rejected, Permission, InvalidInput, Runtime, Linkage }
internal enum class JournalLan { RoutedThroughVpn, Bypassed, BypassUnsupported }
internal enum class JournalTransport { Tcp, WebSocket, XHttp, Chimera, Other }
internal enum class JournalSecurity { Tls, Reality, Other }
internal enum class JournalChimera(val label: String) {
    Off("off"), A1("A1"), A2("A2"),
}
internal enum class JournalVision { Off, Standard, Udp443Allowed }
internal enum class JournalMux { Off, TcpAndUdp, TcpOnly, UdpOnly, EnabledWithoutConcurrency }
internal enum class JournalUdp443 { Default, Allow, Reject, Skip }
internal enum class JournalSniffing { Off, RouteOnly, DestinationOverride }
internal enum class JournalKeepalive { Default, Disabled, Custom }
internal enum class JournalConnectivity { Absent, Unvalidated, Validated }

// Only app-generated operational events belong here. Never add free-form input or native logs.
internal sealed interface TunnelJournalEvent {
    data class CaptureStarted(val status: TunnelStatus, val versionCode: Int, val androidApi: Int, val restored: Boolean) : TunnelJournalEvent
    data object CaptureStopped : TunnelJournalEvent
    data object RawLoggingUnavailable : TunnelJournalEvent
    data class PreviousProcess(val line: String) : TunnelJournalEvent
    data class Failure(val stage: JournalFailureStage, val kind: JournalFailureKind) : TunnelJournalEvent
    data class StatusChanged(val status: TunnelStatus) : TunnelJournalEvent
    data class StartFinished(val outcome: TunnelStartOutcome, val durationMillis: Long) : TunnelJournalEvent
    data class SwitchFinished(val outcome: SwitchResult, val durationMillis: Long) : TunnelJournalEvent
    data class PhaseFinished(val phase: JournalPhase, val durationMillis: Long, val completed: Boolean) : TunnelJournalEvent
    data class InterfaceSettings(
        val appRouting: AppRoutingMode,
        val selectedAppCount: Int,
        val mtu: Int,
        val lan: JournalLan,
        val customVpnDns: Boolean,
        val networkBootstrapDns: Boolean,
    ) : TunnelJournalEvent
    data class CoreSettings(
        val transport: JournalTransport,
        val security: JournalSecurity,
        val vision: JournalVision,
        val mux: JournalMux,
        val udp443: JournalUdp443,
        val fragmentation: Boolean,
        val keepalive: JournalKeepalive,
        val keepaliveIdleSeconds: Int,
        val keepaliveIntervalSeconds: Int,
        val sniffing: JournalSniffing,
        val coreDns: Boolean,
        val tunedAppCount: Int,
        val vlessOutbounds: Int,
        val chainedOutbounds: Int,
        val fragmentedOutbounds: Int,
        val routeCount: Int,
        val tcpFastOpen: Boolean,
        val telegramWarm: Boolean,
        val chimera: JournalChimera = JournalChimera.Off,
        val chimeraTraffic: ChimeraTrafficProfile = ChimeraTrafficProfile.STANDARD,
        val chimeraBreaker: Boolean = false,
        val chimeraTls13Full: Boolean = false,
    ) : TunnelJournalEvent
    data class FeatureSettings(
        val warm: Boolean,
        val warmRefill: Boolean,
        val warmMedia: Boolean,
        val icmpUdp443: Boolean,
        val udpMux: Boolean,
        val fastDial: Boolean,
    ) : TunnelJournalEvent
    data class Underlay(
        val wifi: JournalConnectivity,
        val mobile: JournalConnectivity,
        val other: JournalConnectivity,
    ) : TunnelJournalEvent
    data object UnderlayUnavailable : TunnelJournalEvent
    data object UserMarkedDelay : TunnelJournalEvent
    data object TunedTcpOwnerRecognized : TunnelJournalEvent
}

internal data class TunnelJournalEntry(
    val id: Long,
    val elapsedMillis: Long,
    val event: TunnelJournalEvent,
)

internal data class TunnelJournalState(
    val capturing: Boolean = false,
    val entries: List<TunnelJournalEntry> = emptyList(),
)

internal object TunnelJournal {
    private val store = TunnelJournalStore {
        SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()
    }

    val state = store.state
    val capture = store.capture

    fun initialize(context: Context) {
        val prefs = context.getSharedPreferences("tunnel_journal", Context.MODE_PRIVATE)
        store.installPersistence(
            { TunnelJournalState(
                prefs.getBoolean("enabled", false),
                decodeJournalArchive(prefs.getString("entries", null).orEmpty()),
            ) },
            { snapshot ->
                prefs.edit().putBoolean("enabled", snapshot.capturing)
                    .putString("entries", snapshot.entries.joinToString("\n") { it.archiveLine() })
                    .apply()
            },
            metadata(TunnelStatus.Idle, restored = true),
        )
    }

    fun setCapturing(enabled: Boolean) = store.setCapturing(enabled, if (enabled) metadata(TunnelSession.status.value) else null)
    private fun metadata(status: TunnelStatus, restored: Boolean = false) =
        TunnelJournalEvent.CaptureStarted(status, BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT, restored)

    fun failure(stage: JournalFailureStage, error: Throwable) = record(TunnelJournalEvent.Failure(stage, when (error) {
        is LinkageError -> JournalFailureKind.Linkage
        is SecurityException -> JournalFailureKind.Permission
        is IllegalArgumentException -> JournalFailureKind.InvalidInput
        else -> JournalFailureKind.Runtime
    }))
    fun record(event: TunnelJournalEvent) = store.record(event)
    fun record(capture: JournalCapture, event: TunnelJournalEvent) = store.record(capture, event)
    fun begin(): JournalSpan? = store.begin(capture.value)
    fun begin(capture: JournalCapture): JournalSpan? = store.begin(capture)
    fun finish(span: JournalSpan, event: (Long) -> TunnelJournalEvent) = store.finish(span, event)
    fun remove(id: Long) = store.remove(id)
    fun clear() = store.clear()
}

// Identity scopes work to the opt-in that was active when the measurement started.
internal class JournalCapture

internal class JournalSpan(
    val capture: JournalCapture,
    val startedMillis: Long,
)

internal inline fun <T> JournalSpan?.measure(phase: JournalPhase, block: () -> T): T {
    val timing = this?.let { TunnelJournal.begin(it.capture) } ?: return block()
    var completed = false
    try {
        return block().also { completed = true }
    } finally {
        TunnelJournal.finishPhase(timing, phase, completed)
    }
}

internal fun TunnelJournal.finishPhase(span: JournalSpan?, phase: JournalPhase, completed: Boolean = true) {
    if (span != null) finish(span) { TunnelJournalEvent.PhaseFinished(phase, it, completed) }
}

internal class TunnelJournalStore(
    private val capacity: Int = 256,
    private val elapsedMillis: () -> Long,
) {
    init {
        require(capacity > 0)
    }

    private val lock = Any()
    private val entries = ArrayDeque<TunnelJournalEntry>()
    private val mutableState = MutableStateFlow(TunnelJournalState())
    private val mutableCapture = MutableStateFlow<JournalCapture?>(null)
    private var nextId = 0L
    private var lastElapsedMillis = 0L
    private var persist: ((TunnelJournalState) -> Unit)? = null
    val state = mutableState.asStateFlow()
    val capture = mutableCapture.asStateFlow()

    fun installPersistence(
        load: () -> TunnelJournalState,
        save: (TunnelJournalState) -> Unit,
        restarted: TunnelJournalEvent,
    ) = synchronized(lock) {
        if (persist != null) return@synchronized
        val saved = load()
        entries.addAll(saved.entries.takeLast(capacity).map { it.copy(id = nextId++) })
        persist = save
        mutableCapture.value = if (saved.capturing) JournalCapture() else null
        if (saved.capturing) append(restarted, now(), true) else publish(false)
    }

    fun setCapturing(enabled: Boolean, initial: TunnelJournalEvent? = null) = synchronized(lock) {
        if (enabled == mutableState.value.capturing) return@synchronized
        mutableCapture.value = if (enabled) JournalCapture() else null
        when {
            !enabled -> append(TunnelJournalEvent.CaptureStopped, now(), false)
            initial != null -> append(initial, now(), true)
            else -> publish(true)
        }
    }

    fun begin(capture: JournalCapture?): JournalSpan? = synchronized(lock) {
        if (capture == null || capture !== mutableCapture.value) null
        else JournalSpan(capture, now())
    }

    fun finish(span: JournalSpan, event: (Long) -> TunnelJournalEvent) = synchronized(lock) {
        if (span.capture === mutableCapture.value) {
            val now = now()
            append(event(now - span.startedMillis), now)
        }
    }

    fun record(event: TunnelJournalEvent) = synchronized(lock) {
        if (mutableCapture.value != null) append(event, now())
    }

    fun record(capture: JournalCapture, event: TunnelJournalEvent) = synchronized(lock) {
        if (capture === mutableCapture.value) append(event, now())
    }

    private fun now(): Long {
        lastElapsedMillis = elapsedMillis().coerceAtLeast(lastElapsedMillis)
        return lastElapsedMillis
    }

    private fun append(event: TunnelJournalEvent, elapsed: Long, capturing: Boolean = mutableState.value.capturing) {
        if (entries.size == capacity) entries.removeFirst()
        entries.addLast(TunnelJournalEntry(nextId++, elapsed, event))
        publish(capturing)
    }

    fun remove(id: Long) = synchronized(lock) {
        if (entries.removeIf { it.id == id }) publish()
    }

    fun clear() = synchronized(lock) {
        entries.clear()
        publish()
    }

    private fun publish(capturing: Boolean = mutableState.value.capturing) {
        val snapshot = TunnelJournalState(capturing, Collections.unmodifiableList(entries.toList()))
        mutableState.value = snapshot
        persist?.invoke(snapshot)
    }
}

internal fun TunnelJournalState.exportText(): String = buildString {
    appendLine("Tunnel journal v3 (monotonic elapsed from each process start)")
    appendLine("Local timings only; no Telegram delivery RTT, throughput, or server reachability measurements.")
    appendLine("Underlay entries report Android's available non-VPN networks, not the route used by the tunnel.")
    for (entry in entries) {
        if (entry.event is TunnelJournalEvent.PreviousProcess) append("[previous process]\t")
        appendLine(entry.archiveLine())
    }
}

private fun TunnelJournalEntry.archiveLine(): String =
    (event as? TunnelJournalEvent.PreviousProcess)?.line ?: "+$elapsedMillis ms\t${event.exportLine()}"

// Only text rendered by the typed event allowlist is stored in private, non-backed-up prefs.
internal fun decodeJournalArchive(raw: String): List<TunnelJournalEntry> {
    if (raw.length > 131_072) return emptyList()
    return raw.lineSequence().mapNotNull { line ->
        if (line.length !in 1..512 || line.any { it != '\t' && it !in ' '..'~' }) return@mapNotNull null
        val elapsed = line.substringBefore(" ms\t", "").takeIf { it.startsWith('+') }
            ?.drop(1)?.toLongOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
        TunnelJournalEntry(0, elapsed, TunnelJournalEvent.PreviousProcess(line))
    }.toList().takeLast(256)
}

internal fun TunnelJournalEvent.exportLine(): String = when (this) {
    is TunnelJournalEvent.CaptureStarted ->
        "capture.started status=${status.name} version_code=$versionCode android_api=$androidApi restored=$restored"
    TunnelJournalEvent.CaptureStopped -> "capture.stopped"
    TunnelJournalEvent.RawLoggingUnavailable -> "core.raw_logging_unavailable"
    is TunnelJournalEvent.PreviousProcess -> line.substringAfter('\t')
    is TunnelJournalEvent.Failure -> "failure.${stage.name} kind=${kind.name}"
    is TunnelJournalEvent.StatusChanged -> "status.${status.name}"
    is TunnelJournalEvent.StartFinished -> "start.${outcome.name} duration_ms=$durationMillis"
    is TunnelJournalEvent.SwitchFinished -> "switch.${outcome.name} duration_ms=$durationMillis"
    is TunnelJournalEvent.PhaseFinished -> "phase.${phase.name} duration_ms=$durationMillis completed=$completed"
    is TunnelJournalEvent.InterfaceSettings ->
        "interface.settings app_routing=${appRouting.name} selected_app_count=$selectedAppCount " +
            "mtu=$mtu lan=${lan.name} custom_vpn_dns=$customVpnDns network_bootstrap_dns=$networkBootstrapDns"
    is TunnelJournalEvent.CoreSettings ->
        "core.settings transport=${transport.name} security=${security.name} vision=${vision.name} mux=${mux.name} xudp_udp443=${udp443.name} " +
            "fragmentation=$fragmentation keepalive=${keepalive.name} keepalive_idle_s=$keepaliveIdleSeconds " +
            "keepalive_interval_s=$keepaliveIntervalSeconds sniffing=${sniffing.name} core_dns=$coreDns " +
            "tuned_app_count=$tunedAppCount vless_outbounds=$vlessOutbounds chained_outbounds=$chainedOutbounds " +
            "fragmented_outbounds=$fragmentedOutbounds route_count=$routeCount tcp_fast_open_configured=$tcpFastOpen " +
            "telegram_warm_configured=$telegramWarm chimera=${chimera.label}" +
            if (chimera == JournalChimera.Off) "" else
                " chimera_traffic=${chimeraTraffic.wireName} chimera_breaker=$chimeraBreaker chimera_tls13_full=$chimeraTls13Full"
    is TunnelJournalEvent.FeatureSettings ->
        "settings.features warm=$warm warm_refill=$warmRefill warm_media=$warmMedia " +
            "icmp_udp443=$icmpUdp443 udp_mux=$udpMux fast_dial=$fastDial"
    is TunnelJournalEvent.Underlay ->
        "underlay.available wifi=${wifi.name} mobile=${mobile.name} other=${other.name}"
    TunnelJournalEvent.UnderlayUnavailable -> "underlay.observation_unavailable"
    TunnelJournalEvent.UserMarkedDelay -> "user.delay_observed"
    TunnelJournalEvent.TunedTcpOwnerRecognized -> "core.tuned_tcp_owner_recognized"
}
