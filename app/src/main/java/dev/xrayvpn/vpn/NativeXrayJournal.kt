package dev.xrayvpn.vpn

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Raw logs are never mixed into the safe export, sent to logcat, or uploaded. */
internal object NativeXrayJournal {
    private const val RETAIN_BYTES = 1_048_576
    private const val TRACE_DIRECTORY = "xray-trace"
    private const val TRACE_RETAIN_BYTES = 1_048_576L
    private const val TRACE_READ_CHUNK = 65_536
    private const val TRACE_POLL_BUDGET = 262_144
    private const val TRACE_FINAL_BUDGET = 2_097_152
    private const val TRACE_BACKLOG_LIMIT = 2_097_152L
    private const val TRACE_LINE_LIMIT = 8_192
    private const val TRACE_EVENT_LIMIT = 128
    private const val GAP_TRUNCATED = 1
    private const val GAP_BACKLOG = 2
    private const val GAP_LONG_LINE = 4
    private val logNames = listOf("access", "error")
    private val scope = CoroutineScope(Dispatchers.IO)
    private val lock = Any()
    private val mutableArmed = MutableStateFlow(false)
    private val mutableAvailable = MutableStateFlow(false)
    private val mutableActive = MutableStateFlow(false)
    private val mutableTraceActive = MutableStateFlow(false)
    private lateinit var directory: File
    private var monitor: Job? = null
    private var traceMonitor: Job? = null
    private var traceFile: File? = null
    private var traceSource: File? = null
    private var traceOffset = 0L
    private var traceLastLength = 0L
    private val traceCarry = ByteArrayOutputStream()
    private var traceDiscarding = false
    private var traceCaptureEnabled = false
    private var traceLines = 0L
    private var traceEvents = 0L
    private var traceGaps = 0L
    private var traceGapMask = 0
    private var traceGapBytes = 0L
    private var traceGapLines = 0L
    val armed = mutableArmed.asStateFlow()
    val available = mutableAvailable.asStateFlow()
    val active = mutableActive.asStateFlow()
    val traceActive = mutableTraceActive.asStateFlow()

    fun initialize(context: Context) = initializeDirectory(File(context.noBackupFilesDir, "xray-debug"))

    internal fun initializeDirectory(location: File) = synchronized(lock) {
        check(!mutableActive.value)
        check(!mutableTraceActive.value)
        directory = location
        // A process crash leaves only the bounded transient trace sink behind. Delete it
        // without reading or copying it; legacy raw files are never touched.
        cleanupStaleTraceSinkLocked()
        updateAvailability()
    }

    fun arm(enabled: Boolean) { mutableArmed.value = enabled }

    /** Worker only. One opt-in covers a connection, including hot switches and rollback. */
    fun startSession(): Boolean {
        if (!mutableArmed.compareAndSet(expect = true, update = false)) return false
        return synchronized(lock) {
            try {
                if (!directory.mkdirs() && !directory.isDirectory) throw IOException()
                logNames.forEach { name -> rotate(name, force = true) }
                mutableActive.value = true
                monitor = scope.launch {
                    while (isActive) {
                        synchronized(lock) {
                            if (mutableActive.value) {
                                runCatching { logNames.forEach { rotate(it) } }
                                updateAvailability()
                            }
                        }
                        delay(1_000)
                    }
                }
                true
            } catch (_: IOException) {
                TunnelJournal.record(TunnelJournalEvent.RawLoggingUnavailable)
                false
            }
        }
    }

    /** Adds one bounded app-owned line to the error channel while a session is active. */
    fun note(text: String) = synchronized(lock) {
        if (!mutableActive.value) return@synchronized
        runCatching {
            current("error").appendText(text.replace('\n', ' ').take(512) + "\n")
        }
    }

    fun configure(config: JSONObject) {
        config.put("log", JSONObject()
            .put("access", current("access").absolutePath)
            .put("error", current("error").absolutePath)
            .put("loglevel", "debug")
            .put("dnsLog", true))
    }

