package com.bluebank.blueangel.ui.sensors

import androidx.lifecycle.ViewModel
import com.bluebank.blueangel.ble.sel.UserSettings
import com.bluebank.blueangel.data.preferences.AppPreferences
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

@HiltViewModel
class SensorSettingsViewModel @Inject constructor(
    private val preferences: AppPreferences,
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

    /**
     * Load the sensor settings.
     *
     * The current firmware exposes no SEL command to read its NVS
     * user_settings record, so the settings are kept locally in
     * [AppPreferences] until the firmware adds one.
     */
    fun refresh() {
        _uiState.value = UiState(settings = preferences.userSettings, loading = false)
    }

    fun save(settings: UserSettings) {
        // No firmware settings command yet: persist locally only.
        preferences.userSettings = settings
        _uiState.value = UiState(
            settings = settings,
            loading = false,
            message = "采样设置已保存（暂存本机，待固件支持下发到设备）",
        )
    }
}
