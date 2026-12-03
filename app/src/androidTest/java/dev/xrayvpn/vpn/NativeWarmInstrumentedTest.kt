package dev.xrayvpn.vpn

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeWarmInstrumentedTest {
    @Test fun warmPoolStartsBeforeTrafficAndOneSocketCarriesFirstVlessRequest() {
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 4, loopback).use { peer ->
            peer.soTimeout = 2_000
            val socks = ServerSocket(0, 1, loopback).use { it.localPort }
            val config = """
                {"log":{"logLevel":"none"},
                 "env":{"hray.warm.refill":"true"},
                 "inbounds":[{"listen":"127.0.0.1","port":$socks,"protocol":"socks"}],
                 "outbounds":[{"tag":"hray-telegram-warm","protocol":"vless","settings":{"vnext":[
                   {"address":"127.0.0.1","port":${peer.localPort},"users":[
                     {"id":"01234567-89ab-4cde-8fab-0123456789ab","encryption":"none"}
                   ]}
                 ]}}]}
            """.trimIndent()
            val warmed = mutableListOf<Socket>()
            try {
                assertTrue(invoke("runXray", config))
                while (warmed.size < 3) {
                    val socket = runCatching { peer.accept() }.getOrNull() ?: break
                    warmed += socket
                }
                assertEquals(3, warmed.size)
                // No VLESS bytes are sent before an application request.
                for (socket in warmed) {
                    socket.soTimeout = 150
                    try {
                        socket.getInputStream().read()
                        throw AssertionError("There must be no VLESS bytes before an app request")
                    } catch (_: SocketTimeoutException) {
                        // Idle transport, already connected.
                    }
                }
                Socket(loopback, socks).use { client ->
                    client.soTimeout = 2_000
                    client.getOutputStream().write(byteArrayOf(5, 1, 0))
                    assertEquals(5, client.getInputStream().read())
                    assertEquals(0, client.getInputStream().read())
                    client.getOutputStream().write(byteArrayOf(5, 1, 0, 1, 203.toByte(), 0, 113, 20, 1, 0xbb.toByte()))
                    assertEquals(5, client.getInputStream().read())
                    assertEquals(0, client.getInputStream().read())
                    client.getOutputStream().write(byteArrayOf(65))
                }
                var hits = 0
                for (socket in warmed) {
                    socket.soTimeout = 1_000
                    try {
                        // VLESS version byte arrives on exactly one accepted socket.
                        if (socket.getInputStream().read() == 0) hits++
                    } catch (_: SocketTimeoutException) {
                    }
                }
                assertEquals(1, hits)
                // A consumed socket is replaced while the 60 s warm window lasts.
                peer.soTimeout = 2_000
                val refilled = runCatching { peer.accept() }.getOrNull()
                assertTrue("warm pool did not refill", refilled != null)
                warmed += refilled!!
            } finally {
                invoke("stopXray")
                warmed.forEach { runCatching { it.close() } }
            }
        }
    }

    private fun invoke(method: String, config: String? = null): Boolean {
        val request = JSONObject().put("apiVersion", 3).put("method", method)
        if (config != null) request.put("payload", JSONObject().put("xrayJson", config))
        return JSONObject(LibXray.invoke(request.toString())).optBoolean("success")
    }
}
