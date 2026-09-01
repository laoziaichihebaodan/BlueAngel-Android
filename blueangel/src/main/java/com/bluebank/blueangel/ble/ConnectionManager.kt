package com.bluebank.blueangel.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.Context
import android.content.SharedPreferences
import com.bluebank.blueangel.ble.sel.MockSelChannel
import com.bluebank.blueangel.ble.sel.SelChannel
import com.bluebank.blueangel.ble.sel.SelDisconnectedException
import com.bluebank.blueangel.ble.sel.SelProtocol
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the BLE connection lifecycle and the SEL protocol stack.
 *
 * UI observes [state]; repositories use [protocol] only when state is READY.
 */
@Singleton
class ConnectionManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    enum class State { DISCONNECTED, CONNECTING, BONDING, READY }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(State.DISCONNECTED)
    val state: StateFlow<State> = _state

    private val _protocol = MutableStateFlow<SelProtocol?>(null)
    val protocolFlow: StateFlow<SelProtocol?> = _protocol
    val protocol: SelProtocol? get() = _protocol.value

    var connectedDevice: BluetoothDevice? = null
        private set

    private var channel: SelChannel? = null
    private var disconnectMonitor: Job? = null
    private var autoReconnect = true

    /** Connect to a real device, or attach the mock stack when [useMock] is true. */
    fun connect(device: BluetoothDevice?, useMock: Boolean = false) {
        if (_state.value != State.DISCONNECTED) return
        scope.launch { connectInternal(device, useMock) }
    }

    @SuppressLint("MissingPermission")
    private suspend fun connectInternal(device: BluetoothDevice?, useMock: Boolean) {
        _state.value = State.CONNECTING
        try {
            if (useMock || device == null) {
                attachProtocol(MockSelChannel(), null)
                return
            }

            if (!BondingHelper.isBonded(device)) {
                _state.value = State.BONDING
                val bonded = BondingHelper.bond(context, device)
                if (!bonded) throw SelDisconnectedException("配对失败或已取消")
            }

            _state.value = State.CONNECTING
            val bleChannel = BleSelChannel(context, device)
            channel = bleChannel
            monitorDisconnects(bleChannel, device)
            bleChannel.connect()
            attachProtocol(bleChannel, device)
        } catch (t: Throwable) {
            Timber.e(t, "connect failed")
            disconnect()
        }
    }

    private fun monitorDisconnects(channel: BleSelChannel, device: BluetoothDevice) {
        disconnectMonitor?.cancel()
        disconnectMonitor = scope.launch {
            channel.disconnected.collect { reason ->
                Timber.w("Disconnected (reason=%d)", reason)
                protocol?.close()
                _protocol.value = null
                if (autoReconnect && connectedDevice != null) {
                    _state.value = State.CONNECTING
                    delay(RECONNECT_DELAY_MS)
                    try {
                        channel.connect()
                        attachProtocol(channel, device)
                    } catch (t: Throwable) {
                        Timber.e(t, "auto-reconnect failed")
                        disconnect()
                    }
                } else {
                    disconnect()
                }
            }
        }
    }

    private fun attachProtocol(channel: SelChannel, device: BluetoothDevice?) {
        protocol?.close()
        val proto = SelProtocol(channel, scope)
        proto.start()
        _protocol.value = proto
        connectedDevice = device
        device?.let {
            prefs.edit().putString(KEY_LAST_ADDRESS, it.address).apply()
        }
        _state.value = State.READY
    }

    fun connectBonded(address: String): Boolean {
        val device = GlassesScanner(context).bondedDevice(address) ?: return false
        connect(device)
        return true
    }

    fun reconnectLast(): Boolean {
        val address = prefs.getString(KEY_LAST_ADDRESS, null) ?: return false
        return connectBonded(address)
    }

    fun disconnect() {
        autoReconnect = false
        disconnectMonitor?.cancel()
        disconnectMonitor = null
        protocol?.close()
        _protocol.value = null
        channel?.close()
        channel = null
        connectedDevice = null
        _state.value = State.DISCONNECTED
        autoReconnect = true
    }

    /** Development helper: simulate a high UV exposure notification in mock mode. */
    fun simulateUvAlert() {
        val mock = channel as? MockSelChannel ?: return
        scope.launch { mock.emitUvHighAlert() }
    }

    /** Development helper: simulate a device error notification in mock mode. */
    fun simulateDeviceError() {
        val mock = channel as? MockSelChannel ?: return
        scope.launch { mock.emitDeviceError() }
    }

    companion object {
        private const val PREFS_NAME = "connection"
        private const val KEY_LAST_ADDRESS = "last_device_address"
        private const val RECONNECT_DELAY_MS = 2_000L
    }
}
