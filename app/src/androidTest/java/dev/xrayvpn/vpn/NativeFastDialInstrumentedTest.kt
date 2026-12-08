package dev.xrayvpn.vpn

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import libXray.LibXray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeFastDialInstrumentedTest {
    @Test fun vlessRetriesWhenTheRawTlsHandshakeStalls() {
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 4, loopback).use { peer ->
            peer.soTimeout = 9_000
            val socks = ServerSocket(0, 1, loopback).use { it.localPort }
            val config = """
                {"log":{"loglevel":"none"},"env":{"hray.dial.fast":"true"},
                 "inbounds":[{"listen":"127.0.0.1","port":$socks,"protocol":"socks"}],
                 "outbounds":[{"protocol":"vless","settings":{"vnext":[
                   {"address":"127.0.0.1","port":${peer.localPort},"users":[
                     {"id":"01234567-89ab-4cde-8fab-0123456789ab","encryption":"none"}
                   ]}
                 ]},"streamSettings":{"network":"raw","security":"tls"}}]}
            """.trimIndent()

            try {
                assertTrue(invoke("runXray", config))
                Socket(loopback, socks).use { client ->
                    client.soTimeout = 2_000
                    val response = DataInputStream(client.getInputStream())
                    client.getOutputStream().write(byteArrayOf(5, 1, 0))
                    assertEquals(0x0500, response.readUnsignedShort())
                    client.getOutputStream().write(byteArrayOf(5, 1, 0, 1, 203.toByte(), 0, 113, 20, 1, 0xbb.toByte()))
                    assertEquals(0x0500, response.readUnsignedShort())
                    response.readFully(ByteArray(8))
                    client.getOutputStream().write(byteArrayOf(65))
                    // The peer accepts each TCP connection, but never replies to ClientHello.
                    peer.accept().use { first ->
                        first.soTimeout = 2_000
                        assertEquals(22, first.getInputStream().read())
                        peer.accept().use { second ->
                            second.soTimeout = 2_000
                            assertEquals(22, second.getInputStream().read())
                        }
                    }
                }
            } finally {
                invoke("stopXray")
            }
        }
    }

    private fun invoke(method: String, config: String? = null): Boolean {
        val request = JSONObject().put("apiVersion", 3).put("method", method)
        if (config != null) request.put("payload", JSONObject().put("xrayJson", config))
        return JSONObject(LibXray.invoke(request.toString())).optBoolean("success")
    }
}
