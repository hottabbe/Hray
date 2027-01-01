package dev.xrayvpn.vpn

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import dev.xrayvpn.BuildConfig
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal enum class TraceMode { OFF, NORMAL, PROFILE_TRACE }

internal enum class TraceLayer { APP, VPN_SVC, ADAPTER, TRANS, IPC_JNI, CORE, SYS }

internal enum class TraceLevel { DEBUG, INFO, WARN, ERROR }

internal const val DEFAULT_TRACE_GAP_MILLIS = 50
internal const val MIN_TRACE_GAP_MILLIS = 10
internal const val MAX_TRACE_GAP_MILLIS = 5000

// Pinned core versions from native/README.md. The header must stay truthful if they change.
internal const val TRACE_LIBXRAY_VERSION = "0.1.0"
internal const val TRACE_XRUSTCORE_VERSION = "0.1.0"

internal data class TraceEnvironment(
    val buildVersionName: String,
    val buildVersionCode: Int,
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val androidApi: Int,
    val abi: String,
)

internal class TraceState(
    initialMode: TraceMode = TraceMode.OFF,
    initialGapMillis: Int = DEFAULT_TRACE_GAP_MILLIS,
) {
    val mode = MutableStateFlow(initialMode)
    val available = MutableStateFlow(false)
    val gapThresholdMillis = MutableStateFlow(initialGapMillis)
}

// Opaque span token. Callers only hold and return it; the recorder owns the timing.
internal class TraceSpan internal constructor(
    internal val id: Long,
    internal val layer: TraceLayer,
    internal val name: String,
    internal val startedElapsedNanos: Long,
)

internal object TraceLogger {
    private const val PREFS = "trace_logger"
    private const val KEY_MODE = "mode"
    private const val KEY_GAP = "gap_ms"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val state = TraceState()

    @Volatile
    private var store: TraceStore? = null

    val mode: StateFlow<TraceMode> = state.mode.asStateFlow()
    val available: StateFlow<Boolean> = state.available.asStateFlow()
    val gapThresholdMillis: StateFlow<Int> = state.gapThresholdMillis.asStateFlow()

    fun initialize(context: Context) {
        val app = context.applicationContext
        synchronized(this) {
            if (store != null) return
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val restoredMode = TraceMode.entries.firstOrNull { it.name == prefs.getString(KEY_MODE, null) }
                ?: TraceMode.OFF
            val restoredGap = prefs.getInt(KEY_GAP, DEFAULT_TRACE_GAP_MILLIS)
                .coerceIn(MIN_TRACE_GAP_MILLIS, MAX_TRACE_GAP_MILLIS)
            state.mode.value = restoredMode
            state.gapThresholdMillis.value = restoredGap
            val environment = TraceEnvironment(
                buildVersionName = BuildConfig.VERSION_NAME,
                buildVersionCode = BuildConfig.VERSION_CODE,
                manufacturer = Build.MANUFACTURER.orEmpty(),
                model = Build.MODEL.orEmpty(),
                androidRelease = Build.VERSION.RELEASE.orEmpty(),
                androidApi = Build.VERSION.SDK_INT,
                abi = Build.SUPPORTED_ABIS.firstOrNull().orEmpty(),
            )
            val recorder = TraceStore(
                directory = File(app.noBackupFilesDir, "trace"),
                environment = environment,
                state = state,
                pidProvider = { Process.myPid() },
                tidProvider = { Process.myTid().toLong() },
                nowElapsedNanos = { SystemClock.elapsedRealtimeNanos() },
                persist = { mode, gap ->
                    prefs.edit().putString(KEY_MODE, mode.name).putInt(KEY_GAP, gap).apply()
                },
            )
            recorder.refreshAvailability()
            recorder.startWriter(scope)
            store = recorder
        }
    }

    fun setMode(mode: TraceMode) {
        store?.setMode(mode)
    }

    fun setGapThresholdMillis(value: Int) {
        store?.setGapThresholdMillis(value)
    }

    fun beginSession(protocol: String, transport: String, network: String) {
        store?.beginSession(protocol, transport, network)
    }

