package dev.xrayvpn.storage

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.UUID

internal enum class HwidFormat(val wireValue: Int) {
    LEGACY_HEX(1), COMPACT_UUID(2);

    companion object {
        fun fromWireValue(value: Int): HwidFormat = entries.first { it.wireValue == value }
    }
}

internal fun subscriptionDeviceId(seed: String, url: String, format: HwidFormat): String {
    val input = when (format) {
        HwidFormat.LEGACY_HEX -> "$seed\n$url"
        HwidFormat.COMPACT_UUID -> "hray-hwid-v2\n$seed\n$url"
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(input.encodeToByteArray())
    if (format == HwidFormat.LEGACY_HEX) return digest.joinToString("") { "%02x".format(it.toInt() and 255) }
    // RFC 9562 version 8 (custom derivation) and RFC variant.
    digest[6] = ((digest[6].toInt() and 0x0f) or 0x80).toByte()
    digest[8] = ((digest[8].toInt() and 0x3f) or 0x80).toByte()
    val bits = ByteBuffer.wrap(digest)
    return UUID(bits.long, bits.long).toString()
}
