package com.bluebank.blueangel.ble

import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.content.Context
import com.bluebank.blueangel.ble.sel.SelChannel
import com.bluebank.blueangel.ble.sel.SelDisconnectedException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import no.nordicsemi.android.ble.BleManager
import no.nordicsemi.android.ble.callback.DataReceivedCallback
import timber.log.Timber
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Real [SelChannel] over the SEL GATT service (firmware sel_ble.c).
 *
 * Service:  0000FE41-8E22-4541-9D4C-21EDAE82ED19
 * Write:    00A0FE41-8E22-4541-9D4C-21EDAE82ED19 (host writes CMD LUX frames)
 * Indicate: 00B0FE41-8E22-4541-9D4C-21EDAE82ED19 (device answers ACK/NACK)
 * Notify:   03B0FE41-8E22-4541-9D4C-21EDAE82ED19 (device pushes NOTIFY frames:
 *           sensor records, wear events, counters)
 */
class BleSelChannel(
    context: Context,
    private val device: BluetoothDevice,
) : SelChannel {

    companion object {
        val SEL_SERVICE_UUID: UUID = UUID.fromString("0000FE41-8E22-4541-9D4C-21EDAE82ED19")
        val SEL_WRITE_UUID: UUID = UUID.fromString("00A0FE41-8E22-4541-9D4C-21EDAE82ED19")
        val SEL_INDICATE_UUID: UUID = UUID.fromString("00B0FE41-8E22-4541-9D4C-21EDAE82ED19")
        val SEL_NOTIFY_UUID: UUID = UUID.fromString("03B0FE41-8E22-4541-9D4C-21EDAE82ED19")
        private const val CONNECT_TIMEOUT_MS = 20_000L
        private const val WRITE_TIMEOUT_MS = 5_000L
    }

    private val _incoming = MutableSharedFlow<ByteArray>(extraBufferCapacity = 64)
    override val incoming: Flow<ByteArray> = _incoming

    @Volatile
    override var isConnected: Boolean = false
        private set

    private val _disconnected = MutableSharedFlow<Int>(extraBufferCapacity = 1)
    val disconnected: Flow<Int> = _disconnected

    private var writeCharacteristic: BluetoothGattCharacteristic? = null
    private var indicateCharacteristic: BluetoothGattCharacteristic? = null
    private var notifyCharacteristic: BluetoothGattCharacteristic? = null

    private val manager = object : BleManager(context) {

        override fun isRequiredServiceSupported(gatt: BluetoothGatt): Boolean {
            val service = gatt.getService(SEL_SERVICE_UUID)
            writeCharacteristic = service?.getCharacteristic(SEL_WRITE_UUID)
            indicateCharacteristic = service?.getCharacteristic(SEL_INDICATE_UUID)
            notifyCharacteristic = service?.getCharacteristic(SEL_NOTIFY_UUID)
            val supported = writeCharacteristic != null &&
                indicateCharacteristic != null && notifyCharacteristic != null
            if (!supported) Timber.w("SEL service/characteristics not found")
            return supported
        }

        override fun initialize() {
            // ACK/NACK frames arrive as indications; NOTIFY frames as
            // notifications. Both feed the same incoming stream — SelProtocol
            // dispatches them by frame type.
            val onFrame = DataReceivedCallback { _, data ->
                data.value?.let { _incoming.tryEmit(it) }
            }
            setIndicationCallback(indicateCharacteristic).with(onFrame)
            setNotificationCallback(notifyCharacteristic).with(onFrame)
            enableIndications(indicateCharacteristic).enqueue()
            enableNotifications(notifyCharacteristic).enqueue()
        }

        fun writeFrame(
            characteristic: BluetoothGattCharacteristic,
            data: ByteArray,
            onDone: () -> Unit,
            onFail: (Int) -> Unit,
        ) {
            writeCharacteristic(
                characteristic,
                data,
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
            ).done { onDone() }
                .fail { _, status -> onFail(status) }
                .enqueue()
        }

        override fun onServicesInvalidated() {
            writeCharacteristic = null
            indicateCharacteristic = null
            notifyCharacteristic = null
        }
    }

    init {
        manager.setConnectionObserver(object : no.nordicsemi.android.ble.observer.ConnectionObserver {
            override fun onDeviceConnecting(device: BluetoothDevice) = Unit
            override fun onDeviceConnected(device: BluetoothDevice) = Unit

            override fun onDeviceFailedToConnect(device: BluetoothDevice, reason: Int) {
                isConnected = false
                _disconnected.tryEmit(reason)
            }

            override fun onDeviceReady(device: BluetoothDevice) {
                isConnected = true
            }

            override fun onDeviceDisconnecting(device: BluetoothDevice) = Unit

            override fun onDeviceDisconnected(device: BluetoothDevice, reason: Int) {
                isConnected = false
                _disconnected.tryEmit(reason)
            }
        })
    }

    /** Connect and wait until service discovery + SEL indication/notification setup finish. */
    suspend fun connect(useAutoConnect: Boolean = false) {
        withTimeout(CONNECT_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val completed = AtomicBoolean(false)
                manager.connect(device)
                    .useAutoConnect(useAutoConnect)
                    .retry(if (useAutoConnect) 0 else 3, 100)
                    .done {
                        if (completed.compareAndSet(false, true) && continuation.isActive) {
                            continuation.resume(Unit)
                        }
                    }
                    .fail { _, status ->
                        if (completed.compareAndSet(false, true) && continuation.isActive) {
                            continuation.resumeWithException(
                                SelDisconnectedException("连接失败，GATT status=$status")
                            )
                        }
                    }
                    .enqueue()
            }
        }
    }

    fun disconnect() {
        manager.disconnect().enqueue()
    }

    override suspend fun write(frame: ByteArray) {
        val characteristic = writeCharacteristic ?: throw SelDisconnectedException("SEL 写特征不可用")
        if (!isConnected) throw SelDisconnectedException()

        withTimeout(WRITE_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val completed = AtomicBoolean(false)
                manager.writeFrame(
                    characteristic,
                    frame,
                    onDone = {
                        if (completed.compareAndSet(false, true) && continuation.isActive) {
                            continuation.resume(Unit)
                        }
                    },
                    onFail = { status ->
                        if (completed.compareAndSet(false, true) && continuation.isActive) {
                            continuation.resumeWithException(
                                SelDisconnectedException("SEL 写入失败，GATT status=$status")
                            )
                        }
                    },
                )
            }
        }
    }

    override fun close() {
        disconnect()
    }
}
