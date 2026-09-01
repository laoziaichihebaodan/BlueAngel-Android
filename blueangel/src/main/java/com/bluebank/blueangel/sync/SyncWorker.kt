package com.bluebank.blueangel.sync

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.bluebank.blueangel.ble.ConnectionManager
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.concurrent.TimeUnit

/** Periodic background sync. WorkManager enforces a 15-minute platform minimum. */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val connectionManager: ConnectionManager,
    private val syncManager: SyncManager,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        Timber.i("periodic sync started")

        if (connectionManager.protocol == null) {
            val attempted = connectionManager.reconnectLast()
            if (!attempted) return Result.retry()
            val ready = withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
                connectionManager.state.first { it == ConnectionManager.State.READY }
            }
            if (ready == null) return Result.retry()
        }

        val ok = syncManager.syncAll()
        return if (ok) Result.success() else Result.retry()
    }

    companion object {
        private const val WORK_NAME = "periodic_sync"
        private const val CONNECT_TIMEOUT_MS = 20_000L
        const val DEFAULT_INTERVAL_MIN = 30L

        fun schedule(context: Context, intervalMinutes: Long = DEFAULT_INTERVAL_MIN) {
            val interval = intervalMinutes.coerceAtLeast(15)
            val request = PeriodicWorkRequestBuilder<SyncWorker>(interval, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request,
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }
}
