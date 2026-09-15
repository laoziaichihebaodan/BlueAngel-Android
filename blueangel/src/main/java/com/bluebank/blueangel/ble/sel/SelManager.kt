package com.bluebank.blueangel.ble.sel

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Calibration state of one sensor. */
data class CalibrationStatus(
    val sensor: SensorType,
    val calibrated: Boolean,
    val lastCalibrationTs: Long,
)

/**
 * High-level SEL API, aligned with the firmware command table
 * (BlueAngel src/middleware/sel/sel_cmds.c).
 *
 * All functions are suspending and serialized through the [SelProtocol]
 * queue; callers never deal with frames.
 *
 * Sensor data sync is NOT pull-based: the firmware pushes aggregated FCB
 * records as NOTIFY frames (see [SelProtocol.events]); there are no
 * fetch/confirm commands.
 *
 * This is intentionally a lightweight facade created from the active protocol,
 * not a Hilt singleton: the protocol instance changes after reconnect.
 */
class SelManager(private val protocol: SelProtocol) {

    // ---- Group 0: system ----

    suspend fun getFirmwareVersion(): String =
        String(send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_FW_VERSION))

    suspend fun getHardwareVersion(): String =
        String(send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_HW_VERSION))

    suspend fun getSerialNumber(): String =
        String(send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_SERIAL)).trim(0.toChar())

    suspend fun getDeviceTime(): Long {
        val data = send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_TIME)
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    suspend fun syncTime(epochSeconds: Long = System.currentTimeMillis() / 1000) {
        val params = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(epochSeconds.toInt()).array()
        send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_SET_TIME, params)
    }

    /** ACK payload: [pct, mah_lo, mah_hi]; returns the percentage. */
    suspend fun getBatteryLevel(): Int {
        val data = send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_BATTERY)
        return data.firstOrNull()?.toInt()?.and(0xFF) ?: -1
    }

    suspend fun eraseSettings() {
        send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_ERASE_SETTINGS)
    }

    // ---- Group 1: acquisition ----

    /**
     * Acquisition start timestamp in unix seconds.
     *
     * The firmware NACKs this command while acquisition is off, so callers can
     * use it as an acquisition-state probe.
     */
    suspend fun getAcquisitionTimestamp(): Long {
        val data = send(SelCommands.GROUP_ACQUISITION, SelCommands.CMD_GET_ACQUISITION_TIMESTAMP)
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    /** Flip the device acquisition state (start <-> stop). */
    suspend fun toggleAcquisition() {
        send(SelCommands.GROUP_ACQUISITION, SelCommands.CMD_TOGGLE_ACQUISITION)
    }

    // ---- Group 3: sensors ----

    /** Enable/disable the IMU sensor on the device. */
    suspend fun setImuEnabled(enabled: Boolean) {
        send(
            SelCommands.GROUP_SENSORS,
            SelCommands.CMD_SET_ENABLED_SENSORS,
            byteArrayOf(if (enabled) 1 else 0),
        )
    }

    // ---- Group 2: calibration (not implemented in firmware yet; NACKs on a
    // real device, answered by MockSelChannel for development) ----

    suspend fun startCalibration(sensor: SensorType) {
        send(
            SelCommands.GROUP_CALIBRATION,
            SelCommands.CMD_CALIB_START,
            byteArrayOf(sensor.id.toByte()),
        )
    }

    suspend fun getCalibrationStatus(sensor: SensorType): CalibrationStatus {
        val data = send(
            SelCommands.GROUP_CALIBRATION,
            SelCommands.CMD_CALIB_STATUS,
            byteArrayOf(sensor.id.toByte()),
        )
        return if (data.size >= 5) {
            CalibrationStatus(
                sensor = sensor,
                calibrated = data[0] != 0.toByte(),
                lastCalibrationTs = ByteBuffer.wrap(data, 1, 4)
                    .order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL,
            )
        } else {
            CalibrationStatus(sensor, calibrated = false, lastCalibrationTs = 0)
        }
    }

    private suspend fun send(group: Int, command: Int, params: ByteArray = byteArrayOf()) =
        protocol.send(group, command, params)
}