    fun event(
        layer: TraceLayer,
        name: String,
        detail: String = "",
        level: TraceLevel = TraceLevel.INFO,
    ) {
        store?.event(layer, name, detail, level)
    }

    fun begin(layer: TraceLayer, name: String): TraceSpan? = store?.begin(layer, name)

    fun end(span: TraceSpan?, outcome: String = "ok") {
        store?.end(span, outcome)
    }

    suspend fun export(output: OutputStream): Boolean = store?.export(output) ?: false
}

internal enum class TraceKind { EVENT, SPAN_BEGIN, SPAN_END, GAP_ALERT, SESSION, MODE }

internal data class TraceRecord(
    val sequence: Long,
    val wallNanos: Long,
    val elapsedNanos: Long,
    val deltaNanos: Long,
    val coreDeltaNanos: Long?,
    val pid: Int,
    val tid: Long,
    val thread: String,
    val layer: TraceLayer,
    val level: TraceLevel,
    val kind: TraceKind,
    val name: String,
    val detail: String,
    val spanId: Long? = null,
    val durationNanos: Long? = null,
)

private class OpenTraceSpan(
    val layer: TraceLayer,
    val name: String,
    val startedElapsedNanos: Long,
)

private data class TraceSession(
    val protocol: String,
    val transport: String,
    val network: String,
)

private class TraceSnapshot(
    val header: String,
    val previous: ByteArray,
    val current: ByteArray,
    val pending: List<TraceRecord>,
)

private class ExportMeta(
    val header: String,
    val pending: List<TraceRecord>,
)

/**
 * Bounded, single-writer trace recorder. Producer calls only append to an in-memory ring under a
 * short lock; one coroutine drains batches to disk. Every line is app-generated categorical data.
 */
