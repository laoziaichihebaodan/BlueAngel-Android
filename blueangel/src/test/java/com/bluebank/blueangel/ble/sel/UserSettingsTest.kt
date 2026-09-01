package com.bluebank.blueangel.ble.sel

import org.junit.Assert.assertEquals
import org.junit.Test

class UserSettingsTest {

    @Test
    fun `default settings encode to 16 bytes`() {
        assertEquals(16, UserSettings().encode().size)
    }

    @Test
    fun `encode then decode round-trips`() {
        val settings = UserSettings(
            bleSyncIntervalMin = 10,
            counterLogFreq = 2,
            nvLogInterval = 5,
            capSampleRate = 0x08,
            capScanPeriod = 0x16,
            accSampleRate = 0x04,
            gyroSampleRate = 0x04,
            sls1SampleRateGear = 1,
            sls2SampleRateGear = 2,
            sls1Atime = 0x12,
            sls1Astep = 0x3456,
            sls2Atime = 0x78,
            sls2Astep = 0x9ABC,
            uvGain = 3,
            uvConversionTime = 4,
            uvSampleRateGear = 1,
        )
        assertEquals(settings, UserSettings.decode(settings.encode()))
    }

    @Test
    fun `sync interval code mapping`() {
        // code 6 => 30 min (firmware default)
        val bytes = ByteArray(16)
        val decoded = UserSettings.decode(bytes)
        assertEquals(1, decoded.bleSyncIntervalMin) // code 0 => 1 min

        bytes[0] = 6
        assertEquals(30, UserSettings.decode(bytes).bleSyncIntervalMin)
    }

    @Test
    fun `log interval nibble packing matches firmware`() {
        val settings = UserSettings(counterLogFreq = 0xA, nvLogInterval = 0xB)
        val bytes = settings.encode()
        // low nibble = counter freq, high nibble = nv log interval
        assertEquals(0xBA.toByte(), bytes[1])
    }
}
