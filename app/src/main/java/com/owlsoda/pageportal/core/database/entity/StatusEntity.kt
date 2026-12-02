package com.owlsoda.pageportal.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Offline cache of Storyteller reading statuses (To Read, Reading, Read, and custom statuses).
 */
@Entity(
    tableName = "statuses",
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
data class StatusEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val serverId: Long,
    val remoteUuid: String,
    val name: String,
    val label: String? = null,
    val isDefault: Boolean = false
)
