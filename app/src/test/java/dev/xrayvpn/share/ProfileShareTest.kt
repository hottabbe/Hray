package dev.xrayvpn.share

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dev.xrayvpn.profiles.SubscriptionParser
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileShareTest {
    private val uuid = "123e4567-e89b-12d3-a456-426614174000"
    private val key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { (it + 1).toByte() })
    private val endpoint = "vless://$uuid@Edge.Example:443"

    @Test
    fun realityTcpPreservesFingerprintFlowAndProfileIdentity() {
        val source = "$endpoint?type=raw&security=reality&sni=Cover.Example&pbk=$key=" +
            "&sid=ABcd&fp=firefox&flow=xtls-rprx-vision&packetEncoding=xudp#Node%20%2B%20%23%F0%9F%8C%90"
        val profile = SubscriptionParser.parse(source).single()
        val exported = ProfileShare.toUri(profile)
        assertTrue(exported.endsWith("#Node%20%2B%20%23%F0%9F%8C%90"))
        assertTrue(exported.contains("&fp=firefox"))
        assertEquals(profile, SubscriptionParser.parse(exported).single())
    }

    @Test
    fun tlsTcpPreservesDefaultIpv6ServerNameAndLegacyProfileIdentity() {
        val source = "vless://$uuid@[2001:db8::1]:8443/?security=tls&alpn=h2,http%2F1.1"
        val profile = SubscriptionParser.parse(source).single()
        val exported = ProfileShare.toUri(profile)
        assertFalse(exported.contains("&sni="))
        assertTrue(exported.contains("&alpn=h2%2Chttp%2F1.1"))
        assertEquals(profile, SubscriptionParser.parse(exported).single())
    }

    @Test
    fun websocketKeepsIpv6AuthorityAndEscapesNestedPathOnce() {
        val source = "vless://$uuid@[2001:db8::1]:8443?security=tls&type=websocket" +
            "&sni=%5B2001%3Adb8%3A%3A2%5D&host=%5B2001%3Adb8%3A%3A3%5D%3A9443" +
            "&path=%2Fws%252Fsegment%3Ftoken%3Da+b%26ed%3D2048&alpn=http%2F1.1"
        val profile = SubscriptionParser.parse(source).single()
        val exported = ProfileShare.toUri(profile)
        assertTrue(exported.startsWith("vless://$uuid@[2001:db8:0:0:0:0:0:1]:8443?"))
        assertTrue(exported.contains("&path=%2Fws%252Fsegment%3Ftoken%3Da%2Bb%26ed%3D2048"))
        assertEquals(profile, SubscriptionParser.parse(exported).single())
    }

    @Test
    fun xhttpPreservesNormalizedDefaultsAndExplicitModesForBothSecurityTypes() {
        val tls = "$endpoint?security=tls&type=splithttp&alpn=h2,http%2F1.1"
        val reality = "$endpoint?security=reality&type=xhttp&sni=Cover.Example&pbk=$key" +
            "&host=BÜCHER.Example.%3A8443&path=%2Fdownload%3Fid%3Da+b&packetEncoding=xudp"
        val inputs = listOf(tls, "$tls&mode=packet-up", "$tls&mode=stream-up", "$reality&mode=stream-one", reality)
        for (input in inputs) {
            val profile = SubscriptionParser.parse(input).single()
            assertEquals(profile, SubscriptionParser.parse(ProfileShare.toUri(profile)).single())
        }
    }

    @Test
    fun qrIncludesQuietZoneAndDecodesToTheSameLink() {
        val uri = ProfileShare.toUri(SubscriptionParser.parse("$endpoint?security=tls#Test").single())
        val qr = ProfileShare.qrCode(uri)
        val width = qr.width
        assertEquals(width, qr.height)
        assertTrue(qr.get(4, 4))
        val pixels = IntArray(width * width) { index ->
            val x = index % width
            val y = index / width
            val dark = qr.get(x, y)
            if (x < 4 || y < 4 || x >= width - 4 || y >= width - 4) assertFalse(dark)
            if (dark) 0xff000000.toInt() else 0xffffffff.toInt()
        }
        val image = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, width, pixels)))
        assertEquals(uri, QRCodeReader().decode(image, mapOf(DecodeHintType.PURE_BARCODE to true)).text)
    }

    @Test
    fun oversizedQrErrorNeverIncludesCredentials() {
        val profile = SubscriptionParser.parse("$endpoint?security=reality&sni=Cover.Example&pbk=$key").single()
        val uri = ProfileShare.toUri(profile) + "x".repeat(4_000)
        val error = assertThrows(IllegalArgumentException::class.java) { ProfileShare.qrCode(uri) }
        assertFalse(error.toString().contains(uuid))
        assertFalse(error.toString().contains(key))
        assertFalse(error.toString().contains(profile.host))
        assertNull(error.cause)
    }
}
