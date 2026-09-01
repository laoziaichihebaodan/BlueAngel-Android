package com.bluebank.blueangel.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** One aggregated sensor record pulled from the device. */
@Entity(tableName = "sensor_records")
data class SensorRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sensor: Int,          // SensorType.id
    val timestamp: Long,      // unix seconds (device time)
    val body: ByteArray,      // raw record body
    val syncedAt: Long,       // phone time when the record was pulled
) {
    override fun equals(other: Any?) = other is SensorRecordEntity && id == other.id
    override fun hashCode() = id.hashCode()
}