    fun endSession() = synchronized(lock) {
        monitor?.cancel()
        monitor = null
        mutableActive.value = false
        updateAvailability()
    }

    /**
     * Starts an independent, bounded native-log tail for PROFILE_TRACE.
     *
     * Call after [startSession]. Raw export keeps ownership of its own channels; when
     * raw logging is active this bridge only observes its raw error file. Returns true
     * when trace capture is active.
     */
    fun startTraceSession(): Boolean {
        if (TraceLogger.mode.value != TraceMode.PROFILE_TRACE) return false
        return synchronized(lock) {
            if (mutableTraceActive.value) stopTraceLocked(deleteSink = true)
            val parent = if (::directory.isInitialized) directory.parentFile else null
            val sinkDirectory = parent?.let { File(it, TRACE_DIRECTORY) }
            if (sinkDirectory == null) {
                TraceLogger.event(
                    TraceLayer.CORE, "xray_trace_unavailable",
                    "reason=not_initialized timing=receive", TraceLevel.WARN,
                )
                return@synchronized false
            }
            try {
                val rawOwnsErrorChannel = mutableActive.value
                val sink = if (rawOwnsErrorChannel) {
                    // Legacy raw logging keeps its own files; the trace reader follows them.
                    null
                } else {
                    if (!sinkDirectory.mkdirs() && !sinkDirectory.isDirectory) throw IOException()
                    File(sinkDirectory, "error.log").also { file ->
                        // Xray opens files in O_APPEND. Preserve the path and inode if it
                        // already exists; stale content from the previous session must not leak.
                        RandomAccessFile(file, "rw").use { it.setLength(0) }
                    }
                }
                if (sink != null) File(sinkDirectory, "access.log").delete()
                traceFile = sink
                traceSource = null
                resetTraceReaderLocked()
                traceOffset = 0
                traceLastLength = 0
                traceLines = 0
                traceEvents = 0
                traceGaps = 0
                traceGapMask = 0
                traceGapBytes = 0
                traceGapLines = 0
                traceCaptureEnabled = true
                mutableTraceActive.value = true
                traceMonitor = scope.launch {
                    while (isActive) {
                        synchronized(lock) {
                            if (mutableTraceActive.value) {
                                // No re-enable inside the same native run. If the mode leaves
                                // PROFILE_TRACE, keep draining only to bound the still-open
                                // native sink, and suppress every CORE trace event.
                                if (TraceLogger.mode.value != TraceMode.PROFILE_TRACE) {
                                    traceCaptureEnabled = false
                                }
                                pollTraceLocked(final = false)
                            }
                        }
                        delay(TRACE_POLL_MILLIS)
                    }
                }
                val sinkKind = if (mutableActive.value) "legacy_raw_readonly" else "private_transient"
                val capBytes = if (mutableActive.value) RETAIN_BYTES else TRACE_RETAIN_BYTES
                TraceLogger.event(
                    TraceLayer.CORE, "xray_trace_started",
                    "sink=$sinkKind poll_ms=$TRACE_POLL_MILLIS rotate_bytes=$capBytes " +
                        "backlog_cap_bytes=$TRACE_BACKLOG_LIMIT timing=receive",
                    TraceLevel.INFO,
                )
                true
            } catch (_: IOException) {
                traceFile = null
                traceSource = null
                mutableTraceActive.value = false
                TraceLogger.event(
                    TraceLayer.CORE, "xray_trace_unavailable",
                    "reason=storage timing=receive", TraceLevel.WARN,
                )
                false
            }
        }
    }

