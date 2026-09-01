package com.bluebank.blueangel.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [SensorRecordEntity::class, LogEntryEntity::class],
    version = 1,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun sensorRecordDao(): SensorRecordDao
    abstract fun logEntryDao(): LogEntryDao
}
