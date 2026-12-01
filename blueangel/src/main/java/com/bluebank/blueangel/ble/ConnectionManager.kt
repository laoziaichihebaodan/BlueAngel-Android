package com.bluebank.blueangel.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.SharedPreferences
import com.bluebank.blueangel.ble.proto.BleProtoClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/**
 * Owns the single BLE link to the glasses and the protocol client on top.
 *
 * UI observes [state]; features use [client] (non-null only while READY).
 * The glasses accept one central connection, so OTA must borrow the link
 * with [releaseForOta] / [reconnect].
 */
@Singleton
class ConnectionManager @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    enum class State { DISCONNECTED, CONNECTING, READY }

    /** The device the user picked; kept after a disconnect so it can be reconnected. */
    data class Target(val address: String, val name: String?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(State.DISCONNECTED)
    val state: StateFlow<State> = _state

    private val _client = MutableStateFlow<BleProtoClient?>(null)
    val clientFlow: StateFlow<BleProtoClient?> = _client
    val client: BleProtoClient? get() = _client.value

    private val _target = MutableStateFlow(loadTarget())
    val target: StateFlow<Target?> = _target

    /** Why the last connection attempt ended, for display. */
    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError

    private var connectionJob: Job? = null

    @SuppressLint("MissingPermission")
    @Synchronized
    fun connect(device: BluetoothDevice, name: String? = null) {
        val previous = connectionJob
        val target = Target(device.address, name ?: runCatching { device.name }.getOrNull())
        _target.value = target
        prefs.edit()
            .putString(KEY_LAST_ADDRESS, target.address)
            .putString(KEY_LAST_NAME, target.name)
            .apply()
        _lastError.value = null
        _state.value = State.CONNECTING
        val job = scope.launch(start = CoroutineStart.LAZY) {
            previous?.cancelAndJoin()
            runConnection(device)
        }
        connectionJob = job
        job.start()
    }

    /** Reconnect to the remembered device. Returns false when there is none. */
    fun reconnect(): Boolean {
        val target = _target.value ?: return false
        val adapter = bluetoothAdapter() ?: return false
        if (!BluetoothAdapter.checkBluetoothAddress(target.address)) return false
        connect(adapter.getRemoteDevice(target.address), target.name)
        return true
    }

    @Synchronized
    fun disconnect() {
        connectionJob?.cancel()
        connectionJob = null
        _client.value?.close()
        _client.value = null
        _lastError.value = null
        _state.value = State.DISCONNECTED
    }

    /**
     * Drop the protocol link so the SMP transport can connect, and wait until
     * it is really closed. Returns the device to upgrade, or null.
     */
    suspend fun releaseForOta(): BluetoothDevice? {
        val target = _target.value ?: return null
        val job = synchronized(this) { connectionJob.also { connectionJob = null } }
        job?.cancelAndJoin()
        _client.value = null
        _state.value = State.DISCONNECTED
        delay(LINK_RELEASE_DELAY_MS)
        return bluetoothAdapter()?.getRemoteDevice(target.address)
    }

    private suspend fun runConnection(device: BluetoothDevice) {
        val myJob = coroutineContext[Job]
        var failures = 0
        var everReady = false
        while (coroutineContext.isActive) {
            _state.value = State.CONNECTING
            val channel = BleProtoChannel(context, device)
            var protoClient: BleProtoClient? = null
            try {
                channel.connect()
                protoClient = BleProtoClient(channel, scope)
                _client.value = protoClient
                _lastError.value = null
                _state.value = State.READY
                failures = 0
                everReady = true
                val reason = channel.awaitDisconnect()
                Timber.w("Link lost (reason=%d)", reason)
                _lastError.value = "连接已断开"
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.e(t, "connect failed")
                _lastError.value = t.message ?: "连接失败"
            } finally {
                withContext(NonCancellable) {
                    protoClient?.close()
                    if (_client.value === protoClient) _client.value = null
                    channel.closeAndAwait()
                }
            }
            // A device that never answered is not worth a long retry loop.
            val limit = if (everReady) MAX_RECONNECT_ATTEMPTS else MAX_FIRST_CONNECT_RETRIES
            if (++failures > limit) break
            _state.value = State.CONNECTING
            delay(RECONNECT_DELAY_MS)
        }
        synchronized(this) {
            if (connectionJob === myJob) {
                connectionJob = null
                _state.value = State.DISCONNECTED
            }
        }
    }

    private fun loadTarget(): Target? {
        val address = prefs.getString(KEY_LAST_ADDRESS, null) ?: return null
        return Target(address, prefs.getString(KEY_LAST_NAME, null))
    }

    private fun bluetoothAdapter(): BluetoothAdapter? =
        (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private companion object {
        const val PREFS_NAME = "connection"
        const val KEY_LAST_ADDRESS = "last_device_address"
        const val KEY_LAST_NAME = "last_device_name"
        const val RECONNECT_DELAY_MS = 2_000L
        const val MAX_RECONNECT_ATTEMPTS = 5
        const val MAX_FIRST_CONNECT_RETRIES = 1
        const val LINK_RELEASE_DELAY_MS = 600L
    }
}
