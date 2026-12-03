package dev.xrayvpn.storage

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

internal data class SubscriptionScheduleSettings(
    val enabled: Boolean = false,
    val intervalMinutes: Int = SubscriptionSchedule.DEFAULT_INTERVAL_MINUTES,
) {
    init {
        require(intervalMinutes in SubscriptionSchedule.MIN_INTERVAL_MINUTES..SubscriptionSchedule.MAX_INTERVAL_MINUTES)
    }
}

internal object SubscriptionSchedule {
    const val MIN_INTERVAL_MINUTES = 15
    const val MAX_INTERVAL_MINUTES = 7 * 24 * 60
    const val DEFAULT_INTERVAL_MINUTES = 24 * 60

    private const val PREFS = "subscription_schedule"
    private const val ENABLED = "enabled"
    private const val INTERVAL_MINUTES = "interval_minutes"
    private const val WORK_NAME = "subscription_refresh"

    @Synchronized
    fun read(context: Context): SubscriptionScheduleSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return SubscriptionScheduleSettings(
            enabled = prefs.getBoolean(ENABLED, false),
            intervalMinutes = prefs.getInt(INTERVAL_MINUTES, DEFAULT_INTERVAL_MINUTES)
                .coerceIn(MIN_INTERVAL_MINUTES, MAX_INTERVAL_MINUTES),
        )
    }

    @Synchronized
    fun write(context: Context, settings: SubscriptionScheduleSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(ENABLED, settings.enabled)
            .putInt(INTERVAL_MINUTES, settings.intervalMinutes)
            .apply()
        applySchedule(context, settings)
    }

    @Synchronized
    fun reconcile(context: Context) {
        applySchedule(context, read(context))
    }

    private fun applySchedule(context: Context, settings: SubscriptionScheduleSettings) {
        val workManager = WorkManager.getInstance(context.applicationContext)
        if (!settings.enabled) {
            workManager.cancelUniqueWork(WORK_NAME)
            return
        }

        val request = PeriodicWorkRequestBuilder<SubscriptionRefreshWorker>(
            settings.intervalMinutes.toLong(),
            TimeUnit.MINUTES,
        ).setConstraints(
            Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
        ).build()
        workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}
