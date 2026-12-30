package com.example.messaging

import android.content.Context
import androidx.work.*
import com.example.InnerCircleApplication
import com.example.networking.RetryPolicy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** WorkManager receives no user data, route, token, message or key. */
internal object SyncWork {
    const val PERIODIC = "message-periodic"
    const val EVENT = "message-sync"
    private const val DEADLINE = "message-retry"
    private val scheduling = Mutex()

    fun request() = OneTimeWorkRequestBuilder<SyncWorker>()
        .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
        .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
        .build()

    fun schedulePeriodic(context: Context) = WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        // Update pre-1.0.3 jobs with the periodic tag without resetting their due time.
        PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
        PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .addTag(PERIODIC)
            .setInitialDelay(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build(),
    )

    // A real event during the last transaction needs a successor. A poll can skip a busy pass.
    suspend fun wake(context: Context, poll: Boolean = false) = withContext(Dispatchers.IO) {
        scheduling.withLock {
            val manager = WorkManager.getInstance(context)
            val jobs = manager.getWorkInfosForUniqueWork(EVENT).get()
            if (poll && (jobs.any { it.state == WorkInfo.State.RUNNING } ||
                manager.getWorkInfosForUniqueWork(PERIODIC).get().any { it.state == WorkInfo.State.RUNNING })) return@withLock
            if (jobs.none { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.BLOCKED }) {
                manager.enqueueUniqueWork(EVENT, ExistingWorkPolicy.APPEND_OR_REPLACE, request()).result.get()
            }
        }
    }

    // A new immediate event must not wait behind another peer's delayed retry.
    suspend fun next(context: Context, at: Long?) {
        val manager = WorkManager.getInstance(context)
        val delay = at?.minus(System.currentTimeMillis())
        if (delay == null || delay <= 0) {
            manager.cancelUniqueWork(DEADLINE).result.get()
            if (at != null) wake(context)
        } else {
            val timer = OneTimeWorkRequestBuilder<RetryWakeWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            manager.enqueueUniqueWork(DEADLINE, ExistingWorkPolicy.REPLACE, timer).result.get()
        }
    }
}

class RetryWakeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        SyncWork.wake(applicationContext)
        return Result.success()
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext as InnerCircleApplication
        try {
            // Yield before the OS job window ends. Cancellation leaves uncommitted work in the vault.
            withTimeoutOrNull(8 * 60_000L) {
                val gap = if (SyncWork.PERIODIC in tags) 10_000L else 0L
                val outcome = app.syncTiming.run(gap) {
                    app.backgroundSync()?.run()?.also { SyncWork.next(app, it.nextAt) }
                } ?: return@withTimeoutOrNull Result.success()
                if (outcome.interrupted) retryIfAllowed() else Result.success()
            } ?: retryIfAllowed()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            retryIfAllowed()
        }
    }

    private fun retryIfAllowed() =
        if (RetryPolicy().shouldRetry(runAttemptCount + 1)) Result.retry() else Result.success()
}
