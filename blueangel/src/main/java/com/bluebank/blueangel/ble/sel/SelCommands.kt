package com.bluebank.blueangel.ble.sel

/**
 * SEL command identifiers, aligned with the firmware command table
 * (BlueAngel src/middleware/sel/sel_cmds.c).
 *
 * Data sync is push-based: the firmware ble_sync module periodically
 * (default 10 min) walks the FCB log and pushes aggregated records as
 * NOTIFY frames; there are no host-side fetch/confirm commands.
 */
object SelCommands {

    const val GROUP_SYSTEM = 0x00
    const val GROUP_ACQUISITION = 0x01
    const val GROUP_CALIBRATION = 0x02 // not implemented in firmware yet (NACK)
    const val GROUP_SENSORS = 0x03

    // ---- Group 0: system ----
    const val CMD_GET_FW_VERSION = 0x00
    const val CMD_GET_TIME = 0x01
    const val CMD_SET_TIME = 0x02
    const val CMD_GET_SERIAL = 0x03
    const val CMD_SET_SERIAL = 0x04
    const val CMD_GET_HW_VERSION = 0x05
    const val CMD_GET_BATTERY = 0x07
    const val CMD_ERASE_SETTINGS = 0x08

    // ---- Group 1: acquisition ----
    /** ACK with the acquisition start timestamp (LE32); NACK when not acquiring. */
    const val CMD_GET_ACQUISITION_TIMESTAMP = 0x02

    /** Flip acquisition on/off; no params, ACK only. */
    const val CMD_TOGGLE_ACQUISITION = 0x03

    // ---- Group 2: calibration (not implemented in firmware yet) ----
    const val CMD_CALIB_START = 0x00
    const val CMD_CALIB_STATUS = 0x01

    // ---- Group 3: sensors ----
    /** Enable/disable physical sensors. Param: imu_enable (uint8, 0/1). ACK only. */
    const val CMD_SET_ENABLED_SENSORS = 0x00

    // ---- NOTIFY record IDs (firmware src/app/data/fcb_ids.h) ----
    const val RECORD_IMU_AGG = 22
    const val RECORD_SLS1_AGG = 27
    const val RECORD_SLS2_AGG = 32
    const val RECORD_UV_AGG = 37
    const val RECORD_WEAR_EVENT = 42
    const val RECORD_COUNTER = 43

    /** Map a NOTIFY record id to a [SensorType], or null for system records. */
    fun sensorTypeOfRecord(recordId: Int): SensorType? = when (recordId) {
        RECORD_IMU_AGG -> SensorType.IMU
        RECORD_SLS1_AGG -> SensorType.SLS1
        RECORD_SLS2_AGG -> SensorType.SLS2
        RECORD_UV_AGG -> SensorType.UV
        else -> null
    }

    /** Human-readable name of a NOTIFY record id, for logging. */
    fun recordName(recordId: Int): String = when (recordId) {
        RECORD_IMU_AGG -> "IMU_AGG"
        RECORD_SLS1_AGG -> "SLS1_AGG"
        RECORD_SLS2_AGG -> "SLS2_AGG"
        RECORD_UV_AGG -> "UV_AGG"
        RECORD_WEAR_EVENT -> "WEAR_EVENT"
        RECORD_COUNTER -> "COUNTER"
        else -> "id=$recordId"
    }
}
