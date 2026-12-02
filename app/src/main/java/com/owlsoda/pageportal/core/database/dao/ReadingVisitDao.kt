package com.owlsoda.pageportal.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.owlsoda.pageportal.core.database.entity.ReadingVisitEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ReadingVisitDao {
    @Query("SELECT * FROM reading_visits WHERE bookId = :bookId ORDER BY endedAt DESC LIMIT :limit")
    fun observeVisitsForBook(bookId: Long, limit: Int = 50): Flow<List<ReadingVisitEntity>>

    @Query("SELECT * FROM reading_visits WHERE bookId = :bookId ORDER BY endedAt DESC LIMIT :limit")
    suspend fun getVisitsForBook(bookId: Long, limit: Int = 50): List<ReadingVisitEntity>

    @Query("SELECT * FROM reading_visits WHERE id = :visitId")
    suspend fun getVisitById(visitId: Long): ReadingVisitEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertVisit(visit: ReadingVisitEntity): Long

    @Query("DELETE FROM reading_visits WHERE bookId = :bookId AND id NOT IN (SELECT id FROM reading_visits WHERE bookId = :bookId ORDER BY endedAt DESC LIMIT :keepLatest)")
    suspend fun pruneOldVisits(bookId: Long, keepLatest: Int = 100)
}
