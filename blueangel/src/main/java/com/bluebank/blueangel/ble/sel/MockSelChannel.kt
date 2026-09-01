package com.bluebank.blueangel.ble.sel

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fake [SelChannel] answering SEL commands on behalf of the firmware.
 *
 * Group 0 mirrors the current firmware. Groups that are still missing in the
 * firmware (sync, calibration, settings, async alerts) return deterministic
 * canned data so Android can be developed and tested end-to-end.
 */
class MockSelChannel : SelChannel {

    private val _incoming = MutableSharedFlow<ByteArray>(extraBufferCapacity = 32)
    override val incoming: Flow<ByteArray> = _incoming

    override var isConnected: Boolean = true
        private set

    private var unixTime: Long = System.currentTimeMillis() / 1000
    private var serial: ByteArray = "MOCK-SN-00000001".toByteArray().copyOf(16)
    private var userSettings: ByteArray = UserSettings().encode()
    private val calibrationStartedAt = mutableMapOf<Int, Long>()
    private val confirmedSync = mutableMapOf<Int, Long>()

    private val customHandlers = mutableMapOf<Pair<Int, Int>, (ByteArray) -> ByteArray>()

    /** Register/override a handler for (group, command) -> ACK payload. */
    fun respondWith(group: Int, command: Int, handler: (params: ByteArray) -> ByteArray) {
        customHandlers[group to command] = handler
    }

    /** Simulate a device-initiated NOTIFY frame. */
    suspend fun emitNotify(group: Int, command: Int, data: ByteArray = byteArrayOf()) {
        val frame = LuxFrame(
            address = LuxFrame.ADDR_DEV_TO_HOST,
            type = LuxFrame.Type.NOTIFY,
            payload = byteArrayOf(group.toByte(), command.toByte()) + data,
        )
        _incoming.emit(frame.encode())
    }

    suspend fun emitUvHighAlert(uvIndexMilli: Int = 8_500) {
        val data = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(uvIndexMilli).array()
        emitNotify(SelCommands.GROUP_NOTIFY_ALERTS, SelCommands.NOTIFY_UV_HIGH, data)
    }

    suspend fun emitDeviceError(errorCode: Int = 0x1001) {
        val data = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(errorCode).array()
        emitNotify(SelCommands.GROUP_NOTIFY_ALERTS, SelCommands.NOTIFY_DEVICE_ERROR, data)
    }

    override suspend fun write(frame: ByteArray) {
        if (!isConnected) throw SelDisconnectedException()
        val cmd = LuxFrame.parse(frame) ?: throw SelProtocolException("mock: bad frame")
        delay(20) // simulate BLE round-trip

        val params = if (cmd.payload.size > 2) cmd.payload.copyOfRange(2, cmd.payload.size)
        else byteArrayOf()

        val ackPayload: ByteArray? = customHandlers[cmd.group to cmd.command]?.invoke(params)
            ?: defaultHandler(cmd.group, cmd.command, params)

        val response = if (ackPayload != null) {
            LuxFrame(
                address = LuxFrame.ADDR_DEV_TO_HOST,
                type = LuxFrame.Type.ACK,
                payload = byteArrayOf(0x00) + ackPayload,
            )
        } else {
            LuxFrame(
                address = LuxFrame.ADDR_DEV_TO_HOST,
                type = LuxFrame.Type.NACK,
                payload = byteArrayOf(LuxFrame.NACK_INVALID_COMMAND.toByte()),
            )
        }
        _incoming.emit(response.encode())
    }

    private fun defaultHandler(group: Int, command: Int, params: ByteArray): ByteArray? =
        when (group) {
            SelCommands.GROUP_SYSTEM -> when (command) {
                SelCommands.CMD_GET_FW_VERSION -> "1.0.0-mock".toByteArray()
                SelCommands.CMD_GET_TIME -> ByteBuffer.allocate(4)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .putInt(unixTime.toInt())
                    .array()
                SelCommands.CMD_SET_TIME -> {
                    if (params.size != 4) return null
                    unixTime = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN).int.toLong()
                    byteArrayOf()
                }
                SelCommands.CMD_GET_SERIAL -> serial
                SelCommands.CMD_SET_SERIAL -> {
                    if (params.size == 16) {
                        serial = params.copyOf()
                        byteArrayOf()
                    } else null
                }
                SelCommands.CMD_GET_HW_VERSION -> "06-15-026".toByteArray()
                SelCommands.CMD_GET_BATTERY -> byteArrayOf(87, 0, 0)
                SelCommands.CMD_ERASE_SETTINGS -> {
                    userSettings = UserSettings().encode()
                    calibrationStartedAt.clear()
                    confirmedSync.clear()
                    byteArrayOf()
                }
                else -> null
            }

