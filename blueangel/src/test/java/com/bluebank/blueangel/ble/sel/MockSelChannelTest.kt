package com.bluebank.blueangel.ble.sel

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MockSelChannelTest {

    @Test
    fun `mock returns deterministic sync records`() = runTest {
        val protocol = SelProtocol(MockSelChannel(), backgroundScope)
        protocol.start()
        val sel = SelManager(protocol)

        val records = sel.fetchRecords(SensorType.UV, sinceTs = 0, maxCount = 4)

        assertEquals(4, records.size)
        assertEquals(SensorType.UV, records.first().sensor)
        assertTrue(records.zipWithNext().all { it.first.timestamp < it.second.timestamp })
    }

    @Test
    fun `mock calibration starts and reports calibrated`() = runTest {
        val protocol = SelProtocol(MockSelChannel(), backgroundScope)
        protocol.start()
        val sel = SelManager(protocol)

        sel.startCalibration(SensorType.CAP)
        val status = sel.getCalibrationStatus(SensorType.CAP)

        assertTrue(status.calibrated)
        assertTrue(status.lastCalibrationTs > 0)
    }

    @Test
    fun `mock user settings persist`() = runTest {
        val protocol = SelProtocol(MockSelChannel(), backgroundScope)
        protocol.start()
        val sel = SelManager(protocol)

        assertEquals(30, sel.getUserSettings().bleSyncIntervalMin)
        sel.setUserSettings(UserSettings(bleSyncIntervalMin = 5))
        assertEquals(5, sel.getUserSettings().bleSyncIntervalMin)
    }
}
