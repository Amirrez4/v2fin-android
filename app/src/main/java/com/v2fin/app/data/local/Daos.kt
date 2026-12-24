package com.v2fin.app.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class ProtocolAggregationRow(
    val protocol: String,
    val transport: String,
    val security: String,
    val totalTests: Int,
    val successCount: Int,
    val avgDownloadMbps: Double,
    val avgTtfbMs: Double,
    val avgScore: Double
)

data class OperatorAggregationRow(
    val networkType: String,
    val operatorNormalized: String,
    val ispName: String,
    val protocol: String,
    val transport: String,
    val security: String,
    val totalTests: Int,
    val successCount: Int,
    val avgDownloadMbps: Double,
    val avgTtfbMs: Double,
    val avgScore: Double
)

@Dao
interface ProbeSampleDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(sample: ProbeSampleEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(samples: List<ProbeSampleEntity>): List<Long>

    @Query("SELECT COUNT(*) FROM probe_samples")
    suspend fun countAll(): Int

    @Query("SELECT COUNT(*) FROM probe_samples")
    fun observeCount(): Flow<Int>

    @Query("SELECT * FROM probe_samples ORDER BY epochMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 500): List<ProbeSampleEntity>

    @Query("SELECT * FROM probe_samples WHERE epochMs >= :sinceEpochMs ORDER BY epochMs DESC")
    suspend fun getSamplesSince(sinceEpochMs: Long): List<ProbeSampleEntity>

    @Query("SELECT * FROM probe_samples ORDER BY epochMs ASC")
    suspend fun getAllAscending(): List<ProbeSampleEntity>

    @Query(
        """
        SELECT protocol, transport, security,
               COUNT(*) AS totalTests,
               SUM(CASE WHEN alive = 1 THEN 1 ELSE 0 END) AS successCount,
               COALESCE(AVG(CASE WHEN alive = 1 AND downloadMbps > 0 THEN downloadMbps END), 0.0) AS avgDownloadMbps,
               COALESCE(AVG(CASE WHEN alive = 1 AND ttfbMs > 0 THEN ttfbMs END), 0.0) AS avgTtfbMs,
               COALESCE(AVG(CASE WHEN alive = 1 THEN score END), 0.0) AS avgScore
        FROM probe_samples
        WHERE epochMs >= :sinceEpochMs
        GROUP BY protocol, transport, security
        ORDER BY avgScore DESC
        """
    )
    suspend fun getProtocolAggregations(sinceEpochMs: Long = 0L): List<ProtocolAggregationRow>

    @Query(
        """
        SELECT networkType, operatorNormalized, ispName,
               protocol, transport, security,
               COUNT(*) AS totalTests,
               SUM(CASE WHEN alive = 1 THEN 1 ELSE 0 END) AS successCount,
               COALESCE(AVG(CASE WHEN alive = 1 AND downloadMbps > 0 THEN downloadMbps END), 0.0) AS avgDownloadMbps,
               COALESCE(AVG(CASE WHEN alive = 1 AND ttfbMs > 0 THEN ttfbMs END), 0.0) AS avgTtfbMs,
               COALESCE(AVG(CASE WHEN alive = 1 THEN score END), 0.0) AS avgScore
        FROM probe_samples
        WHERE epochMs >= :sinceEpochMs
        GROUP BY networkType, operatorNormalized, ispName, protocol, transport, security
        ORDER BY totalTests DESC, avgScore DESC
        """
    )
    suspend fun getOperatorProtocolAggregations(sinceEpochMs: Long = 0L): List<OperatorAggregationRow>

    @Query("DELETE FROM probe_samples WHERE epochMs < :olderThanEpochMs")
    suspend fun deleteOlderThan(olderThanEpochMs: Long): Int

    @Query(
        """
        DELETE FROM probe_samples
        WHERE id NOT IN (
            SELECT id FROM probe_samples ORDER BY epochMs DESC LIMIT :keepLatest
        )
        """
    )
    suspend fun pruneToLatest(keepLatest: Int): Int

    @Query("DELETE FROM probe_samples")
    suspend fun deleteAll()
}

@Dao
interface NetworkContextDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: NetworkContextEntity): Long

    @Query("SELECT * FROM network_contexts ORDER BY capturedAtMs DESC LIMIT 1")
    suspend fun getLatest(): NetworkContextEntity?

    @Query(
        """
        DELETE FROM network_contexts
        WHERE id NOT IN (SELECT id FROM network_contexts ORDER BY capturedAtMs DESC LIMIT :keepLatest)
        """
    )
    suspend fun pruneToLatest(keepLatest: Int = 500): Int
}

@Dao
interface ConfigMetadataDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(metadata: ConfigMetadataEntity)

    @Query("SELECT * FROM config_metadata")
    suspend fun getAll(): List<ConfigMetadataEntity>

    @Query("SELECT * FROM config_metadata")
    fun observeAll(): Flow<List<ConfigMetadataEntity>>

    @Query("DELETE FROM config_metadata WHERE configTag = :tag")
    suspend fun deleteByTag(tag: String)
}

@Dao
interface DiagnosticLogDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: DiagnosticLogEntity): Long

    @Query("SELECT * FROM diagnostic_logs ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 200): List<DiagnosticLogEntity>

    @Query("SELECT * FROM diagnostic_logs ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecent(limit: Int = 100): Flow<List<DiagnosticLogEntity>>

    @Query(
        """
        DELETE FROM diagnostic_logs
        WHERE id NOT IN (SELECT id FROM diagnostic_logs ORDER BY timestampMs DESC LIMIT :keepLatest)
        """
    )
    suspend fun pruneToLatest(keepLatest: Int = 2000): Int

    @Query("DELETE FROM diagnostic_logs")
    suspend fun deleteAll()
}

@Dao
interface NetworkProfileDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(profile: NetworkProfileEntity)

    @Query("SELECT * FROM network_profiles WHERE profileId = :profileId LIMIT 1")
    suspend fun getById(profileId: String): NetworkProfileEntity?

    @Query("SELECT * FROM network_profiles ORDER BY updatedAtMs DESC")
    suspend fun getAll(): List<NetworkProfileEntity>

    @Query("SELECT * FROM network_profiles ORDER BY updatedAtMs DESC")
    fun observeAll(): Flow<List<NetworkProfileEntity>>

    @Query("DELETE FROM network_profiles WHERE profileId = :profileId")
    suspend fun deleteById(profileId: String)
}

@Dao
interface VpnSessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(session: VpnSessionEntity): Long

    @Query(
        """
        UPDATE vpn_sessions
        SET endedAtMs = :endedAtMs,
            rxBytes = :rxBytes,
            txBytes = :txBytes,
            avgDelayMs = :avgDelayMs,
            finalState = :finalState
        WHERE id = :id
        """
    )
    suspend fun finishSession(
        id: Long,
        endedAtMs: Long,
        rxBytes: Long,
        txBytes: Long,
        avgDelayMs: Long,
        finalState: String
    )

    @Query("SELECT * FROM vpn_sessions ORDER BY startedAtMs DESC LIMIT :limit")
    suspend fun getRecent(limit: Int = 50): List<VpnSessionEntity>

    @Query("SELECT * FROM vpn_sessions WHERE startedAtMs >= :sinceMs ORDER BY startedAtMs DESC")
    suspend fun getSince(sinceMs: Long): List<VpnSessionEntity>
}
