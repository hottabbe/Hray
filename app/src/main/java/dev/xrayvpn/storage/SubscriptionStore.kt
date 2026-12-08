package dev.xrayvpn.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import dev.xrayvpn.profiles.SubscriptionMetadata
import dev.xrayvpn.profiles.SubscriptionMetadataParser
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class SavedSubscription(
    val id: String,
    val url: String,
    val body: String,
    val bindDevice: Boolean = false,
    val metadata: SubscriptionMetadata = SubscriptionMetadata(),
    val refreshedAtMillis: Long = 0,
    val hwidFormat: HwidFormat = HwidFormat.LEGACY_HEX,
    val nodesOnly: Boolean = false,
    val boundDeviceId: String? = null,
)

internal object SavedSubscriptionJson {
    fun decode(row: JSONObject): SavedSubscription = SavedSubscription(
        id = row.getString("id"),
        url = row.getString("url"),
        body = row.getString("body"),
        bindDevice = row.optBoolean("bindDevice"),
        metadata = row.optJSONObject("metadata")?.let(::decodeMetadata) ?: SubscriptionMetadata(),
        refreshedAtMillis = row.optLong("refreshedAtMillis").coerceAtLeast(0),
        hwidFormat = if (row.has("hwidFormat")) HwidFormat.fromWireValue(row.getInt("hwidFormat"))
            else HwidFormat.LEGACY_HEX,
        nodesOnly = row.optBoolean("nodesOnly"),
        boundDeviceId = (row.opt("boundDeviceId") as? String)?.takeIf { it.isNotBlank() },
    )

    fun encode(source: SavedSubscription): JSONObject =
        JSONObject().put("id", source.id).put("url", source.url).put("body", source.body)
            .put("bindDevice", source.bindDevice).apply {
                if (source.bindDevice) put("boundDeviceId", source.boundDeviceId)
                if (source.hwidFormat != HwidFormat.LEGACY_HEX) put("hwidFormat", source.hwidFormat.wireValue)
                if (source.nodesOnly) put("nodesOnly", true)
                if (source.refreshedAtMillis > 0) put("refreshedAtMillis", source.refreshedAtMillis)
                val metadata = source.metadata
                val fields = JSONObject()
                    .put("title", metadata.title)
                    .put("announcement", metadata.announcement)
                    .put("uploadBytes", metadata.uploadBytes)
                    .put("downloadBytes", metadata.downloadBytes)
                    .put("totalBytes", metadata.totalBytes)
                    .put("expiresAtEpochSeconds", metadata.expiresAtEpochSeconds)
                    .put("webPageUrl", metadata.webPageUrl)
                    .put("updateIntervalHours", metadata.updateIntervalHours)
                if (fields.length() != 0) put("metadata", fields)
            }

    private fun decodeMetadata(fields: JSONObject): SubscriptionMetadata {
        fun string(name: String) = fields.opt(name) as? String
        fun number(name: String): Long? = when (val value = fields.opt(name)) {
            is Int -> value.toLong().takeIf { it >= 0L }
            is Long -> value.takeIf { it >= 0L }
            else -> null
        }
        return SubscriptionMetadata(
            title = SubscriptionMetadataParser.title(string("title")),
            announcement = SubscriptionMetadataParser.announcement(string("announcement")),
            uploadBytes = number("uploadBytes"),
            downloadBytes = number("downloadBytes"),
            totalBytes = number("totalBytes"),
            expiresAtEpochSeconds = SubscriptionMetadataParser.expiry(number("expiresAtEpochSeconds")),
            webPageUrl = SubscriptionMetadataParser.webPageUrl(string("webPageUrl")),
            updateIntervalHours = SubscriptionMetadataParser.interval(number("updateIntervalHours")),
        )
    }
}

internal class MissingSubscriptionDeviceId : IllegalStateException()

internal class SubscriptionStore(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "subscriptions.v1"))
    private val prefs = context.getSharedPreferences("subscription_device", Context.MODE_PRIVATE)

    // A random installation secret, not Android ID, IMEI, serial, or device model.
    // Keep it even after a failed import so retrying does not use another slot.
    fun deviceIdForImport(url: String, format: HwidFormat): String {
        val seed = legacyDeviceSeed() ?: prefs.getString("newBindingSeed", null) ?: UUID.randomUUID().toString().also {
            // A new import must not replace the legacy seed used to recover older bindings.
            check(prefs.edit().putString("newBindingSeed", it).commit())
        }
        return subscriptionDeviceId(seed, url, format)
    }

    fun deviceIdForRefresh(source: SavedSubscription, originalDeviceId: String? = null): String? {
        if (!source.bindDevice) return null
        source.boundDeviceId?.let { return it }
        legacyDeviceSeed()?.let { return subscriptionDeviceId(it, source.url, source.hwidFormat) }
        return originalDeviceId?.takeIf(source.hwidFormat::accepts) ?: throw MissingSubscriptionDeviceId()
    }

    private fun legacyDeviceSeed(): String? = prefs.getString("seed", null)?.takeIf { it.isNotBlank() }

    fun read(): List<SavedSubscription> {
        val bytes = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        require(bytes.size > IV_SIZE)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(0, IV_SIZE)))
        val json = JSONArray(cipher.doFinal(bytes, IV_SIZE, bytes.size - IV_SIZE).decodeToString())
        return List(json.length()) { index -> SavedSubscriptionJson.decode(json.getJSONObject(index)) }
    }

    fun write(subscriptions: List<SavedSubscription>) {
        val json = JSONArray()
        subscriptions.forEach { json.put(SavedSubscriptionJson.encode(it)) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        check(cipher.iv.size == IV_SIZE)
        val encrypted = cipher.iv + cipher.doFinal(json.toString().encodeToByteArray())
        val output = file.startWrite()
        try {
            output.write(encrypted)
            file.finishWrite(output)
        } catch (failure: Exception) {
            file.failWrite(output)
            throw failure
        }
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
        }.generateKey()
    }

    private companion object {
        const val ALIAS = "xrayvpn-subscriptions-v1"
        const val IV_SIZE = 12
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
