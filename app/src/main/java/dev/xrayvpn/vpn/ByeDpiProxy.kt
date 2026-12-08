package dev.xrayvpn.vpn

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.InetAddresses
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import kotlin.time.TimeSource
import javax.net.SocketFactory

internal const val BYE_DPI_PACKAGE = "io.github.romanvht.byedpi"
internal const val BYE_DPI_TAG = "byedpi-socks"

internal data class ByeDpiSettings(val enabled: Boolean = false, val host: String = "127.0.0.1", val port: Int = 1080) {
    val endpoint: ByeDpiEndpoint? get() = if (enabled) ByeDpiEndpoint(host, port) else null

    fun save(context: Context) {
        prefs(context).edit().putBoolean("byedpi_enabled", enabled).putString("byedpi_proxy_host", host)
            .putInt("byedpi_proxy_port", port).apply()
    }

    companion object {
        private fun prefs(context: Context) = context.getSharedPreferences("byedpi", Context.MODE_PRIVATE)

        fun load(context: Context): ByeDpiSettings {
            val saved = prefs(context).all
            return ByeDpiSettings(
                saved["byedpi_enabled"] == true,
                saved["byedpi_proxy_host"] as? String ?: "127.0.0.1",
                saved["byedpi_proxy_port"] as? Int ?: 1080,
            )
        }
    }
}

internal data class ByeDpiEndpoint(val host: String, val port: Int) {
    init {
        require(port in 1..65535)
        require(host == "localhost" || android.os.Build.VERSION.SDK_INT >= 29 && InetAddresses.isNumericAddress(host) ||
            android.os.Build.VERSION.SDK_INT < 29 && isNumericAddress(host))
    }

    private val address: InetAddress
        get() = if (host == "localhost") InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        else InetAddress.getByName(host)
    val display: String get() = if (':' in host) "[$host]:$port" else "$host:$port"
    val proxy: Proxy get() = Proxy(Proxy.Type.SOCKS, InetSocketAddress(address, port))
    val coreHost: String get() = if (host == "localhost") "127.0.0.1" else host

    // OkHttp's SOCKS route delegates DNS to the proxy. Use an explicit socket
    // factory when the caller must connect to a prevalidated IP instead.
    fun pinnedSocketFactory(): SocketFactory = object : SocketFactory() {
        override fun createSocket(): Socket = Socket(proxy)

        override fun createSocket(host: InetAddress, port: Int): Socket = unsupported()
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = unsupported()
        override fun createSocket(host: String, port: Int): Socket = unsupported()
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = unsupported()

        private fun unsupported(): Nothing = throw IOException("Validated, unbound SOCKS socket required")
    }

    suspend fun isReady(): Boolean = runInterruptible(Dispatchers.IO) {
        try {
            Socket(Proxy.NO_PROXY).use { socket ->
                socket.connect(InetSocketAddress(address, port), 800)
                socket.soTimeout = 800
                socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                val input = socket.getInputStream()
                input.read() == 5 && input.read() == 0
            }
        } catch (_: IOException) {
            false
        }
    }

    fun ping(address: InetAddress, port: Int, timeout: Int): Long {
        Socket(proxy).use { socket ->
            val started = TimeSource.Monotonic.markNow()
            socket.connect(InetSocketAddress(address, port), timeout)
            return started.elapsedNow().inWholeMilliseconds.coerceAtLeast(1)
        }
    }
}

private fun isNumericAddress(host: String): Boolean {
    if (':' in host && host.all { it in "0123456789abcdefABCDEF:." }) {
        return runCatching { InetAddress.getByName(host); true }.getOrDefault(false)
    }
    val octets = host.split('.')
    return octets.size == 4 && octets.all { octet ->
        octet.length in 1..3 && octet.all { it in '0'..'9' } && octet.toInt() <= 255
    }
}

internal object ByeDpiApp {
    @Suppress("DEPRECATION")
    fun installed(context: Context): Boolean = try {
        context.packageManager.getApplicationInfo(BYE_DPI_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    fun open(context: Context): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(BYE_DPI_PACKAGE) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    fun showUnavailable(context: Context) {
        val installed = installed(context)
        val message = if (installed) "Включите локальный прокси в ByeByeDPI и вернитесь в Hray"
        else "Установите ByeByeDPI заново или выключите режим в настройках Hray"
        android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show()
        if (installed) open(context)
    }
}
