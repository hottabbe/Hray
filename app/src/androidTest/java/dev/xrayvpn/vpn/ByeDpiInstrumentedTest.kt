package dev.xrayvpn.vpn

import dev.xrayvpn.profiles.VlessProfile
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

class ByeDpiInstrumentedTest {
    @Test
    fun socksGreetingDetectsAListeningProxy() {
        val greeting = AtomicReference<ByteArray>()
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = thread {
            runCatching {
                server.accept().use { socket ->
                    val bytes = ByteArray(3)
                    var read = 0
                    while (read < 3) read += socket.getInputStream().read(bytes, read, 3 - read)
                    greeting.set(bytes)
                    socket.getOutputStream().write(byteArrayOf(5, 0))
                }
            }
        }
        try {
            assertTrue(runBlocking { ByeDpiEndpoint("127.0.0.1", server.localPort).isReady() })
        } finally {
            worker.join(2_000)
            server.close()
        }
        assertEquals("[5, 1, 0]", greeting.get().joinToString(prefix = "[", postfix = "]"))
    }

    @Test
    fun socksGreetingRejectsAnUnsupportedAuthenticationMethod() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val worker = thread {
            runCatching {
                server.accept().use { socket ->
                    socket.getInputStream().read(ByteArray(3))
                    socket.getOutputStream().write(byteArrayOf(5, 0xFF.toByte()))
                }
            }
        }
        try {
            assertFalse(runBlocking { ByeDpiEndpoint("127.0.0.1", server.localPort).isReady() })
        } finally {
            worker.join(2_000)
            server.close()
        }
    }

    @Test
    fun closedPortIsNotReady() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        server.close()
        assertFalse(runBlocking { ByeDpiEndpoint("127.0.0.1", port).isReady() })
    }

    @Test
    fun onlyLoopbackOrNumericHostsAreAccepted() {
        ByeDpiEndpoint("localhost", 1080)
        ByeDpiEndpoint("127.0.0.1", 1080)
        ByeDpiEndpoint("::1", 1080)
        assertThrows(IllegalArgumentException::class.java) { ByeDpiEndpoint("proxy.example", 1080) }
        assertThrows(IllegalArgumentException::class.java) { ByeDpiEndpoint("127.0.0.1", 0) }
        assertThrows(IllegalArgumentException::class.java) { ByeDpiEndpoint("127.0.0.1", 65_536) }
    }

    @Test
    fun configSendsVlessThroughLocalSocksAndDropsFragmentation() {
        val outbounds = configWithProxy().getJSONArray("outbounds")
        val proxy = outbounds.getJSONObject(0).getJSONObject("streamSettings")
        assertEquals("byedpi-socks", proxy.getJSONObject("sockopt").getString("dialerProxy"))
        assertFalse(proxy.has("finalmask"))

        val socks = (0 until outbounds.length()).map(outbounds::getJSONObject)
            .single { it.getString("tag") == BYE_DPI_TAG }
        assertEquals("socks", socks.getString("protocol"))
        val server = socks.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("127.0.0.1", server.getString("address"))
        assertEquals(1080, server.getInt("port"))
    }

    @Test
    fun withoutByeDpiTheConfigKeepsFragmentationAndHasNoSocksOutbound() {
        val config = JSONObject(
            XrayConfig.create(
                profile,
                options = CoreTrafficOptions(fragmentEnabled = true, fragmentPackets = "tlshello"),
            ),
        )
        val stream = config.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings")
        assertTrue(stream.has("finalmask"))
        val outbounds = config.getJSONArray("outbounds")
        assertFalse((0 until outbounds.length()).any { outbounds.getJSONObject(it).optString("tag") == BYE_DPI_TAG })
    }

    private fun configWithProxy(): JSONObject = JSONObject(
        XrayConfig.create(
            profile,
            options = CoreTrafficOptions(fragmentEnabled = true, fragmentPackets = "tlshello"),
            byeDpi = ByeDpiEndpoint("127.0.0.1", 1080),
        ),
    )

    private val profile = VlessProfile(
        id = "id", name = "name", host = "example.com", port = 443,
        uuid = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee", security = "tls", serverName = "example.com",
        publicKey = "", shortId = "", fingerprint = "", flow = "",
    )
}
