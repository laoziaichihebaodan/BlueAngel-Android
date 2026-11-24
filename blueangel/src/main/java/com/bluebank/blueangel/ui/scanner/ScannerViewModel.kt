package com.bluebank.blueangel.ui.scanner

import android.annotation.SuppressLint
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.DiscoveredDevice
import com.bluebank.blueangel.ble.GlassesScanner
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltViewModel
class ScannerViewModel @Inject constructor(
    private val connectionManager: ConnectionManager,
) : ViewModel() {

    private val scanner = GlassesScanner()

    private val _devices = MutableStateFlow<List<DiscoveredDevice>>(emptyList())
    val devices: StateFlow<List<DiscoveredDevice>> = _devices

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    private val _scanError = MutableStateFlow<String?>(null)
    val scanError: StateFlow<String?> = _scanError

    val connectionState = connectionManager.state
    val target = connectionManager.target
    val lastError = connectionManager.lastError

    private var scanJob: Job? = null

    @SuppressLint("MissingPermission")
    fun startScan() {
        if (scanJob != null) return
        _devices.value = emptyList()
        _scanError.value = null
        _scanning.value = true
        scanJob = viewModelScope.launch {
            try {
                scanner.scan().collect { found ->
                    // Preserve discovery order; RSSI fluctuates and must not move rows.
                    val devices = _devices.value.toMutableList()
                    val index = devices.indexOfFirst { it.device.address == found.device.address }
                    if (index >= 0) {
                        devices[index] = found
                    } else {
                        devices += found
                    }
                    _devices.value = devices
                }
            } catch (t: Throwable) {
                Timber.e(t, "scan failed")
                _scanError.value = t.message ?: "扫描失败"
            } finally {
                _scanning.value = false
                scanJob = null
            }
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _scanning.value = false
    }

    fun connect(found: DiscoveredDevice) {
        stopScan()
        connectionManager.connect(found.device, found.name)
    }

    fun connectLast() {
        stopScan()
        if (!connectionManager.reconnect()) startScan()
    }

    fun cancelConnect() = connectionManager.disconnect()

    override fun onCleared() {
        stopScan()
    }
}
