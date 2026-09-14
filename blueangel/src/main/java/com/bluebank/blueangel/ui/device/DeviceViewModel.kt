package com.bluebank.blueangel.ui.device

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.SelManager
import com.bluebank.blueangel.error.ErrorMessageMapper
import com.bluebank.blueangel.operation.OperationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class DeviceViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val operationCoordinator: OperationCoordinator,
) : ViewModel() {

    data class UiState(
        val firmwareVersion: String = "-",
        val hardwareVersion: String = "-",
        val serialNumber: String = "-",
        val batteryPercent: Int = -1,
        val loading: Boolean = false,
        val error: String? = null,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState

    val connectionState = connectionManager.state
    val activeOperation = operationCoordinator.activeOperation

//    init {
//        refresh()
//    }
    private var refreshJob: Job? = null
    fun refresh() {
        // 防止 init/onResume 或快速重复点击导致重复刷新。
        if (refreshJob?.isActive == true) return

        if (operationCoordinator.isBusy()) {
            _uiState.update {
                it.copy(error = "设备正忙，请稍后再试")
            }
            return
        }

        val protocol = connectionManager.protocol
        if (protocol == null) {
            _uiState.update {
                it.copy(
                    loading = false,
                    error = "设备未连接",
                )
            }
            return
        }

        refreshJob = viewModelScope.launch {
            val sel = SelManager(protocol)
            val errors = mutableListOf<String>()

            _uiState.update {
                it.copy(
                    loading = true,
                    error = null,
                )
            }

            try {
                readValue(
                    name = "固件版本",
                    errors = errors,
                    block = { sel.getFirmwareVersion() },
                ) { value ->
                    _uiState.update { it.copy(firmwareVersion = value) }
                }

                readValue(
                    name = "硬件版本",
                    errors = errors,
                    block = { sel.getHardwareVersion() },
                ) { value ->
                    _uiState.update { it.copy(hardwareVersion = value) }
                }

                readValue(
                    name = "序列号",
                    errors = errors,
                    block = { sel.getSerialNumber() },
                ) { value ->
                    _uiState.update { it.copy(serialNumber = value) }
                }

                readValue(
                    name = "电量",
                    errors = errors,
                    block = { sel.getBatteryLevel() },
                ) { value ->
                    _uiState.update { it.copy(batteryPercent = value) }
                }

                _uiState.update {
                    it.copy(
                        error = errors
                            .takeIf { list -> list.isNotEmpty() }
                            ?.joinToString(separator = "；"),
                    )
                }
            } finally {
                _uiState.update { it.copy(loading = false) }
            }
        }
    }

    /**
     * 单项读取。
     *
     * 成功：立即更新对应字段。
     * 失败：保留旧值，只把错误追加到 errors，不中断后面的读取。
     */
    private suspend fun <T> readValue(
        name: String,
        errors: MutableList<String>,
        block: suspend () -> T,
        onSuccess: (T) -> Unit,
    ) {
        try {
            onSuccess(block())
        } catch (error: Throwable) {
            Timber.w(error, "read %s failed", name)
            errors.add("$name：${ErrorMessageMapper.from(error)}")
        }
    }

    fun simulateUvAlert() = connectionManager.simulateUvAlert()
    fun simulateDeviceError() = connectionManager.simulateDeviceError()
    fun disconnect() = connectionManager.disconnect()
}


