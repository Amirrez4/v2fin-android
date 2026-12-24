package com.v2fin.app.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

object DatabaseMigrations {
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `vpn_sessions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `configTag` TEXT NOT NULL,
                    `configName` TEXT NOT NULL,
                    `protocol` TEXT NOT NULL,
                    `server` TEXT NOT NULL,
                    `port` INTEGER NOT NULL,
                    `startedAtMs` INTEGER NOT NULL,
                    `endedAtMs` INTEGER NOT NULL,
                    `rxBytes` INTEGER NOT NULL,
                    `txBytes` INTEGER NOT NULL,
                    `avgDelayMs` INTEGER NOT NULL,
                    `finalState` TEXT NOT NULL,
                    `networkLabel` TEXT NOT NULL
                )
                """.trimIndent()
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_vpn_sessions_startedAtMs` ON `vpn_sessions` (`startedAtMs`)"
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_vpn_sessions_configTag_startedAtMs` ON `vpn_sessions` (`configTag`, `startedAtMs`)"
            )
        }
    }

    // Explicit migration registry — NEVER use fallbackToDestructiveMigration().
    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}

@Database(
    entities = [
        ProbeSampleEntity::class,
        NetworkContextEntity::class,
        ConfigMetadataEntity::class,
        DiagnosticLogEntity::class,
        NetworkProfileEntity::class,
        VpnSessionEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class SmartV2RayDatabase : RoomDatabase() {
    abstract fun probeSampleDao(): ProbeSampleDao
    abstract fun networkContextDao(): NetworkContextDao
    abstract fun configMetadataDao(): ConfigMetadataDao
    abstract fun diagnosticLogDao(): DiagnosticLogDao
    abstract fun networkProfileDao(): NetworkProfileDao
    abstract fun vpnSessionDao(): VpnSessionDao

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
