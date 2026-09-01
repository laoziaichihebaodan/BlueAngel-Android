package com.bluebank.blueangel.ui.sensors

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.SelManager
import com.bluebank.blueangel.ble.sel.UserSettings
import com.bluebank.blueangel.error.ErrorMessageMapper
import com.bluebank.blueangel.operation.OperationCoordinator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SensorSettingsViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val operationCoordinator: OperationCoordinator,
) : ViewModel() {

    data class UiState(
        val settings: UserSettings? = null,
        val loading: Boolean = false,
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
        _uiState.value = _uiState.value.copy(loading = true)
        viewModelScope.launch {
            runCatching { SelManager(protocol).getUserSettings() }
                .onSuccess {
                    _uiState.value = UiState(settings = it, loading = false)
                }
                .onFailure {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        message = ErrorMessageMapper.from(it),
                    )
                }
        }
    }

    fun save(settings: UserSettings) {
        val protocol = connectionManager.protocol ?: run {
            _uiState.value = _uiState.value.copy(message = "设备未连接")
            return
        }
        if (!operationCoordinator.tryStart(OperationCoordinator.Operation.SETTINGS)) {
            _uiState.value = _uiState.value.copy(message = "当前有设备操作正在进行")
            return
        }
        _uiState.value = _uiState.value.copy(loading = true)
        viewModelScope.launch {
            try {
                SelManager(protocol).setUserSettings(settings)
                _uiState.value = UiState(settings, loading = false, message = "采样设置已保存")
            } catch (error: Throwable) {
                _uiState.value = _uiState.value.copy(
                    loading = false,
                    message = ErrorMessageMapper.from(error),
                )
            } finally {
                operationCoordinator.finish(OperationCoordinator.Operation.SETTINGS)
            }
        }
    }
}


