package com.bluebank.blueangel.ble.sel

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The 16-byte user_settings record (firmware: nvs_data_struct.h).
 *
 * Layout (little-endian):
 * ```
 *  0    ble_sync_interval   0-6 => 1,5,10,15,20,25,30 min (default 6)
 *  1    log_interval        low nibble: counter log freq; high nibble: NV log interval
 *  2    cap_sample_rate     5-bit code (default 0x08)
 *  3    cap_scan_period     5-bit code (default 0x16)
 *  4    acc_sample_rate     4-bit code (default 0x04 = 30 Hz)
 *  5    gyro_sample_rate    4-bit code (default 0x04 = 30 Hz)
 *  6    sls1_sample_rate    gear 0-4 => 1,5,10,15,30 min
 *  7    sls2_sample_rate    gear 0-4 => 1,5,10,15,30 min
 *  8-10 sls1_integ_time     atime(1) + astep(2, LE)
 * 11-13 sls2_integ_time     atime(1) + astep(2, LE)
 * 14    uv_gain_conv        high nibble gain, low nibble conversion time
 * 15    uv_sample_rate      gear 0-4 => 1,5,10,15,30 min
 * ```
 */
data class UserSettings(
    /** BLE auto-sync interval in minutes; one of 1, 5, 10, 15, 20, 25, 30. */
    val bleSyncIntervalMin: Int = 30,
    val counterLogFreq: Int = 3,
    val nvLogInterval: Int = 1,
    val capSampleRate: Int = 0x08,
    val capScanPeriod: Int = 0x16,
    val accSampleRate: Int = 0x04,
    val gyroSampleRate: Int = 0x04,
    val sls1SampleRateGear: Int = 0,
    val sls2SampleRateGear: Int = 0,
    val sls1Atime: Int = 0,
    val sls1Astep: Int = 0,
    val sls2Atime: Int = 0,
    val sls2Astep: Int = 0,
    val uvGain: Int = 0,
    val uvConversionTime: Int = 0,
    val uvSampleRateGear: Int = 0,
) {

    fun encode(): ByteArray {
        val buf = ByteBuffer.allocate(SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(syncIntervalToCode(bleSyncIntervalMin).toByte())
        buf.put(((nvLogInterval and 0xF) shl 4 or (counterLogFreq and 0xF)).toByte())
        buf.put(capSampleRate.toByte())
        buf.put(capScanPeriod.toByte())
        buf.put(accSampleRate.toByte())
        buf.put(gyroSampleRate.toByte())
        buf.put(sls1SampleRateGear.toByte())
        buf.put(sls2SampleRateGear.toByte())
        buf.put(sls1Atime.toByte())
        buf.putShort(sls1Astep.toShort())
        buf.put(sls2Atime.toByte())
        buf.putShort(sls2Astep.toShort())
        buf.put(((uvGain and 0xF) shl 4 or (uvConversionTime and 0xF)).toByte())
        buf.put(uvSampleRateGear.toByte())
        return buf.array()
    }

    companion object {
        const val SIZE = 16

        val SYNC_INTERVALS_MIN = intArrayOf(1, 5, 10, 15, 20, 25, 30)

        fun decode(bytes: ByteArray): UserSettings {
            require(bytes.size == SIZE) { "user_settings must be $SIZE bytes, got ${bytes.size}" }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val syncCode = buf.get().toInt() and 0xFF
            val logInterval = buf.get().toInt() and 0xFF
            return UserSettings(
                bleSyncIntervalMin = codeToSyncInterval(syncCode),
                counterLogFreq = logInterval and 0xF,
                nvLogInterval = (logInterval shr 4) and 0xF,
                capSampleRate = buf.get().toInt() and 0xFF,
                capScanPeriod = buf.get().toInt() and 0xFF,
                accSampleRate = buf.get().toInt() and 0xFF,
                gyroSampleRate = buf.get().toInt() and 0xFF,
                sls1SampleRateGear = buf.get().toInt() and 0xFF,
                sls2SampleRateGear = buf.get().toInt() and 0xFF,
                sls1Atime = buf.get().toInt() and 0xFF,
                sls1Astep = buf.short.toInt() and 0xFFFF,
                sls2Atime = buf.get().toInt() and 0xFF,
                sls2Astep = buf.short.toInt() and 0xFFFF,
                uvGain = 0, // set below
                uvConversionTime = 0,
                uvSampleRateGear = 0,
            ).let {
                val uvGainConv = bytes[14].toInt() and 0xFF
                it.copy(
                    uvGain = (uvGainConv shr 4) and 0xF,
                    uvConversionTime = uvGainConv and 0xF,
                    uvSampleRateGear = bytes[15].toInt() and 0xFF,
                )
            }
        }

        private fun codeToSyncInterval(code: Int): Int =
            SYNC_INTERVALS_MIN.getOrElse(code) { 30 }

        private fun syncIntervalToCode(minutes: Int): Int =
            SYNC_INTERVALS_MIN.indexOf(minutes).takeIf { it >= 0 } ?: 6
    }
}
