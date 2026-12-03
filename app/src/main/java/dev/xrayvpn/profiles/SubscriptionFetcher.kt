package dev.xrayvpn.profiles

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URISyntaxException
import java.net.UnknownHostException
import java.nio.charset.CharacterCodingException
import java.util.zip.GZIPInputStream
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocketFactory

internal enum class FetchProblem {
    Url, Destination, Redirect, Dns, Tls, Timeout, Http, Size, Body, Network, DeviceIdRequired, DeviceLimit
}

internal class FetchFailure(
    val problem: FetchProblem,
    message: String,
    val httpStatus: Int? = null,
) : IOException(message)

class SubscriptionDetails(val body: String, val metadata: SubscriptionMetadata) {
    override fun toString(): String = "SubscriptionDetails(redacted)"
}

object SubscriptionFetcher {
    private const val MAX_REDIRECTS = 3
    private const val MAX_URL_CHARS = 8192
    private const val TIMEOUT_MILLIS = 10_000
    private const val BUDGET_NANOS = 45_000_000_000L
    private val redirectStatuses = setOf(301, 302, 303, 307, 308)
    private val deviceIdPattern = Regex("[A-Za-z0-9=-]{10,64}")

    /**
     * Blocking UTF-8 HTTPS download; call from an IO dispatcher. Each redirect starts a new HTTPS
     * request and rechecks its destination. No credentials or referrer are copied to the new hop.
     * Failure messages and exception chains never contain the URL or response body.
     * @throws IOException if the URL, destination, response, or network operation is invalid.
     */
    @Throws(IOException::class)
    fun fetch(url: String, deviceId: String? = null): String = fetchDetails(url, deviceId).body

    @Throws(IOException::class)
    fun fetch(url: String, deviceId: String?, hwidMetadata: HwidMetadata?): String =
        fetchDetails(url, deviceId, hwidMetadata).body

    /** Like [fetch], with optional display metadata from the final successful response. */
    @Throws(IOException::class)
    fun fetchDetails(url: String, deviceId: String? = null): SubscriptionDetails =
        fetchDetails(url, deviceId, null)

    /** Device headers are sent only with a valid, opted-in [deviceId] on the original HTTPS origin. */
    @Throws(IOException::class)
    fun fetchDetails(url: String, deviceId: String?, hwidMetadata: HwidMetadata?): SubscriptionDetails =
        SubscriptionDiagnostics.capture { download(url, deviceId, hwidMetadata, it) }

