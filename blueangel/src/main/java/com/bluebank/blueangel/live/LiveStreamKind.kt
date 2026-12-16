package com.bluebank.blueangel.live

import com.bluebank.blueangel.ble.proto.BleProtoDefs

/** One table column shown on screen. */
data class LiveColumn(
    val title: String,
    val widthDp: Int,
)

/**
 * Sensor data types available through STREAM_ENABLE (0x17).
 * Object/attr ids mirror firmware `ble_proto_stream.c` and PC tool `BleProtoDefs.h`.
 */
enum class LiveStreamKind(
    val objectId: Int,
    val attrId: Int,
    val label: String,
    val tag: String,
) {
    CAP(BleProtoDefs.StreamObj.CAP, BleProtoDefs.StreamAttr.CAP_RAW, "CAP", "cap"),
    ACC(BleProtoDefs.StreamObj.ACC, BleProtoDefs.StreamAttr.ACC_RAW, "IMU 加速度", "acc"),
    GYR(BleProtoDefs.StreamObj.GYR, BleProtoDefs.StreamAttr.GYR_RAW, "IMU 陀螺仪", "gyr"),
    SLS1(BleProtoDefs.StreamObj.SLS1, BleProtoDefs.StreamAttr.SLS_RAW, "SLS 1", "sls1"),
    SLS2(BleProtoDefs.StreamObj.SLS2, BleProtoDefs.StreamAttr.SLS_RAW, "SLS 2", "sls2"),
    UV(BleProtoDefs.StreamObj.UV, BleProtoDefs.StreamAttr.UV_RAW, "UV", "uv");

    val isSls: Boolean get() = this == SLS1 || this == SLS2
    val isSlow: Boolean get() = isSls || this == UV

    /** Columns shown in the on-screen table (same order as the PC tool). */
    val columns: List<LiveColumn>
        get() = when (this) {
            CAP -> listOf(
                col("接收时间", 100), col("设备时间", 88),
                col("AVG", 72), col("DIFF", 72), col("OFFSET", 72),
                col("USEFUL", 72), col("STATE", 64), col("原始", 220),
            )
            ACC -> listOf(
                col("接收时间", 100), col("设备时间", 88),
                col("X (mg)", 80), col("Y (mg)", 80), col("Z (mg)", 80),
                col("RANGE", 64), col("原始", 220),
            )
            GYR -> listOf(
                col("接收时间", 100), col("设备时间", 88),
                col("X (mdps)", 88), col("Y (mdps)", 88), col("Z (mdps)", 88),
                col("RANGE", 64), col("原始", 220),
            )
            SLS1, SLS2 -> buildList {
                add(col("接收时间", 100))
                add(col("设备时间", 88))
                add(col("FD", 56))
                add(col("TINT (ms)", 84))
                add(col("GAIN", 60))
                LiveSample.SLS_CHANNEL_IDS.forEach { add(col("CH$it", 68)) }
                add(col("原始", 220))
            }
            UV -> listOf(
                col("接收时间", 100), col("设备时间", 88),
                col("UVA", 72), col("UVB", 72), col("TEMP (°C)", 88),
                col("TINT (ms)", 84), col("GAIN", 60), col("原始", 220),
            )
        }

    /** CSV column names, matching PC tool `LiveStreamModel::csvHeaders`. */
    val csvHeader: List<String>
        get() = when (this) {
            CAP -> listOf(
                "host_time", "device_time", "object_id", "attr_id",
                "avg", "diff", "offset", "useful", "state", "raw_hex",
            )
            ACC -> listOf(
                "host_time", "device_time", "object_id", "attr_id",
                "x_mg", "y_mg", "z_mg", "range", "raw_hex",
            )
            GYR -> listOf(
                "host_time", "device_time", "object_id", "attr_id",
                "x_mdps", "y_mdps", "z_mdps", "range", "raw_hex",
            )
            SLS1, SLS2 -> buildList {
                addAll(
                    listOf(
                        "host_time", "device_time", "object_id", "attr_id",
                        "fd_state", "tint_ms", "gain",
                    )
                )
                LiveSample.SLS_CHANNEL_IDS.forEach { add("ch$it") }
                add("raw_hex")
            }
            UV -> listOf(
                "host_time", "device_time", "object_id", "attr_id",
                "uva", "uvb", "temp_c", "tint_ms", "gain", "raw_hex",
            )
        }

    private fun col(title: String, widthDp: Int) = LiveColumn(title, widthDp)
}
