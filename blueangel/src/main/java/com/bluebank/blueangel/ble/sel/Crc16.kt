package com.bluebank.blueangel.ble.sel

/**
 * CRC-16/CCITT (poly 0x1021, init 0xFFFF), matching the firmware implementation
 * in sel_protocol.c.
 */
object Crc16 {

    fun compute(data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var crc = 0xFFFF
        for (i in offset until offset + length) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if (crc and 0x8000 != 0) {
                    (crc shl 1) xor 0x1021
                } else {
                    crc shl 1
                } and 0xFFFF
            }
        }
        return crc
    }
}
