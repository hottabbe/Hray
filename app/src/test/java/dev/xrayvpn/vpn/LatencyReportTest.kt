package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyReportTest {
    @Test
    fun downloadProbeRequiresBothHealthAndTheRightPartialTimeout() {
        assertEquals(DownloadProbeStatus.OK, DownloadProbeReport(12, 65536, true, false).status)
        assertEquals(DownloadProbeStatus.FROZEN_16KB, DownloadProbeReport(12, 16384, false, true).status)
        assertEquals(DownloadProbeStatus.UNREACHABLE, DownloadProbeReport(null, 16384, false, true).status)
        assertEquals(DownloadProbeStatus.UNREACHABLE, DownloadProbeReport(12, 16384, false, false).status)
        assertEquals(DownloadProbeStatus.FROZEN_16KB, DownloadProbeReport(12, 0, false, true).status)
        assertEquals(DownloadProbeStatus.UNREACHABLE, DownloadProbeReport(12, 30000, false, true).status)
    }

    @Test
    fun downloadProbeAcceptsOnlyAnHttpsOrigin() {
        assertNotNull(LatencyProbe.downloadProbeOrigin("https://probe.example:8443/"))
        for (invalid in listOf("http://probe.example", "https://probe.example/path", "https://user@probe.example",
            "https://probe.example/?x=1", "https://probe.example/#fragment", "https://probe.example:65536")
        ) {
            assertNull(invalid, LatencyProbe.downloadProbeOrigin(invalid))
        }
    }

    @Test
    fun emptyRunIsNotDegraded() {
        val report = LatencyReport.of(emptyList())
        assertEquals(0, report.count)
        assertEquals(0, report.overSecondPercent)
        assertFalse(report.degraded)
    }

    @Test
    fun percentilesUseNearestRank() {
        // 1..100 ms: p50 = 50, p90 = 90, p99 = 99, max = 100.
        val report = LatencyReport.of((1L..100L).toList())
        assertEquals(50, report.p50)
        assertEquals(90, report.p90)
        assertEquals(99, report.p99)
        assertEquals(100, report.max)
        assertEquals(0, report.overSecond)
    }

    @Test
    fun failedAttemptsMarkTheRunAsDegraded() {
        // curl can time out; the probe drops failures from the timing but must still
        // count them, otherwise a tunnel that drops one handshake in four looks healthy.
        val report = LatencyReport.of(List(15) { 250L }, failures = 5)
        assertEquals(20, report.attempted)
        assertEquals(25, report.failurePercent)
        assertTrue(report.degraded)
    }

    @Test
    fun slowShareMatchesTheBimodalStall() {
        // 13 fast + 17 stalled at 2.2 s mirrors the measured MTS window (~57%).
        val values = List(13) { 240L } + List(17) { 2_200L }
        val report = LatencyReport.of(values)
        assertEquals(30, report.count)
        assertEquals(17, report.overSecond)
        assertEquals(57, report.overSecondPercent)
        assertTrue(report.degraded)
    }
}
