package com.bluebank.blueangel.data.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Log history entry: sync runs, errors, OTA events, device alerts. */
@Entity(tableName = "log_entries")
data class LogEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestamp: Long,
    val category: Category,
    val level: Level,
    val message: String,
) {
    enum class Category { SYNC, ERROR, OTA, DEVICE_ALERT, CONNECTION }
    enum class Level { INFO, WARNING, ERROR }
}