    private fun download(
        url: String,
        deviceId: String?,
        hwidMetadata: HwidMetadata?,
        diagnostics: SubscriptionDiagnostics.Attempt,
    ): SubscriptionDetails {
        try {
            var target = httpsTarget(url)
            val origin = target
            val started = System.nanoTime()
            val context = SSLContext.getInstance("TLS").apply { init(null, null, null) }
            repeat(MAX_REDIRECTS + 1) { hop ->
                checkBudget(started)
                val addresses = InetAddress.getAllByName(target.host).toSet()
                if (addresses.isEmpty() || addresses.any { !isPublicAddress(it) }) {
                    throw FetchFailure(FetchProblem.Destination, "Subscription destination is not public.")
                }
                checkBudget(started)
                val connection = target.toURL().openConnection(Proxy.NO_PROXY) as HttpsURLConnection
                try {
                    connection.sslSocketFactory = PeerCheckingFactory(context.socketFactory, addresses)
                    connection.instanceFollowRedirects = false
                    connection.useCaches = false
                    connection.connectTimeout = TIMEOUT_MILLIS
                    connection.readTimeout = TIMEOUT_MILLIS
                    connection.requestMethod = "GET"
                    connection.setRequestProperty("User-Agent", "XrayVPN/0.1 (Android)")
                    connection.setRequestProperty("Accept", "text/plain, application/octet-stream, */*")
                    connection.setRequestProperty("Accept-Encoding", "gzip")
                    connection.setRequestProperty("Connection", "close")
                    val headers = deviceHeaders(origin, target, deviceId, hwidMetadata)
                    for ((name, value) in headers) {
                        connection.setRequestProperty(name, value)
                    }
                    diagnostics.requestStarted(headers.isNotEmpty())
                    val status = connection.responseCode
                    if (status in 100..599) {
                        diagnostics.responseReceived(status, headers.keys, connection.headerFields.keys)
                    }
                    checkBudget(started)
                    when {
                        status in redirectStatuses -> {
                            if (hop == MAX_REDIRECTS) throw FetchFailure(FetchProblem.Redirect, "Too many subscription redirects.")
                            val next = redirectTarget(target, connection.getHeaderField("Location"))
                            if (!sameHttpsOrigin(target, next)) diagnostics.crossOriginRedirect()
                            target = next
                        }
                        else -> {
                            deviceProblem(connection::getHeaderField)?.let {
                                throw FetchFailure(it, "Subscription device binding was refused.")
                            }
                            if (status != 200) throw FetchFailure(
                                FetchProblem.Http, "Subscription server did not return a successful response.",
                                status.takeIf { it in 100..599 },
                            )
                            if ((connection.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L) > MAX_SUBSCRIPTION_BYTES) {
                                throw FetchFailure(FetchProblem.Size, "Subscription is too large.")
                            }
                            val body = connection.inputStream.use {
                                readEncodedBody(it, connection.contentEncoding) { checkBudget(started) }
                            }
                            return SubscriptionDetails(body, SubscriptionMetadataParser.parse(connection::getHeaderField))
                        }
                    }
                } finally {
                    connection.disconnect()
                }
            }
            throw FetchFailure(FetchProblem.Redirect, "Too many subscription redirects.")
        } catch (failure: FetchFailure) {
            // Closing a stream can add a platform exception as a suppressed exception.
            throw FetchFailure(failure.problem, failure.message ?: "Could not download subscription.", failure.httpStatus)
        } catch (_: SocketTimeoutException) {
            throw FetchFailure(FetchProblem.Timeout, "Subscription download timed out.")
        } catch (_: UnknownHostException) {
            throw FetchFailure(FetchProblem.Dns, "Subscription hostname could not be resolved.")
        } catch (_: SSLException) {
            throw FetchFailure(FetchProblem.Tls, "Subscription TLS connection failed.")
        } catch (_: java.util.zip.ZipException) {
            throw FetchFailure(FetchProblem.Body, "Invalid compressed subscription.")
        } catch (_: Exception) {
            // Platform/network exceptions can embed the full URL, path, host or certificate.
            throw FetchFailure(FetchProblem.Network, "Could not download subscription.")
        }
    }

    private fun checkBudget(started: Long) {
        if (System.nanoTime() - started >= BUDGET_NANOS) {
            throw FetchFailure(FetchProblem.Timeout, "Subscription download timed out.")
        }
    }

