package com.smartv2ray.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.smartv2ray.app.data.local.LegacyCsvImporter
import com.smartv2ray.app.data.local.ProbeSampleEntity
import com.smartv2ray.app.data.local.SmartV2RayDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SmartV2RayDatabaseInstrumentationTest {

    private lateinit var context: Context
    private lateinit var db: SmartV2RayDatabase

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, SmartV2RayDatabase::class.java).build()
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun databaseInsertsQueriesAndDeduplicatesCsvImport() = runBlocking {
        val dao = db.probeSampleDao()
        val now = System.currentTimeMillis()
        dao.insert(
            ProbeSampleEntity(
                epochMs = now, hourOfDay = 15, dayOfWeek = 3, source = "foreground",
                configTag = "cfg1", configName = "Reality-EU", protocol = "VLESS",
                transport = "tcp", security = "reality", server = "1.2.3.4", port = 443,
                alive = true, ttfbMs = 190, downloadMbps = 32.5, stabilityPct = 100,
                jitterMs = 9.0, score = 0.88, networkType = "Cellular", operatorNormalized = "Irancell"
            )
        )
        assertEquals(1, dao.countAll())

        val csv = File(context.cacheDir, "inst_legacy.csv")
        csv.writeText(
            """
            timestamp_iso,epoch_ms,hour,source,network_type,config_tag,config_name,protocol,transport,security,server,port,alive,ttfb_ms,download_mbps,stability_pct,jitter_ms,score
            2026-12-15T15:00:00,${now + 500},15,background,WiFi,cfg2,Trojan-1,Trojan,grpc,tls,5.6.7.8,443,1,240,1.0,100,10.0,0.80
            """.trimIndent()
        )
        val first = LegacyCsvImporter.importFromCsv(csv, dao)
        val second = LegacyCsvImporter.importFromCsv(csv, dao)
        assertEquals(1, first.rowsInserted)
        assertEquals(0, second.rowsInserted)
        assertEquals(2, dao.countAll())
        csv.delete()
    }
}
