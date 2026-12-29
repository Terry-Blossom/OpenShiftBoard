package com.terryblossom.openshiftboard.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface WorkplaceDao {
    @Query("SELECT * FROM workplaces ORDER BY sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<WorkplaceEntity>>

    @Query("SELECT * FROM workplaces ORDER BY sortOrder ASC, id ASC")
    suspend fun getAll(): List<WorkplaceEntity>

    @Query("SELECT * FROM workplaces WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun findByName(name: String): WorkplaceEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(workplace: WorkplaceEntity): Long

    @Update
    suspend fun update(workplace: WorkplaceEntity)

    @Delete
    suspend fun delete(workplace: WorkplaceEntity)
}
