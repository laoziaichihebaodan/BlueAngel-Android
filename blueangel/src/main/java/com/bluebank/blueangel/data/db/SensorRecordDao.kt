package com.bluebank.blueangel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface SensorRecordDao {

    @Insert
    suspend fun insertAll(records: List<SensorRecordEntity>)

    @Query("SELECT * FROM sensor_records WHERE recordId = :recordId ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(recordId: Int, limit: Int = 100): Flow<List<SensorRecordEntity>>

    @Query("SELECT COUNT(*) FROM sensor_records WHERE recordId = :recordId")
    fun observeCount(recordId: Int): Flow<Int>
}
