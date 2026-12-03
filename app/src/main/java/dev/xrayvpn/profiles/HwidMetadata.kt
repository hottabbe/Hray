package dev.xrayvpn.profiles

/**
 * Optional Android display metadata for Remnawave device binding. Pass only the OS release and
 * the public device model, never a device identifier.
 */
class HwidMetadata(
    private val osVersion: String? = null,
    private val deviceModel: String? = null,
) {
    internal fun headers(): Map<String, String> = buildMap {
        put("x-device-os", "Android")
        canonicalValue(osVersion, 32)?.let { put("x-ver-os", it) }
        canonicalValue(deviceModel, 64)?.let { put("x-device-model", it) }
    }

    private fun canonicalValue(value: String?, maxLength: Int): String? {
        if (value == null || value.any { it.isISOControl() && it != '\t' }) return null
        // Keep visible ASCII, fold runs of separators to one space, and bound the wire value.
        return buildString {
            for (char in value) {
                if (char in '!'..'~') {
                    append(char)
                } else if (isNotEmpty() && last() != ' ') {
                    append(' ')
                }
                if (length == maxLength) break
            }
        }.trimEnd().takeIf { it.isNotEmpty() }
    }
}
