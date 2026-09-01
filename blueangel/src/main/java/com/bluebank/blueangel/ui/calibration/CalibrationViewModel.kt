package com.bluebank.blueangel.ui.calibration

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.CalibrationStatus
import com.bluebank.blueangel.ble.sel.SelManager
import com.bluebank.blueangel.ble.sel.SensorType
import com.bluebank.blueangel.error.ErrorMessageMapper
import com.bluebank.blueangel.operation.OperationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class CalibrationViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val operationCoordinator: OperationCoordinator,
) : ViewModel() {

    data class UiState(
        val statuses: Map<SensorType, CalibrationStatus> = emptyMap(),
        val busySensor: SensorType? = null,
        val message: String? = null,
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState

    init {
        refresh()
    }

    fun refresh() {
        if (operationCoordinator.isBusy()) {
            _uiState.value = _uiState.value.copy(message = "设备正忙，请稍后再试")
            return
        }
        val protocol = connectionManager.protocol ?: run {
            _uiState.value = _uiState.value.copy(message = "设备未连接")
            return
        }
        viewModelScope.launch {
            val sel = SelManager(protocol)
            val result = mutableMapOf<SensorType, CalibrationStatus>()
            for (sensor in SensorType.entries) {
                runCatching { sel.getCalibrationStatus(sensor) }
                    .onSuccess { result[sensor] = it }
                    .onFailure { Timber.w(it, "calibration status failed for %s", sensor) }
            }
            _uiState.value = _uiState.value.copy(statuses = result, message = null)
        }
    }

    fun calibrate(sensor: SensorType) {
        val protocol = connectionManager.protocol ?: run {
            _uiState.value = _uiState.value.copy(message = "设备未连接")
            return
        }
        if (!operationCoordinator.tryStart(OperationCoordinator.Operation.CALIBRATION)) {
            _uiState.value = _uiState.value.copy(message = "当前有设备操作正在进行")
            return
        }

        _uiState.value = _uiState.value.copy(
            busySensor = sensor,
            message = "${sensor.name} 校准中，请保持设备静止…",
        )
        viewModelScope.launch {
            try {
                val sel = SelManager(protocol)
                sel.startCalibration(sensor)

                var status = sel.getCalibrationStatus(sensor)
                repeat(10) {
                    if (status.calibrated) return@repeat
                    delay(1_000)
                    status = sel.getCalibrationStatus(sensor)
                }

                val statuses = _uiState.value.statuses.toMutableMap()
                statuses[sensor] = status
                _uiState.value = _uiState.value.copy(
                    statuses = statuses,
                    message = if (status.calibrated) {
                        "${sensor.name} 校准完成"
                    } else {
                        "${sensor.name} 校准仍未完成，请稍后刷新状态"
                    },
                )
            } catch (error: Throwable) {
                Timber.e(error, "calibration failed for %s", sensor)
                _uiState.value = _uiState.value.copy(message = ErrorMessageMapper.from(error))
            } finally {
                _uiState.value = _uiState.value.copy(busySensor = null)
                operationCoordinator.finish(OperationCoordinator.Operation.CALIBRATION)
            }
        }
    }
}


