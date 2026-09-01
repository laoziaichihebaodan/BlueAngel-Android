package com.bluebank.blueangel.ble.sel

/**
 * SEL command identifiers.
 *
 * Group 0 (system) matches the current firmware implementation.
 * Groups 1-3 are Android-side proposals and are answered by MockSelChannel
 * until the firmware lands them.
 */
object SelCommands {

    const val GROUP_SYSTEM = 0x00
    const val GROUP_DATA_SYNC = 0x01
    const val GROUP_CALIBRATION = 0x02
    const val GROUP_USER_SETTINGS = 0x03
    const val GROUP_NOTIFY_ALERTS = 0x80

    // ---- Group 0: system (implemented in firmware) ----
    const val CMD_GET_FW_VERSION = 0x00
    const val CMD_GET_TIME = 0x01
    const val CMD_SET_TIME = 0x02
    const val CMD_GET_SERIAL = 0x03
    const val CMD_SET_SERIAL = 0x04
    const val CMD_GET_HW_VERSION = 0x05
    const val CMD_GET_BATTERY = 0x07
    const val CMD_ERASE_SETTINGS = 0x08

    // ---- Group 1: data sync (TBD with firmware) ----
    const val CMD_SYNC_FETCH = 0x00
    const val CMD_SYNC_CONFIRM = 0x01

    // ---- Group 2: calibration (TBD with firmware) ----
    const val CMD_CALIB_START = 0x00
    const val CMD_CALIB_STATUS = 0x01

    // ---- Group 3: user settings (TBD with firmware) ----
    const val CMD_SETTINGS_GET = 0x00
    const val CMD_SETTINGS_SET = 0x01

    // ---- Group 0x80: async NOTIFY events (TBD with firmware) ----
    const val NOTIFY_UV_HIGH = 0x01
    const val NOTIFY_LOW_BATTERY = 0x02
    const val NOTIFY_DEVICE_ERROR = 0x03
}
