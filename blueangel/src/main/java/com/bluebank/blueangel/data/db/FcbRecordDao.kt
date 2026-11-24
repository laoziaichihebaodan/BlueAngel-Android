package com.bluebank.blueangel.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FcbRecordDao {

    /** Returns row ids; -1 marks a record that was already stored. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(records: List<FcbRecordEntity>): List<Long>

    @Query("SELECT COUNT(*) FROM fcb_records")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM fcb_records ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun observeLatest(limit: Int): Flow<List<FcbRecordEntity>>

    @Query("SELECT * FROM fcb_records WHERE id = :id")
    suspend fun byId(id: Long): FcbRecordEntity?

    @Query("SELECT * FROM fcb_records ORDER BY timestamp DESC, id DESC LIMIT :limit OFFSET :offset")
    suspend fun page(limit: Int, offset: Int): List<FcbRecordEntity>

    @Query("DELETE FROM fcb_records")
    suspend fun deleteAll()
}
