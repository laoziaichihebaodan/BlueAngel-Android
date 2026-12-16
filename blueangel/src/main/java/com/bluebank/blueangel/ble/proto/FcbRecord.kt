package com.bluebank.blueangel.ble.proto

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Decoder of the unified 141-byte FIFO record (firmware `struct fcb_fifo_record`,
 * src/app/data/fcb_data_struct.h). Offsets match PC tool `FcbRecordCodec`.
 *
 * [data] is the wire record with its timestamp field already converted to
 * Unix seconds.
 */
class FcbRecord(val data: ByteArray) {

    init {
        require(data.size == RECORD_LENGTH) { "record must be $RECORD_LENGTH bytes" }
    }

    val objectId: Int get() = data.u8(0)
    val attrId: Int get() = data.u8(1)
    val timestamp: Long get() = data.u32(2)
    val sessionDur: Int get() = data.u16(6)
    val len: Int get() = data.u8(8)
    val isValid: Boolean
        get() = objectId == OBJECT_ID && attrId == ATTR_ID && len == VALUE_LENGTH
    val isTimeSynced: Boolean get() = BleProtoDefs.isTimeSynced(timestamp)

    val eulerAvg0: Int get() = data.s16(9)
    val eulerAvg1: Int get() = data.s16(11)
    val eulerStdev0: Int get() = data.s16(13)
    val eulerStdev1: Int get() = data.s16(15)
    val imuSteps: Int get() = data.u16(17)
    val imuActivityDuration: Int get() = data.u16(19)
    val imuStaticDuration: Int get() = data.u16(21)
    val imuFreeFallCtr: Int get() = data.u8(23)
    val wornDuration: Int get() = data.u16(24)
    val wornSessionCtr: Int get() = data.u8(26)

    val sls1: Sls get() = Sls(SLS1_OFFSET)
    val sls2: Sls get() = Sls(SLS2_OFFSET)

    val uvUvaRaw: Int get() = data.u16(UV_OFFSET)
    val uvUvbRaw: Int get() = data.u16(UV_OFFSET + 2)
    val uvTempC: Double get() = data[UV_OFFSET + 4].toInt() / 2.0
    val uvGain: Int get() = data.u8(UV_OFFSET + 5)
    val uvTintMs: Long get() = data.u32(UV_OFFSET + 6)

    /** View over one 52-byte SLS value block. */
    inner class Sls(private val base: Int) {
        val gain: Int get() = data.u8(base)
        val tintMs: Long get() = data.u32(base + 1)
        val fdGain: Int get() = data.u8(base + 5)
        val fdTintMs: Long get() = data.u32(base + 6)

        /** Raw count of the channel whose stored id equals [channelId], or null. */
        fun raw(channelId: Int): Int? {
            for (i in 0 until CHANNEL_COUNT) {
                val offset = base + 10 + i * 3
                if (data.u8(offset) == channelId) return data.u16(offset + 1)
            }
            return null
        }
    }

    /** All decoded fields in PC-tool CSV order (name to display value). */
    fun fields(): List<Pair<String, String>> = buildList {
        add("object_id" to objectId.toString())
        add("attr_id" to attrId.toString())
        add("len" to len.toString())
        add("valid" to if (isValid) "1" else "0")
        add("session_dur" to sessionDur.toString())
        addAll(imuFields())
        addAll(slsFields("sls1", sls1))
        addAll(slsFields("sls2", sls2))
        addAll(uvFields())
    }

    fun imuFields(): List<Pair<String, String>> = listOf(
        "euler_avg_0" to eulerAvg0.toString(),
        "euler_avg_1" to eulerAvg1.toString(),
        "euler_stdev_0" to eulerStdev0.toString(),
        "euler_stdev_1" to eulerStdev1.toString(),
        "imu_steps" to imuSteps.toString(),
        "imu_activity_duration" to imuActivityDuration.toString(),
        "imu_static_duration" to imuStaticDuration.toString(),
        "imu_free_fall_ctr" to imuFreeFallCtr.toString(),
        "worn_duration" to wornDuration.toString(),
        "worn_session_ctr" to wornSessionCtr.toString(),
    )

    fun slsFields(prefix: String, sls: Sls): List<Pair<String, String>> = buildList {
        add("${prefix}_gain" to sls.gain.toString())
        add("${prefix}_tint_ms" to sls.tintMs.toString())
        add("${prefix}_fd_gain" to sls.fdGain.toString())
        add("${prefix}_fd_tint_ms" to sls.fdTintMs.toString())
        CHANNEL_NAMES.forEachIndexed { id, name ->
            add("${prefix}_${name}_raw" to (sls.raw(id)?.toString() ?: ""))
        }
    }

    fun uvFields(): List<Pair<String, String>> = listOf(
        "uv_uva_raw" to uvUvaRaw.toString(),
        "uv_uvb_raw" to uvUvbRaw.toString(),
        "uv_temp_c" to uvTempC.toString(),
        "uv_gain" to uvGain.toString(),
        "uv_tint_ms" to uvTintMs.toString(),
    )

    companion object {
        const val RECORD_LENGTH = 141
        const val SLOT_LENGTH = 144
        const val RECORD_HEADER_LENGTH = 9
        const val VALUE_LENGTH = 132
        const val OBJECT_ID = 0x13
        const val ATTR_ID = 0x01
        const val CHANNEL_COUNT = 14

        private const val SLS1_OFFSET = RECORD_HEADER_LENGTH + 18
        private const val SLS2_OFFSET = RECORD_HEADER_LENGTH + 70
        private const val UV_OFFSET = RECORD_HEADER_LENGTH + 122

        /**
         * Firmware sls_app_fill_fifo_sls_value() stores ch[i].id = i in this
         * order. Keep in sync with the device / PC tool FcbRecordCodec.
         */
        val CHANNEL_NAMES = listOf(
            "z", "y", "xl", "nir", "vis", "f2", "f3", "f4",
            "f6", "f1", "f7", "f8", "f5", "fd",
        )

        /** Same text as the PC tool: UTC time, or uptime when the clock was never set. */
        fun formatTimestampUtc(timestamp: Long): String {
            if (!BleProtoDefs.isTimeSynced(timestamp)) return "unsynced uptime: $timestamp s"
            val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            return format.format(Date(timestamp * 1000L))
        }
    }
}
