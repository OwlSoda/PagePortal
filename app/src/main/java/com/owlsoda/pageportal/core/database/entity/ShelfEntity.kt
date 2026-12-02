package com.owlsoda.pageportal.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Offline cache of personal Storyteller v3 Shelves (static book lists or dynamic filter shelves).
 */
@Entity(
    tableName = "shelves",
    foreignKeys = [
        ForeignKey(
            entity = ServerEntity::class,
            parentColumns = ["id"],
            childColumns = ["serverId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("serverId"),
        Index(value = ["serverId", "remoteUuid"], unique = true)
    ]
)
data class ShelfEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val serverId: Long,
    val remoteUuid: String,
    val name: String,
    val description: String? = null,
    val isDynamic: Boolean = false,
    val filterJson: String? = null,
    val icon: String? = null,
    val color: String? = null,
    val bookCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)
