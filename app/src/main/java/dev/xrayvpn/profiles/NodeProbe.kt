package dev.xrayvpn.profiles

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.channels.SocketChannel
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.TimeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal sealed interface NodeProbeResult {
    data class Reachable(val latencyMillis: Long) : NodeProbeResult
    data object TimedOut : NodeProbeResult
    data object Unreachable : NodeProbeResult
    data object NotAllowed : NodeProbeResult
}

/**
 * Checks whether public profile endpoints accept a TCP connection. This is not a VLESS, TLS,
 * transport, or tunnel test. It sends no application data and uses no profile credentials.
 * Latency measures the successful TCP connect only, excluding DNS and queueing.
 *
 * Run only on explicit user request while the VPN is idle, and cancel if the VPN starts.
 * Endpoint names are looked up through the app's normal DNS. TCP uses normal app routing:
 * no socket protection, network binding, or proxy. While a VPN is active, results would
 * reflect the app's effective route and would not reliably describe outside reachability.
 */
internal class NodeProbe(
    private val parallelism: Int = 4,
    private val timeoutMillis: Int = 4_000,
    private val resolve: suspend (String) -> List<InetAddress> = ::resolveProbeHost,
    private val connect: suspend (InetAddress, Int, Int) -> Long = ::connectProbeSocket,
) {
    init {
        require(parallelism in 1..6)
        require(timeoutMillis > 0)
    }

    private val slots = Semaphore(parallelism)

    /**
     * Reports one result per input profile, in completion order, on the caller's coroutine
     * context. Profiles sharing an endpoint reuse its result for this batch only.
     */
    suspend fun measure(
        profiles: List<VlessProfile>,
        onResult: (profileId: String, result: NodeProbeResult) -> Unit,
    ): Unit = coroutineScope {
        val endpoints = profiles.groupBy {
            val entry = it.subscriptionPlan?.entryProfile() ?: it
            Endpoint(entry.host.removeSurrounding("[", "]").removeSuffix(".").lowercase(Locale.ROOT), entry.port)
        }.entries.toList()
        val completed = Channel<Pair<List<VlessProfile>, NodeProbeResult>>()
        val next = AtomicInteger()
        repeat(minOf(parallelism, endpoints.size)) {
            launch {
                while (true) {
                    val (endpoint, matches) = endpoints.getOrNull(next.getAndIncrement()) ?: break
                    val result = slots.withPermit { probe(endpoint) }
                    completed.send(matches to result)
                }
            }
        }

        repeat(endpoints.size) {
            val (matches, result) = completed.receive()
            for (profile in matches) {
                ensureActive()
                onResult(profile.id, result)
            }
        }
    }

    private suspend fun probe(endpoint: Endpoint): NodeProbeResult =
        withTimeoutOrNull(timeoutMillis.toLong()) {
            try {
                if (endpoint.port !in 1..65_535 || endpoint.host.isEmpty() ||
                    endpoint.host.any { it !in "abcdefghijklmnopqrstuvwxyz0123456789.-:" }
                ) return@withTimeoutOrNull NodeProbeResult.NotAllowed

                val addresses = resolve(endpoint.host)
                if (addresses.any { !SubscriptionFetcher.isPublicAddress(it) }) {
                    return@withTimeoutOrNull NodeProbeResult.NotAllowed
                }
                for (address in addresses.distinct()) {
                    ensureActive()
                    try {
                        return@withTimeoutOrNull NodeProbeResult.Reachable(
                            connect(address, endpoint.port, timeoutMillis),
                        )
                    } catch (_: SocketTimeoutException) {
                        return@withTimeoutOrNull NodeProbeResult.TimedOut
                    } catch (_: IOException) {
                        // An immediate failure on one address need not rule out the others.
                    }
                }
                NodeProbeResult.Unreachable
            } catch (_: IOException) {
                NodeProbeResult.Unreachable
            } catch (_: SecurityException) {
                NodeProbeResult.NotAllowed
            }
        } ?: NodeProbeResult.TimedOut

    private data class Endpoint(val host: String, val port: Int)
}

private val probeDnsSlots = Semaphore(6)

private suspend fun resolveProbeHost(host: String): List<InetAddress> {
    probeDnsSlots.acquire()
    return suspendCancellableCoroutine { continuation ->
        // The system DNS call may ignore interruption. Keep its slot until it really exits,
        // but let the batch time out or cancel promptly; DNS never opens a probe socket.
        Dispatchers.IO.dispatch(EmptyCoroutineContext) {
            try {
                if (continuation.isActive) {
                    continuation.resumeWith(runCatching { InetAddress.getAllByName(host).toList() })
                }
            } finally {
                probeDnsSlots.release()
            }
        }
    }
}

internal suspend fun connectProbeSocket(address: InetAddress, port: Int, timeoutMillis: Int): Long =
    runInterruptible(Dispatchers.IO) {
        // A channel opens a direct (no SOCKS proxy) socket and can be interrupted on cancellation.
        SocketChannel.open().use { channel ->
            val target = InetSocketAddress(address, port) // Already resolved and policy-checked.
            val started = TimeSource.Monotonic.markNow()
            channel.socket().connect(target, timeoutMillis)
            started.elapsedNow().inWholeMilliseconds
        }
    }
