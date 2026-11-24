package com.bluebank.blueangel.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import no.nordicsemi.android.support.v18.scanner.BluetoothLeScannerCompat
import no.nordicsemi.android.support.v18.scanner.ScanCallback
import no.nordicsemi.android.support.v18.scanner.ScanResult
import no.nordicsemi.android.support.v18.scanner.ScanSettings
import timber.log.Timber

/** A discovered BLE device during scanning. */
data class DiscoveredDevice(
    val device: BluetoothDevice,
    val name: String?,
    val rssi: Int,
)

/**
 * BLE scanner for BlueAngel glasses.
 *
 * The firmware advertises with device name "BLUEANGEL_XXXX" and 16-bit UUID
 * 0x180D. The 128-bit FE50 protocol service UUID is NOT in the advertising
 * packet, so devices are filtered by name prefix instead.
 */
class GlassesScanner {

    companion object {
        /** Prefix of CONFIG_BT_DEVICE_NAME ("BLUEANGEL"). */
        const val DEVICE_NAME_PREFIX = "BLUE"
    }

    @SuppressLint("MissingPermission")
    fun scan(): Flow<DiscoveredDevice> = callbackFlow {
        val scanner = BluetoothLeScannerCompat.getScanner()

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name
                if (name == null || !name.startsWith(DEVICE_NAME_PREFIX, ignoreCase = true)) return
                trySend(
                    DiscoveredDevice(
                        device = result.device,
                        name = name,
                        rssi = result.rssi,
                    )
                )
            }

            override fun onScanFailed(errorCode: Int) {
                Timber.w("BLE scan failed: %d", errorCode)
                close(IllegalStateException("scan failed: $errorCode"))
            }
        }

        scanner.startScan(null, settings, callback)
        awaitClose { scanner.stopScan(callback) }
    }
}
