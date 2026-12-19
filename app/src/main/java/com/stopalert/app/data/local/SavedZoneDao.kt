package com.stopalert.app.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SavedZoneDao {
    @Query("SELECT * FROM saved_zones ORDER BY isFavorite DESC, lastUsedAt DESC LIMIT 50")
    fun observeAllZones(): Flow<List<SavedZoneEntity>>

    @Query("SELECT * FROM saved_zones WHERE isFavorite = 1 ORDER BY lastUsedAt DESC")
    fun observeFavorites(): Flow<List<SavedZoneEntity>>

    @Query("SELECT * FROM saved_zones WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): SavedZoneEntity?

    @Query(
        """
        SELECT * FROM saved_zones
        WHERE ABS(latitude - :lat) < 0.0005 AND ABS(longitude - :lon) < 0.0005
        LIMIT 1
        """
    )
    suspend fun findNear(lat: Double, lon: Double): SavedZoneEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(zone: SavedZoneEntity): Long

    @Update
    suspend fun update(zone: SavedZoneEntity)

    @Delete
    suspend fun delete(zone: SavedZoneEntity)

    @Query("UPDATE saved_zones SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: Long, favorite: Boolean)

    @Query("UPDATE saved_zones SET lastUsedAt = :timestamp WHERE id = :id")
    suspend fun touchLastUsed(id: Long, timestamp: Long = System.currentTimeMillis())
}
