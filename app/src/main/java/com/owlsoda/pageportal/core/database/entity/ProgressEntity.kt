package com.owlsoda.pageportal.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Stores reading/listening progress for books with precise EPUB/ReadAloud locator fields
 * supporting Storyteller v3 ProgressionDocument and v2 Readium Locator sync.
 */
@Entity(
    tableName = "progress",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("bookId", unique = true)]
)
data class ProgressEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val bookId: Long,
    val currentPosition: Long = 0,  // Milliseconds for audio, scroll/char offset for ebook
    val currentChapter: Int = 0,
    val percentComplete: Float = 0f,
    val isFinished: Boolean = false,
    val lastUpdated: Long = System.currentTimeMillis(),
    val syncedAt: Long? = null,
    val locatorJson: String? = null,
    @ColumnInfo(defaultValue = "NULL")
    val locatorHref: String? = null,
    @ColumnInfo(defaultValue = "NULL")
    val locatorCfi: String? = null,
    @ColumnInfo(defaultValue = "NULL")
    val fragmentId: String? = null,
    @ColumnInfo(defaultValue = "NULL")
    val syncFormat: String? = null // "ebook", "audiobook", or "readaloud"
)
