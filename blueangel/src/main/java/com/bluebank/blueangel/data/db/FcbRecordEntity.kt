package com.bluebank.blueangel.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One 141-byte FCB FIFO record collected from the glasses.
 *
 * (timestamp, hash) is unique so re-collecting the same records (the device
 * cursor is inclusive, and "keep on device" collects repeat) never duplicates.
 */
@Entity(
    tableName = "fcb_records",
    indices = [Index(value = ["timestamp", "hash"], unique = true)],
)
class FcbRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Unix seconds, or raw uptime when the device clock was never set. */
    val timestamp: Long,
    /** Record bytes with the timestamp field converted to Unix seconds. */
    @ColumnInfo(typeAffinity = ColumnInfo.BLOB) val data: ByteArray,
    val hash: String,
    @ColumnInfo(name = "device_address") val deviceAddress: String?,
    /** Wall-clock millis when the phone received the record. */
    @ColumnInfo(name = "collected_at") val collectedAt: Long,
)
