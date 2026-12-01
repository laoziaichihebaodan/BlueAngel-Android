package com.bluebank.blueangel.ui.ota

import android.bluetooth.BluetoothGatt
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.device.DeviceInfoRepository
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.operation.OperationCoordinator.Operation
import com.bluebank.blueangel.ota.FirmwarePackage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import no.nordicsemi.android.mcumgr.ble.McuMgrBleTransport
import no.nordicsemi.android.mcumgr.dfu.FirmwareUpgradeCallback
import no.nordicsemi.android.mcumgr.dfu.FirmwareUpgradeController
import no.nordicsemi.android.mcumgr.dfu.mcuboot.FirmwareUpgradeManager
import no.nordicsemi.android.mcumgr.exception.McuMgrException
import timber.log.Timber
import java.io.ByteArrayOutputStream
import javax.inject.Inject

/**
 * OTA through SMP/mcumgr. The glasses accept a single BLE link, so the FE50
 * protocol connection is released before the SMP transport connects and
 * restored when the upgrade ends, whatever the outcome.
 */
@HiltViewModel
class OtaViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connectionManager: ConnectionManager,
    private val operationCoordinator: OperationCoordinator,
    deviceInfoRepository: DeviceInfoRepository,
) : ViewModel() {

    sealed interface OtaState {
        data object Idle : OtaState
        data object Preparing : OtaState
        data class Uploading(val progress: Int, val bytesPerSecond: Long) : OtaState
        data class Paused(val progress: Int) : OtaState
        data object Testing : OtaState
        data object Resetting : OtaState
        data object Confirming : OtaState
        data object Success : OtaState
        data object Cancelled : OtaState
        data class Failed(val error: String) : OtaState

        val isRunning: Boolean
            get() = this is Preparing || this is Uploading || this is Paused ||
                this is Testing || this is Resetting || this is Confirming
    }

    data class SelectedFile(val uri: Uri, val name: String, val size: Long?)

    private val _state = MutableStateFlow<OtaState>(OtaState.Idle)
    val state: StateFlow<OtaState> = _state

    private val _selectedFile = MutableStateFlow<SelectedFile?>(null)
    val selectedFile: StateFlow<SelectedFile?> = _selectedFile

    val connectionState = connectionManager.state
    val deviceInfo = deviceInfoRepository.info
    val activeOperation = operationCoordinator.activeOperation

    private val cleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var transport: McuMgrBleTransport? = null
    private var upgradeManager: FirmwareUpgradeManager? = null
    private var currentProgress = 0
    private var uploadStartedAt = 0L

    fun selectFirmware(uri: Uri) {
        if (_state.value.isRunning) return
        var name = uri.lastPathSegment ?: "firmware"
        var size: Long? = null
        try {
            context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIndex >= 0) cursor.getString(nameIndex)?.let { name = it }
                    if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) size = cursor.getLong(sizeIndex)
                }
            }
        } catch (e: Exception) {
            // Name and size are cosmetic; the upgrade reads the file itself.
            Timber.w(e, "could not query firmware file metadata")
        }
        _selectedFile.value = SelectedFile(uri, name, size)
        _state.value = OtaState.Idle
    }

    fun startOta() {
        if (_state.value.isRunning) return
        val file = _selectedFile.value
        if (file == null) {
            _state.value = OtaState.Failed("请先选择固件包")
            return
        }
        if (connectionManager.state.value != ConnectionManager.State.READY) {
            _state.value = OtaState.Failed("设备未连接")
            return
        }
        if (!operationCoordinator.tryStart(Operation.OTA)) {
            _state.value = OtaState.Failed(
                "设备正忙：${operationCoordinator.activeOperation.value.label}"
            )
            return
        }

        _state.value = OtaState.Preparing
        currentProgress = 0
        viewModelScope.launch(Dispatchers.IO) {
            var linkReleased = false
            try {
                // Parse first: a bad package must not cost us the connection.
                val data = readFirmwareBytes(file)
                val images = FirmwarePackage.parse(data)

                val device = connectionManager.releaseForOta()
                    ?: throw IllegalStateException("设备未连接")
                linkReleased = true

                val bleTransport = McuMgrBleTransport(context, device)
                val manager = FirmwareUpgradeManager(bleTransport, otaCallback)
                transport = bleTransport
                upgradeManager = manager
                manager.setMode(FirmwareUpgradeManager.Mode.TEST_AND_CONFIRM)
                bleTransport.requestConnPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)

                val settings = FirmwareUpgradeManager.Settings.Builder()
                    .setEraseAppSettings(false)
                    .setEstimatedSwapTime(20_000)
                    .setWindowCapacity(4)
                    .setMemoryAlignment(4)
                    .build()
                manager.start(images, settings)
            } catch (e: CancellationException) {
                finish(reconnect = false)
                throw e
            } catch (error: Throwable) {
                Timber.e(error, "OTA start failed")
                _state.value = OtaState.Failed(describe(error))
                finish(reconnect = linkReleased)
            }
        }
    }

    private fun readFirmwareBytes(file: SelectedFile): ByteArray {
        if (file.size != null && file.size > MAX_FIRMWARE_BYTES) {
            throw IllegalArgumentException("固件文件过大（超过 ${MAX_FIRMWARE_BYTES / (1024 * 1024)} MB）")
        }
        val input = context.contentResolver.openInputStream(file.uri)
            ?: throw IllegalArgumentException("无法读取固件文件")
        return input.use { stream ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val read = stream.read(buf)
                if (read < 0) break
                total += read
                if (total > MAX_FIRMWARE_BYTES) {
                    throw IllegalArgumentException("固件文件过大（超过 ${MAX_FIRMWARE_BYTES / (1024 * 1024)} MB）")
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
    }

    fun pauseResume() {
        val manager = upgradeManager ?: return
        when (_state.value) {
            is OtaState.Paused -> {
                manager.resume()
                uploadStartedAt = 0L
                _state.value = OtaState.Uploading(currentProgress, 0)
            }
            is OtaState.Uploading -> {
                manager.pause()
                _state.value = OtaState.Paused(currentProgress)
            }
            else -> Unit
        }
    }

    /** Only the upload can be cancelled; later phases must run to completion. */
    fun cancel() {
        val state = _state.value
        if (state is OtaState.Uploading || state is OtaState.Paused) upgradeManager?.cancel()
    }

    private val otaCallback = object : FirmwareUpgradeCallback<FirmwareUpgradeManager.State> {
        private var uploadStartBytes = 0

        override fun onUpgradeStarted(controller: FirmwareUpgradeController) {
            _state.value = OtaState.Uploading(0, 0)
        }

        override fun onStateChanged(
            prevState: FirmwareUpgradeManager.State,
            newState: FirmwareUpgradeManager.State,
        ) {
            when (newState) {
                FirmwareUpgradeManager.State.UPLOAD -> {
                    uploadStartedAt = 0L
                    _state.value = OtaState.Uploading(currentProgress, 0)
                }
                FirmwareUpgradeManager.State.TEST -> _state.value = OtaState.Testing
                FirmwareUpgradeManager.State.RESET -> _state.value = OtaState.Resetting
                FirmwareUpgradeManager.State.CONFIRM -> _state.value = OtaState.Confirming
                else -> Unit
            }
        }

        override fun onUploadProgressChanged(bytesSent: Int, imageSize: Int, timestamp: Long) {
            if (uploadStartedAt == 0L) {
                uploadStartedAt = timestamp
                uploadStartBytes = bytesSent
            }
            val elapsed = timestamp - uploadStartedAt
            val speed = if (elapsed > 500) (bytesSent - uploadStartBytes) * 1000L / elapsed else 0L
            currentProgress = if (imageSize > 0) (bytesSent * 100L / imageSize).toInt() else 0
            if (_state.value !is OtaState.Paused) {
                _state.value = OtaState.Uploading(currentProgress, speed)
            }
        }

        override fun onUpgradeCompleted() {
            _state.value = OtaState.Success
            finish(reconnect = true)
        }

        override fun onUpgradeFailed(state: FirmwareUpgradeManager.State, error: McuMgrException) {
            Timber.e(error, "OTA failed in %s", state)
            _state.value = OtaState.Failed(describe(error))
            finish(reconnect = true)
        }

        override fun onUpgradeCanceled(state: FirmwareUpgradeManager.State) {
            _state.value = OtaState.Cancelled
            finish(reconnect = true)
        }
    }

    private fun finish(reconnect: Boolean) {
        val manager = upgradeManager
        val activeTransport = transport
        upgradeManager = null
        transport = null
        manager?.setFirmwareUpgradeCallback(null)
        activeTransport?.release()
        if (reconnect) {
            cleanupScope.launch {
                if (activeTransport != null) delay(SMP_RELEASE_DELAY_MS)
                operationCoordinator.finish(Operation.OTA)
                if (!connectionManager.reconnect()) Timber.w("No device to reconnect")
            }
        } else {
            operationCoordinator.finish(Operation.OTA)
        }
    }

    private fun describe(error: Throwable): String = when (error) {
        is McuMgrException -> error.message ?: "设备管理协议错误"
        is SecurityException -> "缺少蓝牙权限"
        else -> error.message ?: error.javaClass.simpleName
    }

    override fun onCleared() {
        val manager = upgradeManager
        val activeTransport = transport
        upgradeManager = null
        transport = null
        manager?.setFirmwareUpgradeCallback(null)
        if (_state.value.isRunning) {
            manager?.cancel()
            activeTransport?.release()
            operationCoordinator.finish(Operation.OTA)
        } else {
            activeTransport?.release()
        }
    }

    private companion object {
        const val MAX_FIRMWARE_BYTES = 16L * 1024 * 1024
        const val SMP_RELEASE_DELAY_MS = 600L
    }
}