internal class TraceStore(
    private val directory: File?,
    private val environment: TraceEnvironment,
    private val state: TraceState,
    private val capacity: Int = 2_048,
    private val maxFileBytes: Long = 512L * 1_024L,
    private val batchSize: Int = 256,
    private val maxOpenSpans: Int = 256,
    private val pidProvider: () -> Int = { -1 },
    private val tidProvider: () -> Long = { Thread.currentThread().id },
    private val nowWallNanos: () -> Long = { System.currentTimeMillis() * 1_000_000L },
    private val nowElapsedNanos: () -> Long = { System.nanoTime() },
    private val threadName: () -> String = { Thread.currentThread().name },
    private val persist: (TraceMode, Int) -> Unit = { _, _ -> },
) {
    init {
        require(capacity > 0)
        require(maxFileBytes > 0)
        require(batchSize > 0)
        require(maxOpenSpans > 0)
    }

    // Producer monitor: in-memory state only. Never perform file I/O while holding it.
    private val lock = Any()
    // Writer/export monitor: physical file access only. Lock order is ioLock -> lock.
    private val ioLock = Any()
    private val queue = ArrayDeque<TraceRecord>()
    private val openSpans = LinkedHashMap<Long, OpenTraceSpan>()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)
    private var nextSequence = 0L
    private var nextSpanId = 1L
    private var lastElapsedNanos = 0L
    private var lastCoreElapsedNanos: Long? = null
    private var lastRecord: TraceRecord? = null
    private var lastSession: TraceSession? = null
    private var droppedTotal = 0L
    private var reportedDrops = 0L
    private var droppedOpenSpans = 0L
    private var reportedOpenSpanDrops = 0L
    private var freshFile = true
    private var writer: Job? = null

    private val currentFile: File? = directory?.let { File(it, "trace-current.log") }
    private val previousFile: File? = directory?.let { File(it, "trace-previous.log") }

    fun startWriter(scope: CoroutineScope) {
        if (directory == null) return
        synchronized(lock) {
            if (writer != null) return
            writer = scope.launch {
                while (isActive) {
                    // Signal-driven: OFF with an empty queue wakes the writer zero times.
                    wakeup.receive()
                    delay(BATCH_WINDOW_MILLIS)
                    if (flush()) {
                        val more = synchronized(lock) { queue.isNotEmpty() }
                        if (more) wakeup.trySend(Unit)
                    }
                }
            }
            if (queue.isNotEmpty()) wakeup.trySend(Unit)
        }
    }

    fun setMode(newMode: TraceMode) = synchronized(lock) {
        if (state.mode.value == newMode) return@synchronized
        // The transition itself is useful evidence and is safe categorical data.
        acceptLocked(transitionRecord(newMode), bypassFilters = true)
        state.mode.value = newMode
        if (newMode != TraceMode.PROFILE_TRACE) openSpans.clear()
        persist(newMode, state.gapThresholdMillis.value)
    }

    fun setGapThresholdMillis(value: Int) = synchronized(lock) {
        val clamped = value.coerceIn(MIN_TRACE_GAP_MILLIS, MAX_TRACE_GAP_MILLIS)
        if (clamped == state.gapThresholdMillis.value) return@synchronized
        state.gapThresholdMillis.value = clamped
        persist(state.mode.value, clamped)
    }

    fun beginSession(protocol: String, transport: String, network: String) = synchronized(lock) {
        if (state.mode.value == TraceMode.OFF) return@synchronized
        val session = TraceSession(
            protocol = sanitizeToken(protocol, SESSION_TOKEN_MAX),
            transport = sanitizeToken(transport, SESSION_TOKEN_MAX),
            network = sanitizeToken(network, SESSION_TOKEN_MAX),
        )
        lastSession = session
        acceptLocked(
            makeRecord(
                layer = TraceLayer.VPN_SVC,
                level = TraceLevel.INFO,
                kind = TraceKind.SESSION,
                name = "trace.session",
                detail = "protocol=${session.protocol} transport=${session.transport} " +
                    "network=${session.network} mode=${state.mode.value.name}",
            ),
            bypassFilters = true,
        )
    }

    fun event(
        layer: TraceLayer,
        name: String,
        detail: String = "",
        level: TraceLevel = TraceLevel.INFO,
    ) {
        // Fast reject before sampling time or thread identity.
        if (!mayCapture(layer, level)) return
        val record = makeRecord(layer, level, TraceKind.EVENT, name, detail)
        synchronized(lock) { acceptLocked(record) }
    }

    fun begin(layer: TraceLayer, name: String): TraceSpan? {
        if (state.mode.value != TraceMode.PROFILE_TRACE) return null
        return synchronized(lock) {
            if (state.mode.value != TraceMode.PROFILE_TRACE) return@synchronized null
            if (openSpans.size >= maxOpenSpans) {
                // Keep the spans already covering a quiet interval; reject the new one and account for it.
                droppedOpenSpans++
                return@synchronized null
            }
            val id = nextSpanId++
            val cleanName = sanitizeToken(name, NAME_MAX)
            val accepted = acceptLocked(
                makeRecord(layer, TraceLevel.DEBUG, TraceKind.SPAN_BEGIN, cleanName, "", spanId = id),
                bypassFilters = true,
            ) ?: return@synchronized null
            openSpans[id] = OpenTraceSpan(layer, cleanName, accepted.elapsedNanos)
            TraceSpan(id, layer, cleanName, accepted.elapsedNanos)
        }
    }

    fun end(span: TraceSpan?, outcome: String = "ok") {
        if (span == null || state.mode.value != TraceMode.PROFILE_TRACE) return
        synchronized(lock) {
            if (state.mode.value != TraceMode.PROFILE_TRACE) return@synchronized
            if (openSpans[span.id] == null) return@synchronized
            // Keep the span visible to gap analysis through acceptance: this span is exactly the
            // evidence when it ends after a quiet interval with no intervening events.
            acceptLocked(
                makeRecord(
                    layer = span.layer,
                    level = TraceLevel.DEBUG,
                    kind = TraceKind.SPAN_END,
                    name = span.name,
                    detail = "outcome=${sanitizeToken(outcome, OUTCOME_MAX)}",
                    spanId = span.id,
                    durationNanos = (nowElapsedNanos() - span.startedElapsedNanos).coerceAtLeast(0),
                ),
                bypassFilters = true,
            )
            openSpans.remove(span.id)
        }
    }

    suspend fun export(output: OutputStream): Boolean = try {
        val snapshot = synchronized(ioLock) {
            // File reads stay under ioLock, never under the producer monitor.
            val meta = synchronized(lock) {
                ExportMeta(
                    header = buildExportHeaderLocked(),
                    pending = queue.toList(),
                )
            }
            TraceSnapshot(
                header = meta.header,
                previous = readTail(previousFile, EXPORT_FILE_LIMIT),
                current = readTail(currentFile, EXPORT_FILE_LIMIT),
                pending = meta.pending,
            )
        }
        val text = StringBuilder(snapshot.header)
        if (snapshot.previous.isNotEmpty()) {
            text.append("# --- retained previous segment ---\n")
            text.append(String(snapshot.previous, Charsets.UTF_8))
            if (snapshot.previous.last() != '\n'.code.toByte()) text.append('\n')
        }
        if (snapshot.current.isNotEmpty()) {
            text.append("# --- current segment ---\n")
            text.append(String(snapshot.current, Charsets.UTF_8))
            if (snapshot.current.last() != '\n'.code.toByte()) text.append('\n')
        }
        if (snapshot.pending.isNotEmpty()) {
            text.append("# --- pending records ---\n")
            for (record in snapshot.pending) {
                text.appendTraceRecord(record)
            }
        }
        output.write(text.toString().toByteArray(Charsets.UTF_8))
        output.flush()
        true
    } catch (_: Exception) {
        false
    }

    internal fun refreshAvailability() {
        synchronized(ioLock) {
            val hasData = (currentFile?.let { it.isFile && it.length() > 0L } == true) ||
                (previousFile?.let { it.isFile && it.length() > 0L } == true)
            if (hasData) state.available.value = true
        }
    }

    internal fun pendingRecords(): List<TraceRecord> = synchronized(lock) { queue.toList() }

    internal fun droppedRecords(): Long = synchronized(lock) { droppedTotal }

    internal fun openSpanDropCount(): Long = synchronized(lock) { droppedOpenSpans }

    internal fun headerText(): String = synchronized(lock) { buildHeaderLocked() }

    /**
     * Snapshot a real batch under the producer monitor, then append it outside that monitor.
     * Records stay in the queue until the append succeeds, so an I/O failure loses nothing.
     */
    internal fun flush(): Boolean {
        val batch = synchronized(lock) {
            if (queue.isEmpty()) emptyList() else queue.take(batchSize)
        }
        if (batch.isEmpty()) return true
        return try {
            synchronized(ioLock) {
                writeBatch(batch)
                // Removal must happen while ioLock is held so export sees either the queue
                // copy or the file copy, never both and never neither.
                synchronized(lock) {
                    val lastSequence = batch.last().sequence
                    while (queue.isNotEmpty() && queue.first().sequence <= lastSequence) {
                        queue.removeFirst()
                    }
                }
            }
            true
        } catch (_: Exception) {
            // Keep the batch queued; the next producer signal retries without a wake loop.
            false
        }
    }

    private fun writeBatch(batch: List<TraceRecord>) {
        val dir = directory ?: return
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("trace directory")
        val current = currentFile ?: return
        val header = synchronized(lock) { buildHeaderLocked() }
        if (freshFile) {
            rotateLocked()
            current.writeText(header, Charsets.UTF_8)
            freshFile = false
        } else if (!current.isFile || current.length() == 0L) {
            current.writeText(header, Charsets.UTF_8)
        } else if (current.length() >= maxFileBytes) {
            rotateLocked()
            current.writeText(header, Charsets.UTF_8)
        }
        val text = StringBuilder()
        val (drops, spanDrops) = synchronized(lock) { droppedTotal to droppedOpenSpans }
        if (drops > reportedDrops || spanDrops > reportedOpenSpanDrops) {
            text.append("# QUEUE_OVERFLOW dropped_total=").append(drops)
                .append(" delta=").append(drops - reportedDrops)
                .append(" open_span_drops=").append(spanDrops)
                .append(" open_span_delta=").append(spanDrops - reportedOpenSpanDrops)
                .append('\n')
        }
        for (record in batch) {
            text.appendTraceRecord(record)
        }
        current.appendText(text.toString(), Charsets.UTF_8)
        reportedDrops = drops
        reportedOpenSpanDrops = spanDrops
        state.available.value = true
    }

    private fun rotateLocked() {
        val current = currentFile ?: return
        val previous = previousFile ?: return
        if (!current.isFile || current.length() == 0L) return
        current.copyTo(previous, overwrite = true)
        if (!current.delete()) throw IOException("trace rotation")
    }

    private fun acceptLocked(base: TraceRecord, bypassFilters: Boolean = false): TraceRecord? {
        if (!bypassFilters && !mayCapture(base.layer, base.level)) return null
        val elapsed = maxOf(base.elapsedNanos, lastElapsedNanos)
        lastElapsedNanos = elapsed
        val previous = lastRecord
        // Monotonic nanos only: never derive either delta from wall-clock values.
        val coreDelta = lastCoreElapsedNanos?.let { (elapsed - it).coerceAtLeast(0L) }
        var prepared = base.copy(elapsedNanos = elapsed, deltaNanos = 0L, coreDeltaNanos = coreDelta)
        if (previous != null) {
            val gap = gapRecordLocked(previous, prepared, elapsed)
            if (gap != null) {
                enqueueLocked(
                    gap.copy(
                        deltaNanos = (elapsed - previous.elapsedNanos).coerceAtLeast(0L),
                        coreDeltaNanos = coreDelta,
                    ),
                )
            } else {
                prepared = prepared.copy(deltaNanos = (elapsed - previous.elapsedNanos).coerceAtLeast(0L))
            }
        }
        enqueueLocked(prepared)
        if (base.layer == TraceLayer.CORE) lastCoreElapsedNanos = elapsed
        lastRecord = prepared
        state.available.value = true
        return prepared
    }

    private fun gapRecordLocked(previous: TraceRecord, next: TraceRecord, elapsed: Long): TraceRecord? {
        if (state.mode.value != TraceMode.PROFILE_TRACE) return null
        if (next.kind != TraceKind.EVENT && next.kind != TraceKind.SPAN_BEGIN && next.kind != TraceKind.SPAN_END) {
            return null
        }
        val gapNanos = elapsed - previous.elapsedNanos
        val thresholdNanos = state.gapThresholdMillis.value.toLong() * 1_000_000L
        if (gapNanos < thresholdNanos) return null
        // A warning needs positive, measured evidence: a span that was already in flight before the
        // previous record and is still open now, so it actually covers the quiet window. Native CORE
        // lines are drained by a delayed ~1 s file tail, so their receipt deltas are only reported on
        // the event line (dcore) and must never raise GAP_ALERT by themselves.
        val overlapping = openSpans.values.filter { it.startedElapsedNanos <= previous.elapsedNanos }
        if (overlapping.isEmpty()) return null
        val sysOpen = overlapping.any { it.layer == TraceLayer.SYS }
        val adjacentSys = when {
            previous.layer == TraceLayer.SYS && next.layer == TraceLayer.SYS -> "both"
            previous.layer == TraceLayer.SYS -> "prev"
            next.layer == TraceLayer.SYS -> "next"
            sysOpen -> "open"
            else -> "none"
        }
        val detail = "gap_ms=${millisText(gapNanos)} " +
            "prev=${previous.layer.traceLabel()}:${previous.name} " +
            "next=${next.layer.traceLabel()}:${next.name} " +
            "open_spans=${overlapping.size}(${describeOpenSpans(overlapping)}) " +
            "queue_depth=${queue.size} adjacent_sys=$adjacentSys"
        return TraceRecord(
            sequence = 0L,
            wallNanos = next.wallNanos,
            elapsedNanos = elapsed,
            deltaNanos = 0L,
            coreDeltaNanos = null,
            pid = next.pid,
            tid = next.tid,
            thread = next.thread,
            layer = TraceLayer.APP,
            level = TraceLevel.WARN,
            kind = TraceKind.GAP_ALERT,
            name = "GAP_ALERT",
            detail = sanitizeDetail(detail),
        )
    }

    private fun describeOpenSpans(spans: Collection<OpenTraceSpan>): String {
        // Kept tiny and categorical: at most two layer:name entries.
        return spans.take(2).joinToString(",") { "${it.layer.traceLabel()}:${it.name}" }
    }

    private fun enqueueLocked(record: TraceRecord) {
        if (queue.size >= capacity) {
            queue.removeFirst()
            droppedTotal++
        }
        queue.addLast(record.copy(sequence = nextSequence++))
        // Non-blocking: a conflated signal cannot stall a producer and does not poll.
        wakeup.trySend(Unit)
    }

    private fun mayCapture(layer: TraceLayer, level: TraceLevel): Boolean = when (state.mode.value) {
        TraceMode.OFF -> false
        TraceMode.NORMAL -> level != TraceLevel.DEBUG && layer != TraceLayer.SYS
        TraceMode.PROFILE_TRACE -> true
    }

    private fun transitionRecord(newMode: TraceMode) = makeRecord(
        layer = TraceLayer.APP,
        level = TraceLevel.INFO,
        kind = TraceKind.MODE,
        name = "trace.mode",
        detail = "mode=${newMode.name}",
    )

    private fun makeRecord(
        layer: TraceLayer,
        level: TraceLevel,
        kind: TraceKind,
        name: String,
        detail: String,
        spanId: Long? = null,
        durationNanos: Long? = null,
    ) = TraceRecord(
        sequence = 0L,
        wallNanos = nowWallNanos(),
        elapsedNanos = nowElapsedNanos(),
        deltaNanos = 0L,
        coreDeltaNanos = null,
        pid = pidProvider(),
        tid = tidProvider(),
        thread = sanitizeToken(threadName(), THREAD_MAX),
        layer = layer,
        level = level,
        kind = kind,
        name = sanitizeToken(name, NAME_MAX),
        detail = sanitizeDetail(detail),
        spanId = spanId,
        durationNanos = durationNanos,
    )

    private fun buildHeaderLocked(): String = buildString {
        append("# Hray trace v1\n")
        append("# build: ").append(headerText(environment.buildVersionName, 40))
            .append(" (").append(environment.buildVersionCode).append(")\n")
        append("# device: ").append(headerText(environment.manufacturer, 24)).append(' ')
            .append(headerText(environment.model, 40))
            .append("; Android ").append(headerText(environment.androidRelease, 16))
            .append(" (API ").append(environment.androidApi).append("); abi ")
            .append(headerText(environment.abi, 16)).append('\n')
        append("# core: libXray v").append(TRACE_LIBXRAY_VERSION)
            .append("; XRustCore v").append(TRACE_XRUSTCORE_VERSION)
            .append(" (Xray 26.12.22 compatibility target)\n")
        append("# layer CORE is XRustCore\n")
        append("# mode: ").append(state.mode.value.name).append('\n')
        append("# session at snapshot: ")
        val session = lastSession
        if (session == null) {
            append("not-started")
        } else {
            append("protocol=").append(session.protocol)
                .append(" transport=").append(session.transport)
                .append(" network=").append(session.network)
        }
        append('\n')
        append("# note: local observations only; no causal claims; ")
        append("no config, URLs, profile names, or exception text\n")
        append("# columns: elapsed event_delta core_delta wall pid tid thread layer level kind name")
        append(" [span] [duration_ms] [detail]\n")
    }

    private fun buildExportHeaderLocked(): String = buildString {
        append("# Hray trace export snapshot\n")
        append("# captured: ").append(wallText(nowWallNanos())).append('\n')
        append("# pending_records: ").append(queue.size).append('\n')
        append("# producer_drops: ").append(droppedTotal).append('\n')
        append("# open_span_drops: ").append(droppedOpenSpans).append('\n')
        append(buildHeaderLocked())
    }

    private fun readTail(file: File?, limit: Int): ByteArray {
        if (file == null || !file.isFile) return ByteArray(0)
        val length = file.length()
        if (length <= 0L) return ByteArray(0)
        val size = minOf(length, limit.toLong()).toInt()
        val bytes = ByteArray(size)
        RandomAccessFile(file, "r").use { input ->
            input.seek(length - size)
            var read = 0
            while (read < size) {
                val count = input.read(bytes, read, size - read)
                if (count < 1) break
                read += count
            }
            if (read < size) return bytes.copyOf(read)
        }
        val start = if (length > size) {
            bytes.indexOf('\n'.code.toByte()).takeIf { it in 0 until size }?.plus(1) ?: 0
        } else {
            0
        }
        return bytes.copyOfRange(start, size)
    }

    companion object {
        private const val BATCH_WINDOW_MILLIS = 50L
        private const val NAME_MAX = 64
        private const val THREAD_MAX = 40
        private const val SESSION_TOKEN_MAX = 32
        private const val OUTCOME_MAX = 32
        private const val EXPORT_FILE_LIMIT = 1_048_576
    }
}

