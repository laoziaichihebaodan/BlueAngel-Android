package com.bluebank.blueangel.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import no.nordicsemi.android.support.v18.scanner.BluetoothLeScannerCompat
import no.nordicsemi.android.support.v18.scanner.ScanCallback
import no.nordicsemi.android.support.v18.scanner.ScanResult
import no.nordicsemi.android.support.v18.scanner.ScanSettings
import timber.log.Timber
import java.util.UUID

/** A discovered BLE device during scanning. */
data class DiscoveredDevice(
    val device: BluetoothDevice,
    val name: String?,
    val rssi: Int,
)

/**
 * BLE scanner for BlueAngel glasses.
 *
 * The firmware advertises with device name "BLUEANGEL" and 16-bit UUID 0x180D
 * (HRS, for iOS system discovery). The SEL 128-bit service UUID is NOT in the
 * advertising packet, so we filter by device name prefix instead.
 *
 * OTA (SMP/mcumgr) runs on the same connection — no separate scan needed.
 */
class GlassesScanner(private val context: Context) {

    companion object {
        /** SEL GATT service UUID (matches firmware sel_ble.c). */
        val SEL_SERVICE_UUID: UUID = UUID.fromString("0000FE41-8E22-4541-9D4C-21EDAE82ED19")

        /** Firmware advertises with this device name (CONFIG_BT_DEVICE_NAME). */
//        const val DEVICE_NAME_PREFIX = "BLUEANGEL"
        const val DEVICE_NAME_PREFIX = "BLUE"
    }

    @SuppressLint("MissingPermission")
    fun scan(): Flow<DiscoveredDevice> = callbackFlow {
        val scanner = BluetoothLeScannerCompat.getScanner()

        // No UUID filter — the SEL UUID is not in the advertising packet.
        // Filter by name prefix in the callback instead.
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

    /** Look up a bonded device by MAC address (for auto-reconnect). */
    fun bondedDevice(address: String): BluetoothDevice? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter?.bondedDevices?.firstOrNull { it.address == address }
    }
}
