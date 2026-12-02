package com.owlsoda.pageportal.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.owlsoda.pageportal.services.ServiceType

/**
 * Represents a connected Storyteller server in the local database.
 * Stores connection URLs (including optional LAN local URL for dual-URL failover),
 * cached v3 capability flags, and auth metadata.
 */
@Entity(tableName = "servers")
data class ServerEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val serviceType: String,
    val serverUrl: String,
    val username: String,
    val authToken: String?,
    val userId: String?,
    val displayName: String,
    val isActive: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val lastSyncAt: Long? = null,
    @ColumnInfo(defaultValue = "NULL")
    val localServerUrl: String? = null,
    @ColumnInfo(defaultValue = "NULL")
    val serverVersion: String? = null,
    @ColumnInfo(defaultValue = "0")
    val supportsV3Progress: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val supportsShelves: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val supportsSse: Boolean = false,
    @ColumnInfo(defaultValue = "NULL")
    val permissionsJson: String? = null
) {
    fun toServiceType(): ServiceType = ServiceType.valueOf(serviceType)
}
