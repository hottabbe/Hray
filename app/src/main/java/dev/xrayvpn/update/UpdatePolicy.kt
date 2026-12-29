package dev.xrayvpn.update

/** Pure scheduling decisions shared by the updater and background workers. */
internal object UpdatePolicy {
    const val MIN_CHECK_INTERVAL_MILLIS = 60L * 60L * 1000L

    fun shouldCheckNow(autoCheck: Boolean, lastAttemptAt: Long, now: Long): Boolean =
        autoCheck && (lastAttemptAt <= 0L || now - lastAttemptAt >= MIN_CHECK_INTERVAL_MILLIS)

    fun shouldPrefetch(autoCheck: Boolean, latestTag: String?, downloadedTag: String?): Boolean =
        autoCheck && latestTag != null && latestTag != downloadedTag

    fun validTag(tag: String): Boolean =
        tag.length in 1..64 && tag.first().isLetterOrDigit() &&
            tag.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in "._-" }
}