    /**
     * Attaches the trace reader after legacy [configure]. When raw logging owns the
     * error channel this only observes that file: it never redirects or rotates it.
     */
    fun configureTrace(config: JSONObject) = synchronized(lock) {
        if (!mutableTraceActive.value) return@synchronized
        if (TraceLogger.mode.value != TraceMode.PROFILE_TRACE) {
            // The run started in PROFILE_TRACE but has already left it. Keep the already
            // opened native sink bounded; do not attach it again on a core reconnect.
            traceCaptureEnabled = false
        }
        if (mutableActive.value) {
            if (traceCaptureEnabled) setTraceSourceLocked(current("error"))
            return@synchronized
        }
        if (!traceCaptureEnabled) return@synchronized
        val sink = traceFile ?: return@synchronized
        config.put("log", JSONObject()
            .put("access", "none")
            .put("error", sink.absolutePath)
            .put("loglevel", "debug")
            // Domain lookups are not needed for the categorical startup/dial baseline.
            .put("dnsLog", false))
        setTraceSourceLocked(sink)
    }

    /** Final drain and stop. Never touches files owned by legacy raw logging. */
    fun endTraceSession() = synchronized(lock) {
        if (mutableTraceActive.value) stopTraceLocked(deleteSink = true)
        else cleanupStaleTraceSinkLocked()
    }

    fun clear(): Boolean = synchronized(lock) {
        if (mutableActive.value) return@synchronized false
        val files = logNames.flatMap { listOf(current(it), previous(it)) }
        val done = files.map { !it.exists() || it.delete() }.all { it }
        updateAvailability()
        done
    }

    fun export(output: OutputStream) {
        // Snapshot at most two MiB per channel; don't hold the lock while writing to a SAF provider.
        val sections = synchronized(lock) {
            logNames.map { Triple(it, readTail(previous(it)), readTail(current(it))) }
        }
        output.write("Hray / RAW XRAY LOGS — contains sensitive network metadata\n".toByteArray())
        sections.forEach { (name, previous, current) ->
            output.write("\n--- Xray $name: previous retained segment ---\n".toByteArray())
            output.write(previous)
            output.write("\n--- Xray $name: latest segment ---\n".toByteArray())
            output.write(current)
        }
    }

    private fun stopTraceLocked(deleteSink: Boolean) {
        traceMonitor?.cancel()
        traceMonitor = null
        if (mutableTraceActive.value) {
            if (TraceLogger.mode.value != TraceMode.PROFILE_TRACE) traceCaptureEnabled = false
            runCatching { pollTraceLocked(final = true) }
            val captured = traceCaptureEnabled
            traceCaptureEnabled = false
            mutableTraceActive.value = false
            if (captured) {
                TraceLogger.event(
                    TraceLayer.CORE, "xray_trace_stopped",
                    "lines=$traceLines events=$traceEvents gaps=$traceGaps " +
                        "poll_ms=$TRACE_POLL_MILLIS rotate_bytes=$TRACE_RETAIN_BYTES " +
                        "backlog_cap_bytes=$TRACE_BACKLOG_LIMIT timing=receive",
                    TraceLevel.INFO,
                )
            }
        }
        traceSource = null
        val sink = traceFile
        traceFile = null
        traceOffset = 0
        traceLastLength = 0
        resetTraceReaderLocked()
        if (deleteSink && sink != null) {
            runCatching {
                sink.delete()
                File(sink.parentFile, "access.log").delete()
                sink.parentFile?.delete()
            }
        }
    }

    private fun setTraceSourceLocked(file: File) {
        val previous = traceSource
        if (previous != null && previous.absolutePath != file.absolutePath) {
            pollTraceLocked(final = true)
        }
        if (previous?.absolutePath != file.absolutePath) {
            traceSource = file
            traceOffset = 0
            traceLastLength = 0
            resetTraceReaderLocked()
        } else {
            val length = runCatching { file.length() }.getOrDefault(0L)
            if (length < traceOffset) {
                val lost = (traceLastLength - traceOffset).coerceAtLeast(0L)
                if (lost > 0) recordTraceGapLocked(GAP_TRUNCATED, lost)
                if (traceCarry.size() > 0) traceGapLines++
                traceOffset = 0
                resetTraceReaderLocked()
            }
        }
    }

