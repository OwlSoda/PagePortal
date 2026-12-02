package com.owlsoda.pageportal.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.owlsoda.pageportal.core.database.entity.StatusEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface StatusDao {
    @Query("SELECT * FROM statuses ORDER BY isDefault DESC, name COLLATE NOCASE ASC")
    fun observeAllStatuses(): Flow<List<StatusEntity>>

    @Query("SELECT * FROM statuses WHERE serverId = :serverId ORDER BY isDefault DESC, name COLLATE NOCASE ASC")
    fun observeStatusesForServer(serverId: Long): Flow<List<StatusEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(statuses: List<StatusEntity>)

    @Query("DELETE FROM statuses WHERE serverId = :serverId")
    suspend fun deleteForServer(serverId: Long)
}
