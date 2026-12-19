package com.stopalert.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [SavedZoneEntity::class],
    version = 1,
    exportSchema = false
)
abstract class StopAlertDatabase : RoomDatabase() {
    abstract fun savedZoneDao(): SavedZoneDao

    companion object {
        @Volatile
        private var INSTANCE: StopAlertDatabase? = null

        fun getInstance(context: Context): StopAlertDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    StopAlertDatabase::class.java,
                    "stop_alert.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