    private fun pollTraceLocked(final: Boolean) {
        if (!mutableTraceActive.value) return
        val source = traceSource ?: return
        val emit = traceEmitAllowedLocked()
        // Raw logging keeps its own file bounded. When trace emission is over, there is
        // nothing useful left to drain from the read-only raw channel.
        if (!emit && mutableActive.value) return
        var budget = if (final) TRACE_FINAL_BUDGET else TRACE_POLL_BUDGET
        var length = runCatching { source.length() }.getOrDefault(0L)
        if (length < traceOffset) {
            val lost = (traceLastLength - traceOffset).coerceAtLeast(0L)
            if (lost > 0) recordTraceGapLocked(GAP_TRUNCATED, lost)
            if (traceCarry.size() > 0) traceGapLines++
            traceOffset = 0
            resetTraceReaderLocked()
        }
        var unclassified = 0L
        var dropped = 0L
        var emitted = 0
        val deliver: ((TraceClassification?) -> Unit)? = if (emit) {
            { classification ->
                when {
                    classification == null -> unclassified++
                    !traceEmitAllowedLocked() -> Unit
                    emitted >= TRACE_EVENT_LIMIT -> dropped++
                    else -> {
                        TraceLogger.event(
                            TraceLayer.CORE, classification.name,
                            classification.detail, classification.level,
                        )
                        emitted++
                        traceEvents++
                    }
                }
            }
        } else {
            null
        }
        try {
            RandomAccessFile(source, "r").use { input ->
                while (budget > 0) {
                    length = source.length()
                    if (traceOffset >= length) break
                    val want = minOf(
                        length - traceOffset,
                        TRACE_READ_CHUNK.toLong(),
                        budget.toLong(),
                    ).toInt()
                    val bytes = ByteArray(want)
                    input.seek(traceOffset)
                    val read = input.read(bytes)
                    if (read <= 0) break
                    traceOffset += read
                    budget -= read
                    processTraceBytesLocked(bytes, read, deliver)
                }
            }
        } catch (_: IOException) {
            // A missing or replaced file becomes an explicit gap on the next poll.
        }
        if (final) {
            if (traceCarry.size() > 0) {
                val tail = String(traceCarry.toByteArray(), Charsets.UTF_8).trimEnd('\r')
                resetTraceReaderLocked()
                traceLines++
                deliver?.invoke(classifyXrayTraceLine(tail))
            }
            if (traceDiscarding) {
                recordTraceGapLocked(GAP_LONG_LINE, 0)
                traceDiscarding = false
            }
            val remaining = runCatching { source.length() }.getOrDefault(0L) - traceOffset
            if (remaining > 0) {
                recordTraceGapLocked(GAP_BACKLOG, remaining)
                traceOffset += remaining
                resetTraceReaderLocked()
            }
        } else {
            val remaining = runCatching { source.length() }.getOrDefault(0L) - traceOffset
            if (remaining > TRACE_BACKLOG_LIMIT) {
                val skip = remaining - TRACE_POLL_BUDGET
                if (skip > 0) {
                    if (traceCarry.size() > 0) traceGapLines++
                    traceOffset += skip
                    recordTraceGapLocked(GAP_BACKLOG, skip)
                    resetTraceReaderLocked()
                }
            }
        }
        traceLastLength = runCatching { source.length() }.getOrDefault(traceLastLength)
        if (!final) rotateTraceSinkLocked(source, traceEmitAllowedLocked())
        if (traceEmitAllowedLocked() && traceGapMask != 0) {
            TraceLogger.event(
                TraceLayer.CORE, "xray_trace_gap",
                "reason=${traceGapReason(traceGapMask)} bytes=$traceGapBytes lines=$traceGapLines " +
                    "source=xray_error_tail timing=receive",
                TraceLevel.WARN,
            )
            traceEvents++
            traceGaps++
            traceGapMask = 0
            traceGapBytes = 0
            traceGapLines = 0
        }
        if (traceEmitAllowedLocked() && unclassified > 0) {
            TraceLogger.event(
                TraceLayer.CORE, "xray_log_unclassified",
                "count=$unclassified source=xray_error_tail timing=receive",
                TraceLevel.DEBUG,
            )
            traceEvents++
        }
        if (traceEmitAllowedLocked() && dropped > 0) {
            TraceLogger.event(
                TraceLayer.CORE, "xray_trace_overflow",
                "dropped=$dropped source=xray_error_tail timing=receive",
                TraceLevel.WARN,
            )
            traceEvents++
        }
    }

