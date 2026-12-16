package com.bluebank.blueangel.dump

import androidx.room.withTransaction
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.proto.BleProtoClient
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.ble.proto.FcbRecord
import com.bluebank.blueangel.ble.proto.ProtoDisconnectedException
import com.bluebank.blueangel.ble.proto.ProtoStatusException
import com.bluebank.blueangel.ble.proto.toHex
import com.bluebank.blueangel.data.db.AppDatabase
import com.bluebank.blueangel.data.db.FcbRecordDao
import com.bluebank.blueangel.data.db.FcbRecordEntity
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.OutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * FCB dump: pulls the records stored on the glasses (LOG_COUNT / LOG_COLLECT /
 * LOG_COMMIT) into the local database. The device never pushes records on its
 * own; every transfer is started here.
 *
 * Lives in a singleton so a running transfer survives screen changes.
 */
@Singleton
class FcbDumpManager @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val operationCoordinator: OperationCoordinator,
    private val database: AppDatabase,
    private val dao: FcbRecordDao,
) {

    sealed interface State {
        data object Idle : State

        /** [total] is the LOG_COUNT answer taken just before, when available. */
        data class Collecting(val received: Int, val total: Long?) : State
        data class Saving(val count: Int) : State

        /**
         * @param inserted records new to the local database.
         * @param advanced whether the device cursor was moved past them.
         * @param warning set when the data is safe but a later step failed.
         */
        data class Done(
            val received: Int,
            val inserted: Int,
            val advanced: Boolean,
            val warning: String? = null,
        ) : State

        data object NoData : State
        data object Cancelled : State
        data class Failed(val message: String) : State
    }

    /** Records waiting on the device (after its collection cursor). */
    data class Pending(
        val count: Long? = null,
        val loading: Boolean = false,
        val error: String? = null,
        /** The device is erasing its storage (LOG_CLEAR) and answers BUSY. */
        val clearing: Boolean = false,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state

    private val _pending = MutableStateFlow(Pending())
    val pending: StateFlow<Pending> = _pending

    private val _countQuerying = MutableStateFlow(false)
    val countQuerying: StateFlow<Boolean> = _countQuerying

    val localCount: Flow<Int> = dao.observeCount()
    val latestRecords: Flow<List<FcbRecordEntity>> = dao.observeLatest(LIST_LIMIT)

    private var collectJob: Job? = null
    private var countJob: Job? = null
    private var clearJob: Job? = null

    init {
        scope.launch {
            connectionManager.clientFlow.collect { client ->
                if (client == null) {
                    clearJob?.cancel()
                    _pending.value = Pending()
                }
                // Do not LOG_COUNT automatically on connect: while a live
                // stream runs the device answers BUSY, and a stale count job
                // would block the stream from starting. The FCB tab refreshes
                // the count when the user opens it.
            }
        }
    }

    val isCollecting: Boolean get() = collectJob?.isActive == true

    /** True while a LOG_COUNT is in flight; the device answers BUSY to other LOG_* commands. */
    val isQueryingCount: Boolean get() = countJob?.isActive == true

    /** Wait for an in-flight LOG_COUNT to finish (bounded), so a following command is not rejected BUSY. */
    suspend fun awaitCountIdle(timeoutMs: Long = COUNT_WAIT_TIMEOUT_MS) {
        val job = countJob ?: return
        withTimeoutOrNull(timeoutMs) { job.join() }
    }

    /** Ask the device how many records are waiting. No-op while a transfer runs. */
    @Synchronized
    fun refreshPendingCount() {
        if (countJob?.isActive == true || isCollecting || clearJob?.isActive == true) return
        if (operationCoordinator.activeOperation.value == Operation.LIVE) return
        val client = connectionManager.client
        if (client == null) {
            _pending.value = Pending(error = "设备未连接")
            return
        }
        _countQuerying.value = true
        countJob = scope.launch {
            _pending.value = _pending.value.copy(loading = true, error = null)
            _pending.value = try {
                Pending(count = client.getLogCount())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProtoStatusException) {
                if (e.status == BleProtoDefs.Status.BUSY) {
                    Pending(error = "眼镜正忙（可能正在清空存储），请稍后刷新")
                } else {
                    Pending(error = e.message)
                }
            } catch (t: Throwable) {
                Timber.w(t, "LOG_COUNT failed")
                Pending(error = t.message ?: "读取失败")
            } finally {
                _countQuerying.value = false
            }
        }
    }

    /**
     * Collect every record after the device cursor.
     *
     * @param advanceCursor true marks the records as taken (the device will
     *        not return them again); false leaves them on the device.
     */
    @Synchronized
    fun start(advanceCursor: Boolean) {
        if (isCollecting) return
        val client = connectionManager.client
        if (client == null) {
            _state.value = State.Failed("设备未连接")
            return
        }
        if (!operationCoordinator.tryStart(Operation.DUMP)) {
            _state.value = State.Failed("设备正忙：${operationCoordinator.activeOperation.value.label}")
            return
        }

        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                countJob?.join()
                val knownTotal = _pending.value.takeIf { it.error == null && !it.clearing }?.count
                _state.value = State.Collecting(0, knownTotal)
                val total = knownTotal ?: runCatching { client.getLogCount() }
                    .onFailure { if (it is CancellationException) throw it }
                    .getOrNull()
                _state.value = State.Collecting(0, total)

                val result = client.collectLog { received ->
                    _state.value = State.Collecting(received, total)
                }
                if (result.count == 0) {
                    _pending.value = Pending(count = 0)
                    _state.value = State.NoData
                    return@launch
                }

                // Once all records are verified, finish saving and committing
                // atomically so a late cancel() cannot leave partial state.
                withContext(NonCancellable) {
                    // Persist before committing: if the commit is lost the records
                    // are simply collected again and de-duplicated.
                    _state.value = State.Saving(result.count)
                    val inserted = save(result.records)

                    var warning: String? = null
                    try {
                        client.commitLog(if (advanceCursor) result.count else 0)
                    } catch (t: Throwable) {
                        Timber.w(t, "LOG_COMMIT failed")
                        warning = "数据已保存，但设备确认失败（${t.message}），下次会重复获取这些记录"
                    }
                    _state.value = State.Done(
                        received = result.count,
                        inserted = inserted,
                        advanced = advanceCursor && warning == null,
                        warning = warning,
                    )
                }
            } catch (e: CancellationException) {
                _state.value = State.Cancelled
                throw e
            } catch (t: Throwable) {
                Timber.e(t, "FCB dump failed")
                _state.value = State.Failed(t.message ?: "获取失败")
            } finally {
                operationCoordinator.finish(Operation.DUMP)
                scope.launch { refreshAfterCollect() }
            }
        }
        collectJob = job
        job.start()
    }

    /**
     * Erase every record stored on the glasses (LOG_CLEAR). Returns once the
     * device has accepted the command; the erase itself takes minutes, during
     * which [pending] reports `clearing` and no transfer can start.
     *
     * Runs inside the manager's singleton scope so leaving the screen mid-call
     * cannot leave Operation.CLEAR or device erase state inconsistent.
     *
     * Throws when the device is not connected, busy, or refuses.
     */
    suspend fun clearDevice() {
        val client = connectionManager.client ?: throw ProtoDisconnectedException("设备未连接")
        if (!operationCoordinator.tryStart(Operation.CLEAR)) {
            throw IllegalStateException("设备正忙：${operationCoordinator.activeOperation.value.label}")
        }
        scope.async {
            try {
                countJob?.join()
                client.clearLog()
            } catch (t: Throwable) {
                operationCoordinator.finish(Operation.CLEAR)
                throw t
            }
            _pending.value = Pending(clearing = true)
            _state.value = State.Idle
            clearJob = scope.launch {
                try {
                    _pending.value = awaitClearFinished(client)
                } finally {
                    operationCoordinator.finish(Operation.CLEAR)
                }
            }
        }.await()
    }

    /** Poll LOG_COUNT until the device stops answering BUSY. */
    private suspend fun awaitClearFinished(client: BleProtoClient): Pending {
        while (true) {
            delay(CLEAR_POLL_INTERVAL_MS)
            try {
                return Pending(count = client.getLogCount())
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProtoStatusException) {
                if (e.status != BleProtoDefs.Status.BUSY) return Pending(error = e.message)
            } catch (t: Throwable) {
                Timber.w(t, "LOG_COUNT after clear failed")
                return Pending(error = t.message ?: "读取失败")
            }
        }
    }

    /** Abort the running transfer; the device cursor is not advanced. */
    fun cancel() {
        if (_state.value is State.Collecting) {
            collectJob?.cancel()
        }
    }

    fun dismissResult() {
        if (!isCollecting) _state.value = State.Idle
    }

    private suspend fun refreshAfterCollect() {
        collectJob?.join()
        refreshPendingCount()
    }

    private suspend fun save(records: List<ByteArray>): Int = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val address = connectionManager.target.value?.address
        val digest = MessageDigest.getInstance("MD5")
        var inserted = 0
        database.withTransaction {
            records.chunked(INSERT_BATCH).forEach { batch ->
                val entities = batch.map { data ->
                    FcbRecordEntity(
                        timestamp = FcbRecord(data).timestamp,
                        data = data,
                        hash = digest.digest(data).toHex(""),
                        deviceAddress = address,
                        collectedAt = now,
                    )
                }
                inserted += dao.insertAll(entities).count { it != -1L }
            }
        }
        inserted
    }

    suspend fun record(id: Long): FcbRecordEntity? = dao.byId(id)

    suspend fun clearLocal() = dao.deleteAll()

    /**
     * Write every local record as CSV, using the same columns as the PC tool
     * ("全部字段" view) so files from both tools can be compared directly.
     * Returns the number of rows written.
     */
    suspend fun exportCsv(output: OutputStream): Int = withContext(Dispatchers.IO) {
        var rows = 0
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(BOM)
            val names = FcbRecord(ByteArray(FcbRecord.RECORD_LENGTH)).fields().map { it.first }
            writer.write("record_id,timestamp,record_time,type,")
            writer.write(names.joinToString(","))
            writer.write(",payload_hex\r\n")
            database.withTransaction {
                var offset = 0
                while (true) {
                    val page = dao.page(EXPORT_PAGE, offset)
                    if (page.isEmpty()) break
                    for (entity in page) {
                        val record = FcbRecord(entity.data)
                        val fields = record.fields()
                        writer.write("${FcbRecord.OBJECT_ID},${entity.timestamp},")
                        writer.write(FcbRecord.formatTimestampUtc(entity.timestamp))
                        writer.write(",fifo_record,")
                        writer.write(fields.joinToString(",") { it.second })
                        // Padded to the 144-byte storage slot, like the PC tool.
                        val slot = entity.data.copyOf(FcbRecord.SLOT_LENGTH)
                        writer.write(",${slot.toHex(" ")}\r\n")
                        rows++
                    }
                    offset += page.size
                }
            }
        }
        rows
    }

    private companion object {
        const val BOM = "\uFEFF"
        const val COUNT_WAIT_TIMEOUT_MS = 5_000L
        const val CLEAR_POLL_INTERVAL_MS = 3_000L
        const val LIST_LIMIT = 500
        const val INSERT_BATCH = 500
        const val EXPORT_PAGE = 500
    }
}
