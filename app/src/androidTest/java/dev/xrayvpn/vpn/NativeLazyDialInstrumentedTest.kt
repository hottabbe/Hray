package dev.xrayvpn.vpn

import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Verifies lazy TCP dialing and the pre-dial UDP/443 rejection in the patched core. */
class NativeLazyDialInstrumentedTest {
    @Test fun deadTcpFlowNeverDials() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val server = ServerSocket(0, 4, loopback)
        server.soTimeout = 1_500
        val accepted = AtomicInteger()
        val serverThread = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                accepted.incrementAndGet()
                thread(isDaemon = true) { serveVlessEcho(socket) }
            }
        }
        val socksPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "lazy-${System.nanoTime()}")
        NativeXrayJournal.initializeDirectory(directory)
        NativeXrayJournal.arm(true)
        try {
            assertTrue(NativeXrayJournal.startSession())
            val config = JSONObject(
                """
                {"inbounds":[{"listen":"127.0.0.1","port":$socksPort,"protocol":"socks"}],
                 "outbounds":[{"protocol":"vless",
                   "settings":{"vnext":[{"address":"127.0.0.1","port":${server.localPort},
                     "users":[{"id":"${UUID.randomUUID()}","encryption":"none"}]}]},
                   "streamSettings":{"network":"tcp","security":"none"}}]}
                """.trimIndent(),
            )
            NativeXrayJournal.configure(config)
            assertTrue(invoke("runXray", config))

            // Connect and close without a payload: the outer dial must not happen.
            Socket(loopback, socksPort).use { socket ->
                socket.soTimeout = 2_000
                val output = socket.getOutputStream()
                val input = socket.getInputStream()
                output.write(byteArrayOf(5, 1, 0))
                check(input.read() == 5 && input.read() == 0)
                output.write(byteArrayOf(5, 1, 0, 1, 203.toByte(), 0, 113, 20, 0, 80))
                check(input.read() == 5 && input.read() == 0)
            }
            Thread.sleep(500)
            assertEquals(0, accepted.get())
            val text = ByteArrayOutputStream().also(NativeXrayJournal::export).toString("UTF-8")
            assertTrue("missing lazy skip marker", text.contains("hray.lazy.skip"))

            // A real flow still reaches the server and returns its echo.
            val payload = ByteArray(4096) { it.toByte() }
            Socket(loopback, socksPort).use { socket ->
                socket.soTimeout = 5_000
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                val output = socket.getOutputStream()
                output.write(byteArrayOf(5, 1, 0))
                check(input.read() == 5 && input.read() == 0)
                output.write(byteArrayOf(5, 1, 0, 1, 203.toByte(), 0, 113, 20, 0, 80))
                check(input.read() == 5 && input.read() == 0)
                input.readFully(ByteArray(8))
                output.write(payload)
                output.flush()
                val received = ByteArray(payload.size)
                input.readFully(received)
                assertTrue(received.contentEquals(payload))
            }
            val deadline = System.nanoTime() + 3_000_000_000
            do {
                if (accepted.get() == 1) break
                Thread.sleep(50)
            } while (System.nanoTime() < deadline)
            assertEquals(1, accepted.get())
        } finally {
            invoke("stopXray")
            NativeXrayJournal.endSession()
            NativeXrayJournal.clear()
            directory.deleteRecursively()
            NativeXrayJournal.initialize(InstrumentationRegistry.getInstrumentation().targetContext)
            server.close()
            serverThread.join(1_000)
        }
    }

    @Test fun udp443IsRejectedBeforeDial() {
        val loopback = InetAddress.getByName("127.0.0.1")
        val inboundPort = DatagramSocket(0, loopback).use { it.localPort }
        val directory = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "udp443-${System.nanoTime()}")
        NativeXrayJournal.initializeDirectory(directory)
        NativeXrayJournal.arm(true)
        try {
            assertTrue(NativeXrayJournal.startSession())
            val config = JSONObject(
                """
                {"inbounds":[{"listen":"127.0.0.1","port":$inboundPort,"protocol":"dokodemo-door",
                   "settings":{"address":"203.0.113.9","port":443,"network":"udp"}}],
                 "outbounds":[{"protocol":"vless",
                   "settings":{"vnext":[{"address":"127.0.0.1","port":1,
                     "users":[{"id":"${UUID.randomUUID()}","encryption":"none","flow":"xtls-rprx-vision"}]}]},
                   "streamSettings":{"network":"tcp","security":"tls",
                     "tlsSettings":{"serverName":"example.com"}}}]}
                """.trimIndent(),
            )
            NativeXrayJournal.configure(config)
            assertTrue(invoke("runXray", config))
            DatagramSocket().use { client ->
                val body = byteArrayOf(1, 2, 3, 4)
                client.send(DatagramPacket(body, body.size, loopback, inboundPort))
            }
            val deadline = System.nanoTime() + 3_000_000_000
            var text = ""
            do {
                text = ByteArrayOutputStream().also(NativeXrayJournal::export).toString("UTF-8")
                if (text.contains("hray.udp443.predial")) break
                Thread.sleep(50)
            } while (System.nanoTime() < deadline)
            assertTrue("missing pre-dial marker", text.contains("hray.udp443.predial"))
            assertTrue("unexpected outer dial", !text.contains("dialing TCP to tcp:127.0.0.1:1"))
        } finally {
            invoke("stopXray")
            NativeXrayJournal.endSession()
            NativeXrayJournal.clear()
            directory.deleteRecursively()
            NativeXrayJournal.initialize(InstrumentationRegistry.getInstrumentation().targetContext)
        }
    }

    private fun serveVlessEcho(socket: Socket) {
        runCatching {
            socket.use {
                val input = DataInputStream(BufferedInputStream(it.getInputStream()))
                val output = it.getOutputStream()
                input.readUnsignedByte()
                input.readFully(ByteArray(16))
                val addons = input.readUnsignedByte()
                if (addons > 0) input.readFully(ByteArray(addons))
                input.readUnsignedByte()
                input.readUnsignedShort()
                when (input.readUnsignedByte()) {
                    1 -> input.readFully(ByteArray(4))
                    2 -> input.readFully(ByteArray(input.readUnsignedByte()))
                    3 -> input.readFully(ByteArray(16))
                }
                output.write(byteArrayOf(0, 0))
                output.flush()
                val buffer = ByteArray(8192)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    output.flush()
                }
            }
        }
    }

    private fun invoke(method: String, config: JSONObject? = null): Boolean {
        val request = JSONObject().put("apiVersion", 3).put("method", method)
        if (config != null) request.put("payload", JSONObject().put("xrayJson", config.toString()))
        return JSONObject(LibXray.invoke(request.toString())).optBoolean("success")
    }
}
