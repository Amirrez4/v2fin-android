package com.v2fin.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.v2fin.app.data.TelemetryRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TelemetryMigrationAndRoomTest {

    private lateinit var context: Context
    private lateinit var db: SmartV2RayDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SmartV2RayDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun idempotentLegacyCsvImportConvertsMibToCanonicalMbpsWithoutDuplicates() = runTest {
        val tempCsv = File(context.cacheDir, "test_legacy_telemetry.csv")
        val now = System.currentTimeMillis()
        tempCsv.writeText(
            """
            timestamp_iso,epoch_ms,hour,source,network_type,config_tag,config_name,protocol,transport,security,server,port,alive,ttfb_ms,download_mbps,stability_pct,jitter_ms,score
            2026-12-15T10:00:00,$now,10,foreground,Cellular,tag_vless,VLESS-Reality,VLESS,tcp,reality,1.2.3.4,443,1,320,1.000,100,12.5,0.7500
            2026-12-15T10:05:00,${now + 1000},10,background,WiFi,tag_trojan,Trojan-gRPC,Trojan,grpc,tls,5.6.7.8,443,1,410,0.500,100,18.0,0.6200
            malformed,row
            """.trimIndent()
        )

        val dao = db.probeSampleDao()
        val firstImport = LegacyCsvImporter.importFromCsv(tempCsv, dao, convertLegacyMibToMbps = true)
        assertEquals(2, firstImport.rowsParsed)
        assertEquals(2, firstImport.rowsInserted)
        assertEquals(0, firstImport.rowsSkippedDuplicate)
        assertEquals(1, firstImport.rowsMalformed)

        // Running import a second time MUST be idempotent (0 new inserts, 2 skipped)
        val secondImport = LegacyCsvImporter.importFromCsv(tempCsv, dao, convertLegacyMibToMbps = true)
        assertEquals(2, secondImport.rowsParsed)
        assertEquals(0, secondImport.rowsInserted)
        assertEquals(2, secondImport.rowsSkippedDuplicate)

        val stored = dao.getAllAscending()
        assertEquals(2, stored.size)
        // Legacy 1.000 MiB/s -> 8.388608 Mbps
        assertEquals(8.388608, stored[0].downloadMbps, 1e-4)
        // Legacy 0.500 MiB/s -> 4.194304 Mbps
        assertEquals(4.194304, stored[1].downloadMbps, 1e-4)
        // Original CSV file must remain intact on disk
        assertTrue(tempCsv.exists())
        tempCsv.delete()
    }

    @Test
    fun roomSqlAggregationAndCsvExportWorkEndToEnd() = runTest {
        val dao = db.probeSampleDao()
        val now = System.currentTimeMillis()
        dao.insertAll(
            listOf(
                ProbeSampleEntity(
                    epochMs = now - 5000, hourOfDay = 12, dayOfWeek = 2, source = "foreground",
                    configTag = "t1", configName = "Reality-1", protocol = "VLESS", transport = "tcp",
                    security = "reality", server = "1.1.1.1", port = 443, alive = true,
                    ttfbMs = 200, downloadMbps = 24.0, stabilityPct = 100, jitterMs = 10.0, score = 0.85,
                    networkType = "Cellular", operatorNormalized = "Irancell"
                ),
                ProbeSampleEntity(
                    epochMs = now - 3000, hourOfDay = 12, dayOfWeek = 2, source = "background",
                    configTag = "t1", configName = "Reality-1", protocol = "VLESS", transport = "tcp",
                    security = "reality", server = "1.1.1.1", port = 443, alive = true,
                    ttfbMs = 300, downloadMbps = 16.0, stabilityPct = 100, jitterMs = 20.0, score = 0.75,
                    networkType = "Cellular", operatorNormalized = "Irancell"
                )
            )
        )

        val aggs = dao.getProtocolAggregations()
        assertEquals(1, aggs.size)
        assertEquals(2, aggs[0].totalTests)
        assertEquals(2, aggs[0].successCount)
        assertEquals(20.0, aggs[0].avgDownloadMbps, 1e-4)

        val repo = TelemetryRepository(context, db)
        val exported = repo.exportCsvFromRoom()
        assertTrue(exported.exists())
        val lines = exported.readLines().filter { it.isNotBlank() }
        assertEquals(3, lines.size) // header + 2 rows
        assertTrue(lines[0].contains("download_mbps"))
        assertTrue(lines[1].contains("Irancell"))
    }

    @Test
    fun roomMigration1To2PreservesExistingRowsAndCreatesVpnSessionsTable() = runTest {
        val dbName = "migration_1_to_2_test.db"
        val dbFile = context.getDatabasePath(dbName)
        dbFile.parentFile?.mkdirs()
        if (dbFile.exists()) dbFile.delete()

        val v1SqlDb = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(dbFile, null)
        v1SqlDb.execSQL("CREATE TABLE IF NOT EXISTS `probe_samples` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `epochMs` INTEGER NOT NULL, `hourOfDay` INTEGER NOT NULL, `dayOfWeek` INTEGER NOT NULL, `source` TEXT NOT NULL, `configTag` TEXT NOT NULL, `configName` TEXT NOT NULL, `protocol` TEXT NOT NULL, `transport` TEXT NOT NULL, `security` TEXT NOT NULL, `server` TEXT NOT NULL, `port` INTEGER NOT NULL, `alive` INTEGER NOT NULL, `ttfbMs` INTEGER NOT NULL, `downloadMbps` REAL NOT NULL, `stabilityPct` INTEGER NOT NULL, `jitterMs` REAL NOT NULL, `score` REAL NOT NULL, `confidence` REAL NOT NULL, `errorCategory` TEXT NOT NULL, `networkType` TEXT NOT NULL, `operatorName` TEXT NOT NULL, `operatorNormalized` TEXT NOT NULL, `mccMnc` TEXT NOT NULL, `ispName` TEXT NOT NULL, `ispAsn` TEXT NOT NULL, `networkProfileId` TEXT NOT NULL, `isMetered` INTEGER NOT NULL, `isRoaming` INTEGER NOT NULL, `correlationId` TEXT NOT NULL, `legacyRowHash` TEXT)")
        v1SqlDb.execSQL("CREATE TABLE IF NOT EXISTS `network_contexts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `capturedAtMs` INTEGER NOT NULL, `networkType` TEXT NOT NULL, `operatorName` TEXT NOT NULL, `operatorNormalized` TEXT NOT NULL, `mccMnc` TEXT NOT NULL, `ispName` TEXT NOT NULL, `ispAsn` TEXT NOT NULL, `ispSource` TEXT NOT NULL, `networkProfileId` TEXT NOT NULL, `isMetered` INTEGER NOT NULL, `isRoaming` INTEGER NOT NULL, `isValidated` INTEGER NOT NULL)")
        v1SqlDb.execSQL("CREATE TABLE IF NOT EXISTS `config_metadata` (`configTag` TEXT NOT NULL, `isFavorite` INTEGER NOT NULL, `groupTag` TEXT NOT NULL, `notes` TEXT NOT NULL, `addedAtMs` INTEGER NOT NULL, `lastUsedAtMs` INTEGER NOT NULL, PRIMARY KEY(`configTag`))")
        v1SqlDb.execSQL("CREATE TABLE IF NOT EXISTS `diagnostic_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestampMs` INTEGER NOT NULL, `level` TEXT NOT NULL, `category` TEXT NOT NULL, `correlationId` TEXT NOT NULL, `message` TEXT NOT NULL)")
        v1SqlDb.execSQL("CREATE TABLE IF NOT EXISTS `network_profiles` (`profileId` TEXT NOT NULL, `displayLabel` TEXT NOT NULL, `networkType` TEXT NOT NULL, `userAssignedIsp` TEXT NOT NULL, `createdAtMs` INTEGER NOT NULL, `updatedAtMs` INTEGER NOT NULL, PRIMARY KEY(`profileId`))")
        v1SqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_probe_samples_epochMs` ON `probe_samples` (`epochMs`)")
        v1SqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_probe_samples_configTag_epochMs` ON `probe_samples` (`configTag`, `epochMs`)")
        v1SqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_probe_samples_networkType_operatorNormalized_epochMs` ON `probe_samples` (`networkType`, `operatorNormalized`, `epochMs`)")
        v1SqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_probe_samples_protocol_transport_security` ON `probe_samples` (`protocol`, `transport`, `security`)")
        v1SqlDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_probe_samples_legacyRowHash` ON `probe_samples` (`legacyRowHash`)")
        v1SqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_network_contexts_capturedAtMs` ON `network_contexts` (`capturedAtMs`)")
        v1SqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_diagnostic_logs_timestampMs` ON `diagnostic_logs` (`timestampMs`)")
        v1SqlDb.execSQL("CREATE INDEX IF NOT EXISTS `index_diagnostic_logs_level_category` ON `diagnostic_logs` (`level`, `category`)")
        v1SqlDb.execSQL("INSERT INTO probe_samples (epochMs, hourOfDay, dayOfWeek, source, configTag, configName, protocol, transport, security, server, port, alive, ttfbMs, downloadMbps, stabilityPct, jitterMs, score, confidence, errorCategory, networkType, operatorName, operatorNormalized, mccMnc, ispName, ispAsn, networkProfileId, isMetered, isRoaming, correlationId, legacyRowHash) VALUES (1760000000000, 10, 2, 'foreground', 'legacy_tag', 'Legacy-Node', 'VLESS', 'tcp', 'reality', '1.2.3.4', 443, 1, 220, 25.0, 100, 8.0, 0.85, 0.9, '', 'WiFi', 'WiFi', 'WiFi', '', 'Shatel', 'AS44244', 'wifi_1', 0, 0, 'corr1', 'hash1')")
        v1SqlDb.version = 1
        v1SqlDb.close()

        val migratedDb = Room.databaseBuilder(context, SmartV2RayDatabase::class.java, dbName)
            .addMigrations(*DatabaseMigrations.ALL)
            .allowMainThreadQueries()
            .build()
        try {
            val samples = migratedDb.probeSampleDao().getAllAscending()
            assertEquals(1, samples.size)
            assertEquals("legacy_tag", samples[0].configTag)

            val insertedId = migratedDb.vpnSessionDao().insert(
                VpnSessionEntity(
                    configTag = "cf_ws",
                    configName = "CF-WS",
                    protocol = "VLESS",
                    server = "188.114.99.224",
                    port = 2053,
                    startedAtMs = 1760000001000L,
                    finalState = "CONNECTED",
                    networkLabel = "WiFi (AS44244)"
                )
            )
            assertTrue(insertedId > 0L)
            val sessions = migratedDb.vpnSessionDao().getRecent(10)
            assertEquals(1, sessions.size)
            assertEquals("cf_ws", sessions[0].configTag)
        } finally {
            migratedDb.close()
            dbFile.delete()
        }
    }
}
