package dev.xrayvpn.profiles

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayYamlImportInstrumentedTest {
    @Test
    fun preservesXrayScalarTypes() {
        val json = JSONObject(XrayYamlImport.toJson(
            """
            streamSettings:
              network: tcp
              sockopt:
                tcpFastOpen: true
                tcpKeepAliveIdle: 90
            remarks: on
            """.trimIndent(),
        ))
        val stream = json.getJSONObject("streamSettings")
        val socket = stream.getJSONObject("sockopt")
        assertEquals("tcp", stream.getString("network"))
        assertEquals(true, socket.get("tcpFastOpen"))
        assertEquals(90, socket.get("tcpKeepAliveIdle"))
        assertEquals("on", json.getString("remarks"))
    }

    @Test
    fun rejectsDuplicateKeysAndRecursiveAliases() {
        assertTrue(runCatching { XrayYamlImport.toJson("outbounds: []\noutbounds: []") }.isFailure)
        assertTrue(runCatching { XrayYamlImport.toJson("outbounds: &loop [*loop]") }.isFailure)
    }

    @Test
    fun detectsYamlWithoutFilenameAndLeavesLinkListsUnchanged() {
        val yaml = "remarks: Demo\noutbounds: []"
        assertEquals("Demo", JSONObject(XrayYamlImport.normalize(yaml)).getString("remarks"))
        val links = "# Demo\nvless://00000000-0000-4000-8000-000000000001@example.com:443"
        assertEquals(links, XrayYamlImport.normalize(links))
    }
}
