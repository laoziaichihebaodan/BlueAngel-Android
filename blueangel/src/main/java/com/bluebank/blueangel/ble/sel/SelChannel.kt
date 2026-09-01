package com.bluebank.blueangel.ble.sel

import kotlinx.coroutines.flow.Flow

/**
 * Transport channel for SEL frames over the GATT characteristics.
 *
 * Implementations:
 *  - [BleSelChannel]: real transport over the SEL Write/Notify characteristics.
 *  - [MockSelChannel]: fake transport answering commands not yet implemented
 *    in firmware, so the app can be developed ahead of the device.
 */
interface SelChannel {

    /** Stream of raw bytes received on the SEL Notify characteristic. */
    val incoming: Flow<ByteArray>

    /** Write a complete LUX frame to the SEL Write characteristic. */
    suspend fun write(frame: ByteArray)

    /** Whether the underlying BLE link is up. */
    val isConnected: Boolean

    /** Release resources; any in-flight command fails with [SelDisconnectedException]. */
    fun close()
}
