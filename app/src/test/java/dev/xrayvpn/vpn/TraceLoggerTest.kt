package dev.xrayvpn.vpn

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceLoggerTest {
    private val environment = TraceEnvironment(
        buildVersionName = "0.9.5-test",
        buildVersionCode = 37,
        manufacturer = "Xiaomi",
        model = "2510DPC44G",
        androidRelease = "16",
        androidApi = 36,
        abi = "arm64-v8a",
    )

    private class Clock(
        var wallNanos: Long = 1_796_256_000_000_000_000L, // 2026-12-03T00:00:00Z
        var elapsedNanos: Long = 0L,
    ) {
        fun advanceMillis(millis: Long) {
            wallNanos += millis * 1_000_000L
            elapsedNanos += millis * 1_000_000L
        }
    }

    private fun recorder(
        mode: TraceMode,
        clock: Clock = Clock(),
        capacity: Int = 2_048,
        directory: File? = null,
        maxFileBytes: Long = 512L * 1_024L,
        batchSize: Int = 256,
        maxOpenSpans: Int = 256,
        persist: (TraceMode, Int) -> Unit = { _, _ -> },
    ): Pair<TraceStore, TraceState> {
        val state = TraceState(mode)
        val store = TraceStore(
            directory = directory,
            environment = environment,
            state = state,
            capacity = capacity,
            maxFileBytes = maxFileBytes,
            batchSize = batchSize,
            maxOpenSpans = maxOpenSpans,
            pidProvider = { 4242 },
            tidProvider = { 5150L },
            nowWallNanos = { clock.wallNanos },
            nowElapsedNanos = { clock.elapsedNanos },
            threadName = { "worker-1" },
            persist = persist,
        )
        return store to state
    }

    @Test
    fun defaultStateIsOptInOffWithFiftyMillisecondGap() {
        val state = TraceState()
        assertEquals(TraceMode.OFF, state.mode.value)
        assertEquals(50, state.gapThresholdMillis.value)
        assertFalse(state.available.value)
    }

    @Test
    fun offAndNormalDoNotCreateSpansAndNormalDropsDebugAndSys() {
        val (off, _) = recorder(TraceMode.OFF)
        assertNull(off.begin(TraceLayer.APP, "span"))
        off.event(TraceLayer.APP, "ignored")
        assertTrue(off.pendingRecords().isEmpty())

        val (normal, normalState) = recorder(TraceMode.NORMAL)
        assertNull(normal.begin(TraceLayer.APP, "span"))
        normal.event(TraceLayer.APP, "connect_requested")
        normal.event(TraceLayer.SYS, "cpu_sample")
        normal.event(TraceLayer.APP, "debug_only", level = TraceLevel.DEBUG)
        normal.event(TraceLayer.CORE, "xray_run", level = TraceLevel.WARN)

        val records = normal.pendingRecords()
        assertEquals(listOf("connect_requested", "xray_run"), records.map { it.name })
        assertEquals(listOf(TraceLayer.APP, TraceLayer.CORE), records.map { it.layer })
        assertTrue(records.none { it.level == TraceLevel.DEBUG })
        assertTrue(records.none { it.layer == TraceLayer.SYS })
        assertTrue(normalState.available.value)
    }

    @Test
    fun profileCapturesDebugSysSpansAndGapOverlapEvidence() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.PROFILE_TRACE, clock)

        store.event(TraceLayer.APP, "phase_start")
        clock.advanceMillis(10)
        val span = store.begin(TraceLayer.TRANS, "dial")
        assertNotNull(span)
        clock.advanceMillis(10)
        store.event(TraceLayer.SYS, "cpu_sample", level = TraceLevel.DEBUG)
        clock.advanceMillis(100)
        store.event(TraceLayer.CORE, "xray_run")
        clock.advanceMillis(10)
        store.end(span, "ok")

        val records = store.pendingRecords()
        assertTrue(records.any { it.layer == TraceLayer.SYS && it.level == TraceLevel.DEBUG })
        val gap = records.single { it.kind == TraceKind.GAP_ALERT }
        assertEquals("GAP_ALERT", gap.name)
        assertTrue(gap.detail, gap.detail.contains("gap_ms=100"))
        assertTrue(gap.detail, gap.detail.contains("prev=SYS:cpu_sample"))
        assertTrue(gap.detail, gap.detail.contains("next=CORE(XRustCore):xray_run"))
        assertTrue(gap.detail, gap.detail.contains("open_spans=1(TRANS:dial)"))
        assertTrue(gap.detail, gap.detail.contains("adjacent_sys=prev"))
        assertTrue(gap.detail, gap.detail.contains("queue_depth="))

        val end = records.single { it.kind == TraceKind.SPAN_END }
        assertEquals("dial", end.name)
        assertEquals(120_000_000L, end.durationNanos ?: -1L)
        assertEquals("outcome=ok", end.detail)
    }

    @Test
    fun spanEndingAfterQuietIntervalTriggersGapWithItsOwnName() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.PROFILE_TRACE, clock)
        val span = store.begin(TraceLayer.IPC_JNI, "jni_call")
        assertNotNull(span)
        // No events at all between begin and end: the ending span itself is the only evidence.
        clock.advanceMillis(150)
        store.end(span, "ok")

        val records = store.pendingRecords()
        val gap = records.single { it.kind == TraceKind.GAP_ALERT }
        assertTrue(gap.detail, gap.detail.contains("gap_ms=150"))
        assertTrue(gap.detail, gap.detail.contains("open_spans=1(IPC_JNI:jni_call)"))
        assertTrue(gap.detail, gap.detail.contains("next=IPC_JNI:jni_call"))
        assertTrue(records.any { it.kind == TraceKind.SPAN_END && it.name == "jni_call" })
    }

    @Test
    fun openSpanCapRejectsNewSpansAndAccountsForOverflow() {
        val directory = Files.createTempDirectory("trace-span-cap").toFile().also { it.deleteOnExit() }
        val clock = Clock()
        val (store, _) = recorder(
            TraceMode.PROFILE_TRACE,
            clock,
            capacity = 5,
            directory = directory,
            maxOpenSpans = 2,
        )
        assertNotNull(store.begin(TraceLayer.TRANS, "a"))
        assertNotNull(store.begin(TraceLayer.TRANS, "b"))
        assertNull(store.begin(TraceLayer.TRANS, "c"))
        assertEquals(1L, store.openSpanDropCount())

        repeat(10) { store.event(TraceLayer.APP, "event_$it") }
        assertTrue(store.flush())
        val text = File(directory, "trace-current.log").readText()
        assertTrue(text, text.contains("open_span_drops=1"))
        assertTrue(text, text.contains("open_span_delta=1"))
    }

    @Test
    fun gapAlertNeedsThresholdAndAnOpenSpanButCoreAloneIsNotEvidence() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.PROFILE_TRACE, clock)

        store.event(TraceLayer.APP, "a")
        clock.advanceMillis(40)
        store.event(TraceLayer.APP, "b")
        clock.advanceMillis(100)
        store.event(TraceLayer.APP, "c")
        assertTrue(store.pendingRecords().none { it.kind == TraceKind.GAP_ALERT })

        store.setGapThresholdMillis(10)
        clock.advanceMillis(100)
        // Long quiet intervals with only CORE edges stay silent: core receipt time is not evidence.
        store.event(TraceLayer.CORE, "xray_run")
        assertTrue(store.pendingRecords().none { it.kind == TraceKind.GAP_ALERT })
        clock.advanceMillis(100)
        store.event(TraceLayer.CORE, "xray_next")
        assertTrue(store.pendingRecords().none { it.kind == TraceKind.GAP_ALERT })

        // The next quiet interval alerts only because a span was measured open across it.
        val span = store.begin(TraceLayer.TRANS, "dial")
        assertNotNull(span)
        clock.advanceMillis(100)
        store.event(TraceLayer.APP, "after_span")
        val gap = store.pendingRecords().single { it.kind == TraceKind.GAP_ALERT }
        assertTrue(gap.detail, gap.detail.contains("open_spans=1(TRANS:dial)"))
        assertTrue(gap.detail, gap.detail.contains("prev=TRANS:dial"))
        assertTrue(gap.detail, gap.detail.contains("next=APP:after_span"))

        val (normal, _) = recorder(TraceMode.NORMAL, clock)
        normal.event(TraceLayer.CORE, "xray_a")
        clock.advanceMillis(500)
        normal.event(TraceLayer.CORE, "xray_b")
        assertTrue(normal.pendingRecords().none { it.kind == TraceKind.GAP_ALERT })
    }

    @Test
    fun coreReceiveDeltasWithoutAnOpenSpanStaySilentOnBothSides() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.PROFILE_TRACE, clock)
        store.setGapThresholdMillis(MIN_TRACE_GAP_MILLIS)

        // Emulator shape: native CORE lines are drained by a ~1 s file tail, so receipt deltas are
        // big, but no span was measured open across the quiet window before or after them.
        store.event(TraceLayer.APP, "app_start")
        clock.advanceMillis(1_200)
        store.event(TraceLayer.CORE, "xray_tail_a")
        clock.advanceMillis(1_000)
        store.event(TraceLayer.CORE, "xray_tail_b")
        clock.advanceMillis(1_000)
        store.event(TraceLayer.APP, "app_done")

        val records = store.pendingRecords()
        assertTrue(records.none { it.kind == TraceKind.GAP_ALERT })
        assertTrue(records.none { it.level == TraceLevel.WARN })
        assertEquals(1_200_000_000L, records.single { it.name == "xray_tail_a" }.deltaNanos)
        // The orphan CORE receive deltas remain visible on the event lines, just not as a warning.
        assertEquals(1_000_000_000L, records.single { it.name == "xray_tail_b" }.coreDeltaNanos)
        assertEquals(1_000_000_000L, records.single { it.name == "app_done" }.coreDeltaNanos)
        assertTrue(
            formatTraceRecord(records.single { it.name == "xray_tail_b" })
                .contains("dcore=+1000000000ns"),
        )
    }

    @Test
    fun spanClosedBeforeQuietIntervalLeavesNoOpenEvidence() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.PROFILE_TRACE, clock)
        val span = store.begin(TraceLayer.TRANS, "dial")
        assertNotNull(span)
        clock.advanceMillis(20)
        store.end(span, "ok")
        clock.advanceMillis(500)
        store.event(TraceLayer.APP, "after_close")
        assertTrue(store.pendingRecords().none { it.kind == TraceKind.GAP_ALERT })
    }

    @Test
    fun offStopsProducersButKeepsHistoricalTraceExportable() {
        val directory = Files.createTempDirectory("trace-off").toFile().also { it.deleteOnExit() }
        val clock = Clock()
        val (store, state) = recorder(TraceMode.PROFILE_TRACE, clock, directory = directory)

        store.beginSession("vless", "ws", "tcp")
        store.event(TraceLayer.APP, "before_off")
        store.flush()
        store.setMode(TraceMode.OFF)
        store.flush()
        store.event(TraceLayer.APP, "after_off")
        store.beginSession("vless", "grpc", "tcp")
        assertNull(store.begin(TraceLayer.APP, "after_off_span"))
        assertTrue(store.pendingRecords().isEmpty())
        assertEquals(TraceMode.OFF, state.mode.value)

        val output = ByteArrayOutputStream()
        assertTrue(runBlocking { store.export(output) })
        val text = output.toString(Charsets.UTF_8.name())
        assertTrue(text.contains("before_off"))
        assertFalse(text.contains("after_off"))
        assertTrue(text.contains("# mode: OFF"))
        assertTrue(state.available.value)
    }

    @Test
    fun queueIsBoundedToNewestRecordsAndCountsDrops() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.NORMAL, clock, capacity = 8)
        repeat(20) { index ->
            store.event(TraceLayer.APP, "event_$index")
            clock.elapsedNanos += 1_000_000L
        }
        val records = store.pendingRecords()
        assertEquals(8, records.size)
        assertEquals((12..19).map { "event_$it" }, records.map { it.name })
        assertEquals(12L, store.droppedRecords())
    }

    @Test
    fun everyRecordCarriesCoreDeltaFromMonotonicNanos() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.PROFILE_TRACE, clock)
        store.event(TraceLayer.APP, "before_core")
        assertNull(store.pendingRecords().single().coreDeltaNanos)

        // Wall clock moves; only monotonic elapsed may drive the core delta.
        clock.wallNanos += 900_000_000_000L
        clock.elapsedNanos += 5_000_000L
        store.event(TraceLayer.CORE, "xray_a")
        val firstCore = store.pendingRecords().last()
        assertNull(firstCore.coreDeltaNanos)
        assertTrue(formatTraceRecord(firstCore).contains("dcore=na"))
        assertEquals(5_000_000L, firstCore.deltaNanos)

        clock.wallNanos -= 400_000_000_000L
        clock.elapsedNanos += 7_000_000L
        store.event(TraceLayer.APP, "after_core")
        val after = store.pendingRecords().last()
        assertEquals(7_000_000L, after.coreDeltaNanos ?: -1L)
        assertEquals(7_000_000L, after.deltaNanos)
        assertTrue(formatTraceRecord(after).contains("dcore=+7000000ns"))
    }

    @Test
    fun writerPersistsARealBatchAndQueueOverflowMarker() {
        val directory = Files.createTempDirectory("trace-batch").toFile().also { it.deleteOnExit() }
        val clock = Clock()
        val (store, _) = recorder(TraceMode.NORMAL, clock, capacity = 5, directory = directory)
        repeat(12) { store.event(TraceLayer.APP, "event_$it") }
        assertEquals(7L, store.droppedRecords())
        assertEquals(5, store.pendingRecords().size)

        assertTrue(store.flush())
        assertTrue(store.pendingRecords().isEmpty())
        val text = File(directory, "trace-current.log").readText()
        assertTrue(text, text.contains("# QUEUE_OVERFLOW dropped_total=7 delta=7"))
        assertTrue(text, text.contains("open_span_drops=0"))
        assertEquals(1, text.lines().count { it == "# Hray trace v1" })
        assertEquals(5, text.lines().count { it.contains("kind=event") })
        assertTrue(text.contains("event_11"))
        assertFalse(text.contains("event_0"))
    }

    @Test
    fun writerWakesOnSignalAndStaysIdleWhenOff() {
        val idleDirectory = Files.createTempDirectory("trace-idle").toFile().also { it.deleteOnExit() }
        val idleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val (idle, _) = recorder(TraceMode.OFF, directory = idleDirectory)
        idle.startWriter(idleScope)
        Thread.sleep(250)
        idleScope.cancel()
        assertFalse(File(idleDirectory, "trace-current.log").exists())

        val directory = Files.createTempDirectory("trace-signal").toFile().also { it.deleteOnExit() }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val (store, _) = recorder(TraceMode.NORMAL, directory = directory)
        store.startWriter(scope)
        repeat(3) { store.event(TraceLayer.APP, "event_$it") }
        val file = File(directory, "trace-current.log")
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline && (!file.isFile || store.pendingRecords().isNotEmpty())) {
            Thread.sleep(20)
        }
        scope.cancel()
        assertTrue(file.isFile)
        assertEquals(3, file.readText().lines().count { it.contains("kind=event") })
    }

    @Test
    fun gapThresholdClampsAndPersistsModeChanges() {
        val persisted = mutableListOf<Pair<TraceMode, Int>>()
        val (store, state) = recorder(
            TraceMode.NORMAL,
            persist = { mode, gap -> persisted += mode to gap },
        )
        store.setGapThresholdMillis(1)
        assertEquals(10, state.gapThresholdMillis.value)
        store.setGapThresholdMillis(99_999)
        assertEquals(5_000, state.gapThresholdMillis.value)
        store.setGapThresholdMillis(75)
        assertEquals(75, state.gapThresholdMillis.value)

        store.setMode(TraceMode.PROFILE_TRACE)
        assertEquals(TraceMode.PROFILE_TRACE, state.mode.value)
        assertEquals(TraceMode.PROFILE_TRACE to 75, persisted.last())
        assertTrue(persisted.any { it.second == 5_000 })
    }

    @Test
    fun headerCarriesBuildDeviceAbiPinnedCoreModeAndSession() {
        val (store, _) = recorder(TraceMode.NORMAL)
        store.beginSession("vless", "ws", "tcp")
        val header = store.headerText()
        assertTrue(header.contains("# build: 0.9.5-test (37)"))
        assertTrue(header.contains("Xiaomi 2510DPC44G"))
        assertTrue(header.contains("Android 16 (API 36); abi arm64-v8a"))
        assertTrue(header.contains("libXray v0.1.0"))
        assertTrue(header.contains("XRustCore v0.1.0"))
        assertTrue(header.contains("Xray 26.12.22 compatibility target"))
        assertTrue(header.contains("# mode: NORMAL"))
        assertTrue(header.contains("protocol=vless transport=ws network=tcp"))
        assertTrue(header.contains("no causal claims"))
    }

    @Test
    fun formatterIsSingleLineAndNamesCoreAsXRustCore() {
        val clock = Clock()
        val (store, _) = recorder(TraceMode.PROFILE_TRACE, clock)
        store.event(TraceLayer.CORE, "xray_run", "detail with\nnewline\tand tabs")
        val record = store.pendingRecords().single()
        val line = formatTraceRecord(record)

        assertFalse(line.contains('\n'))
        assertTrue(line, line.contains("CORE(XRustCore) INFO kind=event name=xray_run"))
        assertTrue(line, line.contains("+0ns d=+0ns dcore=na"))
        assertTrue(line, line.contains("2026-12-03T00:00:00.000000000Z"))
        assertTrue(line, line.contains("pid=4242 tid=5150"))
        assertTrue(line, line.contains(" thread=worker-1"))
        assertTrue(line, line.contains("detail=detail with newline and tabs"))
    }

    @Test
    fun rotationWritesAHeaderPerFileAndExportIncludesPendingRecords() {
        val directory = Files.createTempDirectory("trace-rotate").toFile().also { it.deleteOnExit() }
        val clock = Clock()
        val (store, _) = recorder(
            TraceMode.PROFILE_TRACE,
            clock,
            directory = directory,
            maxFileBytes = 400L,
            batchSize = 4,
        )
        store.beginSession("vless", "ws", "tcp")
        repeat(20) { index ->
            store.event(TraceLayer.APP, "event_$index")
            clock.advanceMillis(1)
        }
        repeat(10) { store.flush() }

        val current = File(directory, "trace-current.log")
        val previous = File(directory, "trace-previous.log")
        assertTrue(current.isFile)
        assertTrue(previous.isFile)
        assertTrue(current.readText().startsWith("# Hray trace v1"))
        assertTrue(previous.readText().startsWith("# Hray trace v1"))

        store.event(TraceLayer.APP, "pending_event")
        val output = ByteArrayOutputStream()
        assertTrue(runBlocking { store.export(output) })
        val text = output.toString(Charsets.UTF_8.name())
        assertTrue(text.startsWith("# Hray trace export snapshot"))
        assertTrue(text.contains("# --- retained previous segment ---"))
        assertTrue(text.contains("# --- current segment ---"))
        assertTrue(text.contains("# --- pending records ---"))
        assertTrue(text.contains("pending_event"))
    }

    @Test
    fun ioFailuresDoNotThrowAndExportReportsFailure() {
        val clock = Clock()
        val fileInsteadOfDirectory = Files.createTempFile("trace-bad", ".file").toFile()
        fileInsteadOfDirectory.deleteOnExit()
        val (store, _) = recorder(TraceMode.NORMAL, clock, directory = fileInsteadOfDirectory)
        store.event(TraceLayer.APP, "kept_after_io_failure")
        assertFalse(store.flush())
        assertEquals(listOf("kept_after_io_failure"), store.pendingRecords().map { it.name })

        val failing = object : OutputStream() {
            override fun write(byte: Int) {
                throw IOException("expected")
            }
        }
        assertFalse(runBlocking { store.export(failing) })
    }
}
