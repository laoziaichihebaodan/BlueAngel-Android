package com.bluebank.blueangel.device

import android.os.SystemClock
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.proto.BleProtoClient
import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.ble.proto.ProtoDisconnectedException
import com.bluebank.blueangel.ble.proto.ProtoStatusException
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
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
    private val operationCoordinator: OperationCoordinator,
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

    /** SYS_STATUS_GET bitfield and SYS_LASTERR_GET result with their load state. */
    data class SystemStatus(
        val status: Long? = null,
        val statusLoading: Boolean = false,
        val statusError: String? = null,
        /** Newest alarm id; the device clears it after reading. */
        val lastError: Int? = null,
        val lastErrorLoading: Boolean = false,
        val lastErrorError: String? = null,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val refreshMutex = Mutex()
    private var refreshJob: Job? = null

    private val _info = MutableStateFlow(DeviceInfo())
    val info: StateFlow<DeviceInfo> = _info

    private val _sysStatus = MutableStateFlow(SystemStatus())
    val sysStatus: StateFlow<SystemStatus> = _sysStatus

    init {
        scope.launch {
            connectionManager.clientFlow.collect { client ->
                refreshJob?.cancel()
                if (client == null) {
                    // The link dropped after a factory reset (device rebooted):
                    // the device-side erase is over and commands are accepted again.
                    operationCoordinator.finish(Operation.FACTORY)
                    _info.value = DeviceInfo()
                    _sysStatus.value = SystemStatus()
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
            readStatus(client)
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

    private fun updateStatusIfCurrent(
        client: BleProtoClient,
        transform: (SystemStatus) -> SystemStatus,
    ) {
        if (connectionManager.client === client) {
            _sysStatus.update(transform)
        }
    }

    /** Read SYS_STATUS_GET on demand (refresh button). */
    suspend fun readStatus() {
        val client = connectionManager.client ?: return
        readStatus(client)
    }

    /** Read SYS_LASTERR_GET. The device clears the stored error on read. */
    suspend fun readLastError() {
        val client = connectionManager.client
        if (client == null) {
            _sysStatus.update { it.copy(lastErrorError = "设备未连接", lastErrorLoading = false) }
            return
        }
        _sysStatus.update { it.copy(lastErrorLoading = true, lastErrorError = null) }
        try {
            val id = client.getLastError()
            updateStatusIfCurrent(client) {
                it.copy(lastError = id, lastErrorLoading = false, lastErrorError = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Timber.w(t, "SYS_LASTERR_GET failed")
            updateStatusIfCurrent(client) {
                it.copy(lastErrorLoading = false, lastErrorError = t.message ?: "读取失败")
            }
        }
    }

    private suspend fun readStatus(client: BleProtoClient) {
        updateStatusIfCurrent(client) { it.copy(statusLoading = true, statusError = null) }
        try {
            val status = client.getSysStatus()
            updateStatusIfCurrent(client) {
                it.copy(status = status, statusLoading = false, statusError = null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProtoStatusException) {
            if (e.status == BleProtoDefs.Status.NOT_IMPLEMENTED) {
                // Older firmware without SYS_STATUS_GET: show "--" without an error.
                updateStatusIfCurrent(client) {
                    it.copy(status = null, statusLoading = false, statusError = null)
                }
            } else {
                updateStatusIfCurrent(client) {
                    it.copy(statusLoading = false, statusError = e.message ?: "读取失败")
                }
            }
        } catch (t: Throwable) {
            Timber.w(t, "SYS_STATUS_GET failed")
            updateStatusIfCurrent(client) {
                it.copy(statusLoading = false, statusError = t.message ?: "读取失败")
            }
        }
    }

    /** Set the device clock to the current phone time and read it back. */
    suspend fun syncTime() {
        val client = requireClient()
        client.setDateTime(System.currentTimeMillis() / 1000)
        val clock = readClock(client)
        _info.update { it.copy(clock = clock) }
        // The RTC bit in SYS_STATUS_GET reflects whether the clock was set.
        readStatus(client)
    }

    /** Reboot, or wipe the device settings and reboot. The link drops right after. */
    suspend fun reset(factory: Boolean) {
        requireClient().reset(factory)
    }

    /** Write the customer serial number and read it back. */
    suspend fun writeSerialNumber(serial: String) {
        val client = requireClient()
        try {
            client.setSerialNumber(serial)
        } catch (e: ProtoStatusException) {
            if (e.status == BleProtoDefs.Status.INVALID_STATE) {
                throw IllegalStateException("请先切换到开发者模式")
            }
            throw e
        }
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
