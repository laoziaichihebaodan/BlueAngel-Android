package com.bluebank.blueangel.ble.proto

import kotlinx.coroutines.channels.ReceiveChannel

/** One frame received from the device, in arrival order. */
sealed interface ProtoEvent {
    /** Indication on the Control Point: [opcode][req_id][status][data...]. */
    class ControlPoint(val frame: ByteArray) : ProtoEvent

    /** Notification on the Data Stream: [stream_id][seq:2][records...]. */
    class Stream(val chunk: ByteArray) : ProtoEvent
}

/**
 * Raw FE50 transport. A single ordered [incoming] queue is used for both
 * characteristics so the LOG_COLLECT summary indication is always processed
 * after the stream chunks that preceded it.
 */
interface ProtoChannel {
    val incoming: ReceiveChannel<ProtoEvent>
    val mtu: Int
    suspend fun writeControlPoint(frame: ByteArray)
}

open class ProtoException(message: String) : Exception(message)

/** The device answered with a non-OK status. */
class ProtoStatusException(val opcode: Int, val status: Int) : ProtoException(
    BleProtoDefs.Status.describe(status)
)

class ProtoTimeoutException(val opcode: Int) : ProtoException(
    "${BleProtoDefs.Op.name(opcode)} 响应超时"
)

class ProtoDisconnectedException(message: String = "蓝牙连接已断开") : ProtoException(message)

/** Malformed or inconsistent data from the device. */
class ProtoDataException(message: String) : ProtoException(message)
