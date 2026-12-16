package com.bluebank.blueangel.ble.proto

import java.util.UUID

/**
 * Wire-level constants of the BlueAngel BLE Protocol (FE50 service).
 *
 * Mirrors firmware `ble_proto_defs.h` and PC tool `BleProtoDefs.h`.
 * All multi-byte fields are little-endian; date/time on the wire is seconds
 * since Y2K (2000-01-01 00:00 UTC).
 */
object BleProtoDefs {

    val SERVICE_UUID: UUID = UUID.fromString("0000FE50-8E22-4541-9D4C-21EDAE82ED19")

    /** Control Point: Write + Indicate. */
    val CONTROL_POINT_UUID: UUID = UUID.fromString("00A1FE50-8E22-4541-9D4C-21EDAE82ED19")

    /** Data Stream: Notify. */
    val DATA_STREAM_UUID: UUID = UUID.fromString("00B1FE50-8E22-4541-9D4C-21EDAE82ED19")

    object Op {
        const val SYS_RESET = 0x00
        const val SYS_PROTVERSION_GET = 0x01
        const val SYS_FWVERSION_GET = 0x02
        const val SYS_HWVERSION_GET = 0x03
        const val SYS_SERNUM_SET = 0x04
        const val SYS_SERNUM_GET = 0x05
        const val SYS_DATETIME_SET = 0x06
        const val SYS_DATETIME_GET = 0x07
        const val SYS_STATUS_GET = 0x08
        const val SYS_MODE_SET = 0x09
        const val SYS_MODE_GET = 0x0A
        const val SYS_LASTERR_GET = 0x0B
        const val LOG_COLLECT = 0x13
        const val LOG_COMMIT = 0x14
        const val LOG_CLEAR = 0x15
        const val LOG_COUNT = 0x16
        const val STREAM_ENABLE = 0x17

        fun name(opcode: Int): String = when (opcode) {
            SYS_RESET -> "SYS_RESET"
            SYS_PROTVERSION_GET -> "SYS_PROTVERSION_GET"
            SYS_FWVERSION_GET -> "SYS_FWVERSION_GET"
            SYS_HWVERSION_GET -> "SYS_HWVERSION_GET"
            SYS_SERNUM_SET -> "SYS_SERNUM_SET"
            SYS_SERNUM_GET -> "SYS_SERNUM_GET"
            SYS_DATETIME_SET -> "SYS_DATETIME_SET"
            SYS_DATETIME_GET -> "SYS_DATETIME_GET"
            SYS_STATUS_GET -> "SYS_STATUS_GET"
            SYS_MODE_SET -> "SYS_MODE_SET"
            SYS_MODE_GET -> "SYS_MODE_GET"
            SYS_LASTERR_GET -> "SYS_LASTERR_GET"
            LOG_COLLECT -> "LOG_COLLECT"
            LOG_COMMIT -> "LOG_COMMIT"
            LOG_CLEAR -> "LOG_CLEAR"
            LOG_COUNT -> "LOG_COUNT"
            STREAM_ENABLE -> "STREAM_ENABLE"
            else -> "OPCODE_0x%02X".format(opcode)
        }
    }

    object Status {
        const val OK = 0x00
        const val NO_DATA = 0x01
        const val BUSY = 0x02
        const val INVALID_PARAM = 0x03
        const val INVALID_STATE = 0x04
        const val NOT_IMPLEMENTED = 0x05
        const val NOT_ALLOWED = 0x06
        const val DEVICE_ERROR = 0x07

        fun name(status: Int): String = when (status) {
            OK -> "OK"
            NO_DATA -> "NO_DATA"
            BUSY -> "BUSY"
            INVALID_PARAM -> "INVALID_PARAM"
            INVALID_STATE -> "INVALID_STATE"
            NOT_IMPLEMENTED -> "NOT_IMPLEMENTED"
            NOT_ALLOWED -> "NOT_ALLOWED"
            DEVICE_ERROR -> "DEVICE_ERROR"
            else -> "UNKNOWN(0x%02X)".format(status)
        }