internal fun formatTraceRecord(record: TraceRecord): String = buildString {
    append('+').append(record.elapsedNanos).append("ns")
    append(" d=+").append(record.deltaNanos).append("ns")
    append(" dcore=").append(record.coreDeltaNanos?.let { "+${it}ns" } ?: "na")
    append(' ').append(wallText(record.wallNanos))
    append(" pid=").append(record.pid)
    append(" tid=").append(record.tid)
    append(" thread=").append(record.thread)
    append(' ').append(record.layer.traceLabel())
    append(' ').append(record.level.name)
    append(" kind=").append(record.kind.traceLabel())
    append(" name=").append(record.name)
    record.spanId?.let { append(" span=").append(it) }
    record.durationNanos?.let { append(" duration_ms=").append(millisText(it)) }
    if (record.detail.isNotEmpty()) append(" detail=").append(record.detail)
}

private fun StringBuilder.appendTraceRecord(record: TraceRecord) {
    if (record.kind == TraceKind.SESSION) append("# VPN session: ").append(record.detail).append('\n')
    append(formatTraceRecord(record)).append('\n')
}

private fun TraceLayer.traceLabel(): String = if (this == TraceLayer.CORE) "CORE(XRustCore)" else name

private fun TraceKind.traceLabel(): String = when (this) {
    TraceKind.EVENT -> "event"
    TraceKind.SPAN_BEGIN -> "span.begin"
    TraceKind.SPAN_END -> "span.end"
    TraceKind.GAP_ALERT -> "gap"
    TraceKind.SESSION -> "session"
    TraceKind.MODE -> "mode"
}

