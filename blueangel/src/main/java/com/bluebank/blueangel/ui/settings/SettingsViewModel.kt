package com.bluebank.blueangel.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.sel.SelManager
import com.bluebank.blueangel.ble.sel.UserSettings
import com.bluebank.blueangel.data.preferences.AppPreferences
import com.bluebank.blueangel.error.ErrorMessageMapper
import com.bluebank.blueangel.operation.OperationCoordinator
import com.bluebank.blueangel.sync.SyncWorker
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
    private val preferences: AppPreferences,
    private val operationCoordinator: OperationCoordinator,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    data class UiState(
        val settings: UserSettings? = null,
        val notificationsEnabled: Boolean = true,
        val loading: Boolean = false,
        val message: String? = null,
    )

    private val _uiState = MutableStateFlow(
        UiState(notificationsEnabled = preferences.notificationsEnabled)
    )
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
                    _uiState.value = _uiState.value.copy(
                        settings = it,
                        loading = false,
                        message = null,
                    )
                }
                .onFailure {
                    _uiState.value = _uiState.value.copy(
                        loading = false,
                        message = ErrorMessageMapper.from(it),
                    )
                }
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        preferences.notificationsEnabled = enabled
        _uiState.value = _uiState.value.copy(notificationsEnabled = enabled)
    }

    fun saveSyncInterval(minutes: Int) {
        val current = _uiState.value.settings ?: UserSettings()
        saveSettings(current.copy(bleSyncIntervalMin = minutes)) {
            SyncWorker.schedule(context, minutes.toLong())
        }
    }

    fun eraseSettings() {
        val protocol = connectionManager.protocol ?: run {
            _uiState.value = _uiState.value.copy(message = "设备未连接")
            return
        }
        if (!operationCoordinator.tryStart(OperationCoordinator.Operation.SETTINGS)) {
            _uiState.value = _uiState.value.copy(message = "当前有设备操作正在进行")
            return
        }
        viewModelScope.launch {
            try {
                SelManager(protocol).eraseSettings()
                _uiState.value = _uiState.value.copy(message = "设备设置已恢复默认")
                refresh()
            } catch (error: Throwable) {
                _uiState.value = _uiState.value.copy(message = ErrorMessageMapper.from(error))
            } finally {
                operationCoordinator.finish(OperationCoordinator.Operation.SETTINGS)
            }
        }
    }

    private fun saveSettings(settings: UserSettings, afterSuccess: () -> Unit = {}) {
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
                _uiState.value = _uiState.value.copy(
                    settings = settings,
                    loading = false,
                    message = "设置已保存",
                )
                afterSuccess()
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


