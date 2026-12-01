package `in`.bynq.bondhu.upi

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import `in`.bynq.bondhu.BondhuApp
import `in`.bynq.bondhu.bench.FailureLog
import java.util.concurrent.TimeUnit

/** Flushes the UPI outbox to the server. WorkManager retries it with exponential backoff. */
class UpiSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as BondhuApp
        if (!app.configStore.current().isConfigured) return Result.success() // nothing to send to yet
        val report = UpiOutboxFlusher(app.upiOutbox) { payload -> app.api.postUpiEvent(payload) }.flush()
        if (report.authProblem) FailureLog.log("UPI_SYNC_AUTH", "server refused the token")
        return if (report.needsRetry) Result.retry() else Result.success()
    }
}

object UpiSync {
    private const val WORK_NAME = "upi-outbox-sync"

    /**
     * @param now true = the user pressed "Sync now": restart the work immediately (resets backoff).
     *            false = a new event arrived: keep an already-waiting job (do not hammer a down server).
     */
    fun enqueue(context: Context, now: Boolean = false) {
        val request = OneTimeWorkRequestBuilder<UpiSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            if (now) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            request
        )
    }
}
