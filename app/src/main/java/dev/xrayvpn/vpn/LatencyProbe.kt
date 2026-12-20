package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport
import dev.xrayvpn.profiles.chimeraMode
import dev.xrayvpn.profiles.chimeraOuterProfile
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Built-in measurement of how long a brand-new connection takes through the tunnel.
 *
 * The client cannot see the outer socket (it belongs to the native core), so the only
 * honest signal is end-to-end: open a fresh TLS session to a fixed host and time it.
 * That is the same shape as `curl -w %{time_appconnect}` and it is what the user feels
 * as "the page hangs for two seconds" when the carrier drops the first SYNs.
 */
internal object LatencyProbe {
    const val HOST = "www.gstatic.com"
    const val PORT = 443
    const val DEFAULT_SAMPLES = 20

    private const val CONNECT_TIMEOUT_MS = 5_000
    private const val READ_TIMEOUT_MS = 5_000
    private const val DOWNLOAD_TIMEOUT_MS = 7_000

    /** Runs [samples] sequential handshakes. Failed attempts are counted, not timed. */
    suspend fun run(samples: Int = DEFAULT_SAMPLES): LatencyReport = withContext(Dispatchers.IO) {
        // Warm the resolver once so the first recorded sample is not a DNS outlier.
        runCatching { measureOnce() }
        val values = ArrayList<Long>(samples)
        var failures = 0
        repeat(samples) {
            val elapsed = runCatching { measureOnce() }.getOrNull()
            if (elapsed == null) failures++ else values.add(elapsed)
        }
        LatencyReport.of(values, failures)
    }

    fun downloadProbeOrigin(value: String): URI? {
        val uri = runCatching { URI(value.trim()) }.getOrNull() ?: return null
        return uri.takeIf {
            it.scheme.equals("https", ignoreCase = true) && it.host != null &&
                (it.port == -1 || it.port in 1..65535) && it.userInfo == null &&
                it.rawQuery == null && it.rawFragment == null && it.rawPath in listOf("", "/")
        }
    }

    /** Run only while this app is routed through the active VPN. */
    suspend fun checkDownload(
        origin: URI,
        healthPath: String = "/generate_204",
        payloadPath: String = "/probe-64k.bin",
        authorization: String? = null,
    ): DownloadProbeReport = withContext(Dispatchers.IO) {
        suspend fun request(path: String, inspect: suspend (HttpsURLConnection) -> Unit) {
            val connection = origin.resolve(path).toURL().openConnection() as HttpsURLConnection
            try {
                connection.connectTimeout = CONNECT_TIMEOUT_MS
                connection.readTimeout = DOWNLOAD_TIMEOUT_MS
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("Accept-Encoding", "identity")
                connection.setRequestProperty("Connection", "close")
                if (!authorization.isNullOrEmpty()) {
                    connection.setRequestProperty("Authorization", "Bearer $authorization")
                }
                inspect(connection)
            } finally {
                connection.disconnect()
            }
        }

        var healthRttMs: Long? = null
        var received = 0
        var completed = false
        var stalled = false
        try {
            request(healthPath) { connection ->
                val started = System.nanoTime()
                if (connection.responseCode == 204) {
                    healthRttMs = (System.nanoTime() - started) / 1_000_000L
                }
            }
            ensureActive()
            if (healthRttMs != null) {
                request(payloadPath) { connection ->
                    val deadline = System.nanoTime() + DOWNLOAD_TIMEOUT_MS * 1_000_000L
                    if (connection.responseCode == 200 && connection.contentLength == DownloadProbeReport.EXPECTED_BYTES &&
                        connection.contentEncoding?.equals("identity", ignoreCase = true) != false
                    ) {
                        connection.inputStream.use { input ->
                            val buffer = ByteArray(4096)
                            while (received < DownloadProbeReport.EXPECTED_BYTES) {
                                val timeLeft = (deadline - System.nanoTime()) / 1_000_000L
                                if (timeLeft <= 0) throw SocketTimeoutException()
                                val count = input.read(buffer, 0, minOf(buffer.size, DownloadProbeReport.EXPECTED_BYTES - received))
                                if (count < 0) break
                                received += count
                            }
                            completed = received == DownloadProbeReport.EXPECTED_BYTES
                        }
                    }
                }
            }
        } catch (_: SocketTimeoutException) {
            stalled = true
        } catch (_: IOException) {
            // An HTTP/TLS error, EOF or reset does not establish a silent stall.
        }
        DownloadProbeReport(healthRttMs, received, completed, stalled)
    }

