package com.bluebank.blueangel.device

import android.os.SystemClock
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.proto.BleProtoClient
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.ble.proto.ProtoDisconnectedException
import com.bluebank.blueangel.ble.proto.ProtoStatusException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Device information read through the SYS_* commands. Loaded automatically
 * each time the link becomes ready and cleared when it drops.
 */
@Singleton
class DeviceInfoRepository @Inject constructor(
    private val connectionManager: ConnectionManager,
) {

    /**
     * Device clock captured against the monotonic clock of the phone, so the
     * UI can show a running device time without polling.
     */
    data class Clock(val deviceUnixSeconds: Long, val readAtElapsedMs: Long) {
        val isSynced: Boolean get() = BleProtoDefs.isTimeSynced(deviceUnixSeconds)

        fun nowUnixSeconds(): Long =
            deviceUnixSeconds + (SystemClock.elapsedRealtime() - readAtElapsedMs) / 1000

        /** Device time minus phone time, in seconds. */
        fun driftSeconds(): Long = nowUnixSeconds() - System.currentTimeMillis() / 1000
    }

    data class DeviceInfo(
        val firmwareVersion: String? = null,
        val hardwareStage: Int? = null,
        val serialNumber: String? = null,
        val protocolVersion: String? = null,
        /** Null when the firmware does not implement SYS_MODE_GET. */
        val mode: Int? = null,
        val mtu: Int? = null,
        val clock: Clock? = null,
        val loading: Boolean = false,
        val loaded: Boolean = false,
        /** One summary line naming the fields that failed to load. */
        val error: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val refreshMutex = Mutex()
    private var refreshJob: Job? = null

    private val _info = MutableStateFlow(DeviceInfo())
    val info: StateFlow<DeviceInfo> = _info

    init {
        scope.launch {
            connectionManager.clientFlow.collect { client ->
                refreshJob?.cancel()
                if (client == null) {
                    _info.value = DeviceInfo()
                } else {
                    refreshJob = launch { refresh() }
                }
            }
        }
    }

    /** Read every field; one failing command does not stop the others. */
    suspend fun refresh() = refreshMutex.withLock {
        val client = connectionManager.client ?: return@withLock
        val failed = mutableListOf<String>()
        _info.update { it.copy(loading = true, error = null) }
        try {
            read("固件版本", failed, { client.getFirmwareVersion() }) { v ->
                updateIfCurrent(client) { it.copy(firmwareVersion = v.toString()) }
            }
            read("硬件版本", failed, { client.getHardwareStage() }) { v ->
                updateIfCurrent(client) { it.copy(hardwareStage = v) }
            }
            read("序列号", failed, { client.getSerialNumber() }) { v ->
                updateIfCurrent(client) { it.copy(serialNumber = v) }
            }
            read("协议版本", failed, { client.getProtocolVersion() }) { v ->
                updateIfCurrent(client) { it.copy(protocolVersion = v.toString()) }
            }
            read("设备时间", failed, { readClock(client) }) { v ->
                updateIfCurrent(client) { it.copy(clock = v) }
            }
            readMode(client)
            updateIfCurrent(client) { it.copy(mtu = client.mtu) }
        } finally {
            updateIfCurrent(client) {
                it.copy(
                    loading = false,
                    loaded = true,
                    error = failed.takeIf { f -> f.isNotEmpty() }
                        ?.joinToString("、", postfix = " 读取失败"),
                )
            }
        }
    }

    private fun updateIfCurrent(client: BleProtoClient, transform: (DeviceInfo) -> DeviceInfo) {
        if (connectionManager.client === client) {
            _info.update(transform)
        }
    }

    /** Set the device clock to the current phone time and read it back. */
    suspend fun syncTime() {
        val client = requireClient()
        client.setDateTime(System.currentTimeMillis() / 1000)
        val clock = readClock(client)
        _info.update { it.copy(clock = clock) }
    }

    /** Reboot, or wipe the device settings and reboot. The link drops right after. */
    suspend fun reset(factory: Boolean) {
        requireClient().reset(factory)
    }

    /** Write the customer serial number and read it back. */
    suspend fun writeSerialNumber(serial: String) {
        val client = requireClient()
        client.setSerialNumber(serial)
        val stored = client.getSerialNumber()
        _info.update { it.copy(serialNumber = stored) }
    }

    /**
     * Switch the operating mode. Shipping mode powers the device off, so
     * we disconnect cleanly instead of letting ConnectionManager auto-reconnect.
     */
    suspend fun setMode(mode: Int) {
        val client = requireClient()
        client.setMode(mode)
        if (mode == BleProtoDefs.MODE_SHIPPING) {
            delay(SHIPPING_DISCONNECT_DELAY_MS)
            connectionManager.disconnect()
        } else {
            try {
                val current = client.getMode()
                updateIfCurrent(client) { it.copy(mode = current) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ProtoStatusException) {
                Timber.i("SYS_MODE_GET unavailable after SYS_MODE_SET: %s", e.message)
                updateIfCurrent(client) { it.copy(mode = mode) }
            }
        }
    }

    private fun requireClient(): BleProtoClient =
        connectionManager.client ?: throw ProtoDisconnectedException("设备未连接")

    private suspend fun readClock(client: BleProtoClient): Clock {
        val time = client.getDateTime()
        return Clock(time.unixSeconds, SystemClock.elapsedRealtime())
    }

    /** SYS_MODE_GET is optional: current firmware answers NOT_IMPLEMENTED. */
    private suspend fun readMode(client: BleProtoClient) {
        try {
            val mode = client.getMode()
            updateIfCurrent(client) { it.copy(mode = mode) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProtoStatusException) {
            Timber.i("SYS_MODE_GET unavailable: %s", e.message)
        } catch (t: Throwable) {
            Timber.w(t, "SYS_MODE_GET failed")
        }
    }

    private companion object {
        const val SHIPPING_DISCONNECT_DELAY_MS = 150L
    }

    private suspend fun <T> read(
        name: String,
        failed: MutableList<String>,
        block: suspend () -> T,
        onSuccess: (T) -> Unit,
    ) {
        try {
            onSuccess(block())
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "read %s failed", name)
            failed.add(name)
        }
    }
}