    private fun processTraceBytesLocked(
        bytes: ByteArray,
        count: Int,
        deliver: ((TraceClassification?) -> Unit)?,
    ) {
        var index = 0
        while (index < count) {
            val byte = bytes[index++].toInt() and 0xFF
            if (traceDiscarding) {
                if (byte == '\n'.code) traceDiscarding = false
                continue
            }
            when {
                byte == '\n'.code -> {
                    if (traceCarry.size() == 0) continue
                    val line = String(traceCarry.toByteArray(), Charsets.UTF_8).trimEnd('\r')
                    traceCarry.reset()
                    traceLines++
                    if (deliver != null) deliver(classifyXrayTraceLine(line))
                }
                traceCarry.size() >= TRACE_LINE_LIMIT -> {
                    traceCarry.reset()
                    traceDiscarding = true
                    traceGapLines++
                    recordTraceGapLocked(GAP_LONG_LINE, 0)
                }
                else -> traceCarry.write(byte)
            }
        }
    }

    /**
     * Keeps the private trace sink bounded without replacing Xray's append descriptor.
     * The check runs after all bytes visible at that instant were consumed. Xray can
     * still append between the size check and setLength(0); that race is reported by
     * the rotation marker rather than claimed as lossless.
     */
    private fun rotateTraceSinkLocked(source: File, emit: Boolean) {
        if (mutableActive.value) return // Raw files are owned by the legacy export.
        val sink = traceFile ?: return
        if (source.absolutePath != sink.absolutePath) return
        if (traceOffset < runCatching { source.length() }.getOrDefault(0L)) return
        val bytes = runCatching { source.length() }.getOrDefault(0L)
        if (bytes <= TRACE_RETAIN_BYTES) return
        if (traceCarry.size() > 0) {
            resetTraceReaderLocked()
            traceGapLines++
            recordTraceGapLocked(GAP_TRUNCATED, 0)
        }
        runCatching { RandomAccessFile(source, "rw").use { it.setLength(0) } }.onSuccess {
            traceOffset = 0
            traceLastLength = 0
            if (emit) {
                TraceLogger.event(
                    TraceLayer.CORE, "xray_trace_sink_rotated",
                    "bytes=$bytes rotate_bytes=$TRACE_RETAIN_BYTES append_race=possible timing=receive",
                    TraceLevel.DEBUG,
                )
                traceEvents++
            }
        }
    }

    private fun traceEmitAllowedLocked(): Boolean {
        if (!traceCaptureEnabled) return false
        if (TraceLogger.mode.value != TraceMode.PROFILE_TRACE) {
            // Sticky for this native run: the sink keeps draining, but no event is
            // re-enabled even if the mode later returns to PROFILE_TRACE.
            traceCaptureEnabled = false
            return false
        }
        return true
    }

    private fun resetTraceReaderLocked() {
        traceCarry.reset()
        traceDiscarding = false
    }

    private fun recordTraceGapLocked(reason: Int, bytes: Long) {
        traceGapMask = traceGapMask or reason
        if (bytes > 0) traceGapBytes += bytes
    }

