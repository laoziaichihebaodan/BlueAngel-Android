package com.bluebank.blueangel.ble.sel

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * LUX wire frame of the SEL protocol.
 *
 * Layout (see firmware sel_protocol.c):
 * ```
 *  'L' 'U' 'X' | addr | type | len | payload[len] | crc_lo | crc_hi
 * ```
 * - addr: high nibble = source, low nibble = destination.
 *         host -> device = 0x40, device -> host = 0x04.
 * - type: CMD(0) / ACK(1) / NACK(2) / NOTIFY(3).
 * - CMD payload:  [group, cmd, ...params]
 * - ACK payload:  [group, cmd, ...response data] (GlassLab convention: the
 *   device echoes the group/cmd it is acknowledging, then the handler output).
 * - NACK payload: [reason]
 * - NOTIFY payload: [record_id, ts(4 LE), ...record body] (sensor data pushed
 *   by the firmware ble_sync module).
 * - CRC-16/CCITT (poly 0x1021, init 0xFFFF) over everything before the CRC,
 *   sent little-endian (low byte first), matching the GlassLab host.
 */
class LuxFrame(
    val address: Int,
    val type: Type,
    val payload: ByteArray,
) {

    enum class Type(val value: Int) {
        CMD(0x00), ACK(0x01), NACK(0x02), NOTIFY(0x03);

        companion object {
            fun of(value: Int): Type? = entries.firstOrNull { it.value == value }
        }
    }

    fun encode(): ByteArray {
        require(payload.size <= MAX_PAYLOAD) { "payload too large: ${payload.size}" }
        val bodyLen = HEADER_SIZE + payload.size // LUX + addr + type + len + payload
        val out = ByteBuffer.allocate(bodyLen + CRC_SIZE).order(ByteOrder.BIG_ENDIAN)
        out.put(SYNC_L).put(SYNC_U).put(SYNC_X)
        out.put(address.toByte())
        out.put(type.value.toByte())
        out.put(payload.size.toByte())
        out.put(payload)
        val crc = Crc16.compute(out.array(), 0, bodyLen)
        // On the wire the CRC is little-endian: low byte first.
        out.put(crc.toByte()).put((crc shr 8).toByte())
        return out.array()
    }

    /** Command group id (payload[0]); valid for CMD/ACK frames. */
    val group: Int get() = payload.getOrElse(0) { 0 }.toInt() and 0xFF

    /** Command id (payload[1]); valid for CMD/ACK frames. */
    val command: Int get() = payload.getOrElse(1) { 0 }.toInt() and 0xFF

    /** NOTIFY record id (payload[0]); valid for NOTIFY frames. */
    val recordId: Int get() = payload.getOrElse(0) { 0 }.toInt() and 0xFF

    /** NOTIFY record timestamp in unix seconds (payload[1..4], little-endian). */
    val recordTimestamp: Long
        get() = if (payload.size >= 5) {
            ByteBuffer.wrap(payload, 1, 4).order(ByteOrder.LITTLE_ENDIAN)
                .int.toLong() and 0xFFFFFFFFL
        } else 0L

    /** NOTIFY record body (payload after [record_id][ts]). */
    val recordBody: ByteArray
        get() = if (payload.size > 5) payload.copyOfRange(5, payload.size) else byteArrayOf()

    override fun equals(other: Any?): Boolean =
        other is LuxFrame && address == other.address && type == other.type &&
            payload.contentEquals(other.payload)

    override fun hashCode() = 31 * (31 * address + type.value) + payload.contentHashCode()

    override fun toString(): String =
        "LuxFrame(addr=0x%02X, type=%s, payload=%s)".format(
            address, type, payload.joinToString("") { "%02X".format(it) })

    companion object {
        const val SYNC_L = 0x4C.toByte() // 'L'
        const val SYNC_U = 0x55.toByte() // 'U'
        const val SYNC_X = 0x58.toByte() // 'X'

        const val ADDR_HOST_TO_DEV = 0x40
        const val ADDR_DEV_TO_HOST = 0x04

        const val MAX_PAYLOAD = 247
        private const val HEADER_SIZE = 6
        private const val CRC_SIZE = 2

        /** NACK reason codes (firmware sel_protocol.c). */
        const val NACK_INVALID_DATA_LEN = 0x00
        const val NACK_INVALID_COMMAND = 0x01
        const val NACK_INVALID_MODE = 0x02

        /**
         * Parse a complete LUX frame. Returns null when the buffer is not a
         * single, complete, CRC-valid frame.
         */
        fun parse(bytes: ByteArray): LuxFrame? {
            if (bytes.size < HEADER_SIZE + CRC_SIZE) return null
            if (bytes[0] != SYNC_L || bytes[1] != SYNC_U || bytes[2] != SYNC_X) return null
            val len = bytes[5].toInt() and 0xFF
            if (bytes.size != HEADER_SIZE + len + CRC_SIZE) return null
            val expected = Crc16.compute(bytes, 0, HEADER_SIZE + len)
            // CRC arrives little-endian: low byte first.
            val actual = (bytes[HEADER_SIZE + len].toInt() and 0xFF) or
                ((bytes[HEADER_SIZE + len + 1].toInt() and 0xFF) shl 8)
            if (expected != actual) return null
            val type = Type.of(bytes[4].toInt() and 0xFF) ?: return null
            return LuxFrame(
                address = bytes[3].toInt() and 0xFF,
                type = type,
                payload = bytes.copyOfRange(HEADER_SIZE, HEADER_SIZE + len),
            )
        }

        /** Build a CMD frame from host to device. */
        fun command(group: Int, command: Int, params: ByteArray = byteArrayOf()): LuxFrame =
            LuxFrame(
                address = ADDR_HOST_TO_DEV,
                type = Type.CMD,
                payload = byteArrayOf(group.toByte(), command.toByte()) + params,
            )
    }
}
