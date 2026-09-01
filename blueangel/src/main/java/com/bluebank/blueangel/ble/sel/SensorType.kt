package com.bluebank.blueangel.ble.sel

/**
 * Sensor identifiers shared by data sync and calibration commands.
 * Order matches the firmware calibration index (nvs_data_struct.h).
 */
enum class SensorType(val id: Int) {
    CAP(0),
    IMU(1),
    SLS1(2),
    SLS2(3),
    UV(4);

    companion object {
        fun of(id: Int): SensorType? = entries.firstOrNull { it.id == id }
    }
}
