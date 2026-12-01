package com.bluebank.blueangel.ble.proto

import com.bluebank.blueangel.ble.proto.BleProtoDefs.Op
import com.bluebank.blueangel.ble.proto.BleProtoDefs.Status
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Drives [BleProtoClient] against an in-memory device that follows the
 * firmware behaviour (ble_proto_cmd.c / ble_proto_log.c).
 */
class BleProtoClientTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    /** Minimal firmware stand-in. */
    private class FakeDevice(override var mtu: Int = 498) : ProtoChannel {
        override val incoming = Channel<ProtoEvent>(Channel.UNLIMITED)
        val writes = mutableListOf<ByteArray>()

        var records: List<ByteArray> = emptyList()
        var corruptCrc = false
        var dropSecondChunk = false
        var silentAfterAck = false
        var committed: Long? = null
        var clearing = false

        fun indicate(opcode: Int, reqId: Int, status: Int, data: ByteArray = ByteArray(0)) {
            incoming.trySend(
                ProtoEvent.ControlPoint(byteArrayOf(opcode.toByte(), reqId.toByte(), status.toByte()) + data)
            )
        }

        override suspend fun writeControlPoint(frame: ByteArray) {
            writes += frame
            val opcode = frame.u8(0)
            val reqId = frame.u8(1)
            val payload = frame.copyOfRange(2, frame.size)
            when (opcode) {
                Op.SYS_PROTVERSION_GET -> indicate(opcode, reqId, Status.OK, byteArrayOf(0, 3))
                Op.SYS_FWVERSION_GET -> indicate(opcode, reqId, Status.OK, byteArrayOf(1, 2, 0x2C, 0x01))
                Op.SYS_HWVERSION_GET -> indicate(opcode, reqId, Status.OK, byteArrayOf(2, 0))
                Op.SYS_SERNUM_GET -> {
                    val value = "SN12345".toByteArray().copyOf(16)
                    indicate(opcode, reqId, Status.OK, byteArrayOf(16) + value)
                }
                Op.SYS_DATETIME_GET -> indicate(opcode, reqId, Status.OK, le32(WIRE_TIME))
                Op.SYS_DATETIME_SET, Op.SYS_RESET -> indicate(opcode, reqId, Status.OK)
                Op.SYS_SERNUM_SET, Op.SYS_MODE_SET -> indicate(opcode, reqId, Status.OK)
                Op.LOG_CLEAR -> indicate(opcode, reqId, if (clearing) Status.BUSY else Status.OK)
                Op.SYS_MODE_GET -> indicate(opcode, reqId, Status.NOT_IMPLEMENTED)
                Op.LOG_COUNT -> indicate(opcode, reqId, Status.OK, le32(records.size.toLong()))
                Op.LOG_COMMIT -> {
                    committed = payload.u32(0)
                    indicate(opcode, reqId, Status.OK)
                }
                Op.LOG_COLLECT -> collect(reqId)
            }
        }

        private fun collect(reqId: Int) {
            if (records.isEmpty()) {
                indicate(Op.LOG_COLLECT, reqId, Status.NO_DATA)
                return
            }
            indicate(Op.LOG_COLLECT, reqId, Status.OK)
            if (silentAfterAck) return

            var crc = 0
            // Three records per chunk, like a 498-byte MTU allows.
            records.chunked(3).forEachIndexed { seq, group ->
                var chunk = byteArrayOf(0x00, (seq and 0xFF).toByte(), (seq shr 8).toByte())
                group.forEach { record ->
                    crc = Crc16Kermit.update(crc, record)
                    chunk += record
                }
                if (!(dropSecondChunk && seq == 1)) incoming.trySend(ProtoEvent.Stream(chunk))
            }
            if (corruptCrc) crc = crc xor 0x0001
            val summary = le32(records.size.toLong()) +
                le32(records.size * 141L) +
                byteArrayOf((crc and 0xFF).toByte(), (crc shr 8).toByte())
            indicate(Op.LOG_COLLECT, reqId, Status.OK, summary)
        }
    }

    private fun run(block: suspend () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    @Test
    fun sysCommandsDecodeLikeThePcTool() = run {
        val client = BleProtoClient(FakeDevice(), scope)
        assertEquals("0.3", client.getProtocolVersion().toString())
        assertEquals("1.2.300", client.getFirmwareVersion().toString())
        assertEquals(2, client.getHardwareStage())
        assertEquals("SN12345", client.getSerialNumber())
        val time = client.getDateTime()
        assertEquals(WIRE_TIME + BleProtoDefs.Y2K_UNIX_OFFSET, time.unixSeconds)
        assertTrue(time.isSynced)
    }

    @Test
    fun requestFrameIsOpcodeReqIdPayload() = run {
        val device = FakeDevice()
        val client = BleProtoClient(device, scope)
        client.setDateTime(BleProtoDefs.Y2K_UNIX_OFFSET + 0x01020304)
        client.reset()

        val setTime = device.writes[0]
        assertEquals(Op.SYS_DATETIME_SET, setTime.u8(0))
        assertEquals(1, setTime.u8(1))
        assertArrayEquals(byteArrayOf(0x04, 0x03, 0x02, 0x01), setTime.copyOfRange(2, 6))

        val reset = device.writes[1]
        assertEquals(2, reset.u8(1))
        assertArrayEquals(
            byteArrayOf(0x00, 0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()),
            reset.copyOfRange(2, reset.size),
        )
    }

    @Test
    fun provisioningFramesMatchTheFirmwareLayout() = run {
        val device = FakeDevice()
        val client = BleProtoClient(device, scope)
        client.setSerialNumber("AB-12")
        client.setMode(BleProtoDefs.MODE_DEVELOPER)
        client.reset(factory = true)
        client.clearLog()

        // SYS_SERNUM_SET: [16][value zero-padded to 16].
        val serial = device.writes[0]
        assertEquals(Op.SYS_SERNUM_SET, serial.u8(0))
        assertEquals(2 + 17, serial.size)
        assertEquals(16, serial.u8(2))
        assertArrayEquals("AB-12".toByteArray().copyOf(16), serial.copyOfRange(3, 19))

        val mode = device.writes[1]
        assertEquals(Op.SYS_MODE_SET, mode.u8(0))
        assertArrayEquals(byteArrayOf(0xFF.toByte()), mode.copyOfRange(2, mode.size))

        val key = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())
        val factory = device.writes[2]
        assertEquals(Op.SYS_RESET, factory.u8(0))
        assertArrayEquals(byteArrayOf(0x01) + key, factory.copyOfRange(2, factory.size))

        val clear = device.writes[3]
        assertEquals(Op.LOG_CLEAR, clear.u8(0))
        assertArrayEquals(key, clear.copyOfRange(2, clear.size))
    }

    @Test
    fun invalidSerialIsRejectedLocally() = run {
        val device = FakeDevice()
        val client = BleProtoClient(device, scope)
        for (bad in listOf("", "12345678901234567", "AB 12", "序列号")) {
            try {
                client.setSerialNumber(bad)
                fail("expected IllegalArgumentException for '$bad'")
            } catch (_: IllegalArgumentException) {
            }
        }
        assertTrue(device.writes.isEmpty())
    }

    @Test
    fun clearWhileBusyReportsBusy() = run {
        val device = FakeDevice().apply { clearing = true }
        try {
            BleProtoClient(device, scope).clearLog()
            fail("expected ProtoStatusException")
        } catch (e: ProtoStatusException) {
            assertEquals(Status.BUSY, e.status)
        }
    }

    @Test
    fun nonOkStatusBecomesException() = run {
        val client = BleProtoClient(FakeDevice(), scope)
        try {
            client.getMode()
            fail("expected ProtoStatusException")
        } catch (e: ProtoStatusException) {
            assertEquals(Status.NOT_IMPLEMENTED, e.status)
        }
    }

    @Test
    fun collectVerifiesAndConvertsTimestamps() = run {
        val device = FakeDevice().apply { records = List(7) { wireRecord(WIRE_TIME + it) } }
        val client = BleProtoClient(device, scope)
        assertEquals(7L, client.getLogCount())

        var lastProgress = 0
        val result = client.collectLog { lastProgress = it }

        assertEquals(7, result.count)
        assertEquals(7, lastProgress)
        assertEquals(0, result.lostFrames)
        result.records.forEachIndexed { index, bytes ->
            val record = FcbRecord(bytes)
            assertTrue(record.isValid)
            assertEquals(WIRE_TIME + index + BleProtoDefs.Y2K_UNIX_OFFSET, record.timestamp)
        }
        // Nothing is committed until the caller has stored the records.
        assertEquals(null, device.committed)
        client.commitLog(result.count)
        assertEquals(7L, device.committed)
    }

    @Test
    fun collectWithNoDataReturnsEmptyWithoutCommit() = run {
        val device = FakeDevice()
        val result = BleProtoClient(device, scope).collectLog()
        assertEquals(0, result.count)
        assertEquals(null, device.committed)
    }

    @Test
    fun crcMismatchFailsAndCancelsOnDevice() = run {
        val device = FakeDevice().apply {
            records = List(4) { wireRecord(WIRE_TIME + it) }
            corruptCrc = true
        }
        try {
            BleProtoClient(device, scope).collectLog()
            fail("expected ProtoDataException")
        } catch (e: ProtoDataException) {
            assertTrue(e.message!!.contains("CRC"))
        }
        assertEquals("transfer must be aborted with LOG_COMMIT[0]", 0L, device.committed)
    }

    @Test
    fun lostChunkIsDetectedByCount() = run {
        val device = FakeDevice().apply {
            records = List(9) { wireRecord(WIRE_TIME + it) }
            dropSecondChunk = true
        }
        try {
            BleProtoClient(device, scope).collectLog()
            fail("expected ProtoDataException")
        } catch (e: ProtoDataException) {
            assertTrue(e.message!!.contains("条数不一致"))
        }
        assertEquals(0L, device.committed)
    }

    @Test
    fun smallMtuIsRejectedBeforeTalkingToTheDevice() = run {
        val device = FakeDevice(mtu = 23).apply { records = listOf(wireRecord(WIRE_TIME)) }
        try {
            BleProtoClient(device, scope).collectLog()
            fail("expected ProtoDataException")
        } catch (e: ProtoDataException) {
            assertTrue(e.message!!.contains("MTU"))
        }
        assertTrue(device.writes.isEmpty())
    }

    @Test
    fun streamSilenceTimesOutAndCancels() = run {
        val device = FakeDevice().apply {
            records = listOf(wireRecord(WIRE_TIME))
            silentAfterAck = true
        }
        try {
            BleProtoClient(device, scope).collectLog()
            fail("expected ProtoDataException")
        } catch (e: ProtoDataException) {
            assertTrue(e.message!!.contains("超时"))
        }
        assertEquals(0L, device.committed)
    }

    @Test
    fun closedLinkFailsPendingRequest() = run {
        val device = object : ProtoChannel {
            override val incoming = Channel<ProtoEvent>(Channel.UNLIMITED)
            override val mtu = 498
            override suspend fun writeControlPoint(frame: ByteArray) {
                incoming.close() // link drops right after the write
            }
        }
        try {
            BleProtoClient(device, scope).getFirmwareVersion()
            fail("expected ProtoDisconnectedException")
        } catch (_: ProtoDisconnectedException) {
        }
    }

    @Test
    fun setDateTimeRejectsOverflowBeyondUnixUint32() = run {
        val device = FakeDevice()
        val client = BleProtoClient(device, scope)
        try {
            client.setDateTime(0x1_0000_0000L)
            fail("expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
        }
        assertTrue(device.writes.isEmpty())
    }

    @Test
    fun nonOkShortSummaryFailsCollectImmediately() = run {
        val device = object : ProtoChannel {
            override val incoming = Channel<ProtoEvent>(Channel.UNLIMITED)
            override val mtu = 498
            var committed: Long? = null
            override suspend fun writeControlPoint(frame: ByteArray) {
                val op = frame.u8(0)
                val req = frame.u8(1)
                when (op) {
                    Op.LOG_COLLECT -> {
                        incoming.trySend(ProtoEvent.ControlPoint(byteArrayOf(op.toByte(), req.toByte(), Status.OK.toByte())))
                        incoming.trySend(ProtoEvent.ControlPoint(byteArrayOf(op.toByte(), req.toByte(), Status.DEVICE_ERROR.toByte())))
                    }
                    Op.LOG_COMMIT -> {
                        committed = frame.u32(2)
                        incoming.trySend(ProtoEvent.ControlPoint(byteArrayOf(op.toByte(), req.toByte(), Status.OK.toByte())))
                    }
                }
            }
        }
        try {
            BleProtoClient(device, scope).collectLog()
            fail("expected ProtoStatusException")
        } catch (e: ProtoStatusException) {
            assertEquals(Status.DEVICE_ERROR, e.status)
        }
        assertEquals(0L, device.committed)
    }

    companion object {
        /** 2026-11-23 in Y2K seconds, well past the "synced" threshold. */
        const val WIRE_TIME = 848_707_200L

        /** A 141-byte record as the firmware sends it (Y2K timestamp). */
        fun wireRecord(wireTimestamp: Long): ByteArray {
            val record = ByteArray(FcbRecord.RECORD_LENGTH) { (it * 7).toByte() }
            record[0] = FcbRecord.OBJECT_ID.toByte()
            record[1] = FcbRecord.ATTR_ID.toByte()
            record.putLe32(2, wireTimestamp)
            record[8] = FcbRecord.VALUE_LENGTH.toByte()
            return record
        }
    }
}
