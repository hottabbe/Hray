package dev.xrayvpn.profiles

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder

class ImportInputsTest {
    private val url = "https://example.com/a%2Fb?token=a+b%2Bc&format=json"
    private val encoded = URLEncoder.encode(url, "UTF-8")
    private val node = "vless://00000000-0000-4000-8000-000000000001@example.com:443?security=tls#Demo"

    @Test
    fun keepsTheExactHttpsUrlAcrossSupportedImportActions() {
        val remote = ImportInputs.parse(" $url ") as ImportInput.Subscription
        assertEquals(url, remote.url)
        assertEquals("example.com", remote.host)
        val wrappers = listOf(
            "happ://add/$url",
            "happ://add/$encoded",
            "v2raytun://import/$encoded",
            "hiddify://import/$url#Demo",
            "hiddify://install-config?url=$encoded#Demo",
            "streisand://import/$url",
            "v2rayng://install-config?name=Demo&url=$encoded",
            "v2rayng://install-sub?url=$encoded",
            "sing-box://import-remote-profile?url=$encoded#Demo",
            "exclave://subscription?url=$encoded",
        )
        for (wrapper in wrappers) {
            for (external in listOf(false, true)) {
                assertEquals(url, (ImportInputs.parse(wrapper, external) as ImportInput.Subscription).url)
            }
        }
    }

    @Test
    fun routesLocalInputWithoutChoosingAFormat() {
        for (input in listOf(node, "$node\n$node", "{\"outbounds\":[]}", "dmxlc3M6Ly8=")) {
            assertEquals(input, (ImportInputs.parse(input) as ImportInput.Local).body)
        }
        assertEquals(node, (ImportInputs.parse(node, external = true) as ImportInput.Local).body)
        assertEquals(node, (ImportInputs.parse("v2raytun://import/$node") as ImportInput.Local).body)
        assertEquals("{}", (ImportInputs.parse("v2raytun://import/%7B%7D", external = true) as ImportInput.Local).body)
    }

    @Test
    fun rejectsNonImportActionsAndAmbiguousOrUnsafeTargets() {
        for (invalid in listOf(
            "happ://add/", "happ://settings/$url", "happ://crypt5/secret", "v2raytun://import/%ZZ",
            "happ://add/http://example.com/sub", "happ://add/file:///etc/hosts",
            "happ://add/https://login@example.com/sub", "happ://add/https://example.com/sub#other",
            "happ://add/hiddify://import/$url", "v2rayng://install-config?url=$encoded&url=$encoded",
            "sing-box://import-remote-profile?url=$encoded&unknown=yes",
            "https://example.com/${"x".repeat(8192)}", "x".repeat(64_001),
        )) {
            assertTrue(ImportInputs.parse(invalid) is ImportInput.Rejected)
        }
        assertTrue(ImportInputs.parse(url, external = true) is ImportInput.Rejected)
        assertTrue(ImportInputs.parse("$node\n$node", external = true) is ImportInput.Rejected)
    }
}