    private fun traceGapReason(mask: Int): String = buildString {
        if (mask and GAP_TRUNCATED != 0) append("truncated")
        if (mask and GAP_BACKLOG != 0) {
            if (isNotEmpty()) append(',')
            append("backlog")
        }
        if (mask and GAP_LONG_LINE != 0) {
            if (isNotEmpty()) append(',')
            append("long_line")
        }
    }

    private fun cleanupStaleTraceSinkLocked() {
        if (!::directory.isInitialized) return
        val sinkDirectory = directory.parentFile?.let { File(it, TRACE_DIRECTORY) } ?: return
        runCatching {
            File(sinkDirectory, "error.log").delete()
            File(sinkDirectory, "access.log").delete()
            sinkDirectory.delete()
        }
    }

    private fun current(name: String) = File(directory, "$name.log")
    private fun previous(name: String) = File(directory, "$name.previous.log")
    private fun updateAvailability() {
        mutableAvailable.value = logNames.any { current(it).length() > 0 || previous(it).length() > 0 }
    }

    private fun rotate(name: String, force: Boolean = false) {
        val file = current(name)
        if (!file.exists() || file.length() == 0L || (!force && file.length() <= RETAIN_BYTES)) return
        if (mutableTraceActive.value && traceSource?.absolutePath == file.absolutePath) {
            // Drain first so the trace tail does not lose bytes moved out of the raw file.
            var passes = 0
            while (passes++ < 8 && traceCaptureEnabled && traceOffset < file.length()) {
                pollTraceLocked(final = false)
            }
        }
        previous(name).writeBytes(readTail(file))
        // Xray opens its files in O_APPEND. Preserve the inode; it keeps writing at the new end.
        RandomAccessFile(file, "rw").use { it.setLength(0) }
    }

    private fun readTail(file: File): ByteArray {
        if (!file.isFile) return ByteArray(0)
        return RandomAccessFile(file, "r").use { input ->
            val length = input.length()
            val size = minOf(length, RETAIN_BYTES.toLong()).toInt()
            input.seek(length - size)
            val bytes = ByteArray(size)
            var read = 0
            while (read < size) {
                val count = input.read(bytes, read, size - read)
                if (count < 1) break
                read += count
            }
            val start = if (length > size) bytes.indexOf('\n'.code.toByte()).takeIf { it in 0 until read }?.plus(1) ?: read else 0
            bytes.copyOfRange(start, read)
        }
    }
}

// Native log text is only polled, never timestamped by the app. Events carry the
// receive time from TraceLogger plus this poll interval, not the original log clock.
private const val TRACE_POLL_MILLIS = 1_000L

internal data class TraceClassification(
    val name: String,
    val detail: String,
    val level: TraceLevel,
)

private val HRAY_TRACE_TAGS = listOf(
    "hray.settings" to "xray_hray_settings",
    "hray.flow" to "xray_hray_flow",
    "hray.dial.fast" to "xray_hray_dial_fast",
    "hray.uplink.pacing" to "xray_hray_uplink_pacing",
    "hray.icmp.reject443" to "xray_hray_icmp_reject443",
    "hray.udp443.icmp" to "xray_hray_udp443_icmp",
    "hray.udp443.predial" to "xray_hray_udp443_predial",
    "hray.lazy.hit" to "xray_hray_lazy_hit",
    "hray.lazy.skip" to "xray_hray_lazy_skip",
    "hray.warm.ready" to "xray_hray_warm_ready",
    "hray.warm.hit" to "xray_hray_warm_hit",
    "hray.warm.refill" to "xray_hray_warm_refill",
    "hray.warm.unavailable" to "xray_hray_warm_unavailable",
)
private val HRAY_ANY = Regex("""hray\.[a-z0-9][a-z0-9._-]*""", RegexOption.IGNORE_CASE)
private val XRAY_LEVEL_BRACKET = Regex(
    """\[(debug|info|warning|warn|error|fatal)]""",
    RegexOption.IGNORE_CASE,
)
private val XRAY_LEVEL_PREFIX = Regex(
    """^\s*(?:\d{4}[/-]\d{2}[/-]\d{2}[ T]\d{2}:\d{2}:\d{2}(?:\.\d+)?\s+)?""" +
        """(debug|info|warning|warn|error|fatal)\b""",
    RegexOption.IGNORE_CASE,
)