    private fun measureOnce(): Long {
        val started = System.nanoTime()
        val address = InetAddress.getByName(HOST)
        val raw = Socket()
        try {
            raw.tcpNoDelay = true
            raw.soTimeout = READ_TIMEOUT_MS
            raw.connect(InetSocketAddress(address, PORT), CONNECT_TIMEOUT_MS)
            val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
            val ssl = factory.createSocket(raw, HOST, PORT, false) as SSLSocket
            ssl.soTimeout = READ_TIMEOUT_MS
            ssl.sslParameters = ssl.sslParameters.apply {
                endpointIdentificationAlgorithm = "HTTPS"
                // Plain TLS without ALPN is refused by some edges; ask for HTTP/1.1.
                applicationProtocols = arrayOf("http/1.1")
            }
            ssl.startHandshake()
            ssl.close()
        } finally {
            runCatching { raw.close() }
        }
        return (System.nanoTime() - started) / 1_000_000L
    }
}

internal enum class DownloadProbeStatus { OK, FROZEN_16KB, UNREACHABLE }

internal data class DownloadProbeReport(
    val healthRttMs: Long?,
    val receivedBytes: Int,
    val completed: Boolean,
    val timedOut: Boolean,
) {
    val status: DownloadProbeStatus
        get() = when {
            healthRttMs == null -> DownloadProbeStatus.UNREACHABLE
            completed && receivedBytes == EXPECTED_BYTES -> DownloadProbeStatus.OK
            // A partial outer TLS record may leave zero decrypted body bytes.
            timedOut && receivedBytes in 0..(25 * 1024) -> DownloadProbeStatus.FROZEN_16KB
            else -> DownloadProbeStatus.UNREACHABLE
        }

    companion object {
        const val EXPECTED_BYTES = 64 * 1024
    }
}

/** Percentiles over a single probe run. Values are milliseconds from connect to TLS finish. */
internal data class LatencyReport(
    val samples: List<Long>,
    val p50: Long,
    val p90: Long,
    val p99: Long,
    val max: Long,
    val overSecond: Int,
    val failures: Int = 0,
) {
    val count: Int get() = samples.size

    val attempted: Int get() = count + failures

    val overSecondPercent: Int
        get() = if (count == 0) 0 else (overSecond * 100 + count / 2) / count

    val failurePercent: Int
        get() = if (attempted == 0) 0 else (failures * 100 + attempted / 2) / attempted

    /** Slow enough that the user notices, and typical for dropped outer SYNs. */
    val degraded: Boolean get() = overSecondPercent >= 10 || failurePercent >= 20

    companion object {
        fun of(values: List<Long>, failures: Int = 0): LatencyReport {
            if (values.isEmpty()) return LatencyReport(emptyList(), 0, 0, 0, 0, 0, failures)
            val sorted = values.sorted()
            fun percentile(p: Int): Long {
                val rank = (p.toLong() * sorted.size + 99) / 100
                return sorted[(rank - 1).toInt().coerceIn(0, sorted.lastIndex)]
            }
            return LatencyReport(
                samples = sorted,
                p50 = percentile(50),
                p90 = percentile(90),
                p99 = percentile(99),
                max = sorted.last(),
                overSecond = sorted.count { it > 1_000 },
                failures = failures,
            )
        }
    }
}

internal data class AutoProbeTarget(
    val origin: URI,
    val healthPath: String,
    val payloadPath: String,
    val authorization: String?,
)

/** HTTPS target served by the outer Chimera listener for automatic 16 KB probes. */
internal fun autoProbeTarget(profile: VlessProfile): AutoProbeTarget? {
    if (profile.chimeraMode == null) return null
    val outer = profile.chimeraOuterProfile
    if (outer.transport != VlessTransport.CHIMERA) return null
    // route12 SNI routing requires SID-MAC on the native TLS dialer; a plain probe would be
    // forwarded to the cover site instead of the local Chimera listener.
    if (outer.chimeraSettings?.route12 != null) return null
    val host = outer.serverName.ifEmpty { outer.transportHost.ifEmpty { outer.host } }
    if (host.isEmpty()) return null
    val authority = if (':' in host && !host.startsWith('[')) "[$host]" else host
    val port = if (outer.port != 443) ":${outer.port}" else ""
    val origin = LatencyProbe.downloadProbeOrigin("https://$authority$port") ?: return null
    val rawPath = outer.chimeraSettings?.path.orEmpty().ifEmpty { outer.transportPath.ifEmpty { "/" } }
        .substringBefore('?')
    val normalized = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
    val prefix = normalized.trimEnd('/')
    return AutoProbeTarget(
        origin = origin,
        healthPath = "$prefix/probe/204",
        payloadPath = "$prefix/probe/64k",
        authorization = outer.chimeraSettings?.bearerToken?.takeIf { it.isNotEmpty() },
    )
}
