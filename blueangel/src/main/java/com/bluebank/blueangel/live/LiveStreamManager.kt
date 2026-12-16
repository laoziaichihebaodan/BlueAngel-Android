package com.bluebank.blueangel.live

import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.proto.BleProtoClient
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.ble.proto.ProtoDisconnectedException
import com.bluebank.blueangel.ble.proto.ProtoStatusException
import com.bluebank.blueangel.dump.FcbDumpManager
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real-time sensor stream over STREAM_ENABLE (0x17) / Data Stream stream_id 0x01.
 *
 * Mirrors PC tool `LiveStreamController`: one stream at a time, a small state
 * machine (Idle/Enabling/Streaming/Stopping/Error), a 1 s rate window, at most
 * [MAX_ROWS] rows kept for display/export and automatic stop on disconnect.
 * Lives in a singleton so the stream survives tab switches.
 */
@Singleton
class LiveStreamManager @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val operationCoordinator: OperationCoordinator,
    private val dumpManager: FcbDumpManager,
) : BleProtoClient.StreamListener {

    enum class State { IDLE, ENABLING, STREAMING, STOPPING, ERROR }

    data class UiState(
        val state: State = State.IDLE,
        val kind: LiveStreamKind? = null,
        /** Samples received since the stream was started. */
        val receivedCount: Long = 0,
        val ratePerSecond: Int = 0,
        val lastDeviceTs: Long = 0,
        val parseErrors: Int = 0,
        /** Last error / notice shown on the status pill. */
        val error: String? = null,
        /** Recent rows (oldest first), at most [MAX_ROWS]. */
        val rows: List<LiveSample> = emptyList(),
        /** Incremented whenever rows change, for the table/auto-scroll. */
        val rowsVersion: Long = 0,
    ) {
        val isActive: Boolean
            get() = state == State.ENABLING || state == State.STREAMING || state == State.STOPPING
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages = _messages.receiveAsFlow()

    private val rows = ArrayDeque<LiveSample>()
    private val rateWindow = ArrayDeque<Long>()
    private var rowsDirty = false
    private var sampleSeq = 0L
    private var receivedCount = 0L
    private var lastDeviceTs = 0L
    private var parseErrors = 0
    private var generation = 0
    private var stopRequested = false
    private var legacySlsWarned = false
    private var activeClient: BleProtoClient? = null
    private var enableJob: Job? = null
    private var stopJob: Job? = null

    init {
        scope.launch {
            connectionManager.clientFlow.collect { client ->
                if (client == null) {
                    val lost = synchronized(lock) {
                        if (activeClient != null) {
                            onLinkLostLocked()
                            true
                        } else {
                            false
                        }
                    }
                    if (lost) _messages.trySend("连接已断开，实时流已停止")
                }
            }
        }
        // Publish buffered rows and recompute the rate about 10 times a second,
        // so high-rate IMU streams do not flood the UI with state updates.
        scope.launch {
            while (true) {
                delay(TICK_MS)
                tick()
            }
        }
    }

    /** Start streaming [kind]. Returns an error message when rejected, null on success. */
    fun start(kind: LiveStreamKind): String? {
        synchronized(lock) {
            if (_state.value.isActive) return "实时流已在运行，请先停止"
            val client = connectionManager.client ?: return "请先连接设备"
            if (connectionManager.state.value != ConnectionManager.State.READY) return "请先连接设备"
            if (dumpManager.isQueryingCount) return "设备正在统计日志，请稍候"
            if (!operationCoordinator.tryStart(Operation.LIVE)) {
                return "设备正忙：${operationCoordinator.activeOperation.value.label}"
            }

            generation++
            val gen = generation
            stopRequested = false
            legacySlsWarned = false
            sampleSeq = 0L
            receivedCount = 0L
            lastDeviceTs = 0L
            parseErrors = 0
            rows.clear()
            rateWindow.clear()
            rowsDirty = false
            activeClient = client
            client.setStreamListener(this)
            _state.value = UiState(
                state = State.ENABLING,
                kind = kind,
                rowsVersion = _state.value.rowsVersion + 1,
            )
            enableJob = scope.launch { runEnable(client, kind, gen) }
            return null
        }
    }

    private suspend fun runEnable(client: BleProtoClient, kind: LiveStreamKind, gen: Int) {
        try {
            // A LOG_COUNT started just before we acquired LIVE must finish
            // first, otherwise the device answers BUSY to STREAM_ENABLE.
            dumpManager.awaitCountIdle()
            client.setStreamEnable(kind.objectId, kind.attrId, true)
            val disableNow = synchronized(lock) {
                when {
                    gen != generation -> false
                    stopRequested -> {
                        stopRequested = false
                        true
                    }
                    else -> {
                        _state.value = _state.value.copy(state = State.STREAMING, error = null)
                        false
                    }
                }
            }
            if (disableNow) {
                disableAndFinish(client, kind, gen)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            val message = describeStartError(t)
            val stillCurrent = synchronized(lock) {
                if (gen != generation) {
                    false
                } else {
                    Timber.w(t, "STREAM_ENABLE failed")
                    failLocked(message)
                    true
                }
            }
            if (stillCurrent) _messages.trySend("开启实时流失败：$message")
        }
    }

    /** Request the stream to stop. Safe to call in any state. */
    fun stop() {
        synchronized(lock) {
            val current = _state.value
            if (!current.isActive) return
            val kind = current.kind ?: return
            val client = activeClient ?: return
            if (current.state == State.ENABLING) {
                // Wait for the enable ACK, then send disable so commands never overlap.
                stopRequested = true
                return
            }
            if (current.state == State.STOPPING) return
            val gen = generation
            _state.value = current.copy(state = State.STOPPING)
            stopJob = scope.launch { disableAndFinish(client, kind, gen) }
        }
    }

    private suspend fun disableAndFinish(client: BleProtoClient, kind: LiveStreamKind, gen: Int) {
        var warning: String? = null
        try {
            client.setStreamEnable(kind.objectId, kind.attrId, false)
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "STREAM_ENABLE disable failed")
            warning = "停止实时流失败：${t.message ?: "未知错误"}"
        }
        val hadWarning = synchronized(lock) {
            if (gen != generation) {
                false
            } else {
                finishSessionLocked(notice = warning)
                warning != null
            }
        }
        if (hadWarning) _messages.trySend(warning!!)
    }

    /** Must be called with [lock] held. */
    private fun publishRowsLocked() {
        rowsDirty = false
        _state.value = _state.value.copy(
            rows = rows.toList(),
            rowsVersion = _state.value.rowsVersion + 1,
        )
    }

    private fun finishSessionLocked(notice: String?) {
        activeClient?.setStreamListener(null)
        activeClient = null
        enableJob = null
        stopJob = null
        stopRequested = false
        publishRowsLocked()
        rateWindow.clear()
        _state.value = _state.value.copy(
            state = State.IDLE,
            receivedCount = receivedCount,
            lastDeviceTs = lastDeviceTs,
            parseErrors = parseErrors,
            ratePerSecond = 0,
            error = notice ?: _state.value.error,
        )
        operationCoordinator.finish(Operation.LIVE)
    }

    private fun failLocked(message: String) {
        activeClient?.setStreamListener(null)
        activeClient = null
        enableJob = null
        stopJob = null
        stopRequested = false
        publishRowsLocked()
        rateWindow.clear()
        _state.value = _state.value.copy(
            state = State.ERROR,
            kind = null,
            ratePerSecond = 0,
            error = message,
        )
        operationCoordinator.finish(Operation.LIVE)
    }

    /** Called with [lock] held when the BLE link drops. */
    private fun onLinkLostLocked() {
        generation++
        enableJob?.cancel()
        stopJob?.cancel()
        enableJob = null
        stopJob = null
        stopRequested = false
        activeClient?.setStreamListener(null)
        activeClient = null
        publishRowsLocked()
        rateWindow.clear()
        val hadSession = _state.value.kind != null
        _state.value = _state.value.copy(
            state = State.IDLE,
            receivedCount = receivedCount,
            lastDeviceTs = lastDeviceTs,
            parseErrors = parseErrors,
            ratePerSecond = 0,
            error = if (hadSession) "连接已断开，实时流已停止" else _state.value.error,
        )
        operationCoordinator.finish(Operation.LIVE)
    }

    fun clearBuffer() {
        synchronized(lock) {
            rows.clear()
            rowsDirty = false
            _state.value = _state.value.copy(
                rows = emptyList(),
                rowsVersion = _state.value.rowsVersion + 1,
            )
        }
    }

    fun dismissError() {
        synchronized(lock) {
            val current = _state.value
            if (!current.isActive && current.error != null) {
                _state.value = current.copy(error = null)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Stream listener (called from the BLE client loop)
    // ---------------------------------------------------------------------

    override fun onStreamRecord(objectId: Int, attrId: Int, value: ByteArray, raw: ByteArray) {
        var legacyWarning: String? = null
        var parseWarning: String? = null
        synchronized(lock) {
            val current = _state.value
            val kind = current.kind ?: return
            if (current.state != State.ENABLING && current.state != State.STREAMING) return
            if (objectId != kind.objectId || attrId != kind.attrId) return

            val sample = try {
                if (kind.isSls && value.size == 46 && !legacySlsWarned) {
                    legacySlsWarned = true
                    legacyWarning = "SLS 帧长度 46，缺少 CH14/CH16；设备端应为 52"
                }
                LiveSampleParser.parse(
                    kind = kind,
                    value = value,
                    raw = raw,
                    hostMs = System.currentTimeMillis(),
                    objectId = objectId,
                    attrId = attrId,
                    seq = sampleSeq + 1,
                )
            } catch (e: LiveSampleParser.ParseException) {
                parseErrors++
                _state.value = current.copy(parseErrors = parseErrors)
                if (parseErrors <= MAX_PARSE_ERROR_MESSAGES) parseWarning = e.message
                return
            }

            sampleSeq++
            receivedCount++
            lastDeviceTs = sample.deviceTs
            rows.addLast(sample)
            while (rows.size > MAX_ROWS) rows.removeFirst()
            rowsDirty = true

            val now = sample.hostMs
            rateWindow.addLast(now)
            while (rateWindow.isNotEmpty() && now - rateWindow.first() > RATE_WINDOW_MS) {
                rateWindow.removeFirst()
            }
        }
        legacyWarning?.let { _messages.trySend(it) }
        parseWarning?.let { _messages.trySend(it) }
    }

    override fun onStreamParseError(message: String) {
        val show = synchronized(lock) {
            parseErrors++
            _state.value = _state.value.copy(parseErrors = parseErrors)
            parseErrors <= MAX_PARSE_ERROR_MESSAGES
        }
        if (show) _messages.trySend(message)
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            while (rateWindow.isNotEmpty() && now - rateWindow.first() > RATE_WINDOW_MS) {
                rateWindow.removeFirst()
            }
            val current = _state.value
            if (current.state != State.ENABLING && current.state != State.STREAMING) return
            val rate = rateWindow.size
            if (!rowsDirty && rate == current.ratePerSecond &&
                receivedCount == current.receivedCount &&
                lastDeviceTs == current.lastDeviceTs &&
                parseErrors == current.parseErrors
            ) {
                return
            }
            _state.value = current.copy(
                receivedCount = receivedCount,
                ratePerSecond = rate,
                lastDeviceTs = lastDeviceTs,
                parseErrors = parseErrors,
                rows = if (rowsDirty) rows.toList() else current.rows,
                rowsVersion = if (rowsDirty) current.rowsVersion + 1 else current.rowsVersion,
            )
            rowsDirty = false
        }
    }

    // ---------------------------------------------------------------------
    // CSV export
    // ---------------------------------------------------------------------

    /** Write the buffered rows as CSV (UTF-8 with BOM, like the PC tool). */
    suspend fun exportCsv(output: OutputStream): Int {
        val kind: LiveStreamKind
        val data: List<LiveSample>
        synchronized(lock) {
            kind = _state.value.kind ?: return 0
            data = rows.toList()
        }
        output.bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.write(BOM)
            writer.write(kind.csvHeader.joinToString(","))
            writer.write("\r\n")
            for (sample in data) {
                writer.write(sample.csvFields(kind).joinToString(",") { csvField(it) })
                writer.write("\r\n")
            }
        }
        return data.size
    }

    private fun describeStartError(t: Throwable): String = when (t) {
        is ProtoStatusException -> when (t.status) {
            BleProtoDefs.Status.BUSY -> "设备忙（正在采集/统计/擦除）"
            BleProtoDefs.Status.INVALID_STATE -> "设备不允许开启该实时流（可能已有其他流，或 IMU 未开启）"
            BleProtoDefs.Status.INVALID_PARAM -> "设备不支持该数据类型"
            BleProtoDefs.Status.NOT_IMPLEMENTED -> "设备固件不支持实时数据流"
            else -> BleProtoDefs.Status.describe(t.status)
        }
        is ProtoDisconnectedException -> t.message ?: "蓝牙连接已断开"
        else -> t.message ?: "命令发送失败"
    }

    companion object {
        const val MAX_ROWS = 2000
        private const val MAX_PARSE_ERROR_MESSAGES = 5
        private const val TICK_MS = 100L
        private const val RATE_WINDOW_MS = 1000L
        private const val BOM = "﻿"

        private fun csvField(value: String): String =
            if (value.contains(',') || value.contains('"') || value.contains('\n')) {
                "\"" + value.replace("\"", "\"\"") + "\""
            } else {
                value
            }
    }
}
