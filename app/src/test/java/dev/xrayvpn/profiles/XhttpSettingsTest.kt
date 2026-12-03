package dev.xrayvpn.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class XhttpSettingsTest {
    private fun settings(json: String) = XhttpSettings.read(StrictSubscriptionJson.read(json) as StrictSubscriptionJson.Object)

    @Test
    fun defaultsAreEmptyAndProduceNoWireOverrides() {
        val defaults = XhttpSettings()
        assertTrue(defaults.isEmpty)
        assertTrue(defaults.wireFields().isEmpty())
    }

    @Test
    fun readsEveryClientFieldWithCoreWireNames() {
        val value = settings(
            """{"xPaddingBytes":"100-200","xPaddingObfsMode":true,"xPaddingPlacement":"cookie",
               "uplinkHTTPMethod":"GET","mode":"packet-up","noGRPCHeader":false,"scMaxBufferedPosts":7,
               "scStreamUpServerSecs":"30-60","xmux":{"maxConcurrency":"4","hKeepAlivePeriod":15}}""",
        )
        val wire = value.wireFields()
        assertEquals("100-200", wire["xPaddingBytes"])
        assertEquals(true, wire["xPaddingObfsMode"])
        assertEquals("cookie", wire["xPaddingPlacement"])
        assertEquals("GET", wire["uplinkHTTPMethod"])
        assertEquals(false, wire["noGRPCHeader"])
        assertEquals(7L, wire["scMaxBufferedPosts"])
        assertEquals("30-60", wire["scStreamUpServerSecs"])
        @Suppress("UNCHECKED_CAST")
        val xmux = wire["xmux"] as Map<String, Any>
        assertEquals("4", xmux["maxConcurrency"])
        assertEquals(15L, xmux["hKeepAlivePeriod"])
    }

    @Test
    fun rejectsUnknownFieldsAndCombinationsTheCoreRefuses() {
        assertThrows(UnsupportedXhttp::class.java) { settings("""{"headers":{"Host":"a"}}""") }
        assertThrows(UnsupportedXhttp::class.java) { settings("""{"serverMaxHeaderBytes":1}""") }
        assertThrows(UnsupportedXhttp::class.java) { settings("""{"xmux":[]}""") }
        assertThrows(UnsupportedXhttp::class.java) { settings("""{"xPaddingBytes":"0-10"}""") }
        assertThrows(UnsupportedXhttp::class.java) { settings("""{"uplinkHTTPMethod":"GET"}""") }
        assertThrows(UnsupportedXhttp::class.java) {
            settings("""{"xmux":{"maxConcurrency":"2","maxConnections":"2"}}""")
        }
    }

    @Test
    fun overlayKeepsImportedValuesAndClearsMutuallyExclusiveLimits() {
        val imported = settings("""{"xPaddingBytes":"10-20","xmux":{"maxConnections":"3"}}""")
        val merged = imported.overlay(XhttpSettings(xPaddingBytes = "30-40", noSseHeader = true))
        assertEquals("30-40", merged.xPaddingBytes)
        assertEquals(true, merged.noSseHeader)
        assertEquals("3", merged.xmux.maxConnections)
        val concurrency = imported.overlay(XhttpSettings(xmux = XhttpXmux(maxConcurrency = "5")))
        assertEquals("5", concurrency.xmux.maxConcurrency)
        assertEquals("", concurrency.xmux.maxConnections)
        assertNull(XhttpSettings().overlay(XhttpSettings()).noSseHeader)
    }
}
