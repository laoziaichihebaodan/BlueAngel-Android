package com.bluebank.blueangel.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.ble.proto.ProtoChannel
import com.bluebank.blueangel.ble.proto.ProtoDisconnectedException
import com.bluebank.blueangel.ble.proto.ProtoEvent
import com.bluebank.blueangel.ble.proto.ProtoException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import no.nordicsemi.android.ble.BleManager
import no.nordicsemi.android.ble.observer.ConnectionObserver
import timber.log.Timber
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * [ProtoChannel] over the FE50 GATT service (firmware ble_proto.c).
 *
 *   Control Point 00A1FE50-…: Write + Indicate
 *   Data Stream   00B1FE50-…: Notify
 *
 * One instance serves exactly one connection; create a new one to reconnect.
 */
class BleProtoChannel(
    context: Context,
    private val device: BluetoothDevice,
) : ProtoChannel {

    private val events = Channel<ProtoEvent>(Channel.UNLIMITED)
    override val incoming: ReceiveChannel<ProtoEvent> = events

    private val linkLost = CompletableDeferred<Int>()

    @Volatile private var ready = false
    private var controlPoint: BluetoothGattCharacteristic? = null
    private var dataStream: BluetoothGattCharacteristic? = null

    private val manager = object : BleManager(context) {

        override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
            val service = gatt.getService(BleProtoDefs.SERVICE_UUID)
            controlPoint = service?.getCharacteristic(BleProtoDefs.CONTROL_POINT_UUID)
            dataStream = service?.getCharacteristic(BleProtoDefs.DATA_STREAM_UUID)
            val supported = controlPoint != null && dataStream != null
            if (!supported) Timber.w("FE50 service/characteristics not found")
            return supported
        }

        override fun initialize() {
            // LOG_COLLECT needs ATT MTU >= 147; ask for the firmware maximum.
            requestMtu(BleProtoDefs.PREFERRED_ATT_MTU)
                .fail { _, status -> Timber.w("MTU request failed (status=%d)", status) }
                .enqueue()
            setIndicationCallback(controlPoint).with { _, data ->
                data.value?.let { events.trySend(ProtoEvent.ControlPoint(it)) }
            }
            setNotificationCallback(dataStream).with { _, data ->
                data.value?.let { events.trySend(ProtoEvent.Stream(it)) }
            }
            enableIndications(controlPoint)
                .fail { _, status ->
                    Timber.e("enableIndications failed (status=%d), disconnecting", status)
                    disconnect().enqueue()
                }
                .enqueue()
            enableNotifications(dataStream)
                .fail { _, status ->
                    Timber.e("enableNotifications failed (status=%d), disconnecting", status)
                    disconnect().enqueue()
                }
                .enqueue()
        }

        override fun onServicesInvalidated() {
            controlPoint = null
            dataStream = null
        }

        fun currentMtu(): Int = mtu

        fun write(data: ByteArray, onDone: () -> Unit, onFail: (Int) -> Unit) {
            writeCharacteristic(controlPoint, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
                .done { onDone() }
                .fail { _, status -> onFail(status) }
                .enqueue()
        }

        fun abortAndDisconnect() {
            cancelQueue()
            disconnect().enqueue()
        }
    }

    init {
        manager.connectionObserver = object : ConnectionObserver {
            override fun onDeviceConnecting(device: BluetoothDevice) = Unit
            override fun onDeviceConnected(device: BluetoothDevice) = Unit
            override fun onDeviceDisconnecting(device: BluetoothDevice) = Unit

            override fun onDeviceReady(device: BluetoothDevice) {
                ready = true
            }

            override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) =
                onLinkLost(reason)

            override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) =
                onLinkLost(reason)
        }
    }

    private fun onLinkLost(reason: Int) {
        ready = false
        linkLost.complete(reason)
        events.close()
    }

    override val mtu: Int get() = manager.currentMtu()

    /** Connect and wait until service discovery, MTU exchange and CCCD setup are done. */
    suspend fun connect() {
        try {
            withTimeout(CONNECT_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    continuation.invokeOnCancellation { close() }
                    manager.connect(device)
                        .useAutoConnect(false)
                        .retry(2, 200)
                        .done { if (continuation.isActive) continuation.resume(Unit) }
                        .fail { _, status ->
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    ProtoDisconnectedException("连接失败（GATT status=$status）")
                                )
                            }
                        }
                        .enqueue()
                }
            }
        } catch (_: TimeoutCancellationException) {
            close()
            throw ProtoDisconnectedException("连接超时")
        }
    }

    /** Suspends until the link drops; returns the ConnectionObserver reason. */
    suspend fun awaitDisconnect(): Int = linkLost.await()

    override suspend fun writeControlPoint(frame: ByteArray) {
        if (!ready) throw ProtoDisconnectedException()
        val limit = mtu - ATT_OVERHEAD
        if (frame.size > limit) {
            throw ProtoDisconnectedException("命令超过当前 MTU：${frame.size} > $limit")
        }
        try {
            withTimeout(WRITE_TIMEOUT_MS) {
                suspendCancellableCoroutine<Unit> { continuation ->
                    manager.write(
                        frame,
                        onDone = { if (continuation.isActive) continuation.resume(Unit) },
                        onFail = { status ->
                            if (continuation.isActive) {
                                continuation.resumeWithException(
                                    ProtoDisconnectedException("写入失败（GATT status=$status）")
                                )
                            }
                        },
                    )
                }
            }
        } catch (_: TimeoutCancellationException) {
            throw ProtoException("写入超时")
        }
    }

    fun close() {
        ready = false
        manager.abortAndDisconnect()
        events.close()
    }

    /** Disconnect and wait briefly for the GATT link to actually close. */
    suspend fun closeAndAwait() {
        val waitForLink = ready || manager.isConnected
        close()
        if (waitForLink) {
            withContext(NonCancellable) {
                withTimeoutOrNull(DISCONNECT_WAIT_TIMEOUT_MS) { linkLost.await() }
            }
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val WRITE_TIMEOUT_MS = 5_000L
        const val DISCONNECT_WAIT_TIMEOUT_MS = 2_000L
        const val ATT_OVERHEAD = 3
    }
}
