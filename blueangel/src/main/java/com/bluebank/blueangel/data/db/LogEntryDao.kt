package com.bluebank.blueangel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LogEntryDao {

    @Insert
    suspend fun insert(entry: LogEntryEntity)

    @Query("SELECT * FROM log_entries ORDER BY timestamp DESC LIMIT :limit")
    fun observeRecent(limit: Int = 500): Flow<List<LogEntryEntity>>

    @Query("SELECT * FROM log_entries WHERE category = :category ORDER BY timestamp DESC LIMIT :limit")
    fun observeByCategory(category: LogEntryEntity.Category, limit: Int = 200): Flow<List<LogEntryEntity>>

    @Query("DELETE FROM log_entries WHERE timestamp < :before")
    suspend fun deleteOlderThan(before: Long)

    @Query("DELETE FROM log_entries")
    suspend fun deleteAll()
}
