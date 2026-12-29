package com.terryblossom.openshiftboard.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ShiftDao {
    @Transaction
    @Query(
        "SELECT * FROM shifts WHERE dateEpochDay >= :startEpochDay AND dateEpochDay < :endEpochDayExclusive " +
            "ORDER BY dateEpochDay ASC, startMinute ASC, id ASC",
    )
    fun observeBetween(startEpochDay: Long, endEpochDayExclusive: Long): Flow<List<ShiftWithWorkplace>>

    @Transaction
    @Query("SELECT * FROM shifts ORDER BY dateEpochDay ASC, startMinute ASC, id ASC")
    suspend fun getAllWithWorkplace(): List<ShiftWithWorkplace>

    @Query("SELECT * FROM shifts WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ShiftEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(shift: ShiftEntity): Long

    @Update
    suspend fun update(shift: ShiftEntity)

    @Delete
    suspend fun delete(shift: ShiftEntity)
}