        /** User-facing reason for a non-OK status. */
        fun describe(status: Int): String = when (status) {
            NO_DATA -> "没有数据"
            BUSY -> "设备正忙"
            INVALID_PARAM -> "参数无效"
            INVALID_STATE -> "设备当前状态不允许"
            NOT_IMPLEMENTED -> "设备固件不支持该命令"
            NOT_ALLOWED -> "设备拒绝执行"
            DEVICE_ERROR -> "设备内部错误"
            else -> "未知状态"
        } + "（${name(status)}）"
    }

    const val RESET_REBOOT = 0x00
    const val RESET_FACTORY = 0x01

    const val MODE_NORMAL = 0x00
    const val MODE_SHIPPING = 0x01
    const val MODE_DEVELOPER = 0xFF

    /** SYS_STATUS_GET bit masks (firmware ble_proto_defs.h). */
    object SysStatus {
        const val RTC = 1L shl 0
        const val WDR_EN = 1L shl 1
        const val MEMFULL = 1L shl 2
        const val STREAM_EN = 1L shl 3
        const val I2C_DEV = 1L shl 4
        const val SPI_DEV = 1L shl 5
    }

    /** Safety key required by SYS_RESET / LOG_CLEAR. */
    val SAFETY_KEY = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())

    /** Data Stream chunk stream_id values. */
    const val STREAM_FIFO_LOG = 0x00
    const val STREAM_SENSOR = 0x01

    /** STREAM_ENABLE state argument. */
    const val STREAM_STATE_DISABLE = 0x00
    const val STREAM_STATE_ENABLE = 0x01

    /** STREAM_ENABLE object ids (firmware ble_proto_stream.c). */
    object StreamObj {
        const val CAP = 0x0B
        const val UV = 0x0C
        const val SLS1 = 0x0D
        const val SLS2 = 0x0E
        const val ACC = 0x0F
        const val GYR = 0x10
    }

    /** STREAM_ENABLE attr ids. */
    object StreamAttr {
        const val CAP_RAW = 0x06
        const val ACC_RAW = 0x02
        const val GYR_RAW = 0x02
        const val SLS_RAW = 0x03
        const val UV_RAW = 0x03
    }

    /** Customer serial number length (BLE_PROTO_SYS_SERNUM_LEN). */
    const val SERIAL_LENGTH = 14

    /** Control Point response header: [opcode][req_id][status]. */
    const val CP_HEADER_LENGTH = 3

    /** Data Stream chunk header: [stream_id][seq:2]. */
    const val CHUNK_HEADER_LENGTH = 3

    /** LOG_COLLECT final summary: [count:4][total_bytes:4][crc16:2]. */
    const val SUMMARY_LENGTH = 10

    /** Smallest ATT MTU that can carry one record (141 + 6 overhead). */
    const val MIN_ATT_MTU = 147

    /** Firmware CONFIG_BT_L2CAP_TX_MTU. */
    const val PREFERRED_ATT_MTU = 498

    /** LOG_COLLECT count meaning "everything after the cursor". */
    const val COLLECT_ALL = 0xFFFFFFFFL

    const val Y2K_UNIX_OFFSET = 946_684_800L

    /** Wire timestamps below this (2020-01-01 in Y2K seconds) are unsynced uptime. */
    const val Y2K_THRESHOLD_2020 = 631_152_000L

    /** Unix timestamps below this (2020-01-01) mean the device clock was never set. */
    const val UNIX_THRESHOLD_2020 = 1_577_836_800L

    /**
     * Device timestamps may be Y2K epoch (current firmware and BLE wire) or
     * Unix epoch (older FCB records). Values below 2020 in either epoch are
     * uncalibrated uptime seconds and are returned unchanged. Mirrors PC tool
     * `BleProto::toUnixTimestamp`.
     */
    fun wireToUnix(wireSeconds: Long): Long = when {
        wireSeconds >= UNIX_THRESHOLD_2020 -> wireSeconds
        wireSeconds >= Y2K_THRESHOLD_2020 -> wireSeconds + Y2K_UNIX_OFFSET
        else -> wireSeconds
    }

    fun isTimeSynced(unixSeconds: Long): Boolean = unixSeconds >= UNIX_THRESHOLD_2020
}
