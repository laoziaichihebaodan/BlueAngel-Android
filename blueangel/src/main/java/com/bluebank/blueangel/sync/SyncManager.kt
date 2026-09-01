package com.bluebank.blueangel.sync

import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.SelManager
import com.bluebank.blueangel.ble.sel.SensorRecord
import com.bluebank.blueangel.ble.sel.SensorType
import com.bluebank.blueangel.data.db.LogEntryDao
import com.bluebank.blueangel.data.db.LogEntryEntity
import com.bluebank.blueangel.data.db.SensorRecordDao
import com.bluebank.blueangel.data.db.SensorRecordEntity
import com.bluebank.blueangel.data.preferences.AppPreferences
import com.bluebank.blueangel.operation.OperationCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/** Orchestrates manual and background data synchronization. */
@Singleton
class SyncManager @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val recordDao: SensorRecordDao,
    private val logDao: LogEntryDao,
    private val operationCoordinator: OperationCoordinator,
    private val preferences: AppPreferences,
) {

    sealed interface SyncState {
        data object Idle : SyncState
        data class Running(val sensor: SensorType, val fetched: Int, val totalSoFar: Int) : SyncState
        data class Success(val totalRecords: Int, val finishedAt: Long) : SyncState
        data class Failed(val error: Throwable) : SyncState
    }

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state

    private val _lastSuccessfulSyncAt = MutableStateFlow(preferences.lastSuccessfulSyncAt)
    val lastSuccessfulSyncAt: StateFlow<Long> = _lastSuccessfulSyncAt

    /** Returns false when another device operation or sync is already running. */
    suspend fun syncAll(): Boolean {
        if (!operationCoordinator.tryStart(OperationCoordinator.Operation.SYNC)) return false
        try {
            val protocol = connectionManager.protocol
            if (protocol == null) {
                val error = IllegalStateException("设备未连接")
                _state.value = SyncState.Failed(error)
                log(LogEntryEntity.Level.ERROR, "同步失败：设备未连接")
                return false
            }

            val sel = SelManager(protocol)
            var total = 0
            log(LogEntryEntity.Level.INFO, "开始同步")

            // Keep the device clock close to phone time before interpreting records.
            runCatching { sel.syncTime() }
                .onFailure { Timber.w(it, "device time sync failed") }

            for (sensor in SensorType.entries) {
                _state.value = SyncState.Running(sensor, 0, total)
                try {
                    total += syncSensor(sel, sensor, total)
                } catch (t: Throwable) {
                    Timber.e(t, "sync failed for %s", sensor)
                    log(LogEntryEntity.Level.ERROR, "同步 ${sensor.name} 失败：${t.message}")
                }
            }

            val finishedAt = System.currentTimeMillis()
            preferences.lastSuccessfulSyncAt = finishedAt
            _lastSuccessfulSyncAt.value = finishedAt
            _state.value = SyncState.Success(total, finishedAt)
            log(LogEntryEntity.Level.INFO, "同步完成，共 $total 条记录")
            return true
        } finally {
            operationCoordinator.finish(OperationCoordinator.Operation.SYNC)
        }
    }

    private suspend fun syncSensor(
        sel: SelManager,
        sensor: SensorType,
        totalBeforeSensor: Int,
    ): Int {
        var since = recordDao.lastTimestamp(sensor.id) ?: 0L
        var fetched = 0
        var lastTs = since

        while (true) {
            val batch: List<SensorRecord> = sel.fetchRecords(sensor, since, MAX_BATCH)
            if (batch.isEmpty()) break

            recordDao.insertAll(batch.map {
                SensorRecordEntity(
                    sensor = sensor.id,
                    timestamp = it.timestamp,
                    body = it.body,
                    syncedAt = System.currentTimeMillis(),
                )
            })
            fetched += batch.size
            lastTs = batch.maxOf { it.timestamp }
            since = lastTs
            _state.value = SyncState.Running(sensor, fetched, totalBeforeSensor + fetched)

            if (batch.size < MAX_BATCH) break
        }

        if (fetched > 0) {
            runCatching { sel.confirmSync(sensor, lastTs) }
                .onFailure { Timber.w(it, "confirm sync failed for %s", sensor) }
        }
        return fetched
    }

    private suspend fun log(level: LogEntryEntity.Level, message: String) {
        logDao.insert(
            LogEntryEntity(
                timestamp = System.currentTimeMillis(),
                category = LogEntryEntity.Category.SYNC,
                level = level,
                message = message,
            )
        )
    }

    companion object {
        const val MAX_BATCH = 32
    }
}
