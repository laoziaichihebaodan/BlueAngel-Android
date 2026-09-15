package com.bluebank.blueangel.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** One aggregated sensor record pushed by the device (SEL NOTIFY frame). */
@Entity(tableName = "sensor_records")
data class SensorRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val recordId: Int,        // firmware FCB record ID (fcb_ids.h, e.g. 22=IMU_AGG, 37=UV_AGG)
    val timestamp: Long,      // unix seconds (device time)
    val body: ByteArray,      // record body (timestamp already split out into `timestamp`)
    val syncedAt: Long,       // phone time when the record was received
) {
    override fun equals(other: Any?) = other is SensorRecordEntity && id == other.id
    override fun hashCode() = id.hashCode()
}
