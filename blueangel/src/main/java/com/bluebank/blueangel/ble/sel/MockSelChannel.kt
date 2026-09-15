package com.bluebank.blueangel.ble.sel

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Fake [SelChannel] answering SEL commands on behalf of the firmware.
 *
 * Groups 0/1/3 mirror the firmware command table (sel_cmds.c). Group 2
 * (calibration) is not implemented in the firmware yet; the mock answers it
 * with deterministic canned data so the calibration UI can be developed.
 *
 * ACK frames use the GlassLab payload format: [group][cmd][...data].
 * NOTIFY frames use the firmware ble_sync format: [record_id][ts LE32][body].
 */
class MockSelChannel : SelChannel {

    private val _incoming = MutableSharedFlow<ByteArray>(extraBufferCapacity = 32)
    override val incoming: Flow<ByteArray> = _incoming

    override var isConnected: Boolean = true
        private set

    private var unixTime: Long = System.currentTimeMillis() / 1000
    private var serial: ByteArray = "MOCK-SN-00000001".toByteArray().copyOf(16)
    private var acquiring = false
    private var acquisitionStartTs: Long = 0
    private var imuEnabled = true
    private val calibrationStartedAt = mutableMapOf<Int, Long>()

    private val customHandlers = mutableMapOf<Pair<Int, Int>, (ByteArray) -> ByteArray>()

    /** Register/override a handler for (group, command) -> ACK data (after the echoed group/cmd). */
    fun respondWith(group: Int, command: Int, handler: (params: ByteArray) -> ByteArray) {
        customHandlers[group to command] = handler
    }

    /**
     * Simulate a device-initiated NOTIFY frame carrying one FCB record
     * (firmware ble_sync format: [record_id][ts LE32][body]).
     */
    suspend fun emitRecord(recordId: Int, timestamp: Long = System.currentTimeMillis() / 1000, body: ByteArray = byteArrayOf()) {
        val payload = ByteBuffer.allocate(5 + body.size).order(ByteOrder.LITTLE_ENDIAN)
            .put(recordId.toByte())
            .putInt(timestamp.toInt())
            .put(body)
            .array()
        val frame = LuxFrame(
            address = LuxFrame.ADDR_DEV_TO_HOST,
            type = LuxFrame.Type.NOTIFY,
            payload = payload,
        )
        _incoming.emit(frame.encode())
    }

    /** Simulate an aggregated UV record push (FCB_ID_UV_AGG body: dose, uva_s, uvb_s). */
    suspend fun emitUvAggRecord(
        cumulativeDose: Int = 2_500,
        uvaExposureSec: Int = 300,
        uvbExposureSec: Int = 120,
    ) {
        val body = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(cumulativeDose)
            .putInt(uvaExposureSec)
            .putInt(uvbExposureSec)
            .array()
        emitRecord(SelCommands.RECORD_UV_AGG, body = body)
    }

    /** Simulate a wear/unwear event (FCB_ID_WEAR_EVENT body: 0 = unwear, 1 = wear). */
    suspend fun emitWearEvent(worn: Boolean = true) {
        emitRecord(SelCommands.RECORD_WEAR_EVENT, body = byteArrayOf(if (worn) 1 else 0))
    }

    override suspend fun write(frame: ByteArray) {
        if (!isConnected) throw SelDisconnectedException()
        val cmd = LuxFrame.parse(frame) ?: throw SelProtocolException("mock: bad frame")
        delay(20) // simulate BLE round-trip

        val params = if (cmd.payload.size > 2) cmd.payload.copyOfRange(2, cmd.payload.size)
        else byteArrayOf()

        val ackData: ByteArray? = customHandlers[cmd.group to cmd.command]?.invoke(params)
            ?: defaultHandler(cmd.group, cmd.command, params)

        val response = if (ackData != null) {
            LuxFrame(
                address = LuxFrame.ADDR_DEV_TO_HOST,
                type = LuxFrame.Type.ACK,
                // GlassLab ACK payload: echo [group][cmd], then handler output.
                payload = byteArrayOf(cmd.group.toByte(), cmd.command.toByte()) + ackData,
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
                SelCommands.CMD_GET_BATTERY -> byteArrayOf(100, 0, 0)
                SelCommands.CMD_ERASE_SETTINGS -> {
                    calibrationStartedAt.clear()
                    byteArrayOf()
                }
                else -> null
            }

            SelCommands.GROUP_ACQUISITION -> when (command) {
                SelCommands.CMD_GET_ACQUISITION_TIMESTAMP -> {
                    // Firmware NACKs while acquisition is off.
                    if (!acquiring) return null
                    ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
                        .putInt(acquisitionStartTs.toInt())
                        .array()
                }
                SelCommands.CMD_TOGGLE_ACQUISITION -> {
                    if (params.isNotEmpty()) return null
                    acquiring = !acquiring
                    if (acquiring) acquisitionStartTs = unixTime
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

            SelCommands.GROUP_SENSORS -> when (command) {
                SelCommands.CMD_SET_ENABLED_SENSORS -> {
                    if (params.size != 1) return null
                    imuEnabled = params[0] != 0.toByte()
                    byteArrayOf()
                }
                else -> null
            }

            else -> null
        }

    override fun close() {
        isConnected = false
    }
}
