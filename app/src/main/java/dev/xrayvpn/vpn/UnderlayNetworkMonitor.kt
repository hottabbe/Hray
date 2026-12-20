package dev.xrayvpn.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler

/**
 * Tracks the best non-VPN network that carries the tunnel's protected sockets.
 * Callbacks are debounced so a Wi-Fi association that briefly keeps cellular alive
 * produces one settled choice instead of a burst of handoffs.
 */
internal class UnderlayNetworkMonitor(
    context: Context,
    private val handler: Handler,
    private val onChanged: (Network?) -> Unit,
) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val networks = LinkedHashMap<Network, NetworkCapabilities>()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var selection = UnderlaySelection<Network>()
    private val settle = Runnable { onChanged(selection.settle()) }

    fun start(): Boolean {
        if (callback != null) return true
        val tracker = object : ConnectivityManager.NetworkCallback() {
            // Since API 26 this follows onAvailable. A synchronous query from
            // onAvailable can return the previous capabilities or null.
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (callback !== this) return
                networks[network] = caps
                schedule()
            }

            override fun onLost(network: Network) {
                if (callback !== this) return
                networks.remove(network)
                schedule()
            }
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        return try {
            manager.registerNetworkCallback(request, tracker, handler)
            callback = tracker
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    fun stop() {
        handler.removeCallbacks(settle)
        callback?.let { runCatching { manager.unregisterNetworkCallback(it) } }
        callback = null
        networks.clear()
        selection = UnderlaySelection()
    }

    private fun schedule() {
        val best = select()
        val caps = best?.let(networks::get)
        val freshWifi = caps != null &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        // Signal and bandwidth updates on the same candidate must not
        // postpone a real handoff indefinitely.
        if (!selection.update(best, freshWifi)) return
        handler.removeCallbacks(settle)
        if (selection.pending) {
            handler.postDelayed(settle, if (freshWifi) WIFI_SETTLE_MILLIS else SETTLE_MILLIS)
        }
    }

    private fun select(): Network? = networks.entries
        .asSequence()
        .filter { (_, caps) -> usable(caps) }
        .maxByOrNull { (_, caps) -> score(caps) }
        ?.key

    // Android's validation probe is often blocked on whitelisted or captive
    // networks even though the tunnel endpoint is reachable. Requiring
    // VALIDATED would leave the monitor stuck on the previous network, so it
    // is a preference only.
    private fun usable(caps: NetworkCapabilities): Boolean =
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)

    private fun score(caps: NetworkCapabilities): Int {
        val base = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 400
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 300
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> 200
            else -> 100
        }
        return base + if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) 50 else 0
    }

    private companion object {
        const val SETTLE_MILLIS = 700L
        const val WIFI_SETTLE_MILLIS = 1500L
    }
}
