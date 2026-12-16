package com.bluebank.blueangel.ble.proto

internal fun ByteArray.u8(offset: Int): Int = this[offset].toInt() and 0xFF

internal fun ByteArray.u16(offset: Int): Int = u8(offset) or (u8(offset + 1) shl 8)

internal fun ByteArray.s16(offset: Int): Int = u16(offset).toShort().toInt()

internal fun ByteArray.s32(offset: Int): Long = u32(offset).toInt().toLong()

internal fun ByteArray.u32(offset: Int): Long =
    u8(offset).toLong() or
        (u8(offset + 1).toLong() shl 8) or
        (u8(offset + 2).toLong() shl 16) or
        (u8(offset + 3).toLong() shl 24)

internal fun le32(value: Long): ByteArray = byteArrayOf(
    (value and 0xFF).toByte(),
    ((value shr 8) and 0xFF).toByte(),
    ((value shr 16) and 0xFF).toByte(),
    ((value shr 24) and 0xFF).toByte(),
)

internal fun ByteArray.putLe32(offset: Int, value: Long) {
    le32(value).copyInto(this, offset)
}

internal fun ByteArray.toHex(separator: String = " "): String =
    joinToString(separator) { "%02x".format(it.toInt() and 0xFF) }

/** CRC-16/KERMIT (poly 0x8408 reflected, seed 0) == Zephyr crc16_ccitt(0, ...). */
object Crc16Kermit {
    fun update(crc: Int, data: ByteArray, offset: Int = 0, length: Int = data.size - offset): Int {
        var value = crc and 0xFFFF
        for (i in offset until offset + length) {
            value = value xor (data[i].toInt() and 0xFF)
            repeat(8) {
                value = if (value and 1 != 0) (value ushr 1) xor 0x8408 else value ushr 1
            }
        }
        return value and 0xFFFF
    }
}
