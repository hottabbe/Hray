package dev.xrayvpn.vpn

import androidx.test.platform.app.InstrumentationRegistry
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the patched core's per-flow accounting through a real VLESS TCP
 * flow to an in-process fake server. No external network is used.
 */
class NativeFlowMetricsInstrumentedTest {
    @Test fun logsAggregateFlowBytesOnClose() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val loopback = InetAddress.getByName("127.0.0.1")
        val server = ServerSocket(0, 1, loopback)
        val serverPort = server.localPort
        val prefix = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val payload = ByteArray(64 * 1024) { (it + prefix[it % prefix.size]).toByte() }
        val serverThread = thread(isDaemon = true) {
            runCatching {
                server.accept().use { socket ->
                    val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                    val output = socket.getOutputStream()
                    input.readUnsignedByte() // VLESS version
                    input.readFully(ByteArray(16)) // UUID
                    val addons = input.readUnsignedByte()
                    if (addons > 0) input.readFully(ByteArray(addons))
                    input.readUnsignedByte() // command
                    input.readUnsignedShort() // destination port
                    when (input.readUnsignedByte()) {
                        1 -> input.readFully(ByteArray(4))
                        2 -> input.readFully(ByteArray(input.readUnsignedByte()))
                        3 -> input.readFully(ByteArray(16))
                    }
                    output.write(byteArrayOf(0, 0)) // response version + empty addons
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

        val socksPort = ServerSocket(0, 1, loopback).use { it.localPort }
        val directory = File(runner.targetContext.cacheDir, "flow-test-${System.nanoTime()}")
        NativeXrayJournal.initializeDirectory(directory)
        NativeXrayJournal.arm(true)
        try {
            assertTrue(NativeXrayJournal.startSession())
            val config = JSONObject(
                """
                {"inbounds":[{"tag":"socks-in","listen":"127.0.0.1","port":$socksPort,"protocol":"socks"}],
                 "outbounds":[{"tag":"proxy","protocol":"vless",
                   "settings":{"vnext":[{"address":"127.0.0.1","port":$serverPort,
                     "users":[{"id":"${UUID.randomUUID()}","encryption":"none"}]}]},
                   "streamSettings":{"network":"tcp","security":"none"}}]}
                """.trimIndent(),
            )
            NativeXrayJournal.configure(config)
            assertTrue(invoke("runXray", config))

            Socket(loopback, socksPort).use { socket ->
                socket.soTimeout = 5_000
                val output = socket.getOutputStream()
                val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
                output.write(byteArrayOf(5, 1, 0))
                check(input.read() == 5 && input.read() == 0)
                // TEST-NET-3 literal: the fake VLESS server echoes without dialing it.
                output.write(byteArrayOf(5, 1, 0, 1, 203.toByte(), 0, 113, 9, 0, 80))
                check(input.read() == 5 && input.read() == 0)
                input.readFully(ByteArray(8)) // RSV, ATYP, address, port
                output.write(payload)
                output.flush()
                val received = ByteArray(payload.size)
                input.readFully(received)
                assertTrue(received.contentEquals(payload))
                Thread.sleep(250)
            }

            val deadline = System.nanoTime() + 5_000_000_000
            var text = ""
            do {
                text = ByteArrayOutputStream().also(NativeXrayJournal::export).toString("UTF-8")
                val line = text.lineSequence().firstOrNull {
                    it.contains("hray.flow ") &&
                        (Regex(" rx=(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() ?: 0) >= payload.size
                }
                if (line != null) {
                    val rx = Regex(" rx=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: -1
                    val tx = Regex(" tx=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull() ?: -1
                    assertTrue("rx=$rx tx=$tx line=$line", rx >= payload.size && tx >= payload.size)
                    assertTrue("missing TCP_INFO", line.contains("rtt_us="))
                    return
                }
                Thread.sleep(50)
            } while (System.nanoTime() < deadline)
            throw AssertionError("Missing hray.flow line; log tail: " + text.takeLast(600))
        } finally {
            invoke("stopXray")
            NativeXrayJournal.endSession()
            NativeXrayJournal.clear()
            directory.deleteRecursively()
            NativeXrayJournal.initialize(runner.targetContext)
            server.close()
            serverThread.join(1_000)
        }
    }

    private fun invoke(method: String, config: JSONObject? = null): Boolean {
        val request = JSONObject().put("apiVersion", 3).put("method", method)
        if (config != null) request.put("payload", JSONObject().put("xrayJson", config.toString()))
        return JSONObject(LibXray.invoke(request.toString())).optBoolean("success")
    }
}