    internal fun httpsTarget(value: String): URI {
        if (value.length > MAX_URL_CHARS) throw FetchFailure(FetchProblem.Url, "Invalid HTTPS subscription URL.")
        val uri = try {
            URI(value)
        } catch (_: URISyntaxException) {
            throw FetchFailure(FetchProblem.Url, "Invalid HTTPS subscription URL.")
        }
        if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrEmpty() ||
            uri.rawUserInfo != null || uri.rawFragment != null || '%' in uri.host ||
            uri.rawAuthority.endsWith(':') || (uri.port != -1 && uri.port !in 1..65535)
        ) {
            throw FetchFailure(FetchProblem.Url, "Invalid HTTPS subscription URL.")
        }
        return uri
    }

    internal fun redirectTarget(current: URI, location: String?): URI {
        if (location.isNullOrEmpty() || location.length > MAX_URL_CHARS) {
            throw FetchFailure(FetchProblem.Redirect, "Invalid subscription redirect.")
        }
        val relative = try {
            URI(location)
        } catch (_: URISyntaxException) {
            throw FetchFailure(FetchProblem.Redirect, "Invalid subscription redirect.")
        }
        // URI.resolve treats query-only redirects as siblings instead of retaining the path.
        val resolved = if (location.startsWith('?')) {
            "${current.scheme}://${current.rawAuthority}${current.rawPath}$location"
        } else {
            current.resolve(relative).toString()
        }
        return try {
            httpsTarget(resolved)
        } catch (_: FetchFailure) {
            throw FetchFailure(FetchProblem.Redirect, "Invalid subscription redirect.")
        }
    }

    internal fun deviceIdHeader(origin: URI, target: URI, id: String?): String? {
        if (id == null || !deviceIdPattern.matches(id)) return null
        return id.takeIf { sameHttpsOrigin(origin, target) }
    }

    private fun sameHttpsOrigin(origin: URI, target: URI): Boolean {
        fun port(uri: URI) = if (uri.port == -1) 443 else uri.port
        return "https".equals(origin.scheme, ignoreCase = true) && "https".equals(target.scheme, ignoreCase = true) &&
            origin.host != null && origin.host.equals(target.host, ignoreCase = true) && port(origin) == port(target)
    }

    internal fun deviceHeaders(origin: URI, target: URI, id: String?, metadata: HwidMetadata?): Map<String, String> {
        val hwid = deviceIdHeader(origin, target, id) ?: return emptyMap()
        return buildMap {
            put("x-hwid", hwid)
            if (metadata != null) putAll(metadata.headers())
        }
    }

    internal fun deviceProblem(header: (String) -> String?): FetchProblem? {
        fun on(name: String) = header(name)?.trim()?.equals("true", ignoreCase = true) == true
        return when {
            on("x-hwid-not-supported") -> FetchProblem.DeviceIdRequired
            on("x-hwid-max-devices-reached") || on("x-hwid-limit") -> FetchProblem.DeviceLimit
            else -> null
        }
    }

    internal fun readEncodedBody(input: InputStream, encoding: String?, checkBudget: () -> Unit = {}): String =
        when (encoding?.lowercase(java.util.Locale.ROOT)) {
            null, "identity" -> readBody(input, checkBudget)
            "gzip" -> GZIPInputStream(input).use { readBody(it, checkBudget) }
            else -> throw FetchFailure(FetchProblem.Body, "Unsupported subscription response encoding.")
        }

    internal fun readBody(input: InputStream, checkBudget: () -> Unit = {}): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            checkBudget()
            // Read at most one byte beyond the limit to distinguish it from an exact-size body.
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_SUBSCRIPTION_BYTES - output.size() + 1))
            checkBudget()
            if (count == -1) break
            if (count > MAX_SUBSCRIPTION_BYTES - output.size()) {
                throw FetchFailure(FetchProblem.Size, "Subscription is too large.")
            }
            output.write(buffer, 0, count)
        }
        return try {
            decodeSubscriptionUtf8(output.toByteArray())
        } catch (_: CharacterCodingException) {
            throw FetchFailure(FetchProblem.Body, "Subscription is not valid UTF-8.")
        }
    }

    internal fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return false
        val bytes = address.address
        fun octet(i: Int) = bytes[i].toInt() and 255
        val a = octet(0)
        val b = octet(1)
        val c = octet(2)
        return when (bytes.size) {
            4 -> a in 1..223 &&
                !(a == 100 && b in 64..127) && // Carrier-grade NAT.
                !(a == 192 && b == 0 && c in setOf(0, 2)) && // Reserved and documentation.
                !(a == 192 && b == 88 && c == 99) && // Deprecated 6to4 relay.
                !(a == 198 && b in setOf(18, 19)) && // Benchmarking.
                !(a == 198 && b == 51 && c == 100) &&
                !(a == 203 && b == 0 && c == 113)
            16 -> a in 0x20..0x3f && // Excludes ULA, NAT64, and v4-mapped addresses.
                !(a == 0x20 && b == 0x01 && (c <= 1 || (c == 0x0d && octet(3) == 0xb8))) &&
                !(a == 0x20 && b == 0x02) && // 6to4.
                !(a == 0x3f && b == 0xff && c <= 0x0f) // Documentation.
            else -> false
        }
    }

    private class PeerCheckingFactory(
        private val delegate: SSLSocketFactory,
        private val addresses: Set<InetAddress>,
    ) : SSLSocketFactory() {
        override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

        override fun createSocket(socket: Socket, host: String, port: Int, autoClose: Boolean): Socket {
            // URLConnection owns the initial TCP socket and can resolve a name again. Verify its
            // actual peer against the validated DNS answers before TLS or any HTTP data is sent.
            if (socket.inetAddress !in addresses) {
                socket.close()
                throw FetchFailure(FetchProblem.Destination, "Subscription destination changed.")
            }
            // HttpsURLConnection retains its default HTTPS hostname verifier. Do not
            // reconfigure the platform TLS socket or replace certificate verification.
            return delegate.createSocket(socket, host, port, autoClose)
        }

        override fun createSocket(host: String, port: Int): Socket = directSocketRefused()
        override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
            directSocketRefused()
        override fun createSocket(host: InetAddress, port: Int): Socket = directSocketRefused()
        override fun createSocket(host: InetAddress, port: Int, localHost: InetAddress, localPort: Int): Socket =
            directSocketRefused()

        private fun directSocketRefused(): Nothing =
            throw FetchFailure(FetchProblem.Destination, "Could not verify subscription destination.")
    }
}
