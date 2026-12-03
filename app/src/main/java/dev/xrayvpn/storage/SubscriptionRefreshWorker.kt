package dev.xrayvpn.storage

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class SubscriptionRefreshWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val repository = SubscriptionRepository(applicationContext)
        if (!SubscriptionSchedule.read(applicationContext).enabled) return Result.success()
        val ids = try {
            repository.read().filter { it.url.isNotEmpty() }.map { it.id }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return Result.success() // Try again on the next scheduled cycle.
        }
        for (id in ids) {
            currentCoroutineContext().ensureActive()
            val schedule = SubscriptionSchedule.read(applicationContext)
            if (!schedule.enabled) break
            try {
                repository.refresh(id, automaticInterval = schedule.intervalMinutes)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Preserve prior content and continue with the other subscriptions.
            } catch (_: LinkageError) {
                // Incompatible parser/runtime: don't overwrite the previously working content.
            }
        }
        return Result.success()
    }
}
