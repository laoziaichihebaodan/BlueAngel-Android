package com.bluebank.blueangel.ui.scanner

import android.annotation.SuppressLint
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bluebank.blueangel.ble.ConnectionManager
import com.bluebank.blueangel.ble.DiscoveredDevice
import com.bluebank.blueangel.ble.GlassesScanner
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
                coroutineScope {
                    val latest = linkedMapOf<String, DiscoveredDevice>()
                    val samples = mutableMapOf<String, ArrayDeque<Int>>()
                    val lastSeen = mutableMapOf<String, Long>()

                    fun publish(nowMs: Long) {
                        val expired = lastSeen.entries
                            .filter { nowMs - it.value > STALE_DEVICE_MS }
                            .map { it.key }
                        for (address in expired) {
                            latest.remove(address)
                            samples.remove(address)
                            lastSeen.remove(address)
                        }
                        val updated = latest.mapValues { (address, device) ->
                            val readings = samples.getValue(address)
                            device.copy(rssi = kotlin.math.round(readings.average()).toInt())
                        }
                        // Start with the current order so a stable band sort preserves
                        // relative positions when devices remain in the same band.
                        val previous = _devices.value.mapNotNull { updated[it.device.address] }
                        val previousAddresses = previous.mapTo(mutableSetOf()) { it.device.address }
                        val ordered = previous + updated.filterKeys { it !in previousAddresses }.values
                        _devices.value = sortBySignalBand(ordered) { it.rssi }
                    }

                    launch {
                        while (isActive) {
                            delay(1_000)
                            publish(SystemClock.elapsedRealtime())
                        }
                    }
                    scanner.scan().collect { found ->
                        val now = SystemClock.elapsedRealtime()
                        val address = found.device.address
                        val wasEmpty = latest.isEmpty()
                        latest[address] = found
                        lastSeen[address] = now
                        val readings = samples.getOrPut(address) { ArrayDeque() }
                        if (readings.size == 5) readings.removeFirst()
                        readings.addLast(found.rssi)
                        if (wasEmpty) publish(now)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Timber.e(t, "scan failed")
                _scanError.value = t.message ?: "扫描失败"
            } finally {
                if (scanJob === kotlinx.coroutines.currentCoroutineContext()[Job]) {
                    _scanning.value = false
                    scanJob = null
                }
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

    private companion object {
        const val STALE_DEVICE_MS = 10_000L
    }
}
