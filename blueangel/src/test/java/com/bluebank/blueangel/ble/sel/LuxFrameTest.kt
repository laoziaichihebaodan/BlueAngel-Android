package com.bluebank.blueangel.ble.sel

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LuxFrameTest {

    @Test
    fun `crc16 matches known vector`() {
        // CRC-16/CCITT (0x1021, init 0xFFFF) of "123456789" is 0x29B1.
        assertEquals(0x29B1, Crc16.compute("123456789".toByteArray()))
    }

    @Test
    fun `encode produces LUX header and little-endian crc`() {
        val frame = LuxFrame.command(group = 0x00, command = 0x00) // get fw version
        val bytes = frame.encode()

        assertEquals('L'.code.toByte(), bytes[0])
        assertEquals('U'.code.toByte(), bytes[1])
        assertEquals('X'.code.toByte(), bytes[2])
        assertEquals(0x40.toByte(), bytes[3]) // host -> device
        assertEquals(0x00.toByte(), bytes[4]) // CMD
        assertEquals(2.toByte(), bytes[5])    // payload len = group + cmd
        assertEquals(6 + 2 + 2, bytes.size)   // header + payload + crc

        // The CRC is on the wire little-endian: low byte first (GlassLab).
        val crc = Crc16.compute(bytes, 0, bytes.size - 2)
        assertEquals((crc and 0xFF).toByte(), bytes[bytes.size - 2])
        assertEquals((crc shr 8).toByte(), bytes[bytes.size - 1])
    }

    @Test
    fun `encode then parse round-trips`() {
        val original = LuxFrame.command(0x03, 0x01, byteArrayOf(1, 2, 3, 4))
        val parsed = LuxFrame.parse(original.encode())
        assertNotNull(parsed)
        assertEquals(original, parsed)
        assertEquals(0x03, parsed!!.group)
        assertEquals(0x01, parsed.command)
    }

    @Test
    fun `parse rejects bad sync bytes`() {
        val bytes = LuxFrame.command(0, 0).encode()
        bytes[0] = 0x00
        assertNull(LuxFrame.parse(bytes))
    }

    @Test
    fun `parse rejects corrupted crc`() {
        val bytes = LuxFrame.command(0, 0).encode()
        bytes[bytes.size - 1] = (bytes.last() + 1).toByte()
        assertNull(LuxFrame.parse(bytes))
    }

    @Test
    fun `parse rejects truncated frame`() {
        val bytes = LuxFrame.command(0, 0).encode()
        assertNull(LuxFrame.parse(bytes.copyOf(bytes.size - 1)))
    }

    @Test
    fun `ack payload echoes group and command`() {
        // GlassLab ACK for get_battery: [group][cmd][pct, mah_lo, mah_hi]
        val ack = LuxFrame(
            address = LuxFrame.ADDR_DEV_TO_HOST,
            type = LuxFrame.Type.ACK,
            payload = byteArrayOf(0x00, 0x07, 100, 0, 0),
        )
        val parsed = LuxFrame.parse(ack.encode())
        assertNotNull(parsed)
        assertEquals(LuxFrame.Type.ACK, parsed!!.type)
        assertEquals(0x00, parsed.group)
        assertEquals(0x07, parsed.command)
        assertTrue(parsed.payload.contentEquals(byteArrayOf(0x00, 0x07, 100, 0, 0)))
    }

    @Test
    fun `notify payload exposes record id timestamp and body`() {
        // NOTIFY: [record_id][ts LE32][body]
        val notify = LuxFrame(
            address = LuxFrame.ADDR_DEV_TO_HOST,
            type = LuxFrame.Type.NOTIFY,
            payload = byteArrayOf(42, 0x01, 0x00, 0x00, 0x00, 0x55),
        )
        assertEquals(42, notify.recordId)
        assertEquals(1L, notify.recordTimestamp)
        assertArrayEquals(byteArrayOf(0x55), notify.recordBody)
    }
}
