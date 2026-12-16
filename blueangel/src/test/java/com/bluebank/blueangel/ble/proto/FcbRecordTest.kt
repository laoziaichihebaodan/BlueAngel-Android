package com.bluebank.blueangel.ble.proto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FcbRecordTest {

    /** Build a record field by field at the offsets of struct fcb_fifo_record. */
    private fun sample(): ByteArray {
        val r = ByteArray(FcbRecord.RECORD_LENGTH)
        r[0] = 0x13
        r[1] = 0x01
        r.putLe32(2, 1_795_392_000L)      // timestamp (Unix)
        put16(r, 6, 300)                  // session_dur
        r[8] = 132.toByte()               // len
        put16(r, 9, -12)                  // euler_average[0]
        put16(r, 11, 34)                  // euler_average[1]
        put16(r, 13, 5)                   // euler_stdev[0]
        put16(r, 15, -6)                  // euler_stdev[1]
        put16(r, 17, 1234)                // steps
        put16(r, 19, 200)                 // activity_duration
        put16(r, 21, 100)                 // static_duration
        r[23] = 3                         // free_fall_ctr
        put16(r, 24, 280)                 // worn duration
        r[26] = 2                         // worn session ctr
        fillSls(r, 27, gain = 9, tint = 182, fdGain = 4, fdTint = 50, rawBase = 1000)
        fillSls(r, 79, gain = 7, tint = 91, fdGain = 2, fdTint = 25, rawBase = 2000)
        put16(r, 131, 4321)               // uva_raw
        put16(r, 133, 8765)               // uvb_raw
        r[135] = (-5).toByte()            // temp_c_x2 => -2.5 C
        r[136] = 11                       // uv gain
        r.putLe32(137, 64)                // uv tint_ms
        return r
    }

    private fun put16(r: ByteArray, offset: Int, value: Int) {
        r[offset] = (value and 0xFF).toByte()
        r[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    private fun fillSls(r: ByteArray, base: Int, gain: Int, tint: Long, fdGain: Int, fdTint: Long, rawBase: Int) {
        r[base] = gain.toByte()
        r.putLe32(base + 1, tint)
        r[base + 5] = fdGain.toByte()
        r.putLe32(base + 6, fdTint)
        for (i in 0 until 14) {
            r[base + 10 + i * 3] = i.toByte()
            put16(r, base + 11 + i * 3, rawBase + i)
        }
    }

    @Test
    fun decodesEveryBlock() {
        val record = FcbRecord(sample())
        assertTrue(record.isValid)
        assertTrue(record.isTimeSynced)
        assertEquals(1_795_392_000L, record.timestamp)
        assertEquals(300, record.sessionDur)

        assertEquals(-12, record.eulerAvg0)
        assertEquals(34, record.eulerAvg1)
        assertEquals(5, record.eulerStdev0)
        assertEquals(-6, record.eulerStdev1)
        assertEquals(1234, record.imuSteps)
        assertEquals(200, record.imuActivityDuration)
        assertEquals(100, record.imuStaticDuration)
        assertEquals(3, record.imuFreeFallCtr)
        assertEquals(280, record.wornDuration)
        assertEquals(2, record.wornSessionCtr)

        assertEquals(9, record.sls1.gain)
        assertEquals(182L, record.sls1.tintMs)
        assertEquals(4, record.sls1.fdGain)
        assertEquals(50L, record.sls1.fdTintMs)
        assertEquals(1000, record.sls1.raw(0))
        assertEquals(1013, record.sls1.raw(13))
        assertEquals(7, record.sls2.gain)
        assertEquals(2005, record.sls2.raw(5))

        assertEquals(4321, record.uvUvaRaw)
        assertEquals(8765, record.uvUvbRaw)
        assertEquals(-2.5, record.uvTempC, 0.0)
        assertEquals(11, record.uvGain)
        assertEquals(64L, record.uvTintMs)
    }

    @Test
    fun fieldListMatchesPcToolColumns() {
        val fields = FcbRecord(sample()).fields()
        // 5 header + 10 IMU + 2 * (4 + 14) SLS + 5 UV, as in FcbRecordCodec::allFieldNames().
        assertEquals(56, fields.size)
        assertEquals("object_id", fields.first().first)
        assertEquals("sls1_z_raw" to "1000", fields[19])
        assertEquals("sls1_f1_raw" to "1009", fields[28])
        assertEquals("sls2_fd_raw" to "2013", fields[50])
        assertEquals("uv_tint_ms" to "64", fields.last())
    }

    @Test
    fun channelIsLookedUpByStoredId() {
        val bytes = sample()
        bytes[27 + 10] = 99 // SLS1 slot 0 now holds an unknown channel id
        val record = FcbRecord(bytes)
        assertNull(record.sls1.raw(0))
        assertEquals(1001, record.sls1.raw(1))
    }

    @Test
    fun unsyncedTimestampIsReportedAsUptime() {
        val bytes = sample()
        bytes.putLe32(2, 3600)
        val record = FcbRecord(bytes)
        assertFalse(record.isTimeSynced)
        assertEquals("unsynced uptime: 3600 s", FcbRecord.formatTimestampUtc(record.timestamp))
        assertEquals("2026-11-23 00:00:00", FcbRecord.formatTimestampUtc(1_795_392_000L))
    }

    @Test
    fun crc16KermitCheckValue() {
        // Standard CRC-16/KERMIT check value for "123456789".
        assertEquals(0x2189, Crc16Kermit.update(0, "123456789".toByteArray()))
    }

    @Test
    fun wireTimeConversionMirrorsPcTool() {
        assertEquals(631_152_000L + 946_684_800L, BleProtoDefs.wireToUnix(631_152_000L))
        assertEquals(12_345L, BleProtoDefs.wireToUnix(12_345L))
        // Already-Unix timestamps (older FCB records) pass through unchanged.
        assertEquals(1_795_392_000L, BleProtoDefs.wireToUnix(1_795_392_000L))
    }
}
