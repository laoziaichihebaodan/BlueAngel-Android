package com.bluebank.blueangel.ui.device

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.SelManager
import com.bluebank.blueangel.error.ErrorMessageMapper
import com.bluebank.blueangel.operation.OperationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

    init {
        refresh()
    }

    fun refresh() {
        if (operationCoordinator.isBusy()) {
            _uiState.value = _uiState.value.copy(error = "设备正忙，请稍后再试")
            return
        }
        val protocol = connectionManager.protocol
        if (protocol == null) {
            _uiState.value = _uiState.value.copy(error = "设备未连接", loading = false)
            return
        }
        val sel = SelManager(protocol)
        _uiState.value = _uiState.value.copy(loading = true, error = null)
        viewModelScope.launch {
            runCatching {
                UiState(
                    firmwareVersion = sel.getFirmwareVersion(),
                    hardwareVersion = sel.getHardwareVersion(),
                    serialNumber = sel.getSerialNumber(),
                    batteryPercent = sel.getBatteryLevel(),
                    loading = false,
                )
            }.onSuccess { _uiState.value = it }
                .onFailure { error ->
                    Timber.e(error, "failed to load device info")
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        error = ErrorMessageMapper.from(error),
                    )
                }
        }
    }

    fun simulateUvAlert() = connectionManager.simulateUvAlert()
    fun simulateDeviceError() = connectionManager.simulateDeviceError()
    fun disconnect() = connectionManager.disconnect()
}


