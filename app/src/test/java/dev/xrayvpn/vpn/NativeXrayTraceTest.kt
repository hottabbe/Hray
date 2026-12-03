package dev.xrayvpn.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeXrayTraceTest {
    @Test
    fun hrayFlowKeepsOnlyCategoryAndNeverLeaksAddressesOrValues() {
        val line = "2026/12/03 12:00:00 [Info] hray.flow target=tcp:149.154.167.35:443 " +
            "via=tcp:185.86.145.223:441 dur_ms=94211 rx=4861234"
        val event = checkNotNull(classifyXrayTraceLine(line))
        assertEquals("xray_hray_flow", event.name)
        assertEquals(TraceLevel.INFO, event.level)
        assertTrue(event.detail.contains("timing=receive"))
        assertTrue(event.detail.contains("poll_ms=1000"))
        assertFalse(event.detail.contains("149."))
        assertFalse(event.detail.contains("185."))
        assertFalse(event.detail.contains("target"))
    }

    @Test
    fun originalLogLevelIsMappedWhenPresent() {
        assertEquals(TraceLevel.DEBUG, classifyXrayTraceLine("[Debug] hray.warm.ready")?.level)
        assertEquals(TraceLevel.WARN, classifyXrayTraceLine("[Warning] hray.warm.unavailable")?.level)
        assertEquals(TraceLevel.ERROR, classifyXrayTraceLine("[Error] hray.lazy.hit")?.level)
    }

    @Test
    fun startupAndDialCategoriesUseFixedNames() {
        assertEquals(
            "xray_core_started",
            classifyXrayTraceLine("[Info] Xray 1.8.0 started")?.name,
        )
        assertEquals(
            "xray_listen_tcp",
            classifyXrayTraceLine("[Info] transport/internet/tcp: listening TCP on 127.0.0.1:1080")?.name,
        )
        assertEquals(
            "xray_dial_tcp",
            classifyXrayTraceLine("[Info] transport/internet/tcp: dialing TCP to tcp:example.com:443")?.name,
        )
        val failed = checkNotNull(classifyXrayTraceLine("failed to dial: connection refused"))
        assertEquals("xray_dial_failed", failed.name)
        assertEquals(TraceLevel.WARN, failed.level)
    }

    @Test
    fun unclassifiedThirdPartyLineIsDropped() {
        assertNull(classifyXrayTraceLine("some unrelated third-party message"))
    }
}
