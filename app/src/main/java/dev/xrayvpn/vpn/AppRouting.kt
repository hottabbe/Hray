package dev.xrayvpn.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import java.text.Collator

internal enum class AppRoutingMode { ALL, INCLUDE, EXCLUDE }

internal data class AppRoutingSettings(
    val mode: AppRoutingMode = AppRoutingMode.ALL,
    val packages: Set<String> = emptySet(),
)

internal data class RoutingApp(val packageName: String, val label: String)

internal object AppRouting {
    private const val PREFS = "app_routing"
    private const val MODE = "mode"
    private const val PACKAGES = "packages"

    fun load(context: Context): AppRoutingSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Read both values from one snapshot in case a save occurs during tunnel startup.
        val snapshot = prefs.all
        val mode = when (val saved = snapshot[MODE]) {
            null -> AppRoutingMode.ALL
            else -> AppRoutingMode.valueOf(saved as String)
        }
        @Suppress("UNCHECKED_CAST")
        val packages = (snapshot[PACKAGES] as Set<String>?)?.toSet().orEmpty()
        return AppRoutingSettings(mode, packages - context.packageName)
    }

    fun save(context: Context, settings: AppRoutingSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(MODE, settings.mode.name)
            .putStringSet(PACKAGES, settings.packages - context.packageName)
            .apply()
    }

    /** Apply before establish(), on a fresh builder with no package rules. */
    fun applyTo(context: Context, builder: VpnService.Builder, settings: AppRoutingSettings, byeDpi: Boolean = false) {
        applyAppRouting(
            settings,
            context.packageName,
            allow = { addIfAvailable { builder.addAllowedApplication(it) } },
            disallow = { addIfAvailable { builder.addDisallowedApplication(it) } },
            proxyPackage = BYE_DPI_PACKAGE.takeIf { byeDpi },
        )
    }

    private inline fun addIfAvailable(add: () -> Unit): Boolean = try {
        add()
        true
    } catch (_: PackageManager.NameNotFoundException) {
        // A selected app can disappear after selection and even during VPN startup.
        false
    }

    @Suppress("DEPRECATION") // The int-flags overload also supports API 26–32.
    fun installedApps(context: Context): List<RoutingApp> {
        val pm = context.packageManager
        val collator = Collator.getInstance()
        return pm.getInstalledApplications(0)
            .asSequence()
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .map { app ->
                RoutingApp(app.packageName, app.loadLabel(pm).toString().ifBlank { app.packageName })
            }
            .sortedWith(compareBy(collator) { app: RoutingApp -> app.label }.thenBy { it.packageName })
            .toList()
    }

    @Suppress("DEPRECATION")
    fun launchablePackages(context: Context): Set<String> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return context.packageManager.queryIntentActivities(launcher, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .toSet()
    }
}

internal fun applyAppRouting(
    settings: AppRoutingSettings,
    ownPackage: String,
    allow: (String) -> Boolean,
    disallow: (String) -> Boolean,
    proxyPackage: String? = null,
) {
    if (proxyPackage != null) {
        when (settings.mode) {
            AppRoutingMode.INCLUDE -> {
                // Keep our own loopback SOCKS connection inside the tunnel namespace; only the
                // proxy itself must stay out so its upstream sockets cannot re-enter the TUN.
                check(allow(ownPackage)) { "Cannot include the VPN app in its own tunnel" }
                settings.packages.forEach { if (it != ownPackage && it != proxyPackage) allow(it) }
            }
            AppRoutingMode.ALL -> disallow(proxyPackage)
            AppRoutingMode.EXCLUDE -> settings.packages.forEach {
                if (it != ownPackage && it != proxyPackage) disallow(it)
            }.also { disallow(proxyPackage) }
        }
        return
    }
    when (settings.mode) {
        AppRoutingMode.ALL -> Unit
        AppRoutingMode.INCLUDE -> {
            // Never establish if our package cannot be added: an empty Android allowlist means all apps.
            // The app stays inside the VPN; only protected tunnel sockets use the underlying network.
            check(allow(ownPackage)) { "Cannot include the VPN app in its own tunnel" }
            settings.packages.forEach { if (it != ownPackage) allow(it) }
        }
        AppRoutingMode.EXCLUDE -> settings.packages.forEach { if (it != ownPackage) disallow(it) }
    }
}
