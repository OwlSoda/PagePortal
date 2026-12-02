package com.owlsoda.pageportal.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Local Reading Timeline entry recording a reading/listening session or a jump/sync snapshot.
 *
 * Powers both the Reading Timeline history sheet and 1-tap "Undo Jump" recovery whenever
 * a cross-device sync or accidental swipe moves the reader's position.
 */
@Entity(
    tableName = "reading_visits",
    foreignKeys = [
        ForeignKey(
            entity = BookEntity::class,
            parentColumns = ["id"],
            childColumns = ["bookId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("bookId"),
        Index(value = ["bookId", "endedAt"])
    ]
)
data class ReadingVisitEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val bookId: Long,
    val startedAt: Long,
    val endedAt: Long,
    val startHref: String? = null,
    val endHref: String? = null,
    val endCfi: String? = null,
    val endFragmentId: String? = null,
    val endAudioMs: Long = 0L,
    val startProgression: Float = 0f,
    val endProgression: Float = 0f,
    val chapterTitle: String? = null,
    val source: String = SOURCE_EBOOK,
    val openedByJump: Boolean = false
) {
    companion object {
        const val SOURCE_EBOOK = "EBOOK"
        const val SOURCE_READALOUD = "READALOUD"
        const val SOURCE_AUDIOBOOK = "AUDIOBOOK"
        const val SOURCE_REMOTE_SYNC = "REMOTE_SYNC"
    }
}
