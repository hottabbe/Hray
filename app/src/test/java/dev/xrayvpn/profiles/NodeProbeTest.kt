package dev.xrayvpn.profiles

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeProbeTest {
    private val publicAddress = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))

    @Test(timeout = 5_000)
    fun deduplicatesByHostAndPortAndReportsEachProfile() = runBlocking {
        val lookups = mutableListOf<String>()
        val ports = mutableListOf<Int>()
        val probe = NodeProbe(
            resolve = { host ->
                lookups += host
                listOf(publicAddress)
            },
            connect = { _, port, _ ->
                ports += port
                port.toLong() % 10
            },
        )
        val results = mutableMapOf<String, NodeProbeResult>()

        probe.measure(
            listOf(
                profile("a", "EXAMPLE.ORG", 443),
                profile("b", "example.org.", 443),
                profile("c", "example.org", 8444),
            ),
        ) { id, result ->
            check(results.put(id, result) == null)
        }

        assertEquals(listOf("example.org", "example.org"), lookups)
        assertEquals(listOf(443, 8444), ports.sorted())
        assertEquals(
            mapOf(
                "a" to NodeProbeResult.Reachable(3),
                "b" to NodeProbeResult.Reachable(3),
                "c" to NodeProbeResult.Reachable(4),
            ),
            results,
        )
    }

    @Test(timeout = 5_000)
    fun limitsConcurrentEndpointsAndReportsBeforeBatchEnds() = runBlocking {
        val slow = CompletableDeferred<Unit>()
        val firstWave = CompletableDeferred<Unit>()
        val firstResult = CompletableDeferred<String>()
        var inFlight = 0
        var peak = 0
        var count = 0
        val probe = NodeProbe(
            resolve = { listOf(publicAddress) },
            connect = { _, port, _ ->
                peak = maxOf(peak, ++inFlight)
                if (inFlight == 4) firstWave.complete(Unit)
                firstWave.await()
                if (port != 444) slow.await()
                --inFlight
                0L
            },
        )
        val job = launch {
            probe.measure((443..454).map { profile(it.toString(), port = it) }) { id, _ ->
                count++
                firstResult.complete(id)
            }
        }

        assertEquals("444", firstResult.await())
        assertEquals(1, count)
        slow.complete(Unit)
        job.join()
        assertEquals(4, peak)
        assertEquals(12, count)
    }

    @Test(timeout = 5_000)
    fun reportsSanitizedFailuresAndRefusesNonPublicAddresses() = runBlocking {
        val probe = NodeProbe(
            timeoutMillis = 200,
            resolve = { host ->
                when (host) {
                    "dns.example.org" -> throw UnknownHostException("private diagnostics")
                    "slow.example.org" -> awaitCancellation()
                    "mixed.example.org" -> listOf(publicAddress, InetAddress.getLoopbackAddress())
                    else -> listOf(publicAddress)
                }
            },
            connect = { _, port, _ ->
                when (port) {
                    443 -> throw IOException("private diagnostics")
                    444 -> throw SocketTimeoutException("private diagnostics")
                    445 -> awaitCancellation()
                    else -> error("Unexpected connection")
                }
            },
        )
        val results = mutableMapOf<String, NodeProbeResult>()
        probe.measure(
            listOf(
                profile("dns", "dns.example.org"),
                profile("slow-dns", "slow.example.org"),
                profile("blocked", "mixed.example.org", 446),
                profile("invalid", "https://example.org", 446),
                profile("refused"),
                profile("timeout", port = 444),
                profile("slow-connect", port = 445),
            ),
        ) { id, result -> results[id] = result }

        assertEquals(
            mapOf(
                "dns" to NodeProbeResult.Unreachable,
                "slow-dns" to NodeProbeResult.TimedOut,
                "blocked" to NodeProbeResult.NotAllowed,
                "invalid" to NodeProbeResult.NotAllowed,
                "refused" to NodeProbeResult.Unreachable,
                "timeout" to NodeProbeResult.TimedOut,
                "slow-connect" to NodeProbeResult.TimedOut,
            ),
            results,
        )
    }

    @Test(timeout = 5_000)
    fun cancellationStopsTheProbeWithoutProgressOrStartingQueuedEndpoints() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val lookups = mutableListOf<String>()
        var stopped = false
        val probe = NodeProbe(
            parallelism = 1,
            resolve = { host ->
                lookups += host
                listOf(publicAddress)
            },
            connect = { _, _, _ ->
                try {
                    started.complete(Unit)
                    awaitCancellation()
                } finally {
                    stopped = true
                }
            },
        )
        val job = launch {
            probe.measure(listOf(profile("a"), profile("b", "other.example.org"))) { _, _ ->
                error("Unexpected progress")
            }
        }

        started.await()
        job.cancelAndJoin()
        assertTrue(stopped)
        assertEquals(listOf("example.org"), lookups)
    }

    @Test(timeout = 5_000)
    fun productionConnectorClosesWithoutSendingApplicationData() = runBlocking {
        val loopback = InetAddress.getLoopbackAddress()
        ServerSocket(0, 1, loopback).use { listener ->
            listener.soTimeout = 1_000
            assertTrue(connectProbeSocket(loopback, listener.localPort, 1_000) >= 0)
            listener.accept().use { peer ->
                peer.soTimeout = 1_000
                assertEquals(-1, peer.getInputStream().read())
            }
        }
    }

    private fun profile(id: String, host: String = "example.org", port: Int = 443) =
        VlessProfile(
            id = id,
            name = id,
            host = host,
            port = port,
            uuid = "",
            security = "",
            serverName = "",
            publicKey = "",
            shortId = "",
            fingerprint = "",
            flow = "",
        )
}
