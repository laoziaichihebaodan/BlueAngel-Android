package com.bluebank.blueangel.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [FcbRecordEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun fcbRecordDao(): FcbRecordDao
}