private fun sanitizeToken(raw: String, max: Int): String {
    val value = buildString(minOf(raw.length, max)) {
        for (char in raw) {
            if (length == max) break
            append(
                when {
                    char.code < 128 && char.isLetterOrDigit() -> char
                    char in "_.:-/@[]" -> char
                    else -> '_'
                },
            )
        }
    }
    return value.ifEmpty { "unknown" }
}

private fun sanitizeDetail(raw: String): String {
    if (raw.isEmpty()) return ""
    val value = buildString(minOf(raw.length, 220)) {
        for (char in raw) {
            if (length == 220) break
            append(
                when {
                    char == '\n' || char == '\r' || char == '\t' -> ' '
                    char.code in 32..126 -> char
                    else -> '_'
                },
            )
        }
    }
    return value.trim()
}

private fun headerText(raw: String, max: Int): String {
    val value = buildString(minOf(raw.length, max)) {
        for (char in raw) {
            if (length == max) break
            append(if (char.code in 32..126 && char != '\n' && char != '\r') char else '_')
        }
    }
    return value.trim().ifEmpty { "unknown" }
}

private val wallFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC)

internal fun wallText(wallNanos: Long): String {
    val seconds = Math.floorDiv(wallNanos, 1_000_000_000L)
    val nanos = Math.floorMod(wallNanos, 1_000_000_000L)
    val base = wallFormatter.format(Instant.ofEpochSecond(seconds))
    return "$base.${nanos.toString().padStart(9, '0')}Z"
}

internal fun millisText(nanos: Long): String {
    val safe = nanos.coerceAtLeast(0L)
    val millis = safe / 1_000_000L
    val micros = (safe % 1_000_000L) / 1_000L
    return if (micros == 0L) millis.toString() else "$millis.${micros.toString().padStart(3, '0')}"
}
