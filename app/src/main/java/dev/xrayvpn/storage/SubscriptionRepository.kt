package dev.xrayvpn.storage

import android.content.Context
import android.os.Build
import dev.xrayvpn.profiles.HwidMetadata
import dev.xrayvpn.profiles.SubscriptionFetcher
import dev.xrayvpn.profiles.SubscriptionParser
import dev.xrayvpn.vpn.ByeDpiSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** One writer for foreground changes and WorkManager in the app process. */
internal class SubscriptionRepository(private val context: Context) {
    private val store = SubscriptionStore(context.applicationContext)

    suspend fun read(): List<SavedSubscription> = withContext(Dispatchers.IO) {
        mutex.withLock { store.read() }
    }

    suspend fun add(source: SavedSubscription) = change {
        if (source.url.isNotEmpty() && it.any { row -> row.url == source.url }) it else it + source
    }

    suspend fun delete(id: String) = change { rows -> rows.filterNot { it.id == id } }

    suspend fun refresh(
        id: String,
        automaticInterval: Int? = null,
        originalDeviceId: String? = null,
        parse: (String, Boolean) -> Unit = { body, nodesOnly ->
            require(SubscriptionParser.parse(body, nodesOnly).isNotEmpty())
        },
    ) = withContext(Dispatchers.IO) {
        refreshMutex.withLock {
            val old = read().firstOrNull { it.id == id && it.url.isNotEmpty() } ?: return@withLock
            if (automaticInterval != null && !subscriptionRefreshDue(
                    old.refreshedAtMillis, System.currentTimeMillis(), automaticInterval,
                )
            ) return@withLock
            val updated = download(
                old.id, old.url, store.deviceIdForRefresh(old, originalDeviceId), old.hwidFormat, old.nodesOnly, parse,
            )
            currentCoroutineContext().ensureActive()
            // Re-read at commit time: a foreground deletion must not resurrect a subscription.
            change { rows -> rows.map { if (it.id == old.id) updated else it } }
        }
    }

    fun downloadNew(
        id: String, url: String, bindDevice: Boolean, hwidFormat: HwidFormat, nodesOnly: Boolean,
        parse: (String, Boolean) -> Unit,
    ): SavedSubscription {
        val deviceId = if (bindDevice) store.deviceIdForImport(url, hwidFormat) else null
        return download(id, url, deviceId, hwidFormat, nodesOnly, parse)
    }

    private fun download(
        id: String, url: String, deviceId: String?, hwidFormat: HwidFormat, nodesOnly: Boolean,
        parse: (String, Boolean) -> Unit,
    ): SavedSubscription {
        val metadata = if (deviceId != null) HwidMetadata(
            osVersion = Build.VERSION.RELEASE?.takeUnless { it.isBlank() || it.equals("unknown", true) }
                ?: Build.VERSION.SDK_INT.toString(),
            deviceModel = Build.MODEL?.takeUnless { it.isBlank() || it.equals("unknown", true) } ?: "Android device",
        ) else null
        val content = SubscriptionFetcher.fetchDetails(url, deviceId, metadata, ByeDpiSettings.load(context).endpoint)
        parse(content.body, nodesOnly)
        return SavedSubscription(
            id, url, content.body, deviceId != null, content.metadata, System.currentTimeMillis(), hwidFormat, nodesOnly,
            boundDeviceId = deviceId,
        )
    }

    private suspend fun change(transform: (List<SavedSubscription>) -> List<SavedSubscription>) =
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val before = store.read()
                val after = transform(before)
                currentCoroutineContext().ensureActive()
                if (before != after) {
                    store.write(after)
                    mutableChanges.value += 1
                }
            }
        }

    companion object {
        private val mutex = Mutex()
        private val refreshMutex = Mutex()
        private val mutableChanges = MutableStateFlow(0L)
        val changes = mutableChanges.asStateFlow()
    }
}

internal fun subscriptionRefreshDue(last: Long, now: Long, intervalMinutes: Int): Boolean =
    last <= 0 || last > now || now - last >= intervalMinutes * 60_000L
