package com.bluebank.blueangel.ble.proto

import com.bluebank.blueangel.ble.proto.BleProtoDefs.Op
import com.bluebank.blueangel.ble.proto.BleProtoDefs.Status
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * BlueAngel BLE Protocol client (business layer over [ProtoChannel]).
 *
 * Request:  [opcode][req_id][payload...]            (write to Control Point)
 * Response: [opcode][req_id][status][data...]       (indication)
 *
 * Requests are strictly serialized. LOG_COLLECT additionally streams
 * 141-byte records on the Data Stream and finishes with an asynchronous
 * summary indication carrying the same opcode/req_id.
 *
 * Behaviour mirrors PC tool `BleProtoManager`.
 */
class BleProtoClient(
    private val channel: ProtoChannel,
    scope: CoroutineScope,
) {
    class Response(val status: Int, val data: ByteArray) {
        val isOk: Boolean get() = status == Status.OK
    }

    data class ProtocolVersion(val major: Int, val minor: Int) {
        override fun toString(): String = "$major.$minor"
    }

    data class FirmwareVersion(val major: Int, val minor: Int, val patch: Int) {
        override fun toString(): String = "$major.$minor.$patch"
    }

    /** Device clock. [unixSeconds] is raw uptime when the clock was never set. */
    data class DeviceTime(val unixSeconds: Long) {
        val isSynced: Boolean get() = BleProtoDefs.isTimeSynced(unixSeconds)
    }

    /** Listener for real-time STREAM_ENABLE sensor records. */
    interface StreamListener {
        fun onStreamRecord(objectId: Int, attrId: Int, value: ByteArray, raw: ByteArray)
        fun onStreamParseError(message: String)
    }

    /**
     * Verified result of one LOG_COLLECT transfer. [records] are 141-byte
     * records with the timestamp converted to Unix seconds. The device cursor
     * is NOT advanced until [commitLog] is called with [count].
     */
    class CollectResult(val records: List<ByteArray>, val lostFrames: Int) {
        val count: Int get() = records.size
    }

    private class Pending(val opcode: Int, val reqId: Int) {
        val result = CompletableDeferred<Response>()
    }

    private sealed interface Signal {
        class Progress(val received: Int) : Signal
        class Summary(val status: Int, val data: ByteArray) : Signal
        class Failure(val error: ProtoException) : Signal
    }

    private class CollectSession(val reqId: Int) {
        val signals = Channel<Signal>(Channel.UNLIMITED)
        val records = ArrayList<ByteArray>()
        @Volatile var receivedCount = 0
        var totalBytes = 0L
        var crc = 0
        var lastSeq = 0
        var seqSeen = false
        var lostFrames = 0
        var failed = false
    }

    private val requestMutex = Mutex()
    private val collectMutex = Mutex()

    @Volatile private var pending: Pending? = null
    @Volatile private var session: CollectSession? = null
    @Volatile private var streamListener: StreamListener? = null
    @Volatile private var closed = false
    private var reqIdCounter = 0

    private val loop = scope.launch {
        for (event in channel.incoming) {
            when (event) {
                is ProtoEvent.ControlPoint -> onControlPoint(event.frame)
                is ProtoEvent.Stream -> onStreamChunk(event.chunk)
            }
        }
        // The transport closed its queue: the link is gone.
        close()
    }

    val mtu: Int get() = channel.mtu

    val isCollecting: Boolean get() = session != null

    /** Install (or clear) the real-time stream listener. */
    fun setStreamListener(listener: StreamListener?) {
        streamListener = listener
    }

    /** Stop processing and fail everything in flight. Safe to call repeatedly. */
    fun close() {
        closed = true
        loop.cancel()
        val error = ProtoDisconnectedException()
        pending?.result?.completeExceptionally(error)
        session?.signals?.trySend(Signal.Failure(error))
    }

    // ---------------------------------------------------------------------
    // SYS commands
    // ---------------------------------------------------------------------

    suspend fun getProtocolVersion(): ProtocolVersion {
        val data = requestOk(Op.SYS_PROTVERSION_GET, minLength = 2)
        return ProtocolVersion(data.u8(0), data.u8(1))
    }

    suspend fun getFirmwareVersion(): FirmwareVersion {
        val data = requestOk(Op.SYS_FWVERSION_GET, minLength = 4)
        return FirmwareVersion(data.u8(0), data.u8(1), data.u16(2))
    }

    /** Hardware stage number (firmware answers [stage][0]). */
    suspend fun getHardwareStage(): Int =
        requestOk(Op.SYS_HWVERSION_GET, minLength = 1).u8(0)

    /**
     * Customer serial number; empty when not provisioned.
     *
     * Current firmware answers [len:1][value:len] (variable length) and
     * status NO_DATA when unprovisioned; the older fixed [14][value:14]
     * response still parses because len=14 and the value is NUL padded.
     */
    suspend fun getSerialNumber(): String {
        val response = request(Op.SYS_SERNUM_GET)
        if (response.status == Status.NO_DATA) return ""
        if (!response.isOk) throw ProtoStatusException(Op.SYS_SERNUM_GET, response.status)
        val data = response.data
        if (data.isEmpty()) throw ProtoDataException("序列号响应为空")
        val len = data.u8(0)
        if (len > BleProtoDefs.SERIAL_LENGTH) {
            throw ProtoDataException("序列号长度字段错误：$len")
        }
        if (data.size < 1 + len) {
            throw ProtoDataException("序列号响应长度错误：${data.size}")
        }
        val raw = data.copyOfRange(1, 1 + len)
        val end = raw.indexOf(0).let { if (it < 0) raw.size else it }
        return String(raw, 0, end, Charsets.UTF_8).trim()
    }

    suspend fun getDateTime(): DeviceTime {
        val wire = requestOk(Op.SYS_DATETIME_GET, minLength = 4).u32(0)
        return DeviceTime(BleProtoDefs.wireToUnix(wire))
    }

    suspend fun setDateTime(unixSeconds: Long) {
        val wire = unixSeconds - BleProtoDefs.Y2K_UNIX_OFFSET
        // Current firmware stores Y2K seconds directly in a uint32, so the
        // whole uint32 range is representable (0xFFFFFFFF is year 2136).
        require(wire in 0..0xFFFFFFFFL) { "时间超出协议可表示范围" }
        command(Op.SYS_DATETIME_SET, le32(wire))
    }

    /**
     * Provision the customer serial number: 1..14 printable ASCII characters,
     * sent as [len:1][value:len] (no NUL padding). Current firmware only
     * accepts this command in developer mode and answers INVALID_STATE otherwise.
     */
    suspend fun setSerialNumber(serial: String) {
        require(isValidSerial(serial)) {
            "序列号必须是 1–${BleProtoDefs.SERIAL_LENGTH} 位字母、数字或符号"
        }
        val value = serial.toByteArray(Charsets.US_ASCII)
        command(Op.SYS_SERNUM_SET, byteArrayOf(value.size.toByte()) + value)
    }

    /** SYS_STATUS_GET bitfield (see [BleProtoDefs.SysStatus]). */
    suspend fun getSysStatus(): Long =
        requestOk(Op.SYS_STATUS_GET, minLength = 4).u32(0)

    /**
     * SYS_LASTERR_GET: newest alarm id, read-and-clear on the device.
     * 0 means "none pending" (the device also uses 0 for low battery).
     */
    suspend fun getLastError(): Int =
        requestOk(Op.SYS_LASTERR_GET, minLength = 4).u32(0).toInt()

    /**
     * Switch the operating mode. [BleProtoDefs.MODE_SHIPPING] powers the
     * device off about 500 ms after the ACK.
     */
    suspend fun setMode(mode: Int) {
        command(Op.SYS_MODE_SET, byteArrayOf(mode.toByte()))
    }

    /** [BleProtoDefs.MODE_NORMAL] / [BleProtoDefs.MODE_DEVELOPER]. */
    suspend fun getMode(): Int = requestOk(Op.SYS_MODE_GET, minLength = 1).u8(0)

    /** Soft reboot (or factory reset). The link drops ~500 ms after the ACK. */
    suspend fun reset(factory: Boolean = false) {
        val type = if (factory) BleProtoDefs.RESET_FACTORY else BleProtoDefs.RESET_REBOOT
        command(Op.SYS_RESET, byteArrayOf(type.toByte()) + BleProtoDefs.SAFETY_KEY)
    }

    /**
     * Enable or disable one real-time sensor stream (STREAM_ENABLE 0x17).
     * The device allows a single stream at a time and answers BUSY while a
     * LOG_* transaction is running.
     */
    suspend fun setStreamEnable(objectId: Int, attrId: Int, enable: Boolean) {
        val state = if (enable) BleProtoDefs.STREAM_STATE_ENABLE else BleProtoDefs.STREAM_STATE_DISABLE
        command(
            Op.STREAM_ENABLE,
            byteArrayOf(objectId.toByte(), attrId.toByte(), state.toByte()),
        )
    }

    // ---------------------------------------------------------------------
    // LOG (FCB dump) commands
    // ---------------------------------------------------------------------

    /** Number of records after the device's collection cursor. */
    suspend fun getLogCount(): Long =
        requestOk(Op.LOG_COUNT, timeoutMs = COUNT_TIMEOUT_MS, minLength = 4).u32(0)

    /**
     * Erase every record stored on the device. OK only means "accepted": the
     * erase takes minutes in the background, during which LOG_COUNT and
     * LOG_COLLECT answer BUSY.
     */
    suspend fun clearLog() {
        command(Op.LOG_CLEAR, BleProtoDefs.SAFETY_KEY, CLEAR_TIMEOUT_MS)
    }

    /**
     * Run one LOG_COLLECT transfer and verify it against the device summary
     * (count / total bytes / CRC-16). Returns an empty result when the device
     * has nothing to collect.
     *
     * On any failure or cancellation the transfer is aborted with
     * LOG_COMMIT[0], which leaves the device cursor untouched.
     *
     * @param requestedCount upper bound, or [BleProtoDefs.COLLECT_ALL].
     * @param onProgress called with the number of records received so far.
     */
    suspend fun collectLog(
        requestedCount: Long = BleProtoDefs.COLLECT_ALL,
        onProgress: (received: Int) -> Unit = {},
    ): CollectResult = collectMutex.withLock {
        require(requestedCount in 1..BleProtoDefs.COLLECT_ALL) { "requestedCount 无效" }
        if (mtu < BleProtoDefs.MIN_ATT_MTU) {
            throw ProtoDataException(
                "BLE MTU 太小：当前 $mtu，设备要求至少 ${BleProtoDefs.MIN_ATT_MTU}"
            )
        }

        val current = CollectSession(nextReqId())
        session = current
        // Until proven otherwise the device may be streaming: abort on exit.
        var abortOnExit = true
        try {
            val ack = request(
                Op.LOG_COLLECT, le32(requestedCount), COLLECT_ACK_TIMEOUT_MS, current.reqId,
            )
            if (ack.status == Status.NO_DATA) {
                abortOnExit = false
                return@withLock CollectResult(emptyList(), 0)
            }
            if (!ack.isOk) {
                abortOnExit = false
                throw ProtoStatusException(Op.LOG_COLLECT, ack.status)
            }

            while (true) {
                val signal = withTimeoutOrNull(STREAM_INACTIVITY_TIMEOUT_MS) {
                    current.signals.receive()
                } ?: throw ProtoDataException(
                    "等待设备数据超时（${STREAM_INACTIVITY_TIMEOUT_MS / 1000} 秒无数据），" +
                        "已接收 ${current.receivedCount} 条"
                )
                when (signal) {
                    is Signal.Progress -> onProgress(signal.received)
                    is Signal.Failure -> throw signal.error
                    is Signal.Summary -> {
                        verifySummary(current, signal)
                        if (current.lostFrames > 0) {
                            Timber.w("LOG_COLLECT completed with %d seq gap(s)", current.lostFrames)
                        }
                        abortOnExit = false
                        return@withLock CollectResult(current.records, current.lostFrames)
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        } finally {
            session = null
            if (abortOnExit) cancelCollectQuietly()
        }
    }

    /**
     * Finish the transaction started by [collectLog]. Pass the collected
     * count to advance the device cursor, or 0 to keep the records on the
     * device (they will be returned again by the next collect).
     */
    suspend fun commitLog(count: Int) {
        command(Op.LOG_COMMIT, le32(count.toLong()), COMMIT_TIMEOUT_MS)
    }

    private fun verifySummary(current: CollectSession, summary: Signal.Summary) {
        if (summary.status != Status.OK) throw ProtoStatusException(Op.LOG_COLLECT, summary.status)
        if (summary.data.size < BleProtoDefs.SUMMARY_LENGTH) {
            throw ProtoDataException("LOG_COLLECT 汇总长度错误：${summary.data.size}")
        }
        val count = summary.data.u32(0)
        val bytes = summary.data.u32(4)
        val crc = summary.data.u16(8)
        if (count != current.records.size.toLong()) {
            throw ProtoDataException("条数不一致：收到 ${current.records.size}，设备报告 $count")
        }
        if (bytes != current.totalBytes) {
            throw ProtoDataException("字节数不一致：收到 ${current.totalBytes}，设备报告 $bytes")
        }
        if (crc != current.crc) {
            throw ProtoDataException(
                "CRC 不一致：本地 0x%04x，设备 0x%04x".format(current.crc, crc)
            )
        }
    }

    private suspend fun cancelCollectQuietly() {
        if (closed) return
        withContext(NonCancellable) {
            runCatching { request(Op.LOG_COMMIT, le32(0), CANCEL_TIMEOUT_MS) }
                .onFailure { Timber.w(it, "LOG_COMMIT[0] cancel failed") }
        }
    }

    // ---------------------------------------------------------------------
    // Request / response plumbing
    // ---------------------------------------------------------------------

    /** Send a command that answers with a bare status. */
    private suspend fun command(
        opcode: Int,
        payload: ByteArray = EMPTY,
        timeoutMs: Long = SYS_TIMEOUT_MS,
    ) {
        val response = request(opcode, payload, timeoutMs)
        if (!response.isOk) throw ProtoStatusException(opcode, response.status)
    }

    /** Send a command and return its response data, at least [minLength] bytes. */
    private suspend fun requestOk(
        opcode: Int,
        payload: ByteArray = EMPTY,
        timeoutMs: Long = SYS_TIMEOUT_MS,
        minLength: Int = 0,
    ): ByteArray {
        val response = request(opcode, payload, timeoutMs)
        if (!response.isOk) throw ProtoStatusException(opcode, response.status)
        if (response.data.size < minLength) {
            throw ProtoDataException("${Op.name(opcode)} 响应长度错误：${response.data.size}")
        }
        return response.data
    }

    /** Send one command and wait for its ACK. Any status is returned as-is. */
    suspend fun request(
        opcode: Int,
        payload: ByteArray = EMPTY,
        timeoutMs: Long = SYS_TIMEOUT_MS,
        reqId: Int = nextReqId(),
    ): Response = requestMutex.withLock {
        if (closed) throw ProtoDisconnectedException()
        val entry = Pending(opcode, reqId)
        pending = entry
        try {
            Timber.d("TX %s req=%d payload=[%s]", Op.name(opcode), reqId, payload.toHex())
            channel.writeControlPoint(byteArrayOf(opcode.toByte(), reqId.toByte()) + payload)
            try {
                withTimeout(timeoutMs) { entry.result.await() }
            } catch (_: TimeoutCancellationException) {
                throw ProtoTimeoutException(opcode)
            }
        } finally {
            pending = null
        }
    }

    @Synchronized
    private fun nextReqId(): Int {
        reqIdCounter = (reqIdCounter + 1) and 0xFF
        if (reqIdCounter == 0) reqIdCounter = 1
        return reqIdCounter
    }

    private fun onControlPoint(frame: ByteArray) {
        if (frame.size < BleProtoDefs.CP_HEADER_LENGTH) {
            Timber.w("Control Point frame too short: %d", frame.size)
            return
        }
        val opcode = frame.u8(0)
        val reqId = frame.u8(1)
        val status = frame.u8(2)
        val data = frame.copyOfRange(BleProtoDefs.CP_HEADER_LENGTH, frame.size)
        Timber.d(
            "RX %s req=%d status=%s len=%d",
            Op.name(opcode), reqId, Status.name(status), data.size,
        )

        // The LOG_COLLECT summary shares opcode/req_id with the start ACK.
        // Once the start ACK has been completed, or whenever the 10-byte
        // summary body arrives, route it to the active session.
        val current = session
        val entry = pending
        val waitingForThisAck = entry != null && !entry.result.isCompleted &&
            entry.opcode == opcode && entry.reqId == reqId
        if (current != null && opcode == Op.LOG_COLLECT && reqId == current.reqId &&
            (data.size == BleProtoDefs.SUMMARY_LENGTH || !waitingForThisAck)
        ) {
            current.signals.trySend(Signal.Summary(status, data))
            return
        }

        if (waitingForThisAck) {
            entry.result.complete(Response(status, data))
            return
        }
        Timber.w("Unmatched response opcode=0x%02X req=%d", opcode, reqId)
    }

    private fun onStreamChunk(chunk: ByteArray) {
        // Real-time sensor stream chunks use stream_id=0x01 and are independent
        // of any LOG_COLLECT session.
        if (chunk.isNotEmpty() && chunk.u8(0) == BleProtoDefs.STREAM_SENSOR) {
            parseSensorChunk(chunk)
            return
        }
        val current = session ?: return
        if (current.failed) return
        try {
            parseChunk(current, chunk)
            current.receivedCount = current.records.size
            current.signals.trySend(Signal.Progress(current.receivedCount))
        } catch (e: ProtoDataException) {
            current.failed = true
            current.signals.trySend(Signal.Failure(e))
        }
    }

    /**
     * Sensor chunk: [stream_id=0x01][object][attr][len][value]... One whole
     * record per notify; still looped to tolerate multiple records.
     */
    private fun parseSensorChunk(chunk: ByteArray) {
        val listener = streamListener ?: return
        var offset = 1
        while (offset < chunk.size) {
            val remain = chunk.size - offset
            if (remain < 3) {
                listener.onStreamParseError("实时流记录头不完整：剩余 $remain 字节")
                return
            }
            val objectId = chunk.u8(offset)
            val attrId = chunk.u8(offset + 1)
            val len = chunk.u8(offset + 2)
            if (remain - 3 < len) {
                listener.onStreamParseError("实时流记录被截断：需要 ${len + 3}，剩余 $remain")
                return
            }
            val value = chunk.copyOfRange(offset + 3, offset + 3 + len)
            val raw = chunk.copyOfRange(offset, offset + 3 + len)
            listener.onStreamRecord(objectId, attrId, value, raw)
            offset += 3 + len
        }
    }

    private fun parseChunk(current: CollectSession, chunk: ByteArray) {
        if (chunk.size < BleProtoDefs.CHUNK_HEADER_LENGTH) {
            throw ProtoDataException("数据块过短：${chunk.size} 字节")
        }
        if (chunk.u8(0) != BleProtoDefs.STREAM_FIFO_LOG) {
            Timber.d("Ignoring stream_id=0x%02X", chunk.u8(0))
            return
        }

        val seq = chunk.u16(1)
        if (!current.seqSeen) {
            current.seqSeen = true
            current.lostFrames += seq
        } else {
            val expected = (current.lastSeq + 1) and 0xFFFF
            if (seq != expected) {
                current.lostFrames += (seq - expected) and 0xFFFF
                Timber.w("Stream seq gap: expected %d, got %d", expected, seq)
            }
        }
        current.lastSeq = seq

        var offset = BleProtoDefs.CHUNK_HEADER_LENGTH
        while (offset < chunk.size) {
            val remain = chunk.size - offset
            if (remain < FcbRecord.RECORD_HEADER_LENGTH) {
                throw ProtoDataException("数据块尾部记录头不完整：$remain 字节")
            }
            val len = chunk.u8(offset + 8)
            if (len != FcbRecord.VALUE_LENGTH) {
                throw ProtoDataException("记录 len 错误：$len")
            }
            if (remain < FcbRecord.RECORD_LENGTH) {
                throw ProtoDataException(
                    "记录被截断：需要 ${FcbRecord.RECORD_LENGTH}，剩余 $remain"
                )
            }
            val objectId = chunk.u8(offset)
            val attrId = chunk.u8(offset + 1)
            if (objectId != FcbRecord.OBJECT_ID || attrId != FcbRecord.ATTR_ID) {
                throw ProtoDataException(
                    "记录 object/attr 不匹配：0x%02x/0x%02x".format(objectId, attrId)
                )
            }

            // CRC and byte count cover the record exactly as sent on the wire.
            current.crc = Crc16Kermit.update(current.crc, chunk, offset, FcbRecord.RECORD_LENGTH)
            current.totalBytes += FcbRecord.RECORD_LENGTH

            val record = chunk.copyOfRange(offset, offset + FcbRecord.RECORD_LENGTH)
            record.putLe32(2, BleProtoDefs.wireToUnix(record.u32(2)))
            current.records.add(record)
            offset += FcbRecord.RECORD_LENGTH
        }
    }

    companion object {
        private val EMPTY = ByteArray(0)
        const val SYS_TIMEOUT_MS = 5_000L
        const val COUNT_TIMEOUT_MS = 30_000L
        const val COLLECT_ACK_TIMEOUT_MS = 30_000L
        const val STREAM_INACTIVITY_TIMEOUT_MS = 15_000L
        const val COMMIT_TIMEOUT_MS = 5_000L
        const val CANCEL_TIMEOUT_MS = 3_000L
        const val CLEAR_TIMEOUT_MS = 5_000L

        /** Printable ASCII without spaces, at most 14 characters. */
        fun isValidSerial(serial: String): Boolean =
            serial.length in 1..BleProtoDefs.SERIAL_LENGTH && serial.all { it.code in 0x21..0x7E }
    }
}
