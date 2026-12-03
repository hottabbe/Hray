package dev.xrayvpn.update

/**
 * Compares a GitHub release tag such as `v0.9.10` with the installed
 * `versionName`. Numeric segments decide the order; an equal numeric version
 * with a different suffix (for example `0.9.9-ui-test` vs `0.9.9`) counts as
 * an update because it is a different published build.
 */
internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
    val remote = remoteTag.removePrefix("v")
    val current = currentVersion.removePrefix("v")
    if (remote == current) return false
    val remoteParts = numericVersionParts(remote)
    val currentParts = numericVersionParts(current)
    for (index in 0 until maxOf(remoteParts.size, currentParts.size)) {
        val r = remoteParts.getOrElse(index) { 0 }
        val c = currentParts.getOrElse(index) { 0 }
        if (r != c) return r > c
    }
    return remote.dropWhile { it.isDigit() || it == '.' } !=
        current.dropWhile { it.isDigit() || it == '.' }
}

private fun numericVersionParts(version: String): List<Int> = version
    .split('.')
    .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