/**
 * Turns one Xray error-log line into a fixed categorical event. The original text,
 * addresses, credentials and exception payloads are never placed in the event.
 */
internal fun classifyXrayTraceLine(line: String): TraceClassification? {
    if (line.isBlank()) return null
    val (level, parsed) = parseXrayTraceLevel(line)
    val detail = "source=xray_error_tail timing=receive poll_ms=$TRACE_POLL_MILLIS level=" +
        if (parsed) "parsed" else "default"
    HRAY_TRACE_TAGS.forEach { (tag, name) ->
        if (line.contains(tag, ignoreCase = true)) return TraceClassification(name, detail, level)
    }
    if (HRAY_ANY.containsMatchIn(line)) {
        // New app-owned marker: classify it, but do not copy an unvetted tag or values.
        return TraceClassification("xray_hray_unlisted", detail, TraceLevel.DEBUG)
    }
    val lower = line.lowercase()
    fun fail(name: String) = TraceClassification(name, detail, if (parsed) level else TraceLevel.WARN)
    return when {
        lower.contains("context deadline exceeded") || lower.contains("i/o timeout") ||
            lower.contains("timed out") -> fail("xray_timeout")
        lower.contains("failed to dial") || lower.contains("dial failed") ||
            lower.contains("failed to process connection") ||
            lower.contains("failed to establish") ||
            lower.contains("connection refused") || lower.contains("no route to host") ||
            lower.contains("network is unreachable") -> fail("xray_dial_failed")
        lower.contains("listening tcp") -> TraceClassification("xray_listen_tcp", detail, level)
        lower.contains("listening udp") -> TraceClassification("xray_listen_udp", detail, level)
        lower.contains("listening") -> TraceClassification("xray_listen", detail, level)
        lower.contains("dialing tcp") -> TraceClassification("xray_dial_tcp", detail, level)
        lower.contains("dialing udp") -> TraceClassification("xray_dial_udp", detail, level)
        lower.contains("dialing") || lower.contains("dial ") -> TraceClassification("xray_dial", detail, level)
        lower.contains(" accepted ") || lower.endsWith(" accepted") ->
            TraceClassification("xray_connection_accepted", detail, level)
        lower.contains(" rejected") -> TraceClassification("xray_connection_rejected", detail, level)
        lower.contains("xray") && (lower.contains("started") || lower.contains("starting")) ->
            TraceClassification("xray_core_started", detail, level)
        lower.contains("xray") && (lower.contains("stopped") || lower.contains("shutting down")) ->
            TraceClassification("xray_core_stopped", detail, level)
        lower.contains("dns") && (lower.contains("fail") || lower.contains("error")) ->
            fail("xray_dns_failed")
        lower.contains("outbound") && (lower.contains("fail") || lower.contains("error")) ->
            fail("xray_outbound_failed")
        lower.contains("failed to") || lower.contains("failure") -> fail("xray_operation_failed")
        lower.contains("warning") -> TraceClassification("xray_warning", detail, level)
        else -> null
    }
}

private fun parseXrayTraceLevel(line: String): Pair<TraceLevel, Boolean> {
    val match = XRAY_LEVEL_BRACKET.find(line) ?: XRAY_LEVEL_PREFIX.find(line)
        ?: return TraceLevel.INFO to false
    return when (match.groupValues[1].lowercase()) {
        "debug" -> TraceLevel.DEBUG
        "info" -> TraceLevel.INFO
        "warning", "warn" -> TraceLevel.WARN
        "error", "fatal" -> TraceLevel.ERROR
        else -> TraceLevel.INFO
    } to true
}
