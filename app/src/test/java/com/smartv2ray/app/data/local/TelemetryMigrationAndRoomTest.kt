package com.smartv2ray.app.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.smartv2ray.app.data.TelemetryRepository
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
}
