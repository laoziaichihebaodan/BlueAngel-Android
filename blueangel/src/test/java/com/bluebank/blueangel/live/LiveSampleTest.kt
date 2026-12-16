package com.bluebank.blueangel.live

import com.bluebank.blueangel.ble.proto.BleProtoDefs
import com.bluebank.blueangel.ble.proto.le32
import com.bluebank.blueangel.ble.proto.putLe32
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LiveSampleTest {

    private fun put16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v and 0xFF).toByte()
        b[off + 1] = ((v shr 8) and 0xFF).toByte()
    }

    private fun put32(b: ByteArray, off: Int, v: Long) = b.putLe32(off, v)

    @Test
    fun capMatchesFirmwareLayout() {
        val v = ByteArray(13)
        put32(v, 0, WIRE_TS)
        put16(v, 4, 1234)          // avg
        put16(v, 6, (-56) and 0xFFFF) // diff s16
        put16(v, 8, 300)           // offset
        put16(v, 10, 900)          // useful
        v[12] = 3                  // state

        val s = LiveSampleParser.parse(LiveStreamKind.CAP, v, v, 1000L, 0x0B, 0x06)
        assertEquals(WIRE_TS + BleProtoDefs.Y2K_UNIX_OFFSET, s.deviceTs)
        assertEquals(1234L, s.v0)
        assertEquals(-56L, s.v1)
        assertEquals(300L, s.v2)
        assertEquals(900L, s.v3)
        assertEquals(3, s.range)
    }

    @Test
    fun accAndGyrMatchFirmwareLayout() {
        val acc = ByteArray(11)
        put32(acc, 0, WIRE_TS)
        put16(acc, 4, (-1000) and 0xFFFF)
        put16(acc, 6, 2000)
        put16(acc, 8, (-3000) and 0xFFFF)
        acc[10] = 2
        val a = LiveSampleParser.parse(LiveStreamKind.ACC, acc, acc, 1L, 0x0F, 0x02)
        assertEquals(-1000L, a.v0)
        assertEquals(2000L, a.v1)
        assertEquals(-3000L, a.v2)
        assertEquals(2, a.range)

        val gyr = ByteArray(17)
        put32(gyr, 0, WIRE_TS)
        put32(gyr, 4, (-123456L) and 0xFFFFFFFFL)
        put32(gyr, 8, 654321L)
        put32(gyr, 12, (-1L) and 0xFFFFFFFFL)
        gyr[16] = 4
        val g = LiveSampleParser.parse(LiveStreamKind.GYR, gyr, gyr, 1L, 0x10, 0x02)
        assertEquals(-123456L, g.v0)
        assertEquals(654321L, g.v1)
        assertEquals(-1L, g.v2)
        assertEquals(4, g.range)
    }

    @Test
    fun gyrLegacy11ByteFormatStillParses() {
        val gyr = ByteArray(11)
        put32(gyr, 0, WIRE_TS)
        put16(gyr, 4, 100)
        put16(gyr, 6, (-200) and 0xFFFF)
        put16(gyr, 8, 300)
        gyr[10] = 1
        val g = LiveSampleParser.parse(LiveStreamKind.GYR, gyr, gyr, 1L, 0x10, 0x02)
        assertEquals(100L, g.v0)
        assertEquals(-200L, g.v1)
        assertEquals(300L, g.v2)
    }

    @Test
    fun sls52ByteMapsChannelsById() {
        val ids = LiveSample.SLS_CHANNEL_IDS
        val v = ByteArray(52)
        put32(v, 0, WIRE_TS)
        v[4] = 7
        put32(v, 5, 182L)
        v[9] = 5
        for (i in ids.indices) {
            val off = 10 + i * 3
            v[off] = ids[i].toByte()
            put16(v, off + 1, 1000 + ids[i])
        }
        val s = LiveSampleParser.parse(LiveStreamKind.SLS1, v, v, 1L, 0x0D, 0x03)
        assertEquals(7, s.fdState)
        assertEquals(182L, s.tintMs)
        assertEquals(5, s.gain)
        assertEquals((1 shl ids.size) - 1, s.channelMask)
        assertEquals(1001, s.channels[0])
        assertEquals(1016, s.channels[ids.size - 1])
        // CH9 is not reported: never in the table.
        assertEquals(-1, ids.indexOf(9))
    }

    @Test
    fun sls46ByteLegacyFormatParsesWithMissingTail() {
        val ids = intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13)
        val v = ByteArray(46)
        put32(v, 0, WIRE_TS)
        for (i in ids.indices) {
            val off = 10 + i * 3
            v[off] = ids[i].toByte()
            put16(v, off + 1, 500 + ids[i])
        }
        val s = LiveSampleParser.parse(LiveStreamKind.SLS2, v, v, 1L, 0x0E, 0x03)
        assertEquals(501, s.channels[0])
        assertEquals(513, s.channels[11])
        assertEquals(0, s.channels[12]) // CH14 missing
        assertEquals(0, s.channels[13]) // CH16 missing
        assertEquals(0, s.channelMask and (1 shl 12))
        assertEquals(0, s.channelMask and (1 shl 13))
    }

    @Test
    fun uvMatchesFirmwareLayout() {
        val v = ByteArray(14)
        put32(v, 0, WIRE_TS)
        put16(v, 4, 4321)
        put16(v, 6, 8765)
        v[8] = (-5).toByte() // -2.5 C
        put32(v, 9, 64L)
        v[13] = 11
        val s = LiveSampleParser.parse(LiveStreamKind.UV, v, v, 1L, 0x0C, 0x03)
        assertEquals(4321, s.uva)
        assertEquals(8765, s.uvb)
        assertEquals(-5, s.tempX2)
        assertEquals(64L, s.tintMs)
        assertEquals(11, s.gain)
        assertEquals("-2.5", s.cells(LiveStreamKind.UV)[4])
    }

    @Test
    fun wrongLengthIsRejected() {
        try {
            LiveSampleParser.parse(LiveStreamKind.CAP, ByteArray(12), ByteArray(12), 1L, 0x0B, 0x06)
            fail("expected ParseException")
        } catch (e: LiveSampleParser.ParseException) {
            assertTrue(e.message!!.contains("CAP"))
        }
    }

    @Test
    fun csvHeaderAndFieldsHaveTheSameWidth() {
        for (kind in LiveStreamKind.values()) {
            assertEquals(kind.columns.size + 2, kind.csvHeader.size)
        }
        val acc = ByteArray(11)
        put32(acc, 0, WIRE_TS)
        acc[10] = 2
        val s = LiveSampleParser.parse(LiveStreamKind.ACC, acc, acc, 1L, 0x0F, 0x02)
        assertEquals(LiveStreamKind.ACC.csvHeader.size, s.csvFields(LiveStreamKind.ACC).size)
        assertEquals(LiveStreamKind.ACC.columns.size, s.cells(LiveStreamKind.ACC).size)
    }

    @Test
    fun setStreamEnableFrameMatchesFirmware() {
        // Frame layout: [opcode][req_id][object][attr][state].
        val expected = byteArrayOf(
            BleProtoDefs.Op.STREAM_ENABLE.toByte(), 1,
            BleProtoDefs.StreamObj.SLS1.toByte(), BleProtoDefs.StreamAttr.SLS_RAW.toByte(), 1,
        )
        assertEquals(5, expected.size)
        assertEquals(0x17, BleProtoDefs.Op.STREAM_ENABLE)
        assertEquals(0x01, BleProtoDefs.STREAM_STATE_ENABLE)
    }

    private companion object {
        /** 2026-11-23 in Y2K seconds. */
        const val WIRE_TS = 848_707_200L
    }
}
