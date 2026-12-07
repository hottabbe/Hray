package dev.xrayvpn.vpn

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.Dispatchers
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
