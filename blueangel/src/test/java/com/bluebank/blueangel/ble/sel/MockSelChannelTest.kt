package com.bluebank.blueangel.ble.sel

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MockSelChannelTest {

    @Test
    fun `acquisition toggle then timestamp probe`() = runTest {
        val protocol = SelProtocol(MockSelChannel(), backgroundScope)
        protocol.start()
        val sel = SelManager(protocol)

        // Not acquiring yet: the firmware NACKs the probe.
        assertTrue(runCatching { sel.getAcquisitionTimestamp() }.exceptionOrNull() is SelNackException)

        sel.toggleAcquisition()
        val startTs = sel.getAcquisitionTimestamp()
        assertTrue(startTs > 0)
    }

    @Test
    fun `set imu enabled is acked`() = runTest {
        val protocol = SelProtocol(MockSelChannel(), backgroundScope)
        protocol.start()
        val sel = SelManager(protocol)

        sel.setImuEnabled(false) // would throw on NACK/timeout
        sel.setImuEnabled(true)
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
    fun `user settings round-trip locally`() {
        // The firmware has no settings command; UserSettings encode/decode is
        // still used for the app-local persistence.
        val encoded = UserSettings(bleSyncIntervalMin = 5).encode()
        assertEquals(5, UserSettings.decode(encoded).bleSyncIntervalMin)
    }
}