            SelCommands.GROUP_DATA_SYNC -> when (command) {
                SelCommands.CMD_SYNC_FETCH -> buildSyncResponse(params)
                SelCommands.CMD_SYNC_CONFIRM -> {
                    if (params.size < 5) return null
                    val buf = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)
                    confirmedSync[buf.get().toInt() and 0xFF] = buf.int.toLong() and 0xFFFFFFFFL
                    byteArrayOf()
                }
                else -> null
            }

            SelCommands.GROUP_CALIBRATION -> when (command) {
                SelCommands.CMD_CALIB_START -> {
                    if (params.isEmpty()) return null
                    val sensorId = params[0].toInt() and 0xFF
                    calibrationStartedAt[sensorId] = System.currentTimeMillis() / 1000
                    byteArrayOf()
                }
                SelCommands.CMD_CALIB_STATUS -> {
                    if (params.isEmpty()) return null
                    val sensorId = params[0].toInt() and 0xFF
                    val startedAt = calibrationStartedAt[sensorId]
                    if (startedAt == null) {
                        byteArrayOf(0, 0, 0, 0, 0)
                    } else {
                        ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
                            .put(1)
                            .putInt(startedAt.toInt())
                            .array()
                    }
                }
                else -> null
            }

            SelCommands.GROUP_USER_SETTINGS -> when (command) {
                SelCommands.CMD_SETTINGS_GET -> userSettings
                SelCommands.CMD_SETTINGS_SET -> {
                    if (params.size == UserSettings.SIZE) {
                        userSettings = params.copyOf()
                        byteArrayOf()
                    } else null
                }
                else -> null
            }

            else -> null
        }

    /**
     * Build deterministic pseudo-history for the proposed sync protocol.
     * Request: [sensor_id, since_ts(4 LE), max_count(2 LE)].
     * Response: repeated [ts(4 LE), len(1), body(8)].
     */
    private fun buildSyncResponse(params: ByteArray): ByteArray? {
        if (params.size < 7) return null
        val request = ByteBuffer.wrap(params).order(ByteOrder.LITTLE_ENDIAN)
        val sensorId = request.get().toInt() and 0xFF
        val sinceTs = request.int.toLong() and 0xFFFFFFFFL
        val maxCount = request.short.toInt() and 0xFFFF
        val sensor = SensorType.of(sensorId) ?: return null

        val now = System.currentTimeMillis() / 1000
        var firstTs = if (sinceTs == 0L) now - 60 * 60 else sinceTs + 60
        if (firstTs > now) return byteArrayOf()

        val available = ((now - firstTs) / 60 + 1).toInt().coerceAtMost(maxCount).coerceAtMost(8)
        val response = ByteBuffer.allocate(available * (4 + 1 + 8)).order(ByteOrder.LITTLE_ENDIAN)
        repeat(available) { index ->
            val ts = firstTs + index * 60
            val body = mockBody(sensor, ts, index)
            response.putInt(ts.toInt())
            response.put(body.size.toByte())
            response.put(body)
        }
        return response.array()
    }

    private fun mockBody(sensor: SensorType, timestamp: Long, index: Int): ByteArray {
        val buffer = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        when (sensor) {
            SensorType.CAP -> buffer
                .putInt(90 + index)
                .putInt(80)
            SensorType.IMU -> buffer
                .putShort((10 + index).toShort())
                .putShort((-20 + index).toShort())
                .putShort((990 + index).toShort())
                .putShort(index.toShort())
            SensorType.SLS1 -> buffer
                .putInt(1000 + index * 10)
                .putInt(20 + index)
            SensorType.SLS2 -> buffer
                .putInt(1100 + index * 10)
                .putInt(30 + index)
            SensorType.UV -> buffer
                .putInt((2500 + index * 125))
                .putInt((timestamp % 10_000).toInt())
        }
        return buffer.array()
    }

    override fun close() {
        isConnected = false
    }
}
