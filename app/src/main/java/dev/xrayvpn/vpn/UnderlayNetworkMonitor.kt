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
    private val onChanged: (Network) -> Unit,
) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val networks = LinkedHashMap<Network, NetworkCapabilities>()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var pending: Runnable? = null
    private var lastDelivered: Network? = null

    var current: Network? = null
        private set

    fun start(): Boolean {
        if (callback != null) return true
        val tracker = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                store(network, manager.getNetworkCapabilities(network))
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                store(network, caps)
            }

            override fun onLost(network: Network) {
                networks.remove(network)
                schedule()
            }

            private fun store(network: Network, caps: NetworkCapabilities?) {
                if (caps == null) networks.remove(network) else networks[network] = caps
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
        pending?.let(handler::removeCallbacks)
        pending = null
        callback?.let { runCatching { manager.unregisterNetworkCallback(it) } }
        callback = null
        networks.clear()
        current = null
        lastDelivered = null
    }

    private fun schedule() {
        pending?.let(handler::removeCallbacks)
        val settle = Runnable {
            pending = null
            val best = select()
            current = best
            if (best != null && best != lastDelivered) {
                lastDelivered = best
                onChanged(best)
            }
        }
        pending = settle
        val best = select()
        val caps = best?.let(networks::get)
        val freshWifi = caps != null &&
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        handler.postDelayed(settle, if (freshWifi) WIFI_SETTLE_MILLIS else SETTLE_MILLIS)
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
