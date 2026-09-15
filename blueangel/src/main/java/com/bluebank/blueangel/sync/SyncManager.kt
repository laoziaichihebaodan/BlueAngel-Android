package com.bluebank.blueangel.sync

import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.SelCommands
import com.bluebank.blueangel.ble.sel.SelManager
import com.bluebank.blueangel.ble.sel.SelProtocol
import com.bluebank.blueangel.data.db.LogEntryDao
import com.bluebank.blueangel.data.db.LogEntryEntity
import com.bluebank.blueangel.data.db.SensorRecordDao
import com.bluebank.blueangel.data.db.SensorRecordEntity
import com.bluebank.blueangel.data.preferences.AppPreferences
import com.bluebank.blueangel.operation.OperationCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Collects sensor records pushed by the device and orchestrates manual sync.
 *
 * Data sync with the current firmware is push-based: the ble_sync module on
 * the device periodically (default 10 min) walks its FCB log and sends new
 * aggregated records as SEL NOTIFY frames while connected. There are no
 * host-side fetch/confirm commands. This manager therefore:
 *  - continuously stores every pushed record (see [start]), and
 *  - on manual "sync now" aligns the device clock (SET_TIME) and reports how
 *    many records arrived during this connection session.
 */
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
        data class Running(val stage: String) : SyncState
        data class Success(val totalRecords: Int, val finishedAt: Long) : SyncState
        data class Failed(val error: Throwable) : SyncState
    }

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    val state: StateFlow<SyncState> = _state

    private val _lastSuccessfulSyncAt = MutableStateFlow(preferences.lastSuccessfulSyncAt)
    val lastSuccessfulSyncAt: StateFlow<Long> = _lastSuccessfulSyncAt

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var collectJob: Job? = null
    private var started = false

    /** Records stored since the app process started (for status display). */
    private val sessionReceived = AtomicInteger(0)

    /** Start collecting pushed NOTIFY records. Idempotent; called once from the app. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            connectionManager.protocolFlow.collect { protocol ->
                collectJob?.cancel()
                if (protocol != null) collectJob = collectRecords(protocol)
            }
        }
    }

    private fun collectRecords(protocol: SelProtocol): Job = scope.launch {
        protocol.events.collect { event ->
            if (event !is SelProtocol.SelEvent.Notify) return@collect
            runCatching {
                recordDao.insertAll(
                    listOf(
                        SensorRecordEntity(
                            recordId = event.recordId,
                            timestamp = event.timestamp,
                            body = event.data,
                            syncedAt = System.currentTimeMillis(),
                        )
                    )
                )
                sessionReceived.incrementAndGet()
                Timber.i(
                    "stored pushed record %s ts=%d (%d bytes)",
                    SelCommands.recordName(event.recordId), event.timestamp, event.data.size,
                )
            }.onFailure { Timber.e(it, "failed to store pushed record") }
        }
    }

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

            log(LogEntryEntity.Level.INFO, "开始同步")
            _state.value = SyncState.Running("校准设备时间")

            // Keep the device clock close to phone time before interpreting records.
            runCatching { SelManager(protocol).syncTime() }
                .onFailure {
                    Timber.w(it, "device time sync failed")
                    log(LogEntryEntity.Level.WARNING, "设备时间校准失败：${it.message}")
                }

            // Records arrive asynchronously via NOTIFY pushes; nothing to pull.
            val received = sessionReceived.get()
            val finishedAt = System.currentTimeMillis()
            preferences.lastSuccessfulSyncAt = finishedAt
            _lastSuccessfulSyncAt.value = finishedAt
            _state.value = SyncState.Success(received, finishedAt)
            log(LogEntryEntity.Level.INFO, "同步完成，本次会话已接收 $received 条设备推送记录")
            return true
        } finally {
            operationCoordinator.finish(OperationCoordinator.Operation.SYNC)
        }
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
}
