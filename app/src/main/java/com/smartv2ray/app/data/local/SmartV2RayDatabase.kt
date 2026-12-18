package com.smartv2ray.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration

object DatabaseMigrations {
    // Explicit migration registry — NEVER use fallbackToDestructiveMigration().
    val ALL: Array<Migration> = emptyArray()
}

@Database(
    entities = [
        ProbeSampleEntity::class,
        NetworkContextEntity::class,
        ConfigMetadataEntity::class,
        DiagnosticLogEntity::class,
        NetworkProfileEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class SmartV2RayDatabase : RoomDatabase() {
    abstract fun probeSampleDao(): ProbeSampleDao
    abstract fun networkContextDao(): NetworkContextDao
    abstract fun configMetadataDao(): ConfigMetadataDao
    abstract fun diagnosticLogDao(): DiagnosticLogDao
    abstract fun networkProfileDao(): NetworkProfileDao

    companion object {
        private const val DB_NAME = "smartv2ray_telemetry.db"

        @Volatile
        private var instance: SmartV2RayDatabase? = null

        fun getInstance(context: Context): SmartV2RayDatabase {
            return instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    SmartV2RayDatabase::class.java,
                    DB_NAME
                )
                    .addMigrations(*DatabaseMigrations.ALL)
                    .build()
                    .also { instance = it }
            }
        }
    }
}
