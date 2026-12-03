package dev.xrayvpn.vpn

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.test.platform.app.InstrumentationRegistry
import dev.xrayvpn.profiles.DomainRuleTransfer
import dev.xrayvpn.profiles.UserRouteAction
import dev.xrayvpn.profiles.UserRouteKind
import dev.xrayvpn.profiles.UserRouteRule
import dev.xrayvpn.storage.readTransferText
import dev.xrayvpn.storage.shareExport
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ListTransferInstrumentedTest {
    @Test
    fun textMergesPackagesWithoutChangingModeOrPerAppSettings() {
        val routing = AppRoutingSettings(AppRoutingMode.EXCLUDE, setOf("com.example.existing"))
        val tuning = ConnectionTuning(keepAlive = setOf("com.example.existing"))
        val input = "\uFEFFcom.example.missing\r\nandroid\r\ncom.example.missing\r\ntrue\r\n"
        val imported = AppListTransfer.parse(readTransferText(input.byteInputStream()))
        val (next, settings) = imported.applyTo(routing, tuning, "com.example.vpn")

        assertEquals(AppRoutingMode.EXCLUDE, next.mode)
        assertEquals(tuning, settings)
        assertEquals("android\ncom.example.existing\ncom.example.missing\n", AppListTransfer.export(next, settings, false))
        assertThrows(IllegalArgumentException::class.java) {
            AppListTransfer.parse("com.example.ok\nnot a package")
        }
    }

    @Test
    fun jsonPreservesForcedOffAndTunedOnlyAppsAndOmitsDefaults() {
        val selected = "com.example.selected"
        val tuned = "com.example.tuned"
        val plain = "com.example.defaults"
        val own = "com.example.vpn"
        val routing = AppRoutingSettings(AppRoutingMode.INCLUDE, setOf(selected, plain, own))
        val tuning = ConnectionTuning(
            withoutMux = setOf(selected),
            keepAlive = setOf(tuned, own),
            servers = mapOf(tuned to "stable-profile-id"),
            fragmentation = mapOf(selected to false),
        )
        val text = AppListTransfer.export(routing, tuning, true)
        val json = JSONObject(text).getJSONArray("apps")
        val defaults = json.getJSONObject(0)
        assertEquals(plain, defaults.getString("package"))
        assertEquals(setOf("package"), defaults.keys().asSequence().toSet())

        val previous = ConnectionTuning(
            keepAlive = setOf(selected, "com.example.unrelated"),
            fragmentation = mapOf(selected to true, plain to true),
        )
        val (next, settings) = AppListTransfer.parse(text).applyTo(AppRoutingSettings(), previous, own)
        assertEquals(setOf(plain, selected), next.packages)
        assertEquals(setOf(selected), settings.withoutMux)
        assertEquals(setOf(tuned, "com.example.unrelated"), settings.keepAlive)
        assertEquals(mapOf(selected to false), settings.fragmentation)
        assertEquals(tuning.servers, settings.servers)
        assertThrows(IllegalArgumentException::class.java) {
            AppListTransfer.parse(text.replace("\"fragmentation\": false", "\"fragmentation\": \"false\""))
        }
    }

    @Test
    fun domainJsonPreservesActionsAndOrderAndLeavesIpRulesInPlace() {
        val first = UserRouteRule(kind = UserRouteKind.DOMAIN, value = "example.org",
            action = UserRouteAction.BLOCK, includeSubdomains = false)
        val second = UserRouteRule(kind = UserRouteKind.GEOSITE, value = UserRouteRule.CATEGORY_RU,
            action = UserRouteAction.DIRECT)
        val ip = UserRouteRule(kind = UserRouteKind.IP, value = "192.0.2.0/24", action = UserRouteAction.PROXY)
        val exported = DomainRuleTransfer.export(listOf(first, ip, second))
        val imported = DomainRuleTransfer.parse(exported)
        assertEquals(listOf(first, second), imported.zip(listOf(first, second)) { parsed, original ->
            parsed.copy(id = original.id)
        })
        val existing = first.copy(id = "existing", action = UserRouteAction.DIRECT, includeSubdomains = true)
        val merged = DomainRuleTransfer.merge(listOf(ip, existing), imported)
        assertEquals(listOf(ip, first.copy(id = existing.id), imported[1]), merged)
        assertThrows(IllegalArgumentException::class.java) {
            DomainRuleTransfer.parse(exported.replace("\"DOMAIN\"", "\"IP\""))
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun sharesNamedReadableFileThroughOwnContentProvider() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val text = "com.example.package\n"
        val chooser = shareExport(context, "Hray-packages.txt", "text/plain", text)
        val send = checkNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        val uri = checkNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals(Intent.ACTION_SEND, send.action)
        assertEquals("text/plain", send.type)
        assertEquals("content", uri.scheme)
        assertEquals(uri, send.clipData?.getItemAt(0)?.uri)
        assertTrue(send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertFalse(send.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0)
        val resolver = context.contentResolver
        assertEquals(text, resolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() })
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            assertTrue(it.moveToFirst())
            assertEquals("Hray-packages.txt", it.getString(0))
        } ?: error("No metadata returned for shared file")
    }
}
