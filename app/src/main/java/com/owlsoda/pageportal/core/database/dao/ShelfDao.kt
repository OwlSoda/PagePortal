package com.owlsoda.pageportal.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.owlsoda.pageportal.core.database.entity.ShelfEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ShelfDao {
    @Query("SELECT * FROM shelves ORDER BY name COLLATE NOCASE ASC")
    fun observeAllShelves(): Flow<List<ShelfEntity>>

    @Query("SELECT * FROM shelves WHERE serverId = :serverId ORDER BY name COLLATE NOCASE ASC")
    fun observeShelvesForServer(serverId: Long): Flow<List<ShelfEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(shelves: List<ShelfEntity>)

    @Query("DELETE FROM shelves WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Long)
}
