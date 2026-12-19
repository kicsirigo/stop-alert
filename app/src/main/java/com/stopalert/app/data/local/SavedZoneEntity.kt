package com.stopalert.app.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "saved_zones")
data class SavedZoneEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val name: String,
    val subtitle: String = "",
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Int,
    val transportModeName: String,
    val isFavorite: Boolean = false,
    val vibrationOnly: Boolean = false,
    val lastUsedAt: Long = System.currentTimeMillis(),
    val createdAt: Long = System.currentTimeMillis()
)
