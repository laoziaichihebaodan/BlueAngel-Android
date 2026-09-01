package com.bluebank.blueangel.ble.sel

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Aggregated sensor record pulled from the device FCB log. */
data class SensorRecord(
    val sensor: SensorType,
    val timestamp: Long,
    val body: ByteArray,
) {
    override fun equals(other: Any?) = other is SensorRecord && sensor == other.sensor &&
        timestamp == other.timestamp && body.contentEquals(other.body)
    override fun hashCode() = 31 * (31 * sensor.hashCode() + timestamp.hashCode()) + body.contentHashCode()
}

/** Calibration state of one sensor. */
data class CalibrationStatus(
    val sensor: SensorType,
    val calibrated: Boolean,
    val lastCalibrationTs: Long,
)

/**
 * High-level SEL API. All functions are suspending and serialized through
 * the [SelProtocol] queue; callers never deal with frames.
 *
 * This is intentionally a lightweight facade created from the active protocol,
 * not a Hilt singleton: the protocol instance changes after reconnect.
 */
class SelManager(private val protocol: SelProtocol) {

    suspend fun getFirmwareVersion(): String =
        String(send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_FW_VERSION))

    suspend fun getHardwareVersion(): String =
        String(send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_HW_VERSION))

    suspend fun getSerialNumber(): String =
        String(send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_SERIAL)).trim('\u0000')

    suspend fun getDeviceTime(): Long {
        val data = send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_TIME)
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
    }

    suspend fun syncTime(epochSeconds: Long = System.currentTimeMillis() / 1000) {
        val params = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(epochSeconds.toInt()).array()
        send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_SET_TIME, params)
    }

    suspend fun getBatteryLevel(): Int {
        val data = send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_GET_BATTERY)
        return data.firstOrNull()?.toInt()?.and(0xFF) ?: -1
    }

    suspend fun eraseSettings() {
        send(SelCommands.GROUP_SYSTEM, SelCommands.CMD_ERASE_SETTINGS)
    }

    suspend fun fetchRecords(
        sensor: SensorType,
        sinceTs: Long,
        maxCount: Int = 32,
    ): List<SensorRecord> {
        val params = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .put(sensor.id.toByte())
            .putInt(sinceTs.toInt())
            .putShort(maxCount.toShort())
            .array()
        val data = send(SelCommands.GROUP_DATA_SYNC, SelCommands.CMD_SYNC_FETCH, params)
        return parseRecords(sensor, data)
    }

    suspend fun confirmSync(sensor: SensorType, lastTs: Long) {
        val params = ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
            .put(sensor.id.toByte())
            .putInt(lastTs.toInt())
            .array()
        send(SelCommands.GROUP_DATA_SYNC, SelCommands.CMD_SYNC_CONFIRM, params)
    }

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

    suspend fun getUserSettings(): UserSettings =
        UserSettings.decode(send(SelCommands.GROUP_USER_SETTINGS, SelCommands.CMD_SETTINGS_GET))

    suspend fun setUserSettings(settings: UserSettings) {
        send(SelCommands.GROUP_USER_SETTINGS, SelCommands.CMD_SETTINGS_SET, settings.encode())
    }

    private suspend fun send(group: Int, command: Int, params: ByteArray = byteArrayOf()) =
        protocol.send(group, command, params)

    private fun parseRecords(sensor: SensorType, data: ByteArray): List<SensorRecord> {
        val out = mutableListOf<SensorRecord>()
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        while (buf.remaining() >= 5) {
            val ts = buf.int.toLong() and 0xFFFFFFFFL
            val len = buf.get().toInt() and 0xFF
            if (buf.remaining() < len) break
            val body = ByteArray(len).also { buf.get(it) }
            out.add(SensorRecord(sensor, ts, body))
        }
        return out
    }
}
