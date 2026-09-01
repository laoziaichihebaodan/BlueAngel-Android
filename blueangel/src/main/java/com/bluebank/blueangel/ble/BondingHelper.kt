package com.bluebank.blueangel.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Bonding state changes for a specific device. */
sealed interface BondEvent {
    data object Bonding : BondEvent
    data object Bonded : BondEvent
    data object Failed : BondEvent
}

/** Helpers around Android's classic Bluetooth bonding flow. */
object BondingHelper {

    /**
     * Request bonding and suspend until bonded/failed/timeout.
     * The firmware enables BLE SMP; the first connection to a new glasses must
     * be bonded before encrypted characteristics can be used.
     */
    @SuppressLint("MissingPermission")
    suspend fun bond(
        context: Context,
        device: BluetoothDevice,
        timeoutMs: Long = 30_000,
    ): Boolean {
        if (isBonded(device)) return true

        return withTimeoutOrNull(timeoutMs) {
            observe(context, device, requestBond = true)
                .first { it is BondEvent.Bonded || it is BondEvent.Failed } is BondEvent.Bonded
        } == true
    }

    @SuppressLint("MissingPermission")
    fun observe(
        context: Context,
        device: BluetoothDevice,
        requestBond: Boolean = false,
    ): Flow<BondEvent> = callbackFlow {
        when (device.bondState) {
            BluetoothDevice.BOND_BONDED -> trySend(BondEvent.Bonded)
            BluetoothDevice.BOND_BONDING -> trySend(BondEvent.Bonding)
            else -> Unit
        }

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                if (intent.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
                val changed: BluetoothDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                }
                if (changed?.address != device.address) return

                when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                    BluetoothDevice.BOND_BONDING -> trySend(BondEvent.Bonding)
                    BluetoothDevice.BOND_BONDED -> trySend(BondEvent.Bonded)
                    BluetoothDevice.BOND_NONE -> trySend(BondEvent.Failed)
                }
            }
        }

        context.registerReceiver(
            receiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
        )

        if (requestBond && device.bondState != BluetoothDevice.BOND_BONDED) {
            if (!device.createBond()) {
                trySend(BondEvent.Failed)
                close()
            }
        }

        awaitClose { context.unregisterReceiver(receiver) }
    }

    @SuppressLint("MissingPermission")
    fun isBonded(device: BluetoothDevice): Boolean =
        device.bondState == BluetoothDevice.BOND_BONDED
}
