package dev.xrayvpn.share

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import dev.xrayvpn.profiles.VlessProfile
import dev.xrayvpn.profiles.VlessTransport

object ProfileShare {
    /** Exports a normalized profile. The returned link contains the credentials needed to connect. */
    fun toUri(profile: VlessProfile): String = buildString {
        require(profile.canShareLink) { "A VLESS link cannot encode this subscription profile" }
        append("vless://")
        appendComponent(profile.uuid)
        append('@').append(authorityHost(profile.host)).append(':').append(profile.port)
        append("?encryption=none")
        val type = when (profile.transport) {
            VlessTransport.TCP -> "tcp"
            VlessTransport.WEBSOCKET -> "ws"
            VlessTransport.XHTTP -> "xhttp"
            VlessTransport.GRPC -> "grpc"
            VlessTransport.HTTP_UPGRADE -> "httpupgrade"
            VlessTransport.MKCP -> "kcp"
            VlessTransport.CHIMERA -> "chimera"
        }
        appendParameter("type", type)
        appendParameter("security", profile.security)
        if (profile.security != "none" && (profile.security != "tls" || profile.serverName != profile.host)) {
            appendParameter("sni", authorityHost(profile.serverName))
        }
        appendParameter("pbk", profile.publicKey)
        appendParameter("sid", profile.shortId)
        appendParameter("spx", profile.realitySpiderPath)
        appendParameter("pqv", profile.realityMldsa65Verify)
        appendParameter("fp", profile.fingerprint)
        appendParameter("flow", profile.flow)
        appendParameter("alpn", profile.alpn.joinToString(","))
        if (profile.transport != VlessTransport.TCP) {
            appendParameter("host", profile.transportHost)
            appendParameter("path", profile.transportPath)
        }
        if (profile.transport == VlessTransport.XHTTP) appendParameter("mode", profile.xhttpMode)
        profile.grpc?.let {
            appendParameter("serviceName", it.serviceName)
            appendParameter("authority", it.authority)
            if (it.multiMode) appendParameter("mode", "multi")
        }
        if (profile.xudp) appendParameter("packetEncoding", "xudp")
        append('#')
        appendComponent(profile.name)
    }

    /**
     * Returns a QR matrix at one pixel per module, including its four-module quiet zone.
     * A set bit is black; render using nearest-neighbor scaling with an opaque white background.
     * @throws IllegalArgumentException if the link is empty or cannot fit in a QR code.
     */
    fun qrCode(uri: String): BitMatrix {
        require(uri.isNotEmpty()) { "There is no profile link to encode." }
        return try {
            QRCodeWriter().encode(
                uri, BarcodeFormat.QR_CODE, 0, 0,
                mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 4),
            )
        } catch (_: WriterException) {
            // Do not attach encoder errors to an exception involving a credential-bearing link.
            throw IllegalArgumentException("The profile link is too large for a QR code.")
        }
    }

    // Normalized endpoint/SNI IPv6 literals have no brackets; HTTP authority fields already do.
    private fun authorityHost(host: String): String = if (':' in host) "[$host]" else host

    private fun StringBuilder.appendParameter(name: String, value: String) {
        if (value.isEmpty()) return
        append('&').append(name).append('=')
        appendComponent(value)
    }

    private fun StringBuilder.appendComponent(value: String) {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val octet = byte.toInt() and 0xff
            val char = octet.toChar()
            if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-._~") {
                append(char)
            } else {
                append('%').append(HEX[octet ushr 4]).append(HEX[octet and 0xf])
            }
        }
    }

    private const val HEX = "0123456789ABCDEF"
}
