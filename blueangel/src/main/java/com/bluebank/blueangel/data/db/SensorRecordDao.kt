package com.bluebank.blueangel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SensorRecordDao {

    @Insert
    suspend fun insertAll(records: List<SensorRecordEntity>)

    @Query("SELECT MAX(timestamp) FROM sensor_records WHERE sensor = :sensorId")
    suspend fun lastTimestamp(sensorId: Int): Long?

    @Query("SELECT * FROM sensor_records WHERE sensor = :sensorId ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(sensorId: Int, limit: Int = 100): Flow<List<SensorRecordEntity>>

    @Query("SELECT COUNT(*) FROM sensor_records WHERE sensor = :sensorId")
    fun observeCount(sensorId: Int): Flow<Int>
}
