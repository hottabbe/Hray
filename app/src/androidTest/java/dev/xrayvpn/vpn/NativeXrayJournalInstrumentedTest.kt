package dev.xrayvpn.vpn

import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeXrayJournalInstrumentedTest {
    @Test fun recordsNativeDebugAndUnmaskedAccessOnLoopback() {
        val runner = InstrumentationRegistry.getInstrumentation()
        val loopback = InetAddress.getByName("127.0.0.1")
        val port = ServerSocket(0, 1, loopback).use { it.localPort }
        val directory = File(runner.targetContext.cacheDir, "debug-test-${System.nanoTime()}")
        NativeXrayJournal.initializeDirectory(directory)
        NativeXrayJournal.arm(true)
        try {
            assertTrue(NativeXrayJournal.startSession())
            val config = JSONObject("""
                {"inbounds":[{"listen":"127.0.0.1","port":$port,"protocol":"socks"}],
                 "outbounds":[{"protocol":"blackhole"}]}
            """.trimIndent())
            NativeXrayJournal.configure(config)
            assertTrue(config.getJSONObject("log").getBoolean("dnsLog"))
            assertTrue(invoke("runXray", config))
            Socket(loopback, port).use { socket ->
                socket.soTimeout = 2_000
                val output = socket.getOutputStream()
                val input = socket.getInputStream()
                output.write(byteArrayOf(5, 1, 0))
                check(input.read() == 5 && input.read() == 0)
                // TEST-NET-3 literal: the blackhole outbound never opens an external socket.
                output.write(byteArrayOf(5, 1, 0, 1, 203.toByte(), 0, 113, 20, 1, 0xbb.toByte()))
                check(input.read() == 5 && input.read() == 0)
            }
            val deadline = System.nanoTime() + 2_000_000_000
            do {
                val text = ByteArrayOutputStream().also(NativeXrayJournal::export).toString("UTF-8")
                if (text.contains("203.0.113.20:443") && text.contains("[Debug]")) return
                Thread.sleep(25)
            } while (System.nanoTime() < deadline)
            throw AssertionError("Missing unmasked access or debug output")
        } finally {
            invoke("stopXray")
            NativeXrayJournal.endSession()
            NativeXrayJournal.clear()
            directory.delete()
            NativeXrayJournal.initialize(runner.targetContext)
        }
    }

    private fun invoke(method: String, config: JSONObject? = null): Boolean {
        val request = JSONObject().put("apiVersion", 3).put("method", method)
        if (config != null) request.put("payload", JSONObject().put("xrayJson", config.toString()))
        return JSONObject(LibXray.invoke(request.toString())).optBoolean("success")
    }
}
