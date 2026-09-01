package com.bluebank.blueangel.ui.ota

import android.bluetooth.BluetoothGatt
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.data.db.LogEntryDao
import com.bluebank.blueangel.data.db.LogEntryEntity
import com.bluebank.blueangel.error.ErrorMessageMapper
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.ota.FirmwarePackage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import no.nordicsemi.android.mcumgr.ble.McuMgrBleTransport
import no.nordicsemi.android.mcumgr.dfu.FirmwareUpgradeCallback
import no.nordicsemi.android.mcumgr.dfu.FirmwareUpgradeController
import no.nordicsemi.android.mcumgr.dfu.mcuboot.FirmwareUpgradeManager
import no.nordicsemi.android.mcumgr.exception.McuMgrException
import timber.log.Timber
import javax.inject.Inject

/** OTA through SMP/mcumgr on the same BLE device. Mock mode simulates progress. */
@HiltViewModel
class OtaViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connectionManager: ConnectionManager,
    private val operationCoordinator: OperationCoordinator,
    private val logDao: LogEntryDao,
) : ViewModel() {

    sealed interface OtaState {
        data object Idle : OtaState
        data class Uploading(val progress: Int) : OtaState
        data class Paused(val progress: Int) : OtaState
        data object Testing : OtaState
        data object Confirming : OtaState
        data object Resetting : OtaState
        data object Success : OtaState
        data class Failed(val error: String) : OtaState
    }

    private val _state = MutableStateFlow<OtaState>(OtaState.Idle)
    val state: StateFlow<OtaState> = _state

    private val _selectedFile = MutableStateFlow<String?>(null)
    val selectedFile: StateFlow<String?> = _selectedFile

    private var upgradeManager: FirmwareUpgradeManager? = null
    private var firmwareUri: Uri? = null
    private var currentProgress = 0
    private var mockJob: Job? = null
    private var mockPaused = false

    fun selectFirmware(uri: Uri, displayName: String) {
        firmwareUri = uri
        _selectedFile.value = displayName
        _state.value = OtaState.Idle
    }

    fun startOta() {
        val uri = firmwareUri
        if (uri == null) {
            _state.value = OtaState.Failed("请先选择固件包")
            return
        }
        val device = connectionManager.connectedDevice
        if (device == null) {
            startMockOta()
            return
        }
        startRealOta(device, uri)
    }

    private fun startMockOta() {
        if (!operationCoordinator.tryStart(OperationCoordinator.Operation.OTA)) {
            _state.value = OtaState.Failed("当前有设备操作正在进行")
            return
        }
        mockPaused = false
        mockJob = viewModelScope.launch {
            try {
                log("开始模拟 OTA")
                currentProgress = 0
                while (currentProgress < 100 && isActive) {
                    while (mockPaused && isActive) delay(200)
                    if (!isActive) break
                    currentProgress = (currentProgress + 5).coerceAtMost(100)
                    _state.value = OtaState.Uploading(currentProgress)
                    delay(120)
                }
                if (isActive && currentProgress >= 100) {
                    _state.value = OtaState.Success
                    log("模拟 OTA 完成")
                }
            } finally {
                operationCoordinator.finish(OperationCoordinator.Operation.OTA)
                mockJob = null
            }
        }
    }

    private fun startRealOta(device: android.bluetooth.BluetoothDevice, uri: Uri) {
        if (!operationCoordinator.tryStart(OperationCoordinator.Operation.OTA)) {
            _state.value = OtaState.Failed("当前有设备操作正在进行")
            return
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                _state.value = OtaState.Uploading(0)
                log("开始 OTA，暂停 SEL 业务连接")

                // The glasses support one BLE link. Release the SEL link before
                // the SMP transport takes over for firmware upload.
                connectionManager.disconnect()
                withTimeoutOrNull(5_000) {
                    connectionManager.state.first { it == ConnectionManager.State.DISCONNECTED }
                }

                val data = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalArgumentException("无法读取固件文件")
                val images = FirmwarePackage.parse(data)

                val transport = McuMgrBleTransport(context, device)
                val manager = FirmwareUpgradeManager(transport, otaCallback)
                upgradeManager = manager
                manager.setMode(FirmwareUpgradeManager.Mode.TEST_AND_CONFIRM)
                transport.requestConnPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)

                val settings = FirmwareUpgradeManager.Settings.Builder()
                    .setEraseAppSettings(false)
                    .setEstimatedSwapTime(20_000)
                    .setWindowCapacity(4)
                    .setMemoryAlignment(4)
                    .build()
                manager.start(images, settings)
            } catch (error: Throwable) {
                Timber.e(error, "OTA start failed")
                _state.value = OtaState.Failed(ErrorMessageMapper.from(error))
                log("OTA 启动失败：${error.message}", LogEntryEntity.Level.ERROR)
                finishRealOta(reconnect = true)
            }
        }
    }

    fun pauseResume() {
        if (mockJob != null) {
            mockPaused = !mockPaused
            _state.value = if (mockPaused) OtaState.Paused(currentProgress)
            else OtaState.Uploading(currentProgress)
            return
        }
        val manager = upgradeManager ?: return
        if (_state.value is OtaState.Paused) {
            manager.resume()
            _state.value = OtaState.Uploading(currentProgress)
        } else {
            manager.pause()
            _state.value = OtaState.Paused(currentProgress)
        }
    }

    fun cancel() {
        mockJob?.cancel()
        mockJob = null
        upgradeManager?.cancel()
        if (_state.value is OtaState.Uploading || _state.value is OtaState.Paused) {
            _state.value = OtaState.Idle
        }
        operationCoordinator.finish(OperationCoordinator.Operation.OTA)
    }

    private val otaCallback = object : FirmwareUpgradeCallback<FirmwareUpgradeManager.State> {
        override fun onUpgradeStarted(controller: FirmwareUpgradeController) {
            _state.value = OtaState.Uploading(currentProgress)
        }

        override fun onStateChanged(
            prevState: FirmwareUpgradeManager.State,
            newState: FirmwareUpgradeManager.State,
        ) {
            _state.value = when (newState) {
                FirmwareUpgradeManager.State.UPLOAD -> OtaState.Uploading(currentProgress)
                FirmwareUpgradeManager.State.TEST -> OtaState.Testing
                FirmwareUpgradeManager.State.CONFIRM -> OtaState.Confirming
                FirmwareUpgradeManager.State.RESET -> OtaState.Resetting
                else -> _state.value
            }
        }

        override fun onUpgradeCompleted() {
            _state.value = OtaState.Success
            log("OTA 完成")
            finishRealOta(reconnect = true)
        }

        override fun onUpgradeFailed(state: FirmwareUpgradeManager.State, error: McuMgrException) {
            _state.value = OtaState.Failed(ErrorMessageMapper.from(error))
            log("OTA 失败：${error.message}", LogEntryEntity.Level.ERROR)
            finishRealOta(reconnect = true)
        }

        override fun onUpgradeCanceled(state: FirmwareUpgradeManager.State) {
            _state.value = OtaState.Idle
            log("OTA 已取消", LogEntryEntity.Level.WARNING)
            finishRealOta(reconnect = true)
        }

        override fun onUploadProgressChanged(bytesSent: Int, imageSize: Int, timestamp: Long) {
            currentProgress = if (imageSize > 0) (bytesSent * 100 / imageSize) else 0
            _state.value = OtaState.Uploading(currentProgress)
        }
    }

    private fun finishRealOta(reconnect: Boolean) {
        operationCoordinator.finish(OperationCoordinator.Operation.OTA)
        upgradeManager = null
        if (reconnect && !connectionManager.reconnectLast()) Timber.w("No bonded device to reconnect")
    }

    private fun log(
        message: String,
        level: LogEntryEntity.Level = LogEntryEntity.Level.INFO,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            logDao.insert(
                LogEntryEntity(
                    timestamp = System.currentTimeMillis(),
                    category = LogEntryEntity.Category.OTA,
                    level = level,
                    message = message,
                )
            )
        }
    }

    override fun onCleared() {
        mockJob?.cancel()
        upgradeManager?.cancel()
        operationCoordinator.finish(OperationCoordinator.Operation.OTA)
    }
}




